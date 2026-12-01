package keystrokesmod.module.impl.player;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.UnaryOperator;
import keystrokesmod.Feral;
import keystrokesmod.event.GameTickEvent;
import keystrokesmod.event.PlayerTeleportEvent;
import keystrokesmod.event.PostMotionEvent;
import keystrokesmod.event.PrePlayerInputEvent;
import keystrokesmod.event.StrafeEvent;
import keystrokesmod.helper.RotationHelper;
import keystrokesmod.lag.api.EnumLagDirection;
import keystrokesmod.lag.api.LagRequest;
import keystrokesmod.lag.timeout.AbstractTimeout;
import keystrokesmod.mixin.impl.accessor.IAccessorEntityPlayerSP;
import keystrokesmod.module.Module;
import keystrokesmod.module.ModuleManager;
import keystrokesmod.module.impl.movement.Speed;
import keystrokesmod.module.setting.Setting;
import keystrokesmod.module.setting.impl.ButtonSetting;
import keystrokesmod.module.setting.impl.KeySetting;
import keystrokesmod.module.setting.impl.SliderSetting;
import keystrokesmod.platform.ornithe.ForgeEvents;
import keystrokesmod.platform.ornithe.ForgeEvents.EventPriority;
import keystrokesmod.platform.ornithe.ForgeEvents.LivingEvent.LivingKnockbackEvent;
import keystrokesmod.platform.ornithe.ForgeEvents.SubscribeEvent;
import keystrokesmod.utility.FrozenPlayerRenderer;
import keystrokesmod.utility.SimulatedPlayer;
import keystrokesmod.utility.Utils;
import net.minecraft.block.Block;
import net.minecraft.block.Blocks;
import net.minecraft.block.material.Material;
import net.minecraft.block.state.BlockState;
import net.minecraft.client.entity.living.player.Input;
import net.minecraft.client.entity.living.player.LocalClientPlayerEntity;
import net.minecraft.client.entity.living.player.RemoteClientPlayerEntity;
import net.minecraft.entity.living.effect.StatusEffect;
import net.minecraft.entity.living.effect.StatusEffectInstance;
import net.minecraft.network.packet.Packet;
import net.minecraft.network.packet.c2s.play.PlayerMoveC2SPacket;
import net.minecraft.network.packet.c2s.play.PlayerMoveC2SPacket.Angles;
import net.minecraft.network.packet.c2s.play.PlayerMoveC2SPacket.Position;
import net.minecraft.network.packet.c2s.play.PlayerMoveC2SPacket.PositionAndAngles;
import net.minecraft.network.packet.s2c.play.PlayerMoveS2CPacket;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.World;
import net.minecraft.world.chunk.WorldChunk;
import net.minecraft.world.chunk.WorldChunkSection;
import net.minecraft.world.gen.WorldGeneratorType;

/** Predicts movement and applies the selected void recovery mode. */
public final class VoidMotionStop extends Module {
    private static final int LEGIT = 0, BLINK = 1, PACKET = 2;
    private static final int FULL_DEPTH = 41;
    private static final int JUMP_LOOKAHEAD = 35;
    private static final double MOTION_EPSILON = .005;
    private static final double DEGREES = .0174532925199433;
    private final VoidMotionContext context = VoidMotionContext.INSTANCE;
    private final SliderSetting mode = new SliderSetting("Mode", LEGIT, new String[] {"Legit", "Blink", "Packet"});
    private final SliderSetting fallDistance = new SliderSetting("Fall Distance", " blocks", 0, 0, 10, .5);
    private final SliderSetting voidDistance =
            new SliderSetting("Void Distance", " blocks (41 = void)", FULL_DEPTH, 2, FULL_DEPTH, 1);
    private final KeySetting overrideKey = new KeySetting("Void Dist. Override Key", 0);
    private final SliderSetting overrideDistance =
            new SliderSetting("Void Dist. Override", " blocks (41 = void)", FULL_DEPTH, 2, FULL_DEPTH, 1);
    private final SliderSetting fallSimulations = new SliderSetting("Fall Simulations", 1, 0, 7, 1);
    private final KeySetting disableBind = new KeySetting("Disable Bind", 0);
    private final ButtonSetting displayFreeze = new ButtonSetting("Display Freeze", false);
    private final ButtonSetting blockClutch = new ButtonSetting("Block Clutch", true);
    private final SliderSetting maxFallDistance =
            new SliderSetting("Max. Fall Dist.", " blocks (41 = disabled)", 20, 1, FULL_DEPTH, 1);
    private final ButtonSetting flagAsLastOption = new ButtonSetting("Flag as last option", true);
    private final ButtonSetting featureRestrictions = new ButtonSetting("Feature restrictions", true);

    private World world;
    private LocalClientPlayerEntity player;
    private int activeMode = LEGIT, freezeTicks, flagCooldown;
    private RemoteClientPlayerEntity landingGhost;
    private long liquidUntil, lastSafe, flagAt;
    private boolean safe;
    private BlinkRecovery blink;
    private Vec3d pendingMotion;

    public VoidMotionStop() {
        super("Void Motion Stop", category.player);
        for (Setting setting : new Setting[] {
            mode, fallDistance, voidDistance, overrideKey, overrideDistance, fallSimulations,
            disableBind, displayFreeze, blockClutch, maxFallDistance, flagAsLastOption, featureRestrictions
        }) this.registerSetting(setting);
        ForgeEvents.MinecraftForge.EVENT_BUS.register(this.context);
        this.guiUpdate();
    }

    @Override
    public String getInfo() {
        return this.mode.getSelectedOption();
    }

