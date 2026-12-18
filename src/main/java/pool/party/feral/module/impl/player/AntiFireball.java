package pool.party.feral.module.impl.player;

import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.Map;
import net.minecraft.entity.Entity;
import net.minecraft.entity.living.player.PlayerEntity;
import net.minecraft.entity.projectile.FireballEntity;
import net.minecraft.network.packet.Packet;
import net.minecraft.network.packet.c2s.play.ArmSwingC2SPacket;
import net.minecraft.network.packet.c2s.play.PlayerHandActionC2SPacket;
import net.minecraft.network.packet.c2s.play.PlayerInteractEntityC2SPacket;
import net.minecraft.network.packet.c2s.play.PlayerUseC2SPacket;
import net.minecraft.network.packet.s2c.play.EntityVelocityS2CPacket;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.HitResult;
import net.minecraft.world.World;
import pool.party.feral.clickgui.IncomingZoneEditor;
import pool.party.feral.event.ClientRotationEvent;
import pool.party.feral.event.GameTickEvent;
import pool.party.feral.event.NoEventPacketEvent;
import pool.party.feral.event.PostPlayerInputEvent;
import pool.party.feral.event.PreAttackEvent;
import pool.party.feral.event.PreEntityVelocityEvent;
import pool.party.feral.event.PreMotionEvent;
import pool.party.feral.event.RightClickMouseEvent;
import pool.party.feral.event.SendPacketEvent;
import pool.party.feral.helper.KeyInputTracker;
import pool.party.feral.helper.RotationHelper;
import pool.party.feral.module.Module;
import pool.party.feral.module.ModuleManager;
import pool.party.feral.module.impl.combat.KillAura;
import pool.party.feral.module.impl.render.HUD;
import pool.party.feral.module.setting.Setting;
import pool.party.feral.module.setting.impl.ButtonSetting;
import pool.party.feral.module.setting.impl.SliderSetting;
import pool.party.feral.platform.ornithe.ForgeEvents;
import pool.party.feral.platform.ornithe.ForgeEvents.EntityJoinWorldEvent;
import pool.party.feral.platform.ornithe.ForgeEvents.EventPriority;
import pool.party.feral.platform.ornithe.ForgeEvents.RenderWorldLastEvent;
import pool.party.feral.platform.ornithe.ForgeEvents.SubscribeEvent;
import pool.party.feral.utility.RenderUtils;
import pool.party.feral.utility.RotationUtils;
import pool.party.feral.utility.Utils;

public final class AntiFireball extends Module {
    private static final double AIM_REACH = 4.5;
    private static final double DRAG = 0.95;
    private static final double RETURN_MOTION = 0.0625;
    private static final int SILENT_MOVE_FIX = 0, NO_HIGHLIGHT = 0, HUD_COLOR = 2;

    private final SliderSetting range = new SliderSetting("Range", 5, 3, 8, 0.1);
    private final SliderSetting fov = new SliderSetting("FOV", 360, 1, 360, 1);
    private final ButtonSetting swing = new ButtonSetting("Swing", true);
    private final SliderSetting moveFix =
            new SliderSetting("Move fix", SILENT_MOVE_FIX, new String[] {"SILENT", "STRICT"});
    private final SliderSetting showTarget =
            new SliderSetting("Show target", NO_HIGHLIGHT, new String[] {"NONE", "DEFAULT", "HUD"});
    private final SliderSetting smoothing = new SliderSetting("Smoothing", "%", 20, 0, 100, 1) {
        @Override
        public void loadProfile(JsonObject data) {
            super.loadProfile(data);
            if (new JsonPrimitive(false).equals(data.get("Smooth rotations"))) this.setValue(0);
        }
    };
    private final ButtonSetting aimThroughBlocks = new ButtonSetting("Aim through blocks", true);
    private final ButtonSetting onlyIncoming = new ButtonSetting("Only incoming", false);
    private final ButtonSetting returnToSender = new ButtonSetting("Return to sender", false);
    private final ButtonSetting editZone = new ButtonSetting("Customize incoming zone", this::openZone);
    private final ZoneSettings incomingZone;

    private static final class Flight {
        private static final double SAME_HEADING = 0.9;
        final Vec3d launchLook;
        Vec3d ownDirection;
        boolean ownLaunch;
        boolean eligible;

