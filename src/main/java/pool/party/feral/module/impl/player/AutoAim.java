package pool.party.feral.module.impl.player;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.DoubleFunction;
import net.minecraft.client.entity.living.player.LocalClientPlayerEntity;
import net.minecraft.client.render.entity.EntityRenderDispatcher;
import net.minecraft.entity.FishingBobberEntity;
import net.minecraft.entity.living.effect.StatusEffect;
import net.minecraft.entity.living.effect.StatusEffectInstance;
import net.minecraft.entity.living.player.PlayerEntity;
import net.minecraft.item.BowItem;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.item.SwordItem;
import net.minecraft.network.packet.c2s.play.PlayerMoveC2SPacket;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.HitResult;
import net.minecraft.world.World;
import org.lwjgl.input.Mouse;
import org.lwjgl.opengl.GL11;
import pool.party.feral.event.ClientRotationEvent;
import pool.party.feral.event.DispatchPacketEvent;
import pool.party.feral.event.GameTickEvent;
import pool.party.feral.event.PostMotionEvent;
import pool.party.feral.event.PreUpdateEvent;
import pool.party.feral.event.ReceivePacketEvent;
import pool.party.feral.event.RightClickMouseEvent;
import pool.party.feral.helper.LeadPrediction.TargetPrediction;
import pool.party.feral.helper.PlayerLeadTracker;
import pool.party.feral.helper.RotationHelper;
import pool.party.feral.mixin.impl.accessor.IAccessorMinecraft;
import pool.party.feral.module.Module;
import pool.party.feral.module.setting.Setting;
import pool.party.feral.module.setting.impl.ButtonSetting;
import pool.party.feral.module.setting.impl.GroupSetting;
import pool.party.feral.module.setting.impl.SliderSetting;
import pool.party.feral.platform.ornithe.ForgeEvents;
import pool.party.feral.platform.ornithe.ForgeEvents.EventPriority;
import pool.party.feral.platform.ornithe.ForgeEvents.RenderWorldLastEvent;
import pool.party.feral.platform.ornithe.ForgeEvents.SubscribeEvent;
import pool.party.feral.platform.ornithe.ForgeEvents.WorldEvent.Unload;
import pool.party.feral.utility.BlockUtils;
import pool.party.feral.utility.CombatTargeting;
import pool.party.feral.utility.RenderUtils;
import pool.party.feral.utility.RotationUtils;
import pool.party.feral.utility.Theme;
import pool.party.feral.utility.Utils;

/** Predictive bow and fishing-rod aim ported from Hard. */
public final class AutoAim extends Module {
    private static final int FULL_DRAW = 20;
    private static final int CLOSE_DRAW = 8;
    private static final float YAW_STEP = 40, PITCH_STEP = 15;
    private static final double OPPONENT_LOOK_COS = Math.cos(Math.toRadians(80));

    private final GroupSetting weapons = new GroupSetting("Weapons");
    private final ButtonSetting bow = new ButtonSetting(weapons, "Bow", true, "Bows");
    private final ButtonSetting rod = new ButtonSetting(weapons, "Rod", true, "Fishing Rods");
    private final SliderSetting fov = new SliderSetting("FOV", " degrees", 8, 1, 360, 1);
    private final SliderSetting range = new SliderSetting("Range", " blocks", 80, 8, 160, 1);
    private final GroupSetting targets = new GroupSetting("Targets");
    private final ButtonSetting players = new ButtonSetting(targets, "Players", true);
    private final ButtonSetting teammates = new ButtonSetting(targets, "Teammates", false);
    private final ButtonSetting invisible = new ButtonSetting(targets, "Invisible", false, "Invisible Players");
    private final SliderSetting bowFlight = new SliderSetting("Bow Flight", " seconds", 1.5, 0.2, 3.5, 0.1);
    private final ButtonSetting closeRange = new ButtonSetting("Close Range", false);
    private final SliderSetting closeRangeDistance =
            new SliderSetting("Close Range Distance", " blocks", 6, 2, 12, 0.5);
    private final SliderSetting minimumConfidence = new SliderSetting("Minimum Confidence", "%", 40, 20, 95, 5);
    private final SliderSetting rodMode = new SliderSetting("Rod Mode", 0, new String[] {"Manual", "Automatic"});
    private final SliderSetting minimumRodRange = new SliderSetting("Minimum Rod Range", " blocks", 2.8, 1, 10, 0.1);
    private final SliderSetting maximumRodRange = new SliderSetting("Maximum Rod Range", " blocks", 4.5, 1, 12, 0.1);
    private final SliderSetting cooldown = new SliderSetting("Cooldown", " seconds", 0.5, 0.05, 1.5, 0.05);
    private final GroupSetting automaticConditions = new GroupSetting("Automatic Conditions");
    private final ButtonSetting notWhilstHoldingLeft =
            new ButtonSetting(automaticConditions, "Not whilst holding left", true);
    private final ButtonSetting notWhilstHoldingRight =
            new ButtonSetting(automaticConditions, "Not whilst holding right", true);
    private final ButtonSetting holdingWeapon = new ButtonSetting(automaticConditions, "Holding weapon", true);
    private final ButtonSetting opponentLooking = new ButtonSetting(automaticConditions, "Opponent looking", true);
    private final ButtonSetting visualise = new ButtonSetting("Visualise", false);

    private final PlayerLeadTracker leads = new PlayerLeadTracker(true);
    private final AimSolver solver = new AimSolver(this.leads);
    private final MovementHistory motion = new MovementHistory();
    private LocalClientPlayerEntity player;
    private World world;
    private PlayerEntity target;
    private AimResult solution;
    private Action pending;
    private int hitStreak, missStreak;
    private boolean close, smoothing, aiming;
    private float smoothedYaw, smoothedPitch;

    private RodState rodState = RodState.READY;
    private boolean castActive, swappedToRod;
    private int swordSlot = -1;
    private int castTick, cooldownTicks;

    private long armedSequence;
    private int loftPlanTick = -1;
    private LoftStart loftStart;
    private LoftShot loftShot;
    private int loftPauseTicks;
    private boolean loftReleasePending;

    private List<Vec3d> bowPreview = Collections.emptyList();
    private TargetPrediction fallbackPreview;
    private boolean triedFallbackPreview;
    private long lastRenderNanos;
    private Vec3d previewPosition, previewAim;

    public AutoAim() {
        super("Auto Aim", category.player);
        for (Setting setting : new Setting[] {
            weapons,
            bow,
            rod,
            fov,
            range,
            targets,
            players,
            teammates,
            invisible,
            bowFlight,
            closeRange,
            closeRangeDistance,
            minimumConfidence,
            rodMode,
            minimumRodRange,
            maximumRodRange,
            cooldown,
            automaticConditions,
            notWhilstHoldingLeft,
            notWhilstHoldingRight,
            holdingWeapon,
            opponentLooking,
            visualise
        }) this.registerSetting(setting);
        // Keep the last actually sent pose available even when enabling mid-draw.
        ForgeEvents.MinecraftForge.EVENT_BUS.register(this.motion);
        this.guiUpdate();
    }

    @Override
    public void guiUpdate() {
        boolean automatic = this.rod.isToggled() && this.rodMode.is(1);
        this.minimumRodRange.setVisible(automatic, this);
        this.maximumRodRange.setVisible(automatic, this);
        this.automaticConditions.setVisible(automatic, this);
        this.closeRangeDistance.setVisible(this.bow.isToggled() && this.closeRange.isToggled(), this);
    }

    @Override
    public void onEnable() {
        this.reset(mc.player, mc.world);
    }

    @Override
    public void onDisable() {
        this.reset(null, null);
    }

    @SubscribeEvent
    public void onWorldUnload(Unload event) {
        if (event.world == this.world) this.reset(null, null);
    }

    @SubscribeEvent(priority = EventPriority.LAST)
    public void onReceivePacket(ReceivePacketEvent event) {
        this.leads.onPacket(event.getPacket());
    }

    @SubscribeEvent(priority = EventPriority.FIRST)
    public void onGameTick(GameTickEvent event) {
        if (this.player != mc.player || this.world != mc.world) this.reset(mc.player, mc.world);
        if (!Utils.nullCheck()) return;

        // Commit at input HEAD, before another aim solve or charge increment.
        this.flushLoftRelease();
        if (this.loftShot != null && (!this.sameLoftBow() || --this.loftPauseTicks == 0)) this.clearLoftShot();
        this.aiming = false;
        this.bowPreview = Collections.emptyList();
        this.triedFallbackPreview = false;
        if (!this.canOperate() || !this.usingBow()) this.loftStart = null;
        if (!this.leads.tick(this.bow.isToggled(), this.target) && this.target != null) {
            this.changeTarget(null);
        }
        if (this.cooldownTicks > 0 && --this.cooldownTicks == 0) this.rodState = RodState.READY;
        this.tickRod();
    }