    @Override
    public void guiUpdate() {
        int selected = (int) this.mode.getInput();
        this.fallDistance.setVisible(selected != LEGIT, this);
        this.fallSimulations.setVisible(selected == BLINK, this);
        this.flagAsLastOption.setVisible(selected == BLINK, this);
        this.featureRestrictions.setVisible(selected != LEGIT, this);
        this.overrideDistance.setVisible(this.overrideKey.getKey() != 0, this);
        this.displayFreeze.setVisible(selected == LEGIT, this);
        this.blockClutch.setVisible(selected == LEGIT, this);
        this.maxFallDistance.setVisible(selected == LEGIT, this);
    }

    @Override
    public void onEnable() {
        this.activeMode = (int) this.mode.getInput();
        this.clearState();
        this.checkContext();
    }

    @Override
    public void onDisable() {
        this.releaseBlink(this.world == mc.world && this.player == mc.player ? null : packet -> null);
        this.clearState();
    }

    @SubscribeEvent
    public void onWorldUnload(ForgeEvents.WorldEvent.Unload event) {
        if (event.world == this.world) this.reset();
    }

    @SubscribeEvent
    public void onGameTick(GameTickEvent event) {
        this.checkContext();
        this.checkMode();
    }

    @SubscribeEvent(priority = EventPriority.FIRST)
    public void onEarlyInput(PrePlayerInputEvent event) {
        this.checkContext();
        this.checkMode();
        if (this.player != null && this.activeMode == BLINK && this.freezeTicks >= 1 && !this.context.isServerGui()) {
            event.setForward(0);
            event.setStrafe(0);
            event.setJump(false);
            event.setSneak(true);
        }
    }

    @SubscribeEvent(priority = EventPriority.LAST)
    public void onInput(PrePlayerInputEvent event) {
        if (this.activeMode == LEGIT) this.updateClutch(this.handleLegitInput(event));
    }

    @SubscribeEvent
    public void onRenderWorld(ForgeEvents.RenderWorldLastEvent event) {
        if (this.activeMode == LEGIT
                && this.displayFreeze.isToggled()
                && this.landingGhost != null
                && this.world == mc.world
                && this.player == mc.player) {
            FrozenPlayerRenderer.render(this.landingGhost, event.partialTicks);
        }
    }

    private boolean handleLegitInput(PrePlayerInputEvent event) {
        LocalClientPlayerEntity p = this.player;
        if (p == null || p.onGround) this.landingGhost = null;
        boolean safeWalk = SafeWalk.canSafeWalk();
        if (this.ignore()
                || Scaffold.ownsPlacement()
                || !event.isJump() && p.onGround && (event.isSneak() || safeWalk)
                || (!p.onGround || event.isJump())
                        && safeWalk
                        && ModuleManager.safeWalk != null
                        && ModuleManager.safeWalk.sneak.isToggled()) {
            this.landingGhost = null;
            return false;
        }
        long now = System.currentTimeMillis();
        boolean water = p.isInWater(), ladder = p.isClimbing();
        if (water || ladder) this.liquidUntil = now + 1000;
        if (p.onGround
                && event.getForward() == 0
                && event.getStrafe() == 0
                && p.velocityX == 0
                && p.velocityZ == 0
                && p.x == p.prevX
                && p.y == p.prevY
                && p.z == p.prevZ
                && !water
                && !ladder) return false;

        Terrain terrain = this.terrain();
        LegitPlanner planner = new LegitPlanner(terrain, ladder);
        boolean rescue = false;
        boolean jump = event.isOriginalJump();
        int horizon = p.onGround && !mc.options.jumpKey.isPressed() && !p.input.jumping ? 3 : ladder ? 2 : 7;
        if (planner.tryPath(event, jump, true, horizon) || jump && planner.tryPath(event, false, false, horizon)) {
            this.lastSafe = now;
        } else if (this.blockClutch.isToggled()) {
            rescue = true;
        } else if (now - this.lastSafe < 150) {
            Utils.sendMessage("Void Motion Stop: Unable to find a safe spot for your current position. Sorry :(");
            this.lastSafe = 0;
        }
        if (water) {
            Box below = new Box(p.x, p.y - 1, p.z, p.x + 1, p.y, p.z + 1);
            if (p.velocityY < -.18 || !terrain.scan(below, true, false)) event.setJump(true);
        }
        return rescue;
    }

    private boolean ignore() {
        return this.world == null
                || this.player == null
                || this.player.ticks < 11
                || !this.world.isChunkLoaded(new BlockPos(this.player.x + .5, this.player.y + .5, this.player.z + .5))
                || !this.player.isAlive()
                || this.player.abilities.flying
                || this.player.noClip
                || this.disableBind.isPressed()
                || this.context.antiVoidTrackerIgnore()
                || enabled(ModuleManager.fly)
                || enabled(ModuleManager.longJump)
                || this.activeMode == LEGIT && (enabled(ModuleManager.speed) || enabled(ModuleManager.bHop));
    }

    private static boolean enabled(Module module) {
        return module != null && module.isEnabled();
    }

    private void updateClutch(boolean rescue) {
        Clutch clutch = (Clutch) ModuleManager.getModule(Clutch.class);
        if (clutch != null) {
            if (rescue) clutch.requestVoidRescue();
            else clutch.releaseVoidRescue();
        }
    }

    private int distance() {
        return (int) (this.overrideKey.isPressed() ? this.overrideDistance.getInput() : this.voidDistance.getInput());
    }

    private Terrain terrain() {
        return new Terrain(
                this.world,
                this.distance(),
                System.currentTimeMillis() < this.liquidUntil,
                this.player.width,
                this.activeMode == LEGIT);
    }

    private void checkContext() {
        if (this.world != mc.world || this.player != mc.player) {
            this.reset();
            this.world = mc.world;
            this.player = mc.player;
        }
    }

    private void reset() {
        this.releaseBlink(packet -> null);
        this.clearState();
        this.world = null;
        this.player = null;
    }