        Flight(FireballEntity projectile) {
            boolean aimed = intersects(
                    pickBox(projectile), mc.player.getEyePosition(1), mc.player.yaw, mc.player.pitch, AIM_REACH);
            this.launchLook = aimed ? Utils.getLookVec(mc.player.yaw, mc.player.pitch) : null;
            this.eligible = !aimed && RotationUtils.distanceSqFromEyeToClosestOnAABB(projectile) > 9;
            if (projectile.shooter == mc.player) this.recordLaunch(flightMotion(projectile));
        }

        private void recordLaunch(Vec3d motion) {
            this.ownLaunch = true;
            if (motion.length() >= 0.025) this.ownDirection = motion.normalize();
        }

        boolean canTarget(FireballEntity projectile, Vec3d eye) {
            // Shooter metadata can survive a deflection. Compare against the original flight, not current aim.
            if (this.eligible && !this.ownLaunch && projectile.shooter != mc.player) return true;
            Vec3d motion = flightMotion(projectile);
            // A plugin may omit the shooter but launch directly along our crosshair.
            if (this.ownDirection == null
                    && (this.ownLaunch
                            || projectile.shooter == mc.player
                            || this.launchLook != null && motion.normalize().dot(this.launchLook) > SAME_HEADING)) {
                this.recordLaunch(motion);
                return false;
            }
            if (!isApproaching(projectile, eye, motion)) return false;
            if (this.ownDirection != null) return motion.dot(this.ownDirection) <= SAME_HEADING * motion.length();
            this.eligible = true;
            return true;
        }
    }

    private final Map<FireballEntity, Flight> flights = new IdentityHashMap<>();
    private World indexedWorld;
    private PlayerEntity indexedPlayer, sender;
    private FireballEntity target, lastHit;
    private boolean deflected, senderTarget, searchedSender;
    private Vec3d hitLook, reportedPosition;
    private volatile boolean actionThisTick;
    private float[] aim, claimed, previousView;
    private boolean tracking;

    // Let AntiVoid distinguish a deflection from a competing click, including nested events.
    static final class Deflection extends PreAttackEvent {
        private Deflection(HitResult hit) {
            super(hit);
        }
    }

    public AntiFireball() {
        super("Anti Fireball", category.player);
        this.editZone.visible = this.onlyIncoming.isToggled();
        for (Setting setting : new Setting[] {
            range, fov, swing, moveFix, showTarget, smoothing, aimThroughBlocks, onlyIncoming, editZone, returnToSender
        }) this.registerSetting(setting);
        this.incomingZone = new ZoneSettings(this);
    }

    @Override
    public void guiUpdate() {
        this.editZone.setVisible(this.onlyIncoming.isToggled(), this);
    }

    @Override
    public void guiButtonToggled(ButtonSetting setting) {
        if (setting == this.onlyIncoming) this.guiUpdate();
    }

    private void openZone() {
        if (this.onlyIncoming.isToggled() && Utils.nullCheck()) {
            mc.openScreen(new IncomingZoneEditor(this.incomingZone, this.range, this.moduleCategory()));
        }
    }

    @Override
    public void onDisable() {
        this.indexWorld(null, null);
    }

    private void indexWorld(World world, PlayerEntity player) {
        this.flights.clear();
        this.clearTarget();
        this.indexedWorld = world;
        this.indexedPlayer = player;
        // Seed once, then use join events and the world's entity-ID map.
        if (world != null) world.entities.forEach(this::index);
    }