    @SubscribeEvent
    public void onClientRotation(ClientRotationEvent event) {
        if (!this.canOperate()) {
            if (mc.player == null || mc.player.fishingBobber == null) this.restoreSlot();
            this.clearAim();
            this.smoothing = this.close = false;
            return;
        }
        boolean aimingBow = this.usingBow();
        boolean automatic = !aimingBow && this.rod.isToggled() && this.rodMode.is(1);
        boolean holdingRod = this.holdingRod();
        if (!aimingBow && !automatic && !(this.rod.isToggled() && holdingRod)) {
            this.changeTarget(null);
            this.clearAim();
            this.smoothing = this.close = false;
            return;
        }
        if (automatic && !this.automaticConditionsMet()) {
            this.restoreSlot();
            this.changeTarget(null);
            this.clearAim();
            this.close = false;
            return;
        }

        this.changeTarget(this.selectTarget(automatic));
        if (this.target == null) {
            if (this.player.fishingBobber == null) this.restoreSlot();
            this.solution = null;
            this.hitStreak = 0;
            if (aimingBow && this.smoothing) this.turnBow(event, this.player.yaw, this.player.pitch, false);
            return;
        }

        boolean canCast = this.rodState == RodState.READY && this.player.fishingBobber == null;
        if (automatic && (!holdingRod && canCast || holdingRod && !this.swappedToRod)) {
            int sword = this.findSwordSlot();
            if (sword < 0 || !holdingRod && findRodSlot() < 0) {
                if (!holdingRod) this.changeTarget(null);
                return;
            }
            this.swordSlot = sword;
            this.swappedToRod = holdingRod;
        }
        if (aimingBow) {
            this.aimBow(event);
        } else {
            if (canCast) {
                this.solution =
                        this.solver.solveRod(this.world, this.player, this.target, this.latency(), this.confidence());
                this.updateOutcome(false);
                if (!event.hasExactRotations()
                        && hit(this.solution)
                        && this.hitStreak >= 2
                        && withinAim(this.solution, 3)) {
                    this.pending = automatic && !holdingRod ? Action.SWAP_TO_ROD : Action.CAST_ROD;
                }
            }
            if (viable(this.solution)) this.claim(event, this.solution.getYaw(), this.solution.getPitch());
        }
    }

    private void aimBow(ClientRotationEvent event) {
        boolean wasClose = this.close;
        this.close = this.closeRange.isToggled()
                && this.player.distanceTo(this.target) <= this.closeRangeDistance.getInput() + (wasClose ? 0.75 : 0);
        if (wasClose != this.close) {
            this.hitStreak = 0;
            this.pending = null;
        }
        int draw = this.drawTicks();
        int releaseDraw = this.drawingBow() ? Math.min(FULL_DRAW, draw + 1) : 0;
        if (!this.solveBow(draw, releaseDraw)) {
            this.hitStreak = 0;
            this.pending = null;
            this.claimSmoothed(event);
            return;
        }

        this.planLoftStart(true);
        this.updateOutcome(true);
        AimResult shot = this.solution;
        if (viable(shot) && shot.getTicks() <= this.flightTicks() && this.reachable(shot)) {
            boolean loft = shot.isLofted();
            int requiredDraw = this.close ? CLOSE_DRAW : FULL_DRAW;
            double tolerance = this.close ? this.closeAimTolerance() : 1.5;
            if (!event.hasExactRotations()
                    && hit(shot)
                    && (loft
                            ? this.drawingBow() && releaseDraw == shot.getDrawTicks()
                            : draw >= requiredDraw
                                    && this.hitStreak >= (this.close ? 1 : 2)
                                    && withinAim(shot, tolerance))) {
                this.pending = this.close && !loft ? Action.CLOSE_BOW : Action.RELEASE_BOW;
                if (loft) this.armedSequence = this.motion.sequence();
            }

            if (loft) {
                float[] sent = RotationUtils.serverRotations;
                int remaining = Math.max(1, shot.getDrawTicks() - draw);
                this.smoothedYaw = sent[0] + loftStep(yawGap(shot.getYaw(), sent[0]), remaining, YAW_STEP);
                this.smoothedPitch = sent[1] + loftStep(shot.getPitch() - sent[1], remaining, PITCH_STEP);
                this.smoothing = true;
                this.claimSmoothed(event);
            } else {
                this.turnBow(event, shot.getYaw(), shot.getPitch(), this.close);
            }
        } else if (!blocked(shot)) {
            this.claimSmoothed(event);
        }
    }

    private boolean solveBow(int draw, int releaseDraw) {
        double latency = this.latency();
        boolean recentVelocity = !this.close && this.leads.hasRecentVelocity(this.target);
        if (recentVelocity && !this.solver.isHitboxHidden(this.world, this.player, this.target)) {
            this.solution = null;
            return false;
        }
        double speed = this.close ? Math.max(arrowSpeed(CLOSE_DRAW), arrowSpeed(draw)) : 3.0;
        this.solution = recentVelocity
                ? this.solver.solveHiddenBow(
                        this.world, this.player, this.target, releaseDraw, this.flightTicks(), latency)
                : this.solver.solveBow(
                        this.world,
                        this.player,
                        this.target,
                        speed,
                        latency + (this.close ? 0 : this.lateralLead()),
                        this.close ? 0.18 : this.confidence(),
                        releaseDraw,
                        this.flightTicks(),
                        latency);
        return true;
    }

    @SubscribeEvent
    public void onPreUpdate(PreUpdateEvent event) {
        // Also covers a player update before the next client input phase.
        this.flushLoftRelease();
        if (!this.pendingLoftRelease()) this.performAction();
    }

    @SubscribeEvent
    public void onPostMotion(PostMotionEvent event) {
        if (this.pendingLoftRelease()) this.performAction();
        this.updateBowPreview();
    }

    private boolean pendingLoftRelease() {
        return this.pending == Action.RELEASE_BOW && this.solution != null && this.solution.isLofted();
    }

    private void performAction() {
        Action action = this.pending;
        if (action == null || !this.canOperate()) return;
        this.pending = null;
        if (action == Action.RELEASE_BOW || action == Action.CLOSE_BOW) {
            this.tryReleaseBow(action == Action.CLOSE_BOW);
        } else {
            this.useRod(action);
        }
    }

    private void tryReleaseBow(boolean closeShot) {
        AimResult shot = this.solution;
        if (!this.usingBow()
                || !this.drawingBow()
                || this.target == null
                || !hit(shot)
                || this.leads.hasPendingTeleport(this.target)) return;
        int draw = this.drawTicks();
        if (closeShot
                && (!this.closeRange.isToggled()
                        || !this.close
                        || draw < CLOSE_DRAW
                        || !this.validBowTarget(this.target)
                        || this.player.distanceTo(this.target) > this.closeRangeDistance.getInput() + 0.75)) return;
        if (shot.isLofted()) {
            MovementPose pose = this.motion.snapshot();
            if (Math.min(FULL_DRAW, draw) < shot.getDrawTicks()
                    || pose.sequence <= this.armedSequence
                    || !this.validBowTarget(this.target)
                    || !this.validLoft(shot, this.target, pose, draw)) return;
            if (draw < FULL_DRAW) {
                if (!this.loftReleasePending) {
                    this.loftShot = new LoftShot(this.player, this.target, draw, shot, pose);
                    this.loftPauseTicks = 3;
                    this.loftReleasePending = true;
                }
                return;
            }
        }
        this.releaseBow();
    }

    private void flushLoftRelease() {
        if (!this.loftReleasePending) return;
        LoftShot shot = this.loftShot;
        this.loftReleasePending = false;
        if (!this.sameLoftBow()
                || !this.canOperate()
                || !this.usingBow()
                || !this.drawingBow()
                || this.player.getItemInUse() != shot.usedStack
                || this.drawTicks() != shot.draw
                || !this.validBowTarget(shot.target)
                || this.leads.hasPendingTeleport(shot.target)
                || shot.pose.sequence != this.motion.sequence()) {
            this.clearLoftShot();
            return;
        }
        this.leads.flush();
        if (this.validLoft(shot.solution, shot.target, shot.pose, shot.draw)) {
            this.releaseBow();
        } else {
            this.clearLoftShot();
        }
    }

    private boolean validLoft(AimResult shot, PlayerEntity target, MovementPose pose, int draw) {
        return this.solver.validateLoftedShot(
                this.world, this.player, target, shot, draw, this.latency(), pose.yaw, pose.pitch, pose.position);
    }

    private void releaseBow() {
        mc.interactionManager.stopUsingHand(this.player);
        if (Mouse.isButtonDown(1)) ((IAccessorMinecraft) mc).setRightClickDelayTimer(2);
        this.hitStreak = 0;
    }

    @SubscribeEvent(priority = EventPriority.FIRST)
    public void onLoftRedraw(RightClickMouseEvent event) {
        if (this.loftShot == null) return;
        if (this.sameLoftBow()) event.setCanceled(true);
        else this.clearLoftShot();
    }

    @SubscribeEvent(priority = EventPriority.LAST)
    public void onBowStart(RightClickMouseEvent event) {
        if (!event.isVanillaInput() || !this.canOperate() || !this.usingBow() || this.drawingBow()) return;
        HitResult hit = mc.crosshairTarget;
        if (hit != null
                && hit.type != HitResult.Type.MISS
                && (hit.type != HitResult.Type.BLOCK
                        || !BlockUtils.isSuitableBridgeBlock(BlockUtils.getBlock(hit.getPos())))) {
            return;
        }
        // A new physical press can arrive after this tick's regular rotation event.
        if (this.loftPlanTick != this.player.ticks) {
            this.changeTarget(this.selectTarget(false));
            this.loftPlanTick = this.player.ticks;
            if (this.target != null && !this.leads.hasPendingTeleport(this.target)) {
                boolean previousClose = this.close;
                this.close = false;
                boolean solved = this.solveBow(0, 0);
                this.close = previousClose;
                if (solved) this.planLoftStart(false);
            }
        }
        LoftStart start = this.loftStart;
        if (start != null
                && start.matches(this.player, this.target)
                && hit(this.solution)
                && this.solution.isLofted()
                && this.validBowTarget(this.target)
                && !this.leads.hasPendingTeleport(this.target)
                && this.player.ticks < Math.min(start.tick, start.deadline)) {
            event.setCanceled(true);
        }
    }