    private void checkMode() {
        int selected = (int) this.mode.getInput();
        if (this.activeMode != selected) {
            this.releaseBlink(null);
            this.clearState();
            this.activeMode = selected;
        }
    }

    private void clearState() {
        this.updateClutch(false);
        this.landingGhost = null;
        this.safe = false;
        this.pendingMotion = null;
        this.freezeTicks = this.flagCooldown = 0;
        this.liquidUntil = this.lastSafe = this.flagAt = 0;
    }

    private static boolean acceptInput(PrePlayerInputEvent event, float forward, float strafe, boolean jump) {
        event.setForward(forward);
        event.setStrafe(strafe);
        event.setJump(jump);
        event.setSneak(false);
        return true;
    }

    @SubscribeEvent
    public void onKnockback(LivingKnockbackEvent event) {
        this.landingGhost = null;
    }

    @SubscribeEvent
    public void onCorrection(PlayerTeleportEvent.Applying event) {
        this.checkContext();
        if (this.player == null || this.world == null) return;
        this.landingGhost = null;
        this.updateClutch(false);
        this.lastSafe = 0;
        if (this.activeMode != BLINK) return;
        PlayerMoveS2CPacket packet = event.packet;
        Set<PlayerMoveS2CPacket.Argument> relative = packet.getRelativeArgs();
        Vec3d position = new Vec3d(
                packet.getX() + (relative.contains(PlayerMoveS2CPacket.Argument.X) ? this.player.x : 0),
                packet.getY() + (relative.contains(PlayerMoveS2CPacket.Argument.Y) ? this.player.y : 0),
                packet.getZ() + (relative.contains(PlayerMoveS2CPacket.Argument.Z) ? this.player.z : 0));
        Terrain terrain = this.terrain();
        if (!terrain.overVoid(position)) {
            this.releaseBlink(null);
            this.safe = true;
        }
        if (this.flagAt != 0 && System.currentTimeMillis() - this.flagAt < 1200) {
            this.freezeTicks = 4;
            this.flagCooldown = 15;
            this.pendingMotion = this.findMotion(terrain, position, new Vec3d(0, 0, 0), .34, .49, .68, .79, .85, 1);
            this.flagAt = 0;
        }
    }

    @SubscribeEvent(priority = EventPriority.LAST)
    public void onPostMotion(PostMotionEvent event) {
        if (this.activeMode != PACKET || !this.featureAllowed() || this.ignore() || this.safeEnvironment()) return;
        LocalClientPlayerEntity p = this.player;
        if (isStationaryOrSneakingOnGround(p)) return;
        if (p.velocityY <= 0
                && this.context.lastGroundY(p) > p.y
                && p.fallDistance > this.fallDistance.getInput()
                && this.terrain().overVoid(new Vec3d(p.x, p.y, p.z))) {
            Feral.lagHandler.sendThroughLag(new Position(0, 0, 0, false));
        }
    }

    @SubscribeEvent(priority = EventPriority.LAST)
    public void beforeMoveFlying(StrafeEvent event) {
        if (this.activeMode != BLINK || this.player == null || this.world == null) return;
        --this.freezeTicks;
        if (this.flagCooldown > 0) --this.flagCooldown;
        if (this.freezeTicks > 0 || this.pendingMotion != null) event.afterMovement(this::afterMoveFlying);
        if (this.ignore()) {
            this.safe = false;
            this.releaseBlink(null);
            return;
        }
        LocalClientPlayerEntity p = this.player;
        Terrain terrain = this.terrain();
        boolean falling = !isStationaryOrSneakingOnGround(p)
                && this.featureAllowed()
                && !this.safeEnvironment()
                && this.predictsVoid(terrain, this.preview(true));
        if (!falling) {
            this.safe = true;
            this.releaseBlink(null);
            return;
        }
        if (this.blink == null && this.safe) {
            this.blink = new BlinkRecovery(this.preview(false), (IAccessorEntityPlayerSP) p);
            Feral.lagHandler.beginRecovery(this.blink.hold);
            this.safe = false;
            return;
        }
        if (this.blink != null && p.fallDistance > this.fallDistance.getInput() + .0005 && this.canRecover(terrain)) {
            this.finishBlink(terrain);
            if (!terrain.overVoid(new Vec3d(p.x, p.y, p.z))) return;
        }
        if (this.blink != null && System.currentTimeMillis() - this.blink.started >= 1337) this.releaseBlink(null);
        this.safe = false;
    }

    private void afterMoveFlying() {
        if (this.activeMode != BLINK || this.player == null) return;
        LocalClientPlayerEntity p = this.player;
        if (this.freezeTicks >= 1) p.velocityX = p.velocityY = p.velocityZ = 0;
        if (this.pendingMotion != null) {
            p.velocityX = this.pendingMotion.x;
            p.velocityY = this.pendingMotion.y;
            p.velocityZ = this.pendingMotion.z;
            this.pendingMotion = null;
        }
    }

    private boolean featureAllowed() {
        return !this.featureRestrictions.isToggled() || this.context.antiVoidFeatureAllowed();
    }

    private boolean safeEnvironment() {
        LocalClientPlayerEntity p = this.player;
        return p.onGround && p.isSneaking() || p.isClimbing() || p.isInWater() || p.isRiding() || p.noClip;
    }

    private static boolean isStationaryOrSneakingOnGround(LocalClientPlayerEntity p) {
        return p.onGround && (Math.hypot(p.velocityX, p.velocityZ) == 0 || p.isSneaking());
    }

    private SimulatedPlayer preview(boolean roundInput) {
        Input input = new Input();
        setInput(input, this.player.input.movementForward, this.player.input.movementSideways, false);
        if (roundInput) roundInput(input);
        return SimulatedPlayer.forMovementPreview(input);
    }