    private void clearTarget() {
        this.target = this.lastHit = null;
        this.sender = null;
        this.senderTarget = this.searchedSender = this.deflected = false;
        this.hitLook = this.reportedPosition = null;
        this.aim = this.claimed = this.previousView = null;
        this.tracking = false;
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public void onEntityJoin(EntityJoinWorldEvent event) {
        if (event.world == this.indexedWorld && this.indexedPlayer == mc.player) this.index(event.entity);
    }

    private void index(Entity entity) {
        if (entity instanceof FireballEntity && entity.getShape() != null) {
            this.flights.computeIfAbsent((FireballEntity) entity, Flight::new);
        }
    }

    @SubscribeEvent
    public void onGameTick(GameTickEvent event) {
        this.actionThisTick = false;
        this.claimed = null;
        World world = Utils.nullCheck() ? mc.world : null;
        PlayerEntity player = world == null ? null : mc.player;
        if (world != this.indexedWorld || player != this.indexedPlayer) this.indexWorld(world, player);
        if (!canAct()) {
            this.clearTarget();
            return;
        }
        if (!this.isLive(this.lastHit)) this.lastHit = null;
        if (this.lastHit == null) this.deflected = false;
        else if (!this.deflected) {
            // The normal controller predicts a bounce locally; only server motion confirms it.
            Vec3d reported = serverPosition(this.lastHit);
            this.deflected = reported.subtract(this.reportedPosition).dot(this.hitLook) > RETURN_MOTION;
            this.reportedPosition = reported;
        }
        this.selectTarget();
    }

    private void selectTarget() {
        Vec3d eye = mc.player.getEyePosition(1);
        boolean senderEnabled = this.returnToSender.isToggled();
        Vec3d forward = senderEnabled ? Utils.getLookVec(mc.player.yaw, 0) : null;
        Box zone = this.onlyIncoming.isToggled() && !KeyInputTracker.isPhysicallyDown(mc.options.attackKey.getKeyCode())
                ? ZoneSettings.bounds(RenderUtils.boxCenter(mc.player.getShape()), this.incomingZone.values())
                : null;
        double range = this.range.getInput();
        double best = square(range + 3), senderRange = square(Math.max(range, 5.5));
        if (!this.deflected
                && this.lastHit != null
                && RotationUtils.distanceSqFromEyeToClosestOnAABB(this.lastHit) <= best) return;
        FireballEntity selected = null;
        boolean sending = false;
        Iterator<Map.Entry<FireballEntity, Flight>> it = this.flights.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<FireballEntity, Flight> flight = it.next();
            FireballEntity projectile = flight.getKey();
            if (!this.isIndexed(projectile)) {
                it.remove();
                continue;
            }
            if (!projectile.inChunk || !projectile.canBePunched() || projectile == this.lastHit && this.deflected)
                continue;
            if (projectile.getShape() == null || projectile.getShape().isInvalid()) continue;
            if (!flight.getValue().canTarget(projectile, eye)) continue;
            Box pickBox = pickBox(projectile);
            Vec3d nearest = RotationUtils.closestPointOnAabb(pickBox, eye);
            double distance = eye.squaredDistanceTo(nearest);
            if (distance > best
                    || selected != null && distance == best && projectile.getNetworkId() >= selected.getNetworkId())
                continue;
            boolean canSend =
                    forward != null && forward.dot(position(projectile, 0).subtract(eye)) >= 0;
            if (canSend && (distance > senderRange || !isApproaching(projectile, eye, flightMotion(projectile))))
                continue;
            if (!this.inFov(pickBox, eye, nearest) || zone != null && !canSend && !crossesZone(projectile, zone))
                continue;
            selected = projectile;
            sending = canSend;
            best = distance;
        }
        if (this.target != selected || this.senderTarget != sending) {
            this.sender = null;
            this.searchedSender = false;
        }
        if (!this.deflected) this.lastHit = null;
        this.target = selected;
        this.senderTarget = sending;
    }