    private void planLoftStart(boolean canAimNow) {
        int now = this.player.ticks;
        this.loftPlanTick = now;
        if (this.drawingBow()) {
            this.loftStart = null;
            return;
        }
        if (this.loftStart != null) this.loftStart.tick = -1;
        if (!isPartialLoft(this.solution)) return;
        if (this.loftStart == null || !this.loftStart.matches(this.player, this.target)) {
            this.loftStart = new LoftStart(this.player, this.target);
        }
        int wait = this.loftWait(this.solution, now, canAimNow);
        if (wait < 0) return;
        // A delayed start changes the intercept. Only wait if the revised aim and charge agree.
        for (int attempt = 0; attempt < 3 && (attempt != 0 || wait != 0); attempt++) {
            this.solution = this.solver.solveHiddenBow(
                    this.world, this.player, this.target, 0, this.flightTicks(), this.latency() + wait);
            if (!isPartialLoft(this.solution)) return;
            int revised = this.loftWait(this.solution, now, canAimNow);
            if (revised == wait) break;
            if (revised < 0 || attempt == 2) return;
            wait = revised;
        }
        this.loftStart.tick = now + wait;
    }

    private int loftWait(AimResult shot, int now, boolean canAimNow) {
        int draw = shot.getDrawTicks();
        float[] sent = RotationUtils.serverRotations;
        double tolerance = Math.toDegrees(Math.atan2(0.15, Math.max(1, this.player.distanceTo(this.target))));
        int maxWait = Math.max(0, this.loftStart.deadline - now);
        for (int wait = 0; wait <= maxWait; wait++) {
            float yaw = sent[0], pitch = sent[1];
            for (int tick = canAimNow ? 0 : 1; tick < wait + draw; tick++) {
                int remaining = Math.max(1, draw - Math.max(0, tick - wait));
                yaw += loftStep(yawGap(shot.getYaw(), yaw), remaining, YAW_STEP);
                pitch += loftStep(shot.getPitch() - pitch, remaining, PITCH_STEP);
            }
            if (Math.abs(yawGap(shot.getYaw(), yaw)) <= tolerance && Math.abs(shot.getPitch() - pitch) <= tolerance)
                return wait;
        }
        return -1;
    }

    private boolean sameLoftBow() {
        LoftShot shot = this.loftShot;
        return shot != null
                && this.bow.isToggled()
                && this.currentContext()
                && this.player.inventory.selectedSlot == shot.slot
                && this.player.getItemInHand() == shot.heldStack;
    }

    private void clearLoftShot() {
        this.loftShot = null;
        this.loftReleasePending = false;
        this.loftPauseTicks = 0;
    }

    private void tickRod() {
        if (!this.rod.isToggled()) {
            this.restoreSlot();
            this.rodState = RodState.READY;
            return;
        }
        if (!this.holdingRod()) {
            if (this.rodState != RodState.COOLDOWN && (!this.swappedToRod || this.pending != Action.SWAP_TO_ROD)) {
                this.swappedToRod = false;
                this.swordSlot = -1;
                this.rodState = RodState.READY;
            }
            return;
        }
        FishingBobberEntity hook = this.player.fishingBobber;
        if (hook == null) {
            if (this.rodState == RodState.CAST
                    && this.player.ticks - this.castTick > 10 + Math.ceil(this.leads.getPingTicks())) {
                this.beginRodCooldown();
            }
        } else if (this.castActive) {
            this.rodState = RodState.CAST;
            int travel = this.solution == null ? 20 : this.solution.getTicks();
            DoubleFunction<TargetPrediction> forecast =
                    this.target == null ? null : this.leads.forecast(this.target, false);
            boolean missed = hook.ticks > 3 && !this.hookApproaching(hook, forecast);
            TargetPrediction atHook =
                    forecast == null ? null : forecast.apply(this.latency() + Math.max(1, travel - hook.ticks));
            Box hookBox = hook.getShape();
            if (this.target != null
                    && (hook.hookedEntity == this.target
                            || hookBox != null
                                    && this.target
                                            .getShape()
                                            .grown(0.35, 0.35, 0.35)
                                            .intersects(hookBox))) {
                this.pending = Action.REEL_ROD;
            } else if (atHook == null || atHook.getConfidence() < this.confidence()) {
                this.pending = Action.RECYCLE_ROD;
            } else if (hook.hookedEntity != null || hook.ticks > travel + 10 || hook.removed || missed) {
                this.pending = Action.REEL_ROD;
            }
        }
    }

    private boolean hookApproaching(FishingBobberEntity hook, DoubleFunction<TargetPrediction> forecast) {
        if (forecast == null
                || !(this.targetAngle(this.target) <= 360)
                || !this.world.players.contains(this.target)
                || !this.player.canSee(this.target)) return false;
        Vec3d start = new Vec3d(hook.x, hook.y, hook.z);
        Vec3d velocity = new Vec3d(hook.velocityX, hook.velocityY, hook.velocityZ);
        double latency = this.latency();
        for (int tick = 1; tick <= 24; tick++) {
            Vec3d end = start.add(velocity);
            HitResult block = this.world.rayTrace(start, end, false, true, false);
            TargetPrediction lead = forecast.apply(latency + tick);
            if (lead == null) return true;
            Box bounds = targetBox(this.target, lead.getX(), lead.getY(), lead.getZ())
                    .grown(0.3, 0.3, 0.3);
            HitResult hit = bounds.clip(start, end);
            if (hit != null
                    && (block == null
                            || start.squaredDistanceTo(hit.facePos) <= start.squaredDistanceTo(block.facePos))) {
                return true;
            }
            if (block != null) return false;
            start = end;
            velocity = new Vec3d(velocity.x * 0.92, velocity.y * 0.92 - 0.04, velocity.z * 0.92);
        }
        return false;
    }

    private void useRod(Action action) {
        if (action == Action.SWAP_TO_ROD) {
            int slot = this.swordSlot < 0 ? -1 : findRodSlot();
            if (slot < 0) return;
            this.swappedToRod = true;
            Utils.switchSlot(slot, true);
        }
        if (!this.holdingRod()) return;
        boolean hookOut = this.player.fishingBobber != null;
        if (action == Action.CAST_ROD || action == Action.SWAP_TO_ROD) {
            if (!hookOut) {
                this.useHeldRod();
                this.rodState = RodState.CAST;
                this.castTick = this.player.ticks;
                this.castActive = true;
            } else if (action == Action.SWAP_TO_ROD) {
                return;
            }
        } else {
            this.castActive = false;
            if (action == Action.RECYCLE_ROD) {
                this.rodState = RodState.READY;
                this.cooldownTicks = 0;
                this.solution = null;
            } else {
                this.beginRodCooldown();
            }
            if (this.swappedToRod) this.restoreSlot();
            else if (hookOut) this.useHeldRod();
        }
        this.hitStreak = 0;
    }

    private void useHeldRod() {
        mc.interactionManager.useItem(this.player, this.world, this.player.getItemInHand());
    }

    private void beginRodCooldown() {
        this.rodState = RodState.COOLDOWN;
        this.cooldownTicks = this.swappedToRod ? Math.max(1, (int) Math.round(this.cooldown.getInput() * 20)) : 1;
        this.solution = null;
        this.hitStreak = 0;
        this.castActive = false;
    }

    private boolean automaticConditionsMet() {
        return (!this.notWhilstHoldingLeft.isToggled() || !Mouse.isButtonDown(0))
                && (!this.notWhilstHoldingRight.isToggled() || !Mouse.isButtonDown(1))
                && (!this.holdingWeapon.isToggled() || Utils.holdingWeapon());
    }

    private static int findRodSlot() {
        return Utils.findHotbarSlot(AutoAim::isRod);
    }

    private int findSwordSlot() {
        ItemStack held = this.player.getItemInHand();
        return held != null && held.getItem() instanceof SwordItem
                ? this.player.inventory.selectedSlot
                : Utils.findHotbarSlot(stack -> stack != null && stack.getItem() instanceof SwordItem);
    }

    private void restoreSlot() {
        if (this.swappedToRod
                && this.currentContext()
                && this.holdingRod()
                && this.swordSlot >= 0
                && this.swordSlot != this.player.inventory.selectedSlot
                && mc.interactionManager != null) {
            Utils.switchSlot(this.swordSlot, true);
        }
        if (this.swappedToRod) this.swordSlot = -1;
        this.swappedToRod = false;
    }