    private static void setInput(Input input, float forward, float strafe, boolean jump) {
        input.movementForward = forward;
        input.movementSideways = strafe;
        input.jumping = jump;
        input.sneaking = false;
    }

    private static void roundInput(Input input) {
        setInput(input, roundAxis(input.movementForward), roundAxis(input.movementSideways), false);
    }

    private static float roundAxis(float value) {
        return (float) (value > 0 ? Math.ceil(value) : Math.floor(value));
    }

    private boolean predictsVoid(Terrain terrain, SimulatedPlayer simulation) {
        Vec3d position = simulation.getPos();
        boolean below = terrain.overVoid(position);
        if (!below && !enabled(Scaffold.instance)) {
            below = terrain.overVoid(position.add(simulation.motionX, simulation.motionY, simulation.motionZ));
            if (!below) {
                simulation.tick();
                below = terrain.overVoid(simulation.getPos());
            }
        }
        if (!below) return false;
        for (int i = 0; i < (int) this.fallSimulations.getInput(); ++i) {
            simulation.tick();
            if (!terrain.overVoid(simulation.getPos())) return false;
        }
        return true;
    }

    private boolean canRecover(Terrain terrain) {
        if (terrain.distance < 12) return true;
        double fraction = (double) terrain.distance / FULL_DEPTH;
        SimulatedPlayer simulation = this.preview(false);
        Speed.Prediction speed = speedPrediction();
        boolean passed = false;
        for (int tick = 0; tick < (passed ? 45 : 25) * fraction; ++tick) {
            tickWithSpeed(simulation, speed);
            if (simulation.onGround || simulation.isInWater() || simulation.isOnLadder()) return false;
            if (tick >= 6 && !passed) {
                SimulatedPlayer test = simulation.fork();
                roundInput(test.movementInput);
                if (!this.predictsVoid(terrain, test)) passed = true;
            }
        }
        return true;
    }

    private static Speed.Prediction speedPrediction() {
        return enabled(ModuleManager.speed) ? ModuleManager.speed.prediction() : null;
    }

    private static void tickWithSpeed(SimulatedPlayer simulation, Speed.Prediction speed) {
        if (speed == null) simulation.tick();
        else speed.tick(simulation);
    }

    private double potionSpeed(double speed) {
        StatusEffectInstance boost = this.player.getEffectInstance(StatusEffect.SPEED);
        return boost == null ? speed : speed * (1 + .2 * (boost.getAmplifier() + 1));
    }

    private Vec3d findMotion(Terrain terrain, Vec3d position, Vec3d motion, double... extra) {
        double[] speeds = new double[extra.length + 4];
        speeds[1] = .06;
        speeds[2] = .12;
        speeds[3] = this.potionSpeed(.21);
        for (int i = 0; i < extra.length; i++) speeds[i + 4] = this.potionSpeed(extra[i]);
        for (int i = 0; i < speeds.length; i++) speeds[i] += Math.random() * .0095;
        SimulatedPlayer seed = this.preview(true);
        seed.setPosition(position.x, position.y, position.z);
        double reverse = Math.atan2(motion.x, -motion.z);
        double forward = Math.atan2(-motion.x, motion.z);
        for (double speed : speeds) {
            Vec3d candidate =
                    new Vec3d(-motion.x - Math.sin(reverse) * speed, motion.y, -motion.z + Math.cos(reverse) * speed);
            if (landsOverSupport(terrain, seed, candidate)) return candidate;
            candidate = new Vec3d(motion.x - Math.sin(forward) * speed, motion.y, motion.z + Math.cos(forward) * speed);
            if (landsOverSupport(terrain, seed, candidate)) return candidate;
        }
        for (double speed : speeds) {
            for (int angle = 0; speed != 0 && angle < 360; angle += 45) {
                double radians = angle * DEGREES;
                Vec3d candidate = new Vec3d(-Math.sin(radians) * speed, motion.y, Math.cos(radians) * speed);
                if (landsOverSupport(terrain, seed, candidate)) return candidate;
            }
        }
        return null;
    }

    private static boolean landsOverSupport(Terrain terrain, SimulatedPlayer seed, Vec3d motion) {
        SimulatedPlayer simulation = seed.fork();
        simulation.motionX = motion.x;
        simulation.motionY = motion.y;
        simulation.motionZ = motion.z;
        simulation.tick();
        return !terrain.overVoid(simulation.getPos());
    }

    private Vec3d flagPosition(Terrain terrain, Vec3d position) {
        List<Vec3d> offsets = new ArrayList<>(24);
        for (double radius : new double[] {.8, 1.2, 1.6}) {
            for (int angle = 0; angle < 360; angle += 45) {
                double distance = radius + Math.random() * .01, radians = angle * DEGREES;
                offsets.add(new Vec3d(-Math.sin(radians) * distance, 0, Math.cos(radians) * distance));
            }
        }
        for (double y : new double[] {0, -.5}) {
            for (Vec3d offset : offsets) {
                Vec3d pos = position.add(offset.x, y, offset.z);
                Box box = new Box(pos.x - .3F, pos.y, pos.z - .3F, pos.x + .3F, pos.y + 1.8F, pos.z + .3F)
                        .contract(.0625, .0625, .0625);
                if (terrain.scan(box, false, false)) return pos;
            }
        }
        return null;
    }