    private boolean inFov(Box bounds, Vec3d eye, Vec3d nearest) {
        double half = this.fov.getInput() * 0.5;
        if (half >= 180 || intersects(bounds, eye, mc.player.yaw, mc.player.pitch, 30)) return true;
        Vec3d middle = RenderUtils.boxCenter(bounds);
        float pitchOffset = (float)
                (10 * MathHelper.clamp((eye.y - middle.y) / Math.max(0.001, middle.y - bounds.minY), -0.5, 0.5));
        Vec3d point = along(middle, nearest.subtract(middle), 0.875);
        float[] rotation = RotationUtils.getRotationsToPoint(
                point.x, nearest.y, point.z, mc.player.yaw, mc.player.pitch, pitchOffset);
        return Math.abs(MathHelper.wrapDegrees(rotation[0] - mc.player.yaw)) <= half
                && Math.abs(rotation[1] - mc.player.pitch) <= half;
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public void onRotation(ClientRotationEvent event) {
        this.claimed = null;
        if (!canAct()
                || mc.interactionManager == null
                || event.scriptRotations
                || event.yaw != null
                || event.pitch != null
                || busy()) {
            this.aim = null;
            return;
        }
        float[] camera = {mc.player.yaw, mc.player.pitch}, sent = RotationUtils.serverRotations;
        FireballEntity projectile = this.target;
        boolean live = this.isLive(projectile) && !(this.deflected && projectile == this.lastHit);
        Box bounds = live ? pickBox(projectile) : null;
        Vec3d eye = mc.player.getEyePosition(1);
        double reach = this.hitReach(), smooth = this.smoothing.getInput();
        boolean headHit = live && pick(projectile, bounds, eye, camera, reach) != null;
        float[] desired = live && !headHit ? this.aimAt(projectile, bounds, eye) : null;
        this.tracking = headHit || desired != null || live && projectile == this.lastHit;
        if (!this.tracking
                && (this.aim == null
                        || smooth == 0
                        || Math.abs(MathHelper.wrapDegrees(camera[0] - this.previousView[0])) > 20
                        || Math.abs(camera[1] - this.previousView[1]) > 8
                        || rotationGap(camera, this.aim) <= 1)) {
            this.aim = null;
            return;
        }
        if (this.aim == null || headHit) this.aim = camera.clone();
        if (!this.tracking) desired = camera;
        if (!headHit && desired != null) {
            float blend = (float) (this.tracking ? 1 - smooth * 0.006 : 0.55 - smooth * 0.0035);
            this.aim[0] += MathHelper.wrapDegrees(desired[0] - this.aim[0]) * blend;
            this.aim[1] += (desired[1] - this.aim[1]) * blend;
        }
        // Keep small corrections from twitching while the previous ray still has a clear hit.
        boolean stable = this.tracking
                && !headHit
                && smooth > 0
                && rotationGap(sent, this.aim) < 2
                && pick(projectile, bounds, eye, sent, reach) != null;
        this.claimed = headHit
                ? camera
                : stable ? sent : RotationUtils.fixRotation(this.aim[0], this.aim[1], sent[0], sent[1]);
        this.previousView = camera;
        event.claimExactRotations(this.claimed[0], this.claimed[1], true);
    }

    private static float rotationGap(float[] first, float[] second) {
        return Math.max(Math.abs(MathHelper.wrapDegrees(first[0] - second[0])), Math.abs(first[1] - second[1]));
    }

    private float[] aimAt(FireballEntity projectile, Box bounds, Vec3d eye) {
        Vec3d point = RenderUtils.boxCenter(bounds);
        Vec3d heading =
                !this.senderTarget ? null : projectile == this.lastHit ? this.hitLook : this.senderHeading(projectile);
        if (heading != null) {
            Vec3d wanted = along(eye, heading, eye.distanceTo(point));
            Box inset = bounds.contract(0.06, 0.06, 0.06);
            HitResult aligned = inset.clip(eye, wanted.add(heading));
            // Use the preferred return direction if it already crosses the fireball.
            point = aligned != null ? aligned.facePos : RotationUtils.closestPointOnAabb(inset, wanted);
        }
        if (!this.aimThroughBlocks.isToggled()
                && eye.squaredDistanceTo(RotationUtils.closestPointOnAabb(bounds, eye)) <= square(AIM_REACH)
                && !RotationUtils.canAimAtPoint(eye, point, projectile, AIM_REACH)) {
            double nearest = Double.POSITIVE_INFINITY;
            point = null;
            for (Vec3d candidate : RotationUtils.buildBackupPoints(projectile, eye)) {
                double distance = eye.squaredDistanceTo(candidate);
                if (distance >= nearest || !RotationUtils.canAimAtPoint(eye, candidate, projectile, AIM_REACH))
                    continue;
                nearest = distance;
                point = candidate;
            }
        }
        return point == null
                ? null
                : RotationUtils.getRotationsToPoint(point.x, point.y, point.z, mc.player.yaw, mc.player.pitch, 0);
    }

    private Vec3d senderHeading(FireballEntity projectile) {
        Vec3d motion = flightMotion(projectile);
        if (motion.length() < 0.025) return null;
        Vec3d back = new Vec3d(-motion.x, -motion.y, -motion.z).normalize();
        Vec3d origin = position(projectile, 0);
        if (!this.searchedSender) {
            this.searchedSender = true;
            double best = Double.POSITIVE_INFINITY;
            for (PlayerEntity player : mc.world.players) {
                if (player == mc.player || player.removed || Utils.isFriended(player)) continue;
                Vec3d delta = position(player, 0.55).subtract(origin);
                double distance = delta.dot(delta), behind = delta.dot(back);
                double lateral = Math.max(0, distance - square(behind));
                double score = lateral * 4 + behind * 0.05;
                if (distance >= 1
                        && distance <= 48 * 48
                        && behind >= 0.5
                        && lateral <= Math.max(9, square(behind) * 0.36)
                        && score < best) {
                    best = score;
                    this.sender = player;
                }
            }
        }
        if (this.sender == null || this.sender.removed) return back;
        Vec3d lead = displacement(this.sender);
        double horizontal = Math.hypot(lead.x, lead.z);
        double factor = horizontal > 0.55 ? 0.55 / horizontal : 1;
        lead = new Vec3d(
                lead.x * factor, this.sender.onGround ? 0 : MathHelper.clamp(lead.y, -0.45, 0.42), lead.z * factor);
        Vec3d relative = along(position(this.sender, 0.58).subtract(origin), motion, -0.5);
        double time = Math.min(7, interceptTime(relative, lead) + 0.5);
        return along(relative, lead, time).normalize();
    }

    private static double interceptTime(Vec3d distance, Vec3d velocity) {
        double a = velocity.dot(velocity) - square(1.15), b = 2 * distance.dot(velocity);
        double c = distance.dot(distance), fallback = Math.sqrt(c) / 1.15;
        if (Math.abs(a) < 1.0E-7) return b < -1.0E-7 ? -c / b : fallback;
        double discriminant = b * b - 4 * a * c;
        if (discriminant >= 0) {
            double root = Math.sqrt(discriminant);
            double first = (-b - root) / (2 * a), second = (-b + root) / (2 * a);
            if (first > 0) return second > 0 ? Math.min(first, second) : first;
            if (second > 0) return second;
        }
        return fallback;
    }

    @SubscribeEvent
    public void onPostInput(PostPlayerInputEvent event) {
        float[] facing = this.claimed;
        if (facing == null || this.moveFix.getInput() != SILENT_MOVE_FIX) return;
        RotationHelper helper = RotationHelper.get();
        if (helper.ownsServerRelativeMovement()
                && Float.valueOf(facing[0]).equals(helper.getServerYaw())
                && Float.valueOf(facing[1]).equals(helper.getServerPitch())) {
            RotationHelper.remapMovement(mc.player.input, mc.player.yaw, facing[0]);
        }
    }

    FireballEntity aimedFireball() {
        if (!isEnabled() || claimed == null || !tracking || deflected && target == lastHit) return null;
        return isLive(target) ? target : null;
    }

    // Clicks run before PreMotion. Pause them before the client predicts a placement.
    private boolean reservingHit() {
        return aimedFireball() != null && canAct() && !busy();
    }

    @SubscribeEvent(priority = EventPriority.FIRST)
    public void onRightClick(RightClickMouseEvent event) {
        if (this.reservingHit()) event.setCanceled(true);
    }

    @SubscribeEvent(priority = EventPriority.FIRST)
    public void onPreAttack(PreAttackEvent event) {
        // Our own PreAttackEvent is posted after marking the action below.
        if (!this.actionThisTick && this.reservingHit()) event.setCanceled(true);
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public void onPreMotion(PreMotionEvent event) {
        // Attack before movement; serverRotations still holds the previous tick here.
        float[] facing = this.claimed;
        if (!this.reservingHit()
                || facing[0] != event.getYaw()
                || facing[1] != event.getPitch()
                || Utils.isLocalPlayerSubUpdate()
                || this.actionThisTick
                || mc.interactionManager == null
                || mc.getNetworkHandler() == null) return;
        FireballEntity projectile = this.target;
        // Pick at the current movement angles, not at an older frame's crosshair.
        HitResult hit = pick(projectile, pickBox(projectile), mc.player.getEyePosition(1), facing, this.hitReach());
        if (hit == null) return;
        this.actionThisTick = true;
        if (ForgeEvents.MinecraftForge.EVENT_BUS.post(new Deflection(hit))) return;
        if (projectile != this.lastHit) {
            this.lastHit = projectile;
            this.hitLook = Utils.getLookVec(facing[0], facing[1]);
            this.reportedPosition = serverPosition(projectile);
            this.deflected = false;
        }
        boolean animate = this.swing.isToggled();
        Utils.attackEntity(projectile, animate, !animate);
        if (ModuleManager.antiVoid != null) ModuleManager.antiVoid.onFireballHit(projectile);
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public void onVelocity(PreEntityVelocityEvent event) {
        EntityVelocityS2CPacket packet = event.packet;
        if (!mc.isOnSameThread() || !this.isLive(this.lastHit) || this.lastHit.getNetworkId() != packet.getId()) return;
        Vec3d velocity = new Vec3d(packet.getVelocityX(), packet.getVelocityY(), packet.getVelocityZ());
        double forward = velocity.dot(this.hitLook) / 8000;
        if (forward > RETURN_MOTION) this.deflected = true;
        else if (this.deflected && forward < -RETURN_MOTION) this.lastHit = null;
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public void onSendPacket(SendPacketEvent event) {
        this.noteAction(event.getPacket());
    }

    @SubscribeEvent
    public void onNoEventPacket(NoEventPacketEvent event) {
        this.noteAction(event.getPacket());
    }

    private void noteAction(Packet<?> packet) {
        if (packet instanceof ArmSwingC2SPacket
                || packet instanceof PlayerInteractEntityC2SPacket
                || packet instanceof PlayerUseC2SPacket
                || packet instanceof PlayerHandActionC2SPacket) {
            this.actionThisTick = true;
        }
    }

    @SubscribeEvent
    public void onRenderWorld(RenderWorldLastEvent event) {
        int mode = (int) this.showTarget.getInput();
        if (mode == NO_HIGHLIGHT || !canAct() || !this.isLive(this.target)) return;
        FireballEntity projectile = this.target;
        int color = mode == HUD_COLOR
                ? HUD.getHudColor(0)
                : mc.player
                                        .getEyePosition(1)
                                        .subtract(position(projectile, 0.5))
                                        .dot(displacement(projectile))
                                < 0
                        ? 0xFF5555
                        : 0x55FF55;
        Box box = RenderUtils.interpolatedRenderBox(projectile, event.partialTicks);
        RenderUtils.withWorldOverlay(
                false,
                () -> RenderUtils.drawBoundingBox(
                        box, (color >> 16 & 255) / 255F, (color >> 8 & 255) / 255F, (color & 255) / 255F, 0.1F));
    }

    private static boolean canAct() {
        return Utils.nullCheck()
                && mc.screen == null
                && mc.getCamera() == mc.player
                && !mc.player.abilities.flying
                && !mc.player.isSpectator()
                && mc.player.isAlive();
    }

    private boolean busy() {
        return ModuleManager.antiVoidUsingItems() && !ModuleManager.antiVoid.allowsFireball(target)
                || ModuleManager.bedAura != null && ModuleManager.bedAura.shouldOverrideMouseOver()
                || ModuleManager.killAura != null && ModuleManager.killAura.isEnabled() && KillAura.target != null;
    }

    private boolean isLive(FireballEntity projectile) {
        return this.isIndexed(projectile) && projectile.inChunk && projectile.canBePunched();
    }

    private boolean isIndexed(FireballEntity projectile) {
        return projectile != null
                && this.indexedWorld != null
                && mc.world == this.indexedWorld
                && mc.player == this.indexedPlayer
                && projectile.world == this.indexedWorld
                && projectile.isAlive()
                && this.indexedWorld.getEntity(projectile.getNetworkId()) == projectile;
    }

    private static boolean isApproaching(FireballEntity projectile, Vec3d eye, Vec3d motion) {
        return eye.subtract(position(projectile, 0.5)).normalize().dot(motion) > 0.05;
    }

    private static Vec3d flightMotion(FireballEntity projectile) {
        if (projectile.ticks == 0) return velocity(projectile);
        Vec3d motion = displacement(projectile);
        return motion.length() < 0.025 ? velocity(projectile) : motion;
    }

    private static Vec3d displacement(Entity entity) {
        return new Vec3d(entity.x - entity.prevX, entity.y - entity.prevY, entity.z - entity.prevZ);
    }

    private static Vec3d velocity(Entity entity) {
        return new Vec3d(entity.velocityX, entity.velocityY, entity.velocityZ);
    }

    private static Vec3d position(Entity entity, double heightFraction) {
        return new Vec3d(entity.x, entity.y + entity.height * heightFraction, entity.z);
    }

    private static Vec3d serverPosition(Entity entity) {
        return new Vec3d(entity.lastKnownX / 32.0, entity.lastKnownY / 32.0, entity.lastKnownZ / 32.0);
    }

    private static boolean crossesZone(FireballEntity projectile, Box zone) {
        Vec3d point = position(projectile, 0), speed = velocity(projectile), observed = displacement(projectile);
        double ax = speed.x / DRAG - observed.x, ay = speed.y / DRAG - observed.y, az = speed.z / DRAG - observed.z;
        double acceleration = Math.sqrt(ax * ax + ay * ay + az * az);
        double cap = acceleration > 0.5 ? 0.5 / acceleration : 1;
        for (int tick = 0; tick < 60; tick++) {
            Vec3d next = point.add(speed);
            if (zone.contains(point) || zone.clip(point, next) != null) return true;
            point = next;
            speed = new Vec3d((speed.x + ax * cap) * DRAG, (speed.y + ay * cap) * DRAG, (speed.z + az * cap) * DRAG);
        }
        return false;
    }

    private static boolean intersects(Box box, Vec3d eye, float yaw, float pitch, double reach) {
        return box.contains(eye) || box.clip(eye, along(eye, Utils.getLookVec(yaw, pitch), reach)) != null;
    }

    private double hitReach() {
        return Math.min(this.range.getInput(), mc.interactionManager.hasExtendedReach() ? AIM_REACH : 3);
    }

    private static HitResult pick(FireballEntity projectile, Box box, Vec3d eye, float[] facing, double reach) {
        if (!intersects(box, eye, facing[0], facing[1], reach)) return null;
        HitResult hit = RotationUtils.rayTrace(mc.interactionManager.getReach(), 1, facing, null);
        return hit != null && hit.entity == projectile ? hit : null;
    }

    private static Box pickBox(FireballEntity projectile) {
        float border = projectile.getPickRadius();
        return projectile.getShape().grown(border, border, border);
    }

    private static Vec3d along(Vec3d origin, Vec3d direction, double distance) {
        return origin.add(direction.x * distance, direction.y * distance, direction.z * distance);
    }

    private static double square(double value) {
        return value * value;
    }

    /** Persistent dimensions and offsets, shared by the incoming check and its draft editor. */
    public static final class ZoneSettings {
        private static final String[] KEYS = {"width", "height", "depth", "X offset", "Y offset", "Z offset"};
        private static final double[] DEFAULT = {3, 4, 3, 0, 0, 0};
        private final SliderSetting[] sliders = new SliderSetting[DEFAULT.length];

        private ZoneSettings(AntiFireball owner) {
            for (int i = 0; i < this.sliders.length; i++) {
                SliderSetting slider = new SliderSetting("Incoming " + KEYS[i], DEFAULT[i], min(i), max(i), 0.1);
                slider.visible = false;
                owner.registerSetting(this.sliders[i] = slider);
            }
        }

        public double[] values() {
            double[] zone = defaults();
            for (int i = 0; i < zone.length; i++) {
                double value = this.sliders[i].getInput();
                if (Double.isFinite(value)) zone[i] = MathHelper.clamp(value, min(i), max(i));
            }
            return zone;
        }

        public void save(double[] zone) {
            for (int i = 0; i < zone.length; i++) this.sliders[i].setValue(zone[i]);
        }

        public static double[] defaults() {
            return DEFAULT.clone();
        }

        public static double min(int axis) {
            return axis < 3 ? 0.5 : -6;
        }

        public static double max(int axis) {
            return axis < 3 ? 12 : 6;
        }

        public static Box bounds(Vec3d origin, double[] zone) {
            Vec3d center = origin.add(zone[3], zone[4], zone[5]);
            return new Box(center.x, center.y, center.z, center.x, center.y, center.z)
                    .grown(zone[0] / 2, zone[1] / 2, zone[2] / 2);
        }
    }
}