    private PlayerEntity selectTarget(boolean automaticRod) {
        double limit = this.fov.getInput();
        double bestAngle = limit, bestVisibleAngle = limit, currentAngle = Double.POSITIVE_INFINITY;
        double minRod = Math.min(this.minimumRodRange.getInput(), this.maximumRodRange.getInput());
        double maxRod = Math.max(this.minimumRodRange.getInput(), this.maximumRodRange.getInput());
        PlayerEntity best = null, bestVisible = null;
        boolean currentVisible = false;
        for (PlayerEntity candidate : this.world.players) {
            double angle = this.targetAngle(candidate);
            if (!(angle <= limit)) continue;
            if (automaticRod) {
                double distance = this.player.squaredDistanceTo(candidate);
                if (!(distance >= minRod * minRod && distance <= maxRod * maxRod)
                        || this.opponentLooking.isToggled() && !this.isOpponentLooking(candidate)) continue;
            }
            // A visible target always wins for the bow. Once one is found, only
            // a better angle or the locked target can affect that decision.
            boolean visible = (candidate == this.target || angle < bestVisibleAngle) && this.player.canSee(candidate);
            if (automaticRod && !visible) continue;
            if (candidate == this.target) {
                currentAngle = angle;
                currentVisible = visible;
            }
            if (angle < bestAngle) {
                bestAngle = angle;
                best = candidate;
            }
            if (visible && angle < bestVisibleAngle) {
                bestVisibleAngle = angle;
                bestVisible = candidate;
            }
        }
        if (bestVisible != null) {
            return currentVisible && !(bestVisibleAngle + 1.25 < currentAngle) ? this.target : bestVisible;
        }
        return currentAngle <= limit && !(bestAngle + 1.25 < currentAngle) ? this.target : best;
    }

    private boolean validBowTarget(PlayerEntity target) {
        return this.targetAngle(target) <= this.fov.getInput() && this.world.players.contains(target);
    }

    private double targetAngle(PlayerEntity candidate) {
        if (!CombatTargeting.isTrackablePlayer(candidate, false)
                || candidate.getHealth() <= 0
                || this.world.getEntity(candidate.getNetworkId()) != candidate
                || !(Utils.isTeammate(candidate) ? this.teammates : this.players).isToggled()
                || !this.invisible.isToggled() && candidate.isInvisible()
                || this.player.squaredDistanceTo(candidate) > square(this.range.getInput())) {
            return Double.POSITIVE_INFINITY;
        }
        double dx = candidate.x - this.player.x, dz = candidate.z - this.player.z;
        double dy = candidate.y + candidate.getEyeHeight() * 0.8 - (this.player.y + this.player.getEyeHeight());
        float yaw = (float) Math.toDegrees(Math.atan2(dz, dx)) - 90;
        float pitch = (float) -Math.toDegrees(Math.atan2(dy, Math.sqrt(dx * dx + dz * dz)));
        return Math.sqrt(square(yawGap(yaw, this.player.yaw)) + square(pitch - this.player.pitch));
    }

    private boolean isOpponentLooking(PlayerEntity candidate) {
        double dx = this.player.x - candidate.x, dz = this.player.z - candidate.z;
        double length = Math.sqrt(dx * dx + dz * dz), yaw = Math.toRadians(candidate.headYaw);
        return length < 1.0E-6 || -Math.sin(yaw) * (dx / length) + Math.cos(yaw) * (dz / length) >= OPPONENT_LOOK_COS;
    }

    private double lateralLead() {
        double[] velocity = this.leads.horizontalVelocity(this.target);
        double dx = this.target.lastKnownX / 32.0 - this.player.x;
        double dz = this.target.lastKnownZ / 32.0 - this.player.z;
        double distance = Math.sqrt(dx * dx + dz * dz), speed = Math.sqrt(square(velocity[0]) + square(velocity[1]));
        if (distance < 1.0E-6 || speed < 0.04) return 0;
        double sine = Math.abs(dx * velocity[1] - dz * velocity[0]) / (distance * speed);
        return 4.0 * MathHelper.clamp(sine * sine, 0, 1);
    }

    private boolean reachable(AimResult result) {
        TargetPrediction lead = result.getPrediction();
        if (lead == null || !result.isLofted() && lead.getConfidence() < 0.18) return false;
        if (lead.hasTerrainPath() || this.target != null && this.leads.hasObservedAirborne(this.target)) return true;
        double height = this.target == null ? 0 : lead.getY() - this.target.lastKnownY / 32.0;
        return height >= -1.5 && height <= jumpHeight(this.target);
    }

    private static double jumpHeight(PlayerEntity target) {
        StatusEffectInstance jump = target == null ? null : target.getEffectInstance(StatusEffect.JUMP_BOOST);
        return 1.5 + (jump == null ? 0 : (jump.getAmplifier() + 1) * 0.75);
    }

    private double closeAimTolerance() {
        return MathHelper.clamp(
                Math.toDegrees(Math.atan2(this.target.width * 0.5, Math.max(0.5, this.player.distanceTo(this.target)))),
                3,
                10);
    }

    private void turnBow(ClientRotationEvent event, float yaw, float pitch, boolean close) {
        if (!this.smoothing) {
            this.smoothedYaw = event.yaw == null ? RotationUtils.serverRotations[0] : event.yaw;
            this.smoothedPitch = event.pitch == null ? RotationUtils.serverRotations[1] : event.pitch;
            this.smoothing = true;
        }
        this.smoothedYaw += bowStep(yawGap(yaw, this.smoothedYaw), close, close ? 60 : YAW_STEP);
        this.smoothedPitch = MathHelper.clamp(
                this.smoothedPitch + bowStep(pitch - this.smoothedPitch, close, close ? 30 : PITCH_STEP), -90, 90);
        this.claimSmoothed(event);
    }

    private void claimSmoothed(ClientRotationEvent event) {
        if (this.smoothing) this.claim(event, this.smoothedYaw, this.smoothedPitch);
    }

    private void claim(ClientRotationEvent event, float yaw, float pitch) {
        if (event.hasExactRotations()) return;
        RotationHelper.get().forceMovementFix = true;
        event.claimExactRotations(yaw, pitch, false);
        this.aiming = true;
    }

    private static float bowStep(float gap, boolean close, float limit) {
        return !close && Math.abs(gap) <= 0.08F ? gap : MathHelper.clamp(gap * (close ? 0.8F : 0.45F), -limit, limit);
    }

    private static float loftStep(float gap, int remaining, float limit) {
        return MathHelper.clamp(gap / remaining, -limit, limit);
    }

    private static boolean withinAim(AimResult shot, double tolerance) {
        float[] sent = RotationUtils.serverRotations;
        return Math.abs(yawGap(shot.getYaw(), sent[0])) <= tolerance
                && Math.abs(shot.getPitch() - sent[1]) <= tolerance;
    }

    private static float yawGap(float target, float current) {
        return MathHelper.wrapDegrees(target - current);
    }

    private void updateOutcome(boolean bow) {
        if (hit(this.solution)) {
            this.hitStreak++;
            this.missStreak = 0;
        } else {
            this.hitStreak = 0;
            if (viable(this.solution) || bow && blocked(this.solution)) this.missStreak = 0;
            else if (++this.missStreak > 20) this.target = null;
        }
    }

    private static boolean viable(AimResult shot) {
        return hit(shot) || shot != null && shot.getType() == AimResult.Type.LOW_CONFIDENCE;
    }

    private static boolean hit(AimResult shot) {
        return shot != null && shot.getType() == AimResult.Type.HIT;
    }

    private static boolean blocked(AimResult shot) {
        return shot != null && shot.getType() == AimResult.Type.BLOCKED;
    }

    private static boolean isPartialLoft(AimResult shot) {
        return hit(shot) && shot.isLofted() && shot.getDrawTicks() < FULL_DRAW;
    }

    private boolean currentContext() {
        return this.player != null && this.player == mc.player && this.world != null && this.world == mc.world;
    }

    private boolean canOperate() {
        return this.currentContext() && Utils.tabbedIn() && !this.player.removed && mc.interactionManager != null;
    }

    private boolean usingBow() {
        return this.bow.isToggled() && Mouse.isButtonDown(1) && isBow(this.player.getItemInHand());
    }

    private boolean drawingBow() {
        return isBow(this.player.getItemInHand())
                && isBow(this.player.getItemInUse())
                && this.player.getItemUseTimer() > 0;
    }

    private int drawTicks() {
        return this.drawingBow() ? Math.max(0, 72000 - this.player.getItemUseTimer()) : 0;
    }

    private static boolean isBow(ItemStack stack) {
        return stack != null && stack.getItem() instanceof BowItem;
    }

    private boolean holdingRod() {
        return isRod(this.player.getItemInHand());
    }

    private static boolean isRod(ItemStack stack) {
        return stack != null && stack.getItem() == Items.FISHING_ROD;
    }

    private int flightTicks() {
        return Math.max(1, (int) Math.round(this.bowFlight.getInput() * 20));
    }

    private double latency() {
        return this.leads.getOneWayLatencyTicks();
    }

    private double confidence() {
        return this.minimumConfidence.getInput() / 100;
    }

    private static double square(double value) {
        return value * value;
    }

    private void changeTarget(PlayerEntity next) {
        if (next == this.target) return;
        this.target = next;
        this.clearAim();
        this.close = false;
        this.resetPreview();
    }

    private void clearAim() {
        this.solution = null;
        this.hitStreak = 0;
        this.pending = null;
    }

    private void reset(LocalClientPlayerEntity player, World world) {
        this.restoreSlot();
        this.player = player;
        this.world = world;
        this.target = null;
        this.clearAim();
        this.close = this.smoothing = this.aiming = this.castActive = false;
        this.rodState = RodState.READY;
        this.swordSlot = -1;
        this.cooldownTicks = this.missStreak = 0;
        this.loftStart = null;
        this.loftPlanTick = -1;
        this.clearLoftShot();
        this.resetPreview();
        this.leads.reset();
    }

    private void updateBowPreview() {
        this.bowPreview = Collections.emptyList();
        if (!this.visualise.isToggled()
                || !this.canOperate()
                || !this.usingBow()
                || !this.drawingBow()
                || this.target == null
                || this.solution == null
                || this.solution.getPrediction() == null) return;
        MovementPose pose = this.motion.snapshot();
        this.bowPreview = this.solver.previewBowPath(
                this.world,
                this.player,
                this.target,
                this.drawTicks(),
                this.flightTicks(),
                this.latency(),
                pose.yaw,
                pose.pitch,
                pose.position);
    }