    private void finishBlink(Terrain terrain) {
        BlinkRecovery recovery = this.blink;
        SimulatedPlayer simulation = recovery.simulation;
        setInput(simulation.movementInput, 0, 0, false);
        Vec3d motion = this.findMotion(
                terrain, simulation.getPos(), new Vec3d(simulation.motionX, simulation.motionY, simulation.motionZ));
        if (motion != null) {
            simulation.motionX = motion.x;
            simulation.motionY = motion.y;
            simulation.motionZ = motion.z;
        } else if (this.flagCooldown < 1 && this.flagAsLastOption.isToggled()) {
            Vec3d position = this.flagPosition(terrain, simulation.getPos());
            if (position != null) {
                simulation.setPosition(position.x, position.y, position.z);
                this.flagAt = System.currentTimeMillis();
            }
        }
        LocalClientPlayerEntity owner = this.player;
        World ownerWorld = this.world;
        IAccessorEntityPlayerSP tracking = (IAccessorEntityPlayerSP) owner;
        recovery.walking.restore(tracking);
        this.releaseBlink(packet -> {
            if (mc.player != owner || mc.world != ownerWorld) return null;
            if (!(packet instanceof PlayerMoveC2SPacket)) return packet;
            tickWithSpeed(simulation, recovery.speed);
            if (!terrain.overVoid(simulation.getPos())) simulation.motionX = simulation.motionZ = 0;
            return WalkingState.packet(owner, tracking, simulation, (PlayerMoveC2SPacket) packet);
        });
        if (mc.player == owner && mc.world == ownerWorld) {
            Vec3d pos = simulation.getPos();
            owner.setPosition(pos.x, pos.y, pos.z);
            owner.velocityY = simulation.motionY;
            owner.velocityX = owner.velocityZ = 0;
            this.safe = true;
        }
    }

    private void releaseBlink(UnaryOperator<Packet<?>> transform) {
        BlinkRecovery recovery = this.blink;
        this.blink = null;
        if (recovery != null) Feral.lagHandler.finishRecovery(recovery.hold, transform);
    }

    /** A fresh plan for this input tick; only the selected landing preview persists. */
    private final class LegitPlanner {
        final Terrain terrain;
        final Vec3d origin;
        final float yaw;
        final boolean ladder, dry, previewLanding;
        final double fallLimit, jumpLimit, launchY;
        private SimulatedPlayer fallbackSeed, steeringSeed;

        LegitPlanner(Terrain terrain, boolean ladder) {
            this.terrain = terrain;
            this.ladder = ladder;
            this.dry = !ladder && !player.isInWater() && !player.isInLava() && !player.isRiding();
            this.previewLanding = displayFreeze.isToggled() && landingGhost == null;
            this.yaw = player.yaw;
            this.origin = new Vec3d(player.x, player.y, player.z);
            double ground = context.lastGroundY(player);
            this.launchY = player.onGround || ground == 0 ? this.origin.y : ground;
            this.fallLimit =
                    maxFallDistance.getInput() == FULL_DEPTH ? Double.POSITIVE_INFINITY : maxFallDistance.getInput();
            StatusEffectInstance boost = player.getEffectInstance(StatusEffect.JUMP_BOOST);
            this.jumpLimit = boost == null ? 3 : boost.getAmplifier() + 4;
        }

        private SimulatedPlayer fallbackSeed() {
            if (this.fallbackSeed == null) this.fallbackSeed = SimulatedPlayer.forMovementPreview(new Input());
            return this.fallbackSeed;
        }

        private SimulatedPlayer branch(SimulatedPlayer seed, float forward, float strafe, boolean jump) {
            SimulatedPlayer sim = seed.fork();
            setInput(sim.movementInput, forward, strafe, jump);
            return sim;
        }

        boolean tryPath(PrePlayerInputEvent event, boolean jump, boolean allowDelay, int horizon) {
            boolean sneak = event.isSneak();
            float scale = sneak ? .3F : 1;
            float forward = event.getForward() * scale, strafe = event.getStrafe() * scale;
            boolean steer = this.dry && !sneak;
            boolean edgeWalk = steer && player.onGround && !jump;
            boolean takeoff = steer && player.onGround && jump;
            if (edgeWalk) {
                if (this.canCoast(forward, strafe)) {
                    event.setJump(false);
                    return true;
                }
            } else if (!takeoff) {
                SimulatedPlayer requested = this.branch(this.fallbackSeed(), forward, strafe, jump);
                for (int tick = 0; !this.terrain.unsafe(requested.getPos()); tick++) {
                    if (tick == horizon) return true;
                    requested.tick();
                }
            }
            if (steer && !edgeWalk && this.guideJump(event, forward, strafe, jump)) return true;
            if (allowDelay && !sneak && !player.isInWater()) {
                boolean running = Math.hypot(player.velocityX, player.velocityZ) >= .02;
                int lastDelay = player.onGround && (jump || running) ? 3 : -1;
                for (int delay = jump ? 0 : -1; delay <= lastDelay; delay++) {
                    JumpLanding landing = this.delayedJump(forward, strafe, delay);
                    if (landing != null) return this.useLanding(event, forward, strafe, delay == 0, landing);
                }
            }
            if (edgeWalk && this.releaseUnsafeKeys(event, forward, strafe)) return true;
            // An unverified takeoff must not fall through to the short-horizon steering search.
            return !takeoff && this.chooseFallback(event, forward, strafe, jump, horizon);
        }

        private boolean releaseUnsafeKeys(PrePlayerInputEvent event, float forward, float strafe) {
            if (forward != 0 && strafe != 0) {
                if (this.canCoast(forward, 0)) return acceptInput(event, forward, 0, false);
                if (this.canCoast(0, strafe)) return acceptInput(event, 0, strafe, false);
            } else if ((forward != 0 || strafe != 0) && Math.abs(MathHelper.wrapDegrees(this.yaw * 4)) > 1) {
                // Follow the ledge if exactly one adjacent direction works; don't pick an arbitrary side.
                boolean left = this.canCoast(forward == 0 ? -1 : forward, strafe == 0 ? -1 : strafe);
                boolean right = this.canCoast(forward == 0 ? 1 : forward, strafe == 0 ? 1 : strafe);
                if (left != right) {
                    int side = left ? -1 : 1;
                    return acceptInput(event, forward == 0 ? side : forward, strafe == 0 ? side : strafe, false);
                }
            }
            return (forward != 0 || strafe != 0) && this.canCoast(0, 0) && acceptInput(event, 0, 0, false);
        }

        private SimulatedPlayer steer(float forward, float strafe, boolean jump) {
            if (this.steeringSeed == null) this.steeringSeed = SimulatedPlayer.forWalkingPreview(new Input());
            SimulatedPlayer sim = this.branch(this.steeringSeed, forward, strafe, jump);
            RotationHelper rotations = RotationHelper.get();
            Float sentYaw = rotations.fixMovement() ? rotations.getServerYaw() : null;
            if (sentYaw != null) {
                if (!rotations.ownsServerRelativeMovement())
                    RotationHelper.remapMovement(sim.movementInput, player.yaw, sentYaw);
                sim.rotationYaw = sentYaw;
            }
            return sim;
        }

        /** Take one step and verify that releasing the input would still stop safely. */
        private boolean canCoast(float forward, float strafe) {
            SimulatedPlayer sim = this.steer(forward, strafe, false);
            sim.tick();
            return this.coastsSafely(sim);
        }

        private boolean coastsSafely(SimulatedPlayer sim) {
            setInput(sim.movementInput, 0, 0, false);
            for (int tick = 0; tick < 48 && !this.terrain.unsafe(sim.getPos()); tick++) {
                // Vanilla rounds off smaller horizontal velocities before moving again.
                if (Math.abs(sim.motionX) < MOTION_EPSILON && Math.abs(sim.motionZ) < MOTION_EPSILON) return true;
                sim.tick();
            }
            return false;
        }

        private boolean guideJump(PrePlayerInputEvent event, float forward, float strafe, boolean jump) {
            JumpLanding landing = this.landing(forward, strafe, jump, true);
            if (landing == null) landing = this.landing(forward, strafe, jump, false);
            if (landing != null) return this.useLanding(event, forward, strafe, jump, landing);
            // Try letting go before adding any countersteering. If a tap suffices, replan next tick.
            if (forward != 0 || strafe != 0) {
                landing = this.landing(0, 0, jump, true);
                if (landing != null) return this.useLanding(event, 0, 0, jump, landing);
            }
            int bestForward = 0, bestStrafe = 0;
            float bestChange = Float.POSITIVE_INFINITY;
            for (int i = 0; i < 9; i++) {
                int f = i / 3 - 1, s = i % 3 - 1;
                if (f == 0 && s == 0 || f == forward && s == strafe) continue;
                float change = Math.abs(f - forward) + Math.abs(s - strafe);
                if (change >= bestChange) continue;
                JumpLanding candidate = this.landing(f, s, jump, true);
                if (candidate == null) continue;
                landing = candidate;
                bestForward = f;
                bestStrafe = s;
                bestChange = change;
            }
            return landing != null && this.useLanding(event, bestForward, bestStrafe, jump, landing);
        }

        private boolean useLanding(
                PrePlayerInputEvent event, float forward, float strafe, boolean jump, JumpLanding landing) {
            acceptInput(event, forward, strafe, jump);
            if (landing.preview != null && (jump || !player.onGround))
                landingGhost = FrozenPlayerRenderer.capture(player, landing.preview);
            return true;
        }

        private JumpLanding landing(float forward, float strafe, boolean jump, boolean tap) {
            SimulatedPlayer sim = this.steer(forward, strafe, jump && player.onGround);
            boolean crossesVoid = false;
            for (int tick = 0; tick < JUMP_LOOKAHEAD; tick++) {
                sim.tick();
                if (tap) setInput(sim.movementInput, 0, 0, false);
                else sim.movementInput.jumping = false;
                Vec3d pos = sim.getPos();
                if (!crossesVoid && this.canPreviewCrossing(sim)) crossesVoid = this.terrain.unsafe(pos, this.launchY);
                if (sim.isInWater()) return JumpLanding.safe(sim, crossesVoid);
                if (this.fellTooFar(sim, pos, this.launchY)) return null;
                if (sim.onGround) return this.checkLanding(sim, crossesVoid);
            }
            return null;
        }

        private JumpLanding delayedJump(float forward, float strafe, int delay) {
            SimulatedPlayer sim = this.steer(forward, strafe, false);
            for (int i = 0; i < delay; i++) sim.tick();
            if (delay >= 0 && !sim.onGround) return null;
            sim.movementInput.jumping = delay >= 0;
            boolean crossed = false, crossesVoid = false;
            double launchY = sim.getPos().y;
            for (int tick = 0; tick < JUMP_LOOKAHEAD; tick++) {
                Vec3d pos = sim.getPos();
                if (this.fellTooFar(sim, pos, this.origin.y)) return null;
                boolean unsafe = this.terrain.unsafe(pos);
                if (crossed && !unsafe && (sim.onGround || sim.isInWater())) return this.checkLanding(sim, crossesVoid);
                if (tick > 0 && unsafe) {
                    crossed = true;
                    if (!crossesVoid && this.canPreviewCrossing(sim)) {
                        // The normal scan already checked for water.
                        crossesVoid = pos.y <= launchY || this.terrain.overVoid(pos, launchY);
                    }
                }
                if (tick >= 6 && !crossed) break;
                sim.tick();
                if (tick == 0 && delay >= 0 && sim.getPos().y <= pos.y) return null;
                sim.movementInput.jumping = false;
            }
            return null;
        }

        private boolean canPreviewCrossing(SimulatedPlayer sim) {
            return this.previewLanding && !sim.onGround;
        }

        private boolean fellTooFar(SimulatedPlayer sim, Vec3d pos, double launchY) {
            return sim.fallDistance > this.fallLimit
                    || this.terrain.distance != FULL_DEPTH && launchY - pos.y >= this.terrain.scanDepth;
        }