    public boolean hasSilentAim() {
        return this.isEnabled() && this.aiming && this.currentContext();
    }

    public boolean hasBowPath() {
        return this.isEnabled()
                && this.bowPreview.size() > 1
                && this.visualise.isToggled()
                && this.canOperate()
                && this.usingBow()
                && this.drawingBow()
                && this.target != null
                && !this.target.removed
                && this.solution != null
                && this.solution.getPrediction() != null;
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public void onRenderWorld(RenderWorldLastEvent event) {
        if (!this.visualise.isToggled() || !this.currentContext() || this.target == null) return;
        TargetPrediction lead = this.solution == null ? null : this.solution.getPrediction();
        if (lead == null) {
            if (!this.triedFallbackPreview) {
                this.triedFallbackPreview = true;
                this.fallbackPreview = this.leads
                        .forecast(this.target, isBow(this.player.getItemInHand()))
                        .apply(this.latency() + 10.0);
            }
            lead = this.fallbackPreview;
        }
        if (lead == null) return;
        long now = System.nanoTime();
        double dt = this.lastRenderNanos == 0L ? 1 : MathHelper.clamp((now - this.lastRenderNanos) / 1.0E9, 0, 0.1);
        double blend = 1 - Math.exp(-dt * 14);
        Vec3d position = this.visualPosition(lead);
        if (this.previewPosition == null || this.previewPosition.squaredDistanceTo(position) > 36) {
            this.previewPosition = position;
            this.previewAim = null;
        } else {
            this.previewPosition = blend(this.previewPosition, position, blend);
        }
        this.lastRenderNanos = now;

        Box targetBounds =
                targetBox(this.target, this.previewPosition.x, this.previewPosition.y, this.previewPosition.z);
        Box marker = this.aimMarker(targetBounds, blend);
        EntityRenderDispatcher camera = mc.getEntityRenderDispatcher();
        int theme = Theme.getGradient(Theme.DEFAULT_THEME_INDEX, 0);
        RenderUtils.withWorldOverlay(false, () -> {
            GL11.glLineWidth(2);
            if (this.hasBowPath()) this.drawBowPath(camera);
            drawOverlay(targetBounds, camera, theme);
            if (marker != null) drawOverlay(marker, camera, theme);
        });
    }

    private Vec3d visualPosition(TargetPrediction lead) {
        if (lead.hasTerrainPath()) return new Vec3d(lead.getX(), lead.getY(), lead.getZ());
        double x = this.target.lastKnownX / 32.0, y = this.target.lastKnownY / 32.0, z = this.target.lastKnownZ / 32.0;
        double ticks = this.latency() + (this.solution == null ? 10 : this.solution.getTicks());
        double max = MathHelper.clamp(1.25 + ticks * 0.38, 2, 8);
        double dx = lead.getX() - x, dz = lead.getZ() - z, distance = Math.sqrt(dx * dx + dz * dz);
        if (distance > max) {
            dx *= max / distance;
            dz *= max / distance;
        }
        return new Vec3d(x + dx, MathHelper.clamp(lead.getY(), y - 1.5, y + jumpHeight(this.target)), z + dz);
    }

    private Box aimMarker(Box targetBounds, double blend) {
        Vec3d aim = viable(this.solution) ? this.solution.getAimPoint() : null;
        if (aim == null) return null;
        double half = Math.min(0.14, Math.min(this.target.width * 0.5, this.target.height * 0.5));
        if (this.solution.isLofted()) {
            this.previewAim = aim;
        } else {
            Box interior = targetBounds.contract(half, half, half);
            Vec3d point = RotationUtils.closestPointOnAabb(interior, aim);
            this.previewAim = this.previewAim == null
                    ? point
                    : RotationUtils.closestPointOnAabb(interior, blend(this.previewAim, point, blend));
        }
        return new Box(
                this.previewAim.x - half,
                this.previewAim.y - half,
                this.previewAim.z - half,
                this.previewAim.x + half,
                this.previewAim.y + half,
                this.previewAim.z + half);
    }

    private void drawBowPath(EntityRenderDispatcher camera) {
        float confidence =
                (float) MathHelper.clamp(this.solution.getConfidence() / Math.max(0.01, this.confidence()), 0, 1);
        GL11.glColor4f(Math.min(1, 2 * (1 - confidence)), Math.min(1, 2 * confidence), 0.1F, 1);
        GL11.glEnable(GL11.GL_LINE_SMOOTH);
        GL11.glBegin(GL11.GL_LINE_STRIP);
        for (Vec3d point : this.bowPreview) {
            GL11.glVertex3d(point.x - camera.cameraX, point.y - camera.cameraY, point.z - camera.cameraZ);
        }
        GL11.glEnd();
    }

    private static void drawOverlay(Box box, EntityRenderDispatcher camera, int color) {
        float red = (color >> 16 & 255) / 255F, green = (color >> 8 & 255) / 255F, blue = (color & 255) / 255F;
        RenderUtils.drawBoundingBox(
                box.moved(-camera.cameraX, -camera.cameraY, -camera.cameraZ), red, green, blue, 0.25F);
        GL11.glColor4f(red, green, blue, 1);
        RenderUtils.drawOutlinedBox(box, camera.cameraX, camera.cameraY, camera.cameraZ);
    }

    private void resetPreview() {
        this.bowPreview = Collections.emptyList();
        this.triedFallbackPreview = false;
        this.fallbackPreview = null;
        this.lastRenderNanos = 0;
        this.previewPosition = this.previewAim = null;
    }

    private static Vec3d blend(Vec3d current, Vec3d target, double amount) {
        return current.add(
                (target.x - current.x) * amount, (target.y - current.y) * amount, (target.z - current.z) * amount);
    }

    private static Box targetBox(PlayerEntity target, double x, double y, double z) {
        double half = target.width * 0.5;
        return new Box(x - half, y, z - half, x + half, y + target.height, z + half);
    }

    private enum Action {
        RELEASE_BOW,
        CLOSE_BOW,
        SWAP_TO_ROD,
        CAST_ROD,
        REEL_ROD,
        RECYCLE_ROD
    }

    private enum RodState {
        READY,
        CAST,
        COOLDOWN
    }

    private static final class MovementHistory {
        private LocalClientPlayerEntity player;
        private World world;
        private long sequence;
        private Vec3d position;
        private float yaw = Float.NaN, pitch = Float.NaN;

        @SubscribeEvent(priority = EventPriority.LAST)
        public synchronized void onDispatch(DispatchPacketEvent event) {
            LocalClientPlayerEntity local = mc.player;
            World level = mc.world;
            if (!(event.getPacket() instanceof PlayerMoveC2SPacket)
                    || local == null
                    || level == null
                    || local.networkHandler == null
                    || event.getNetworkManager() != local.networkHandler.getConnection()) return;
            if (this.player != local || this.world != level) {
                this.clearPose();
                this.player = local;
                this.world = level;
            }
            PlayerMoveC2SPacket packet = (PlayerMoveC2SPacket) event.getPacket();
            if (packet.hasPos()) {
                double x = packet.getX(), y = packet.getMinY(), z = packet.getZ();
                this.position = y != -999.0 && Double.isFinite(x) && Double.isFinite(y) && Double.isFinite(z)
                        ? new Vec3d(x, y, z)
                        : null;
            }
            if (packet.hasAngles()) {
                this.yaw = packet.getYaw();
                this.pitch = packet.getPitch();
            }
            this.sequence++;
        }

        @SubscribeEvent
        public synchronized void onUnload(Unload event) {
            if (event.world != this.world) return;
            this.player = null;
            this.world = null;
            this.clearPose();
        }

        private void clearPose() {
            this.position = null;
            this.yaw = this.pitch = Float.NaN;
        }

        synchronized long sequence() {
            return this.sequence;
        }

        synchronized MovementPose snapshot() {
            return this.player == mc.player && this.world == mc.world
                    ? new MovementPose(this.sequence, this.position, this.yaw, this.pitch)
                    : new MovementPose(this.sequence, null, Float.NaN, Float.NaN);
        }
    }

    private static final class MovementPose {
        final long sequence;
        final Vec3d position;
        final float yaw, pitch;

        MovementPose(long sequence, Vec3d position, float yaw, float pitch) {
            this.sequence = sequence;
            this.position = position;
            this.yaw = yaw;
            this.pitch = pitch;
        }
    }

    private static final class LoftStart {
        final PlayerEntity target;
        final ItemStack stack;
        final int slot, deadline;
        int tick = -1;

        LoftStart(LocalClientPlayerEntity player, PlayerEntity target) {
            this.target = target;
            this.stack = player.getItemInHand();
            this.slot = player.inventory.selectedSlot;
            this.deadline = player.ticks + 8;
        }

        boolean matches(LocalClientPlayerEntity player, PlayerEntity target) {
            return this.target == target
                    && this.stack == player.getItemInHand()
                    && this.slot == player.inventory.selectedSlot;
        }
    }

    private static final class LoftShot {
        final PlayerEntity target;
        final ItemStack heldStack, usedStack;
        final int slot, draw;
        final AimResult solution;
        final MovementPose pose;

        LoftShot(LocalClientPlayerEntity player, PlayerEntity target, int draw, AimResult solution, MovementPose pose) {
            this.target = target;
            this.heldStack = player.getItemInHand();
            this.usedStack = player.getItemInUse();
            this.slot = player.inventory.selectedSlot;
            this.draw = draw;
            this.solution = solution;
            this.pose = pose;
        }
    }

    private static double arrowSpeed(int drawTicks) {
        double progress = Math.max(0, drawTicks) / 20.0;
        progress = (progress * progress + progress * 2.0) / 3.0;
        return Math.min(1.0, progress) * 3.0;
    }

    private static final class AimResult {
        enum Type {
            HIT,
            LOW_CONFIDENCE,
            BLOCKED,
            IMPOSSIBLE
        }

        private final Type type;
        private final float yaw, pitch;
        private final int ticks, drawTicks;
        private final double confidence;
        private final TargetPrediction prediction;
        private final Vec3d aimPoint;

        AimResult(
                Type type,
                float yaw,
                float pitch,
                int ticks,
                double confidence,
                TargetPrediction prediction,
                Vec3d aimPoint,
                int drawTicks) {
            this.type = type;
            this.yaw = yaw;
            this.pitch = pitch;
            this.ticks = ticks;
            this.confidence = confidence;
            this.prediction = prediction;
            this.aimPoint = aimPoint;
            this.drawTicks = drawTicks;
        }

        Type getType() {
            return this.type;
        }

        float getYaw() {
            return this.yaw;
        }

        float getPitch() {
            return this.pitch;
        }

        int getTicks() {
            return this.ticks;
        }

        double getConfidence() {
            return this.confidence;
        }

        TargetPrediction getPrediction() {
            return this.prediction;
        }

        Vec3d getAimPoint() {
            return this.aimPoint;
        }

        boolean isLofted() {
            return this.drawTicks > 0;
        }

        int getDrawTicks() {
            return this.drawTicks;
        }
    }

    private static final class AimSolver {
        private static final double CENTER_HEIGHT = 0.58;
        private static final double[] CENTER = {0, CENTER_HEIGHT, 0};
        private static final double[] OFFSETS = {-0.5, -0.25, 0, 0.25, 0.5};
        private static final double[] HEIGHTS = {0, 0.25, 0.5, CENTER_HEIGHT, 0.75, 1};
        private static final double[] TIME_OFFSETS = {-1, 0, 1};
        private static final int EXPOSED_TRACES = 6;
        private static final int LOFT_TRACES = 32;
        private static final int LOFT_CANDIDATES = 192;
        private static final double[][] LOFT_POINTS = {
            {0, 0.5, 0}, {0, 0.85, 0}, {-0.35, 0.65, 0}, {0.35, 0.65, 0}, {0, 0.65, -0.35}, {0, 0.65, 0.35}
        };
        private final PlayerLeadTracker leads;

        AimSolver(PlayerLeadTracker leads) {
            this.leads = leads;
        }

        AimResult solveBow(
                World world,
                PlayerEntity shooter,
                PlayerEntity target,
                double speed,
                double directLatency,
                double confidence,
                int drawTicks,
                int maxFlightTicks,
                double latency) {
            if (world == null || shooter == null || target == null) return impossible();
            return this.isHitboxHidden(world, shooter, target)
                    ? this.solveHiddenBow(world, shooter, target, drawTicks, maxFlightTicks, latency)
                    : this.solve(world, shooter, target, Projectile.BOW, speed, directLatency, confidence);
        }

        AimResult solveRod(World world, PlayerEntity shooter, PlayerEntity target, double latency, double confidence) {
            return this.solve(world, shooter, target, Projectile.ROD, 1.5, latency, confidence);
        }

        AimResult solveHiddenBow(
                World world,
                PlayerEntity shooter,
                PlayerEntity target,
                int drawTicks,
                int maxFlightTicks,
                double latency) {
            if (world == null || shooter == null || target == null) return impossible();
            Forecast forecast = new Forecast(this.leads, target, Projectile.BOW);
            int minimumDraw = Math.max(3, Math.min(FULL_DRAW, drawTicks));
            int flightLimit = Math.min(Projectile.BOW.maxTicks - 2, maxFlightTicks);
            int traces = 0, candidates = 0, alternativeStart = 4;
            double furthestProgress = -1;
            Candidate bestAttempt = null;
            AimResult bestShot = null;
            // Reserve part of the trace budget for the alternatives around the center.
            for (double[] point : LOFT_POINTS) {
                boolean center = point == LOFT_POINTS[0];
                int pointTraces = 0;
                for (int ticks = center ? 4 : alternativeStart; ticks <= flightLimit; ticks++) {
                    if (++candidates > LOFT_CANDIDATES || traces >= LOFT_TRACES) {
                        return bestShot != null ? bestShot : blockedBow(bestAttempt);
                    }
                    if (pointTraces >= (center ? 16 : 4)) break;
                    int charge = minimumDraw;
                    Candidate candidate = null;
                    for (int iteration = 0; iteration < 3; iteration++) {
                        double launchDelay = latency + Math.max(0, charge - drawTicks);
                        candidate = aimAt(shooter, target, 0, launchDelay, ticks, point, forecast);
                        if (candidate == null) break;
                        int needed = (int) Math.round(FULL_DRAW * (Math.sqrt(1 + candidate.distanceDelta) - 1));
                        int next = Math.max(minimumDraw, needed);
                        if (next == charge) break;
                        charge = next;
                        if (charge > FULL_DRAW) break;
                    }
                    if (candidate == null || charge > FULL_DRAW || candidate.pitch >= 0) continue;
                    double launchDelay = latency + Math.max(0, charge - drawTicks);
                    double speed = arrowSpeed(charge);
                    candidate = aimAt(shooter, target, speed, launchDelay, ticks, point, forecast);
                    if (candidate == null || candidate.distanceError > 0.055) continue;
                    if (bestAttempt == null || candidate.distanceError < bestAttempt.distanceError)
                        bestAttempt = candidate;
                    if (bestShot != null && charge >= bestShot.getDrawTicks()) continue;
                    double verticalSpeed = -Math.sin(Math.toRadians(candidate.pitch)) * speed;
                    double drag = Projectile.BOW.drag;
                    double dragPower = Math.pow(drag, ticks);
                    if (verticalSpeed * dragPower - Projectile.BOW.gravity * (1 - dragPower) / (1 - drag) >= 0) {
                        continue;
                    }
                    traces++;
                    pointTraces++;
                    Trace trace = trace(
                            world, shooter, target, candidate, speed, launchDelay, ticks, forecast, null, true, false);
                    if (center && trace.hit != null) {
                        double progress = square(trace.hit.x - shooter.x) + square(trace.hit.z - shooter.z);
                        if (progress > furthestProgress + 0.01) {
                            furthestProgress = progress;
                            alternativeStart = Math.max(4, ticks - 2);
                        }
                    }
                    if (trace.hits && !trace.blocked) {
                        bestShot = result(AimResult.Type.HIT, candidate, charge);
                        if (charge == minimumDraw) return bestShot;
                    }
                }
            }
            return bestShot != null ? bestShot : blockedBow(bestAttempt);
        }

        boolean isHitboxHidden(World world, PlayerEntity shooter, PlayerEntity target) {
            if (shooter.canSee(target)) return false;
            TargetPrediction current = new TargetPrediction(target.x, target.y, target.z, 0, 1, "", "");
            if (exposed(world, shooter, target, current, CENTER)) return false;
            for (double x : OFFSETS) {
                for (double y : HEIGHTS) {
                    for (double z : OFFSETS) {
                        if (onSurface(x, y, z) && exposed(world, shooter, target, current, new double[] {x, y, z})) {
                            return false;
                        }
                    }
                }
            }
            return true;
        }

        boolean validateLoftedShot(
                World world,
                PlayerEntity shooter,
                PlayerEntity target,
                AimResult shot,
                int drawTicks,
                double latency,
                float yaw,
                float pitch,
                Vec3d position) {
            if (!validLaunch(world, shooter, target, position, yaw, pitch)
                    || shot == null
                    || !shot.isLofted()
                    || Math.min(FULL_DRAW, drawTicks) < shot.getDrawTicks()) return false;
            Forecast forecast = new Forecast(this.leads, target, Projectile.BOW);
            if (forecast.predict(latency + shot.getTicks()) == null) return false;
            Candidate candidate = new Candidate(yaw, pitch, shot.getTicks(), 0);
            Trace trace = trace(
                    world,
                    shooter,
                    target,
                    candidate,
                    arrowSpeed(Math.min(FULL_DRAW, drawTicks)),
                    latency,
                    shot.getTicks(),
                    forecast,
                    position,
                    true,
                    false);
            return trace.hits && !trace.blocked;
        }

        List<Vec3d> previewBowPath(
                World world,
                PlayerEntity shooter,
                PlayerEntity target,
                int drawTicks,
                int maxFlightTicks,
                double latency,
                float yaw,
                float pitch,
                Vec3d position) {
            if (!validLaunch(world, shooter, target, position, yaw, pitch) || drawTicks <= 0) {
                return Collections.emptyList();
            }
            Forecast forecast = new Forecast(this.leads, target, Projectile.BOW);
            Candidate candidate = new Candidate(yaw, pitch, maxFlightTicks, 0);
            return trace(
                            world,
                            shooter,
                            target,
                            candidate,
                            arrowSpeed(Math.min(FULL_DRAW, drawTicks)),
                            latency,
                            Math.min(Projectile.BOW.maxTicks - 2, maxFlightTicks),
                            forecast,
                            position,
                            true,
                            true)
                    .path;
        }

        private static boolean validLaunch(
                World world, PlayerEntity shooter, PlayerEntity target, Vec3d position, float yaw, float pitch) {
            return world != null
                    && shooter != null
                    && target != null
                    && position != null
                    && Float.isFinite(yaw)
                    && Float.isFinite(pitch);
        }

        private AimResult solve(
                World world,
                PlayerEntity shooter,
                PlayerEntity target,
                Projectile projectile,
                double speed,
                double latency,
                double confidence) {
            if (shooter == null || target == null || speed <= 0.05) return impossible();
            Forecast forecast = new Forecast(this.leads, target, projectile);
            Candidate bestHit = null, bestNonHit = null;
            for (Candidate candidate : buildCandidates(shooter, target, speed, latency, forecast)) {
                Trace trace = trace(
                        world,
                        shooter,
                        target,
                        candidate,
                        speed,
                        latency,
                        candidate.travelTicks,
                        forecast,
                        null,
                        false,
                        false);
                candidate.blocked = trace.blocked;
                if (trace.hits && !trace.blocked) {
                    if (bestHit == null || candidate.exactTicks < bestHit.exactTicks) bestHit = candidate;
                } else if (bestNonHit == null || candidate.distanceError < bestNonHit.distanceError) {
                    bestNonHit = candidate;
                }
            }
            if (bestHit != null) return confidenceResult(bestHit, confidence);
            if (bestNonHit == null) return impossible();
            if (projectile == Projectile.BOW && bestNonHit.blocked) {
                Candidate exposed = exposedFallback(world, shooter, target, speed, latency, bestNonHit, forecast);
                if (exposed != null) return confidenceResult(exposed, confidence);
            }
            return result(bestNonHit.blocked ? AimResult.Type.BLOCKED : AimResult.Type.IMPOSSIBLE, bestNonHit, 0);
        }

        private static Candidate exposedFallback(
                World world,
                PlayerEntity shooter,
                PlayerEntity target,
                double speed,
                double latency,
                Candidate blocked,
                Forecast forecast) {
            List<double[]> points = new ArrayList<>();
            for (double x : OFFSETS) {
                for (double y : HEIGHTS) {
                    for (double z : OFFSETS) {
                        if (onSurface(x, y, z)) points.add(new double[] {x, y, z});
                    }
                }
            }
            points.sort((a, b) -> {
                int order = Double.compare(pointDistance(target, a), pointDistance(target, b));
                if (order == 0) order = Double.compare(a[1], b[1]);
                if (order == 0) order = Double.compare(a[0], b[0]);
                return order != 0 ? order : Double.compare(a[2], b[2]);
            });
            int traces = 0, index = 0;
            Candidate found = null;
            // Check equally central points together, then stop at the nearest exposed hit.
            while (index < points.size() && traces < EXPOSED_TRACES && found == null) {
                double distance = pointDistance(target, points.get(index));
                while (index < points.size()
                        && traces < EXPOSED_TRACES
                        && Math.abs(pointDistance(target, points.get(index)) - distance) <= 1.0E-9) {
                    double[] point = points.get(index++);
                    if (!exposed(world, shooter, target, blocked.prediction, point)) continue;
                    List<Candidate> options = new ArrayList<>(TIME_OFFSETS.length);
                    double previousTicks = Double.NaN;
                    for (double offset : TIME_OFFSETS) {
                        double ticks = Math.max(0.25, Math.min(Projectile.BOW.maxTicks, blocked.exactTicks + offset));
                        if (Math.abs(ticks - previousTicks) <= 1.0E-9) continue;
                        previousTicks = ticks;
                        TargetPrediction prediction = forecast.predict(latency + ticks);
                        if (Math.abs(ticks - blocked.exactTicks) > 1.0E-9
                                && !exposed(world, shooter, target, prediction, point)) continue;
                        Candidate candidate = aimAt(shooter, target, speed, latency, ticks, point, forecast);
                        if (candidate != null) options.add(candidate);
                    }
                    options.sort((a, b) -> {
                        int order = Double.compare(a.distanceError, b.distanceError);
                        return order != 0 ? order : Double.compare(a.exactTicks, b.exactTicks);
                    });
                    for (Candidate candidate : options) {
                        if (traces == EXPOSED_TRACES) break;
                        traces++;
                        Trace trace = trace(
                                world,
                                shooter,
                                target,
                                candidate,
                                speed,
                                latency,
                                candidate.travelTicks,
                                forecast,
                                null,
                                false,
                                false);
                        if (trace.hits
                                && !trace.blocked
                                && (found == null
                                        || candidate.exactTicks < found.exactTicks
                                        || candidate.exactTicks == found.exactTicks
                                                && candidate.distanceError < found.distanceError)) {
                            found = candidate;
                        }
                    }
                }
            }
            if (found == null || traces >= EXPOSED_TRACES) return found;
            return refineExposed(world, shooter, target, speed, latency, found, forecast);
        }

        private static Candidate refineExposed(
                World world,
                PlayerEntity shooter,
                PlayerEntity target,
                double speed,
                double latency,
                Candidate found,
                Forecast forecast) {
            double[] exposedPoint = found.point, occludedPoint = CENTER;
            if (exposed(world, shooter, target, found.prediction, CENTER)) {
                exposedPoint = CENTER;
            } else {
                for (int i = 0; i < 6; i++) {
                    double[] midpoint = {
                        (exposedPoint[0] + occludedPoint[0]) * 0.5,
                        (exposedPoint[1] + occludedPoint[1]) * 0.5,
                        (exposedPoint[2] + occludedPoint[2]) * 0.5
                    };
                    if (exposed(world, shooter, target, found.prediction, midpoint)) exposedPoint = midpoint;
                    else occludedPoint = midpoint;
                }
            }
            Candidate refined = aimAt(shooter, target, speed, latency, found.exactTicks, exposedPoint, forecast);
            if (refined == null || !exposed(world, shooter, target, refined.prediction, exposedPoint)) return found;
            Trace trace = trace(
                    world, shooter, target, refined, speed, latency, refined.travelTicks, forecast, null, false, false);
            return trace.hits && !trace.blocked ? refined : found;
        }

        private static boolean onSurface(double x, double y, double z) {
            return Math.abs(x) == 0.5 || Math.abs(z) == 0.5 || y == 0 || y == 1;
        }

        private static double pointDistance(PlayerEntity target, double[] point) {
            double x = target.width * point[0], y = target.height * (point[1] - CENTER_HEIGHT);
            double z = target.width * point[2];
            return Math.sqrt(x * x + y * y + z * z);
        }

        private static boolean exposed(
                World world, PlayerEntity shooter, PlayerEntity target, TargetPrediction prediction, double[] point) {
            Vec3d aim = aimPoint(target, prediction, point);
            return aim != null
                    && (world == null
                            || world.rayTrace(
                                            new Vec3d(shooter.x, shooter.y + shooter.getEyeHeight(), shooter.z),
                                            aim,
                                            false,
                                            true,
                                            false)
                                    == null);
        }

        private static Vec3d aimPoint(PlayerEntity target, TargetPrediction prediction, double[] point) {
            if (prediction == null) return null;
            Box box = predictedBox(target, prediction);
            double x = Math.max(box.minX, Math.min(box.maxX, prediction.getX() + target.width * point[0]));
            double y = Math.max(box.minY, Math.min(box.maxY, prediction.getY() + target.height * point[1]));
            double z = Math.max(box.minZ, Math.min(box.maxZ, prediction.getZ() + target.width * point[2]));
            return Double.isFinite(x) && Double.isFinite(y) && Double.isFinite(z) ? new Vec3d(x, y, z) : null;
        }

        private static List<Candidate> buildCandidates(
                PlayerEntity shooter, PlayerEntity target, double speed, double latency, Forecast forecast) {
            List<Candidate> candidates = new ArrayList<>();
            Candidate previous = aimAt(shooter, target, speed, latency, 0.25, CENTER, forecast);
            Candidate best = previous;
            for (double ticks = 0.5; ticks <= forecast.projectile.maxTicks + 1.0E-9; ticks += 0.25) {
                Candidate current = aimAt(shooter, target, speed, latency, ticks, CENTER, forecast);
                if (current == null) continue;
                if (best == null || current.distanceError < best.distanceError) best = current;
                if (previous != null && signChange(previous.distanceDelta, current.distanceDelta)) {
                    Candidate refined =
                            refine(shooter, target, speed, latency, previous.exactTicks, current.exactTicks, forecast);
                    if (refined != null
                            && (candidates.isEmpty()
                                    || Math.abs(refined.exactTicks - candidates.get(candidates.size() - 1).exactTicks)
                                            > 0.2)) {
                        candidates.add(refined);
                    }
                }
                previous = current;
            }
            if (best != null && candidates.isEmpty()) candidates.add(best);
            return candidates;
        }

        private static Candidate refine(
                PlayerEntity shooter,
                PlayerEntity target,
                double speed,
                double latency,
                double low,
                double high,
                Forecast forecast) {
            Candidate left = aimAt(shooter, target, speed, latency, low, CENTER, forecast);
            Candidate right = aimAt(shooter, target, speed, latency, high, CENTER, forecast);
            if (left == null || right == null) return null;
            Candidate best = left.distanceError <= right.distanceError ? left : right;
            for (int i = 0; i < 12; i++) {
                double mid = (low + high) * 0.5;
                Candidate candidate = aimAt(shooter, target, speed, latency, mid, CENTER, forecast);
                if (candidate == null) break;
                if (candidate.distanceError < best.distanceError) best = candidate;
                if (signChange(left.distanceDelta, candidate.distanceDelta)) {
                    high = mid;
                } else {
                    low = mid;
                    left = candidate;
                }
            }
            return best;
        }

        private static boolean signChange(double a, double b) {
            return a == 0 || b == 0 || (a < 0) != (b < 0);
        }

        private static Candidate aimAt(
                PlayerEntity shooter,
                PlayerEntity target,
                double speed,
                double latency,
                double ticks,
                double[] point,
                Forecast forecast) {
            TargetPrediction prediction = forecast.predict(latency + ticks);
            Vec3d aim = aimPoint(target, prediction, point);
            if (aim == null) return null;
            double yaw = Math.atan2(aim.z - shooter.z, aim.x - shooter.x) - Math.PI / 2;
            double vx = 0, vy = 0, vz = 0;
            LaunchFactors factors = forecast.launchFactors(ticks);
            double y = shooter.y + shooter.getEyeHeight() - 0.10000000149;
            // Projectile spawn is offset from the eye in the direction set by yaw.
            for (int i = 0; i < 3; i++) {
                double x = shooter.x - Math.cos(yaw) * 0.16;
                double z = shooter.z - Math.sin(yaw) * 0.16;
                vx = (aim.x - x) / factors.dragSum;
                vy = (aim.y - y + factors.gravityCorrection) / factors.dragSum;
                vz = (aim.z - z) / factors.dragSum;
                yaw = Math.atan2(vz, vx) - Math.PI / 2;
            }
            double length = Math.sqrt(vx * vx + vy * vy + vz * vz);
            Candidate candidate = new Candidate(
                    (float) (Math.atan2(vz, vx) * 180 / Math.PI) - 90,
                    (float) (-Math.atan2(vy, Math.sqrt(vx * vx + vz * vz)) * 180 / Math.PI),
                    ticks,
                    length - speed);
            candidate.prediction = prediction;
            candidate.point = point;
            candidate.aimPoint = aim;
            return candidate;
        }

        private static Trace trace(
                World world,
                PlayerEntity shooter,
                PlayerEntity target,
                Candidate candidate,
                double speed,
                double latency,
                int ticks,
                Forecast forecast,
                Vec3d release,
                boolean precise,
                boolean preview) {
            Projectile projectile = forecast.projectile;
            double yaw = Math.toRadians(candidate.yaw), pitch = Math.toRadians(candidate.pitch);
            Vec3d start = new Vec3d(
                    (release == null ? shooter.x : release.x) - Math.cos(yaw) * 0.16,
                    (release == null ? shooter.y : release.y) + shooter.getEyeHeight() - 0.10000000149,
                    (release == null ? shooter.z : release.z) - Math.sin(yaw) * 0.16);
            double vx = -Math.sin(yaw) * Math.cos(pitch) * speed;
            double vy = -Math.sin(pitch) * speed;
            double vz = Math.cos(yaw) * Math.cos(pitch) * speed;
            List<Vec3d> path = preview ? new ArrayList<>() : Collections.emptyList();
            if (preview) path.add(start);
            for (int tick = 1; tick <= ticks + 2; tick++) {
                Vec3d end = start.add(vx, vy, vz);
                HitResult obstruction = world == null ? null : world.rayTrace(start, end, false, true, false);
                TargetPrediction before = forecast.predict(latency + tick - 1.0);
                TargetPrediction after = forecast.predict(latency + tick);
                if (before == null || after == null) break;
                Box a = predictedBox(target, before);
                double expansion = projectile.expansion;
                Vec3d hit;
                if (precise) {
                    hit = movingHit(start, end, a.grown(expansion, expansion, expansion), before, after);
                } else {
                    Box swept = a.union(predictedBox(target, after)).grown(expansion, expansion, expansion);
                    HitResult targetHit = swept.clip(start, end);
                    hit = targetHit == null ? null : targetHit.facePos;
                }
                if (hit != null
                        && (obstruction == null
                                || start.squaredDistanceTo(hit) <= start.squaredDistanceTo(obstruction.facePos))) {
                    if (preview) path.add(hit);
                    return new Trace(true, false, path, hit);
                }
                if (obstruction != null) {
                    if (preview) path.add(obstruction.facePos);
                    return new Trace(false, true, path, obstruction.facePos);
                }
                if (preview) path.add(end);
                start = end;
                vx *= projectile.drag;
                vy = vy * projectile.drag - projectile.gravity;
                vz *= projectile.drag;
            }
            return new Trace(false, false, path, null);
        }

        private static Vec3d movingHit(
                Vec3d start, Vec3d end, Box box, TargetPrediction before, TargetPrediction after) {
            // Intersect in the moving target's frame for lofts and the live preview.
            if (start.x >= box.minX
                    && start.x <= box.maxX
                    && start.y >= box.minY
                    && start.y <= box.maxY
                    && start.z >= box.minZ
                    && start.z <= box.maxZ) return start;
            Vec3d relativeEnd = new Vec3d(
                    end.x - (after.getX() - before.getX()),
                    end.y - (after.getY() - before.getY()),
                    end.z - (after.getZ() - before.getZ()));
            HitResult relativeHit = box.clip(start, relativeEnd);
            if (relativeHit == null) return null;
            double length = start.squaredDistanceTo(relativeEnd);
            return length < 1.0E-12
                    ? start
                    : blend(start, end, Math.sqrt(start.squaredDistanceTo(relativeHit.facePos) / length));
        }

        private static Box predictedBox(PlayerEntity target, TargetPrediction prediction) {
            return targetBox(target, prediction.getX(), prediction.getY(), prediction.getZ());
        }

        private static AimResult confidenceResult(Candidate candidate, double threshold) {
            return result(
                    candidate.prediction.getConfidence() >= threshold
                            ? AimResult.Type.HIT
                            : AimResult.Type.LOW_CONFIDENCE,
                    candidate,
                    0);
        }

        private static AimResult blockedBow(Candidate candidate) {
            return candidate == null
                    ? new AimResult(AimResult.Type.BLOCKED, 0, 0, 0, 0, null, null, 0)
                    : result(AimResult.Type.BLOCKED, candidate, 0);
        }

        private static AimResult impossible() {
            return new AimResult(AimResult.Type.IMPOSSIBLE, 0, 0, 0, 0, null, null, 0);
        }

        private static AimResult result(AimResult.Type type, Candidate candidate, int charge) {
            return new AimResult(
                    type,
                    candidate.yaw,
                    candidate.pitch,
                    candidate.travelTicks,
                    candidate.prediction.getConfidence(),
                    candidate.prediction,
                    candidate.aimPoint,
                    charge);
        }

        private enum Projectile {
            BOW(0.99, 0.05, 0.3, 70),
            ROD(0.92, 0.04, 0.3, 35);
            final double drag, gravity, expansion;
            final int maxTicks;

            Projectile(double drag, double gravity, double expansion, int maxTicks) {
                this.drag = drag;
                this.gravity = gravity;
                this.expansion = expansion;
                this.maxTicks = maxTicks;
            }
        }

        private static final class Candidate {
            final float yaw, pitch;
            final int travelTicks;
            final double exactTicks, distanceDelta, distanceError;
            boolean blocked;
            TargetPrediction prediction;
            double[] point;
            Vec3d aimPoint;

            Candidate(float yaw, float pitch, double ticks, double delta) {
                this.yaw = yaw;
                this.pitch = pitch;
                this.exactTicks = ticks;
                this.travelTicks = (int) Math.ceil(ticks);
                this.distanceDelta = delta;
                this.distanceError = Math.abs(delta);
            }
        }

        private static final class Trace {
            final boolean hits, blocked;
            final List<Vec3d> path;
            final Vec3d hit;

            Trace(boolean hits, boolean blocked, List<Vec3d> path, Vec3d hit) {
                this.hits = hits;
                this.blocked = blocked;
                this.path = path;
                this.hit = hit;
            }
        }

        private static final class LaunchFactors {
            final double dragSum, gravityCorrection;

            LaunchFactors(Projectile projectile, double ticks) {
                this.dragSum = (1 - Math.pow(projectile.drag, ticks)) / (1 - projectile.drag);
                this.gravityCorrection = projectile.gravity / (1 - projectile.drag) * (ticks - this.dragSum);
            }
        }

        private static final class Forecast {
            final Projectile projectile;
            private final DoubleFunction<TargetPrediction> query;
            private final Map<Double, TargetPrediction> predictions;
            private final Map<Double, LaunchFactors> factors;

            Forecast(PlayerLeadTracker leads, PlayerEntity target, Projectile projectile) {
                this.projectile = projectile;
                boolean bow = projectile == Projectile.BOW;
                this.query = leads.forecast(target, bow);
                this.predictions = bow ? new HashMap<>() : null;
                this.factors = bow ? new HashMap<>() : null;
            }

            TargetPrediction predict(double ticks) {
                if (this.predictions == null) return this.query.apply(ticks);
                Double key = ticks;
                TargetPrediction prediction = this.predictions.get(key);
                if (prediction == null && !this.predictions.containsKey(key)) {
                    prediction = this.query.apply(ticks);
                    this.predictions.put(key, prediction);
                }
                return prediction;
            }

            LaunchFactors launchFactors(double ticks) {
                return this.factors == null
                        ? new LaunchFactors(this.projectile, ticks)
                        : this.factors.computeIfAbsent(ticks, time -> new LaunchFactors(this.projectile, time));
            }
        }
    }
}