        private JumpLanding checkLanding(SimulatedPlayer sim, boolean crossesVoid) {
            // Only keep the unmodified landing pose when it can be rendered.
            if (sim.onGround && !this.coastsSafely(crossesVoid ? sim.fork() : sim)) return null;
            return JumpLanding.safe(sim, crossesVoid);
        }

        /** Test nine input pairs; ties retain Hard's candidate ordering. */
        private boolean chooseFallback(
                PrePlayerInputEvent event, float forward, float strafe, boolean jump, int horizon) {
            SimulatedPlayer seed = this.fallbackSeed();
            float preferred = this.direction(forward, strafe);
            double direction = preferred * DEGREES;
            double speed = MathHelper.clamp(Math.hypot(seed.motionX, seed.motionZ), .3, 1);
            double x = this.origin.x + (this.ladder ? 0 : Math.sin(direction) * speed);
            double z = this.origin.z - (this.ladder ? 0 : Math.cos(direction) * speed);
            double bestScore = Double.NEGATIVE_INFINITY, bestTie = Double.NEGATIVE_INFINITY;
            boolean bestWithin = false, limitsFall = !Double.isInfinite(this.fallLimit);
            int best = -1;
            for (int i = 0; i < 9; i++) {
                int f = i / 3 - 1, s = i % 3 - 1;
                if (f == forward && s == strafe) continue;
                SimulatedPlayer sim = this.branch(seed, f, s, jump);
                double tie = i == 4
                        ? Double.POSITIVE_INFINITY
                        : Math.abs(MathHelper.wrapDegrees(preferred - this.direction(f, s)));
                boolean belowJump = true;
                for (int step = 0; step <= horizon; step++) {
                    belowJump &= sim.fallDistance <= this.jumpLimit;
                    sim.tick();
                }
                Vec3d pos = sim.getPos();
                boolean overVoid = this.terrain.overVoid(pos);
                boolean water = (overVoid || limitsFall) && this.terrain.water(pos);
                if (overVoid && !water) continue;
                boolean within = !limitsFall
                        || water
                        || belowJump && sim.fallDistance <= this.jumpLimit && this.withinLimit(sim);
                double dx = x - pos.x, dz = z - pos.z;
                double score = Math.sqrt(dx * dx + dz * dz) - Math.max(0, this.origin.y - pos.y);
                if (this.ladder) score = -score;
                if (best == -1
                        || within && !bestWithin
                        || within == bestWithin && (score > bestScore || score == bestScore && tie > bestTie)) {
                    best = i;
                    bestScore = score;
                    bestTie = tie;
                    bestWithin = within;
                }
            }
            return best != -1 && acceptInput(event, best / 3 - 1, best % 3 - 1, jump);
        }

        private float direction(float forward, float strafe) {
            return (float) Math.toDegrees(RotationHelper.getDirection(this.yaw, forward, strafe));
        }

        private boolean withinLimit(SimulatedPlayer sim) {
            if (sim.fallDistance > this.fallLimit) return false;
            if (sim.onGround) return true;
            SimulatedPlayer stopped = this.branch(sim, 0, 0, false);
            stopped.motionX = stopped.motionZ = 0;
            for (int i = 0; i < 60; i++) {
                if (stopped.fallDistance > this.fallLimit) return false;
                if (stopped.onGround) return true;
                stopped.tick();
            }
            return false;
        }
    }

    private static final class JumpLanding {
        // null result = unsafe; SAFE = valid landing without a display pose.
        private static final JumpLanding SAFE = new JumpLanding(null);
        final SimulatedPlayer preview;

        private JumpLanding(SimulatedPlayer preview) {
            this.preview = preview;
        }

        static JumpLanding safe(SimulatedPlayer landing, boolean crossesVoid) {
            return crossesVoid ? new JumpLanding(landing) : SAFE;
        }
    }

    private static final class Terrain {
        private final World world;
        private final boolean debug;
        final int distance;
        final boolean liquids;
        final double scanDepth, half, waterHalf;
        final BlockPos.Mutable pos = new BlockPos.Mutable();
        final List<Box> collisions = new ArrayList<>(2);
        private WorldChunk chunk;
        private int chunkX, chunkZ;

        Terrain(World world, int distance, boolean liquids, float width, boolean legit) {
            this.world = world;
            this.debug = world.getGeneratorType() == WorldGeneratorType.DEBUG_ALL_BLOCK_STATES;
            this.distance = distance;
            this.scanDepth = distance - .6;
            this.liquids = liquids;
            // Legit can use more of the real collision footprint while retaining a small margin.
            this.half = width * .5F - (legit ? .005 : 0);
            this.waterHalf = width * .45F;
        }

        private Box footprint(Vec3d at, double bottom, double width) {
            return new Box(at.x - width, bottom, at.z - width, at.x + width, at.y, at.z + width);
        }

        private WorldChunk chunkAt(int x, int z) {
            if (this.chunk == null || this.chunkX != x || this.chunkZ != z) {
                this.chunk = world.getChunkAt(x, z);
                this.chunkX = x;
                this.chunkZ = z;
            }
            return this.chunk;
        }

        boolean unsafe(Vec3d at) {
            return this.overVoid(at) && !this.water(at);
        }

        /** Don't count ground as a gap just because the jump rose above it. */
        boolean unsafe(Vec3d at, double launchY) {
            return this.overVoid(at, Math.min(at.y, launchY)) && !this.water(at);
        }

        boolean overVoid(Vec3d at) {
            return this.overVoid(at, at.y);
        }

        private boolean overVoid(Vec3d at, double referenceY) {
            double bottom = this.distance == FULL_DEPTH ? 0 : Math.max(0, referenceY - this.scanDepth);
            return !this.scan(this.footprint(at, bottom, this.half), this.liquids, false);
        }

        boolean water(Vec3d at) {
            return at.y >= 0 && this.scan(this.footprint(at, 0, this.waterHalf), false, true);
        }

        /** Scan actual block shapes; jump over empty vertical chunk sections. */
        boolean scan(Box bounds, boolean allowLiquid, boolean waterOnly) {
            int bottom = Math.max(0, MathHelper.floor(bounds.minY) - 1);
            int top = Math.min(255, MathHelper.floor(bounds.maxY));
            for (int x = MathHelper.floor(bounds.minX); x <= MathHelper.floor(bounds.maxX); x++) {
                for (int z = MathHelper.floor(bounds.minZ); z <= MathHelper.floor(bounds.maxZ); z++) {
                    // Debug worlds synthesize block states instead of storing them in the chunk.
                    WorldChunkSection[] sections =
                            this.debug ? null : this.chunkAt(x >> 4, z >> 4).getSections();
                    for (int y = top; y >= bottom; y--) {
                        BlockState state;
                        this.pos.set(x, y, z);
                        if (sections == null) {
                            state = this.world.getBlockState(this.pos);
                        } else {
                            WorldChunkSection section = sections[y >> 4];
                            if (section == null || section.isEmpty()) {
                                y &= ~15;
                                continue;
                            }
                            state = section.getBlockState(x & 15, y & 15, z & 15);
                        }
                        Block block = state.getBlock();
                        if (block == Blocks.AIR) continue;
                        if (waterOnly) {
                            if (block.getMaterial() == Material.WATER) return true;
                            Box solid = block.getCollisionShape(world, this.pos, state);
                            if (solid != null && solid.maxY > solid.minY) break;
                        } else {
                            if (allowLiquid
                                    && (block.getMaterial().isLiquid()
                                            || block == Blocks.LADDER
                                            || block == Blocks.VINE)) return true;
                            block.addCollisions(world, this.pos, state, bounds, this.collisions, null);
                            if (!this.collisions.isEmpty()) {
                                this.collisions.clear();
                                return true;
                            }
                        }
                    }
                }
            }
            return false;
        }
    }

    private static final class BlinkRecovery {
        final SimulatedPlayer simulation;
        final Speed.Prediction speed = speedPrediction();
        final WalkingState walking;
        final LagRequest hold = new LagRequest(EnumLagDirection.ONLY_OUTBOUND, new AbstractTimeout() {
            @Override
            protected boolean shouldHaveTimedOut() {
                return false;
            }
        });
        final long started = System.currentTimeMillis();

        BlinkRecovery(SimulatedPlayer simulation, IAccessorEntityPlayerSP player) {
            this.simulation = simulation;
            this.walking = new WalkingState(player);
        }
    }

    /** Snapshot of the packet baseline, independent of the client's actual position while blinking. */
    private static final class WalkingState {
        final double x, y, z;
        final float yaw, pitch;
        final int ticks;
        final boolean sprint;

        WalkingState(IAccessorEntityPlayerSP tracking) {
            this.x = tracking.getLastReportedPosX();
            this.y = tracking.getLastReportedPosY();
            this.z = tracking.getLastReportedPosZ();
            this.yaw = tracking.getLastReportedYaw();
            this.pitch = tracking.getLastReportedPitch();
            this.ticks = tracking.getTicksSinceSentPosition();
            this.sprint = tracking.getSentSprinting();
        }

        void restore(IAccessorEntityPlayerSP tracking) {
            tracking.setLastReportedPosX(this.x);
            tracking.setLastReportedPosY(this.y);
            tracking.setLastReportedPosZ(this.z);
            tracking.setLastReportedYaw(this.yaw);
            tracking.setLastReportedPitch(this.pitch);
            tracking.setTicksSinceSentPosition(this.ticks);
            tracking.setSentSprinting(this.sprint);
        }

        static PlayerMoveC2SPacket packet(
                LocalClientPlayerEntity owner,
                IAccessorEntityPlayerSP tracking,
                SimulatedPlayer sim,
                PlayerMoveC2SPacket original) {
            Vec3d pos = sim.getPos();
            float yaw = original.hasAngles() ? original.getYaw() : tracking.getLastReportedYaw();
            float pitch = original.hasAngles() ? original.getPitch() : tracking.getLastReportedPitch();
            double dx = pos.x - tracking.getLastReportedPosX();
            double dy = pos.y - tracking.getLastReportedPosY();
            double dz = pos.z - tracking.getLastReportedPosZ();
            boolean moving = dx * dx + dy * dy + dz * dz > 9e-4 || tracking.getTicksSinceSentPosition() >= 20;
            boolean rotating = yaw != tracking.getLastReportedYaw() || pitch != tracking.getLastReportedPitch();
            PlayerMoveC2SPacket replacement;
            if (owner.isRiding()) {
                replacement = new PositionAndAngles(owner.velocityX, -999, owner.velocityZ, yaw, pitch, sim.onGround);
                moving = false;
            } else if (moving && rotating) {
                replacement = new PositionAndAngles(pos.x, pos.y, pos.z, yaw, pitch, sim.onGround);
            } else if (moving) {
                replacement = new Position(pos.x, pos.y, pos.z, sim.onGround);
            } else if (rotating) {
                replacement = new Angles(yaw, pitch, sim.onGround);
            } else {
                replacement = new PlayerMoveC2SPacket(sim.onGround);
            }
            tracking.setTicksSinceSentPosition(tracking.getTicksSinceSentPosition() + 1);
            if (moving) {
                tracking.setLastReportedPosX(pos.x);
                tracking.setLastReportedPosY(pos.y);
                tracking.setLastReportedPosZ(pos.z);
                tracking.setTicksSinceSentPosition(0);
            }
            if (rotating) {
                tracking.setLastReportedYaw(yaw);
                tracking.setLastReportedPitch(pitch);
            }
            return replacement;
        }
    }
}
