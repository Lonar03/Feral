package pool.party.feral.module.impl.player;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.block.Block;
import net.minecraft.block.Blocks;
import net.minecraft.block.LadderBlock;
import net.minecraft.block.SlabBlock;
import net.minecraft.block.StairsBlock;
import net.minecraft.block.state.BlockState;
import net.minecraft.client.entity.living.player.Input;
import net.minecraft.client.entity.living.player.LocalClientPlayerEntity;
import net.minecraft.item.BlockItem;
import net.minecraft.item.ItemStack;
import net.minecraft.network.packet.c2s.play.PlayerUseC2SPacket;
import net.minecraft.resource.Identifier;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Direction.Plane;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.HitResult;
import net.minecraft.world.HitResult.Type;
import net.minecraft.world.World;
import pool.party.feral.Feral;
import pool.party.feral.event.ClientRotationEvent;
import pool.party.feral.event.GameTickEvent;
import pool.party.feral.event.PlayerTeleportEvent;
import pool.party.feral.event.PreAttackEvent;
import pool.party.feral.event.PreEntityVelocityEvent;
import pool.party.feral.event.PreInputEvent;
import pool.party.feral.event.PrePlayerInputEvent;
import pool.party.feral.event.RightClickMouseEvent;
import pool.party.feral.helper.AutoLadderHelper;
import pool.party.feral.helper.RotationHelper;
import pool.party.feral.module.Module;
import pool.party.feral.module.ModuleManager;
import pool.party.feral.module.setting.impl.BlockListSetting;
import pool.party.feral.module.setting.impl.ButtonSetting;
import pool.party.feral.module.setting.impl.SliderSetting;
import pool.party.feral.platform.ornithe.ForgeEvents;
import pool.party.feral.utility.BlockUtils;
import pool.party.feral.utility.RenderUtils;
import pool.party.feral.utility.RotationUtils;
import pool.party.feral.utility.SimulatedPlayer;
import pool.party.feral.utility.Utils;

public class AutoLadder extends Module {
    private static final int LOOKAHEAD_TICKS = 20;
    // Allow enough air ticks to reach the next cell without a last-second turn.
    private static final int GROUND_LOOKAHEAD_TICKS = 12;
    private static final int MAX_GROUND_ATTEMPTS = 8;
    private static final int GUIDE_TIMEOUT_TICKS = 26;
    private static final int GUIDE_INVALID_LIMIT = 4;
    private static final int STAGE_INVALID_TICK_LIMIT = 2;
    private final AutoLadderHelper session = new AutoLadderHelper();
    private int retryAfterTick;
    private boolean fallQualified;
    private final List<Vec3d> fallPath = new ArrayList<>();
    private final Direction[] placementFaces = new Direction[4];
    private boolean predictedLanding;
    private World trackedWorld;
    private RotationHit stableHit;
    private static final double MAX_PLACE_BELOW_PLAYER_Y = 3.0;
    private static final double MAX_PLACE_XZ_DELTA = 4.5;
    private static final double ENTRY_TICK_WEIGHT = 120.0;
    private static final double ENTRY_ALIGNMENT_WEIGHT = 90.0;
    private static final double TARGET_DISTANCE_WEIGHT = 10.0;
    private static final double[] HIT_OFFSETS = new double[] {0.5, 0.35, 0.65, 0.2, 0.8, 0.1, 0.9};
    private final SliderSetting minimumDropDistance;
    private final SliderSetting rotationSpeed;
    private final ButtonSetting onlyWhileHoldingLadder;
    private final ButtonSetting renderPlacements;
    private final ButtonSetting blockBlacklistToggle;
    private final BlockListSetting blockBlacklist;
    private ExecutionStage stage = ExecutionStage.IDLE;
    private PlacementPlan activePlan;
    private int currentPlacementTick;
    private boolean placedThisTick;
    private int lastPlacementAttemptTick = Integer.MIN_VALUE;
    private int guideStartTick = Integer.MIN_VALUE;
    private int guideInvalidTicks;
    private int stageInvalidTicks;
    private float stickyYaw;
    private float stickyPitch;
    private boolean hasStickyRotation;
    private int stageStartTick;
    private int rotationTick = Integer.MIN_VALUE;
    private ExecutionStage rotationStage;
    private RotationHit placementHit;
    private LocalClientPlayerEntity trackedPlayer;
    private boolean movementClaimed;
    private boolean trajectoryChanged;

    public AutoLadder() {
        super("AutoLadder", Module.category.player);
        this.registerSetting(
                this.minimumDropDistance =
                        new SliderSetting("Minimum height", " blocks", 4.0, 0.0, 20.0, 0.5, "Minimum drop distance"));
        this.registerSetting(this.rotationSpeed = new SliderSetting("Rotation speed", "°", 90.0, 10.0, 180.0, 5.0));
        this.registerSetting(this.onlyWhileHoldingLadder = new ButtonSetting("Only while holding ladder", false));
        this.registerSetting(this.renderPlacements = new ButtonSetting("Render placements", false));
        this.registerSetting(this.blockBlacklistToggle = new ButtonSetting("Block blacklist", false));
        this.registerSetting(this.blockBlacklist = new BlockListSetting("Blacklisted blocks"));
        this.blockBlacklist.visible = false;
        this.closetModule = true;
        this.session.observe();
    }

    @Override
    public void guiUpdate() {
        this.blockBlacklist.setVisible(this.blockBlacklistToggle.isToggled(), this);
    }

    @Override
    public void onEnable() {
        this.fallQualified = false;
        this.session.start();
        this.trackedPlayer = mc.player;
        this.trackedWorld = mc.world;
        this.retryAfterTick = 0;
        this.placedThisTick = false;
        this.resetExecutionState(true, "enabled");
        this.hasStickyRotation = false;
    }

    @Override
    public void onDisable() {
        this.releaseMovement();
        this.fallQualified = false;
        this.resetExecutionState(true, "disabled");
        this.session.finish();
        this.hasStickyRotation = false;
    }

    @ForgeEvents.SubscribeEvent(priority = ForgeEvents.EventPriority.HIGHEST)
    public void onGameTick(GameTickEvent e) {
        this.movementClaimed = false;
        this.placedThisTick = false;
        this.currentPlacementTick++;
        this.rotationTick = Integer.MIN_VALUE;
        this.placementHit = null;
        this.session.updatePlayer();
        // A support block in hand during an interrupted placement is our own slot change.
        boolean replan = this.trajectoryChanged && this.activePlan != null && this.stage != ExecutionStage.GUIDE_ENTRY;
        if (this.trajectoryChanged) {
            this.trajectoryChanged = false;
            // Replan after the velocity has been applied, keeping the original hotbar slot.
            if (this.activePlan != null) this.resetExecutionState(false, "velocity-changed");
            this.retryAfterTick = this.currentPlacementTick;
        }
        if (this.trackedPlayer != mc.player || this.trackedWorld != mc.world) {
            replan = false;
            this.fallQualified = false;
            this.resetExecutionState(false, "player-changed");
            this.trackedWorld = mc.world;
            this.hasStickyRotation = false;
            this.trackedPlayer = mc.player;
        }

        if (!this.isModuleReady()) {
            this.fallQualified = false;
            this.resetExecutionState(true, "module-not-ready");
            this.hasStickyRotation = false;
        } else {
            boolean falling = this.isCurrentlyFalling();
            if (!falling) this.fallQualified = false;
            if (this.shouldYieldToClutch()) {
                this.yieldToClutch();
            } else if (!this.session.changedManually() && !this.hasIncompatibleModule()) {
                if (!falling) {
                    this.resetExecutionState(true, "fall-ended");
                } else {
                    if (!this.fallQualified)
                        this.fallQualified = this.meetsMinimumDrop(this.minimumDropDistance.getInput());

                    if (this.activePlan == null) {
                        if (this.currentPlacementTick >= this.retryAfterTick
                                && !this.session.restoring()
                                && this.session.sent().rotationKnown
                                && this.session.sent().positionKnown
                                && this.fallQualified
                                && this.findLadderSlot() != -1
                                && (replan
                                        || !this.onlyWhileHoldingLadder.isToggled()
                                        || this.isLadderStack(mc.player.getDisplayItemInHand()))) {
                            this.startExecutionPlan();
                        } else if (replan) {
                            this.session.restore();
                        }
                    } else if (this.isInsideTargetLadder(this.activePlan.ladderPos)) {
                        this.resetExecutionState(true, "ladder-occupied");
                    } else if (!this.isPlanWithinPlacementBounds(this.activePlan)) {
                        this.resetExecutionState(true, "plan-out-of-bounds");
                    } else {
                        if (this.stage == ExecutionStage.PLACE_SUPPORT
                                && this.isSolidLadderSupportBlock(this.activePlan.supportPlacePos)) {
                            this.stage = ExecutionStage.PLACE_LADDER;
                            this.stageStartTick = this.currentPlacementTick;
                        }

                        if (this.stage == ExecutionStage.PLACE_LADDER
                                && this.isLadderBlock(this.activePlan.ladderPos)) {
                            this.enterGuideState(this.currentPlacementTick);
                        }

                        if (this.stage == ExecutionStage.GUIDE_ENTRY) {
                            this.tickGuideState();
                        } else if (!this.shouldAbortForMissingItems()
                                && this.currentPlacementTick - this.stageStartTick
                                        <= (this.activePlan.groundCatch ? 40 : 10)) {
                            this.prepareHeldItemForStage();
                        } else {
                            this.resetExecutionState(true, "placement-expired");
                        }
                    }
                }
            } else {
                if (this.session.changedManually()) {
                    this.fallQualified = false;
                }

                this.resetExecutionState(true, "control-conflict");
                this.session.clearManualChange();
            }
        }
    }

    @ForgeEvents.SubscribeEvent(priority = ForgeEvents.EventPriority.LOWEST)
    public void onVelocity(PreEntityVelocityEvent event) {
        if (mc.isOnSameThread()
                && mc.player != null
                && event.packet.getId() == mc.player.getNetworkId()
                && !event.isCanceled()
                && !mc.player.onGround) {
            this.trajectoryChanged = true;
        }
    }

    @ForgeEvents.SubscribeEvent
    public void onCorrection(PlayerTeleportEvent.Applying event) {
        // A predicted support at the old position may never have been placed on the server.
        this.trajectoryChanged = this.fallQualified = this.hasStickyRotation = false;
        this.resetExecutionState(true, "position-corrected");
    }

    @ForgeEvents.SubscribeEvent(priority = ForgeEvents.EventPriority.LOWEST)
    public void onClientRotation(ClientRotationEvent e) {
        if (!this.isModuleReady()) {
            this.resetExecutionState(true, "module-not-ready");
            this.hasStickyRotation = false;
        } else if (this.shouldYieldToClutch()) {
            this.yieldToClutch();
        } else if (e.yaw != null || e.pitch != null || this.hasIncompatibleModule()) {
            this.resetExecutionState(true, "rotation-conflict");
            this.hasStickyRotation = false;
        } else if (this.session.holdingAim()) {
            this.claimRotations(e, this.session.heldYaw(), this.session.heldPitch());
        } else if (this.activePlan == null || this.stage == ExecutionStage.GUIDE_ENTRY) {
            this.restoreRotations(e);
            if (this.activePlan != null && e.yaw == null) {
                this.claimRotations(e, mc.player.yaw, mc.player.pitch);
            }
        } else if (!this.isPlanWithinPlacementBounds(this.activePlan)) {
            this.resetExecutionState(true, "plan-out-of-bounds");
            this.restoreRotations(e);
        } else {
            RotationHit hit = this.resolveStableHit();
            if (hit == null) {
                if (++this.stageInvalidTicks > STAGE_INVALID_TICK_LIMIT) {
                    this.resetExecutionState(true, "no-placement-ray");
                }

                this.restoreRotations(e);
            } else {
                this.stageInvalidTicks = 0;
                this.applyRotations(e, hit.yaw, hit.pitch, (float) this.rotationSpeed.getInput());
                this.rotationTick = this.currentPlacementTick;
                this.rotationStage = this.stage;
                this.placementHit = hit;
            }
        }
    }

    private void applyRotations(ClientRotationEvent e, float yaw, float pitch, float limit) {
        float baseYaw = this.session.sent().yaw;
        float basePitch = this.session.sent().pitch;
        float yawStep = MathHelper.clamp(MathHelper.wrapDegrees(yaw - baseYaw), -limit, limit);
        float pitchStep = MathHelper.clamp(pitch - basePitch, -limit, limit);
        float[] fixed = RotationUtils.fixRotation(baseYaw + yawStep, basePitch + pitchStep, baseYaw, basePitch);
        this.stickyYaw = fixed[0];
        this.stickyPitch = fixed[1];
        this.hasStickyRotation = true;
        this.session.rememberAim();
        this.claimRotations(e, this.stickyYaw, this.stickyPitch);
    }

    private void claimRotations(ClientRotationEvent event, float yaw, float pitch) {
        this.movementClaimed = this.activePlan != null;
        event.claimExactRotations(yaw, pitch, this.movementClaimed);
    }

    private void releaseMovement() {
        if (this.movementClaimed) {
            RotationHelper.get().releaseServerRelativeMovement();
            this.movementClaimed = false;
        }
    }

    private void restoreRotations(ClientRotationEvent e) {
        if (this.hasStickyRotation) {
            if (e.yaw == null && e.pitch == null) {
                float yaw = mc.player.yaw;
                float pitch = mc.player.pitch;
                if (Math.abs(MathHelper.wrapDegrees(yaw - this.session.sent().yaw)) < 1.0F
                        && Math.abs(pitch - this.session.sent().pitch) < 1.0F) {
                    this.hasStickyRotation = false;
                } else {
                    this.applyRotations(e, yaw, pitch, Math.min(45.0F, (float) this.rotationSpeed.getInput()));
                }
            } else {
                this.hasStickyRotation = false;
            }
        }
    }

    @ForgeEvents.SubscribeEvent(priority = ForgeEvents.EventPriority.HIGHEST)
    public void onPreInput(PreInputEvent e) {
        if (this.shouldYieldToClutch()) {
            this.yieldToClutch();
        } else if (this.isModuleReady() && this.isCurrentlyFalling()) {
            if (!this.placedThisTick
                    && this.activePlan != null
                    && !this.session.holdingAim()
                    && !this.session.changedManually()
                    && this.session.canSwitch()
                    && this.lastPlacementAttemptTick != this.currentPlacementTick
                    && this.rotationTick == this.currentPlacementTick
                    && this.rotationStage == this.stage
                    && this.placementHit != null
                    && (this.stage == ExecutionStage.PLACE_SUPPORT || this.stage == ExecutionStage.PLACE_LADDER)) {
                Float yaw = RotationHelper.get().getServerYaw();
                Float pitch = RotationHelper.get().getServerPitch();
                if (yaw != null && pitch != null && RotationHelper.get().ownsServerRelativeMovement()) {
                    HitResult hit = RotationUtils.rayCastBlock(this.getPlacementReach(), yaw, pitch);
                    BlockPos placePos = this.stage == ExecutionStage.PLACE_SUPPORT
                            ? this.activePlan.supportPlacePos
                            : this.activePlan.ladderPos;
                    BlockPos anchor = this.placementHit.mop.getPos();
                    Direction face = this.placementHit.mop.face;
                    AutoLadderHelper.SentState sent = this.session.sent();
                    Vec3d eye = new Vec3d(sent.x, sent.y + mc.player.getEyeHeight(), sent.z);
                    Vec3d look = RotationUtils.getVectorForRotation(sent.pitch, sent.yaw);
                    HitResult publishedHit = mc.world.rayTrace(
                            eye,
                            eye.add(
                                    look.x * this.getPlacementReach(),
                                    look.y * this.getPlacementReach(),
                                    look.z * this.getPlacementReach()),
                            false,
                            false,
                            true);
                    if (sent.rotationKnown
                            && sent.positionKnown
                            && this.isValidPlacementRay(publishedHit, placePos, anchor, face)
                            && this.isValidPlacementRay(hit, placePos, anchor, face)) {
                        if (!this.isPlanStillValidForCurrentStage()) {
                            this.resetExecutionState(true, "stage-invalid");
                        } else {
                            ItemStack heldStack = this.resolveHeldStackForCurrentStage();
                            if (heldStack != null && this.session.sent().slot == mc.player.inventory.selectedSlot) {
                                this.lastPlacementAttemptTick = this.currentPlacementTick;
                                BlockState previousState = mc.world.getBlockState(placePos);
                                int previousCount = heldStack.size;
                                PlayerUseC2SPacket previousPlacement = this.session.lastPlacement();
                                boolean accepted = mc.interactionManager.useBlock(
                                        mc.player, mc.world, heldStack, hit.getPos(), hit.face, hit.facePos);
                                PlayerUseC2SPacket dispatched = this.session.lastPlacement();
                                if (dispatched != previousPlacement
                                        && dispatched != null
                                        && anchor.equals(dispatched.getPos())
                                        && dispatched.getFace() == face.getId()) {
                                    this.session.pinAim(yaw, pitch);
                                    if (accepted) {
                                        this.placedThisTick = true;
                                        mc.player.swingArm();
                                        mc.getItemInHandRenderer().onBlockUsed();
                                        if (this.stage == ExecutionStage.PLACE_SUPPORT
                                                && this.isSolidLadderSupportBlock(this.activePlan.supportPlacePos)) {
                                            this.stage = ExecutionStage.PLACE_LADDER;
                                            this.stageStartTick = this.currentPlacementTick;
                                        } else if (this.stage == ExecutionStage.PLACE_LADDER
                                                && this.isLadderBlock(this.activePlan.ladderPos)) {
                                            this.enterGuideState(this.currentPlacementTick);
                                        }
                                    }
                                } else {
                                    mc.world.setBlockState(placePos, previousState, 3);
                                    heldStack.size = previousCount;
                                    this.resetExecutionState(true, "placement-not-dispatched");
                                }
                            }
                        }
                    }
                }
            }
        } else {
            this.resetExecutionState(true, "placement-interrupted");
        }
    }

    @ForgeEvents.SubscribeEvent(priority = ForgeEvents.EventPriority.HIGH)
    public void onPrePlayerInput(PrePlayerInputEvent e) {
        if (this.activePlan == null
                || !this.isModuleReady()
                || !this.isCurrentlyFalling()
                || this.stage == ExecutionStage.IDLE
                || !RotationHelper.get().ownsServerRelativeMovement()
                || this.session.changedManually()
                || this.hasIncompatibleModule()) {
            this.releaseMovement();
        } else if (this.shouldYieldToClutch()) {
            this.yieldToClutch();
        } else {
            this.prepareHeldItemForStage();
            Vec3d movementTarget = this.getLadderSteerTarget(this.activePlan.ladderPos);
            this.applyMovementOverride(e, movementTarget);
        }
    }

    @ForgeEvents.SubscribeEvent(priority = ForgeEvents.EventPriority.HIGHEST)
    public void onRightClick(RightClickMouseEvent e) {
        if (this.placedThisTick) {
            e.setCanceled(true);
        }
    }

    @ForgeEvents.SubscribeEvent(priority = ForgeEvents.EventPriority.HIGHEST)
    public void onAttack(PreAttackEvent e) {
        if (this.placedThisTick) {
            e.setCanceled(true);
        }
    }

    @ForgeEvents.SubscribeEvent
    public void onRenderWorld(ForgeEvents.RenderWorldLastEvent e) {
        if (this.renderPlacements.isToggled()
                && this.isModuleReady()
                && this.activePlan != null
                && this.trackedWorld == mc.world
                && this.trackedPlayer == mc.player
                && (this.stage == ExecutionStage.PLACE_SUPPORT || this.stage == ExecutionStage.PLACE_LADDER)) {
            PlacementPlan plan = this.activePlan;
            if (this.stage == ExecutionStage.PLACE_SUPPORT
                    && plan.supportPlacePos != null
                    && !this.isSolidLadderSupportBlock(plan.supportPlacePos)) {
                RenderUtils.renderBlock(plan.supportPlacePos, -43691, false, true);
            }

            if (!this.isLadderBlock(plan.ladderPos)) {
                int dx = plan.ladderFace.getOffsetX();
                int dz = plan.ladderFace.getOffsetZ();
                double x = plan.ladderPos.getX() + (dx < 0 ? 0.875 : 0);
                double z = plan.ladderPos.getZ() + (dz < 0 ? 0.875 : 0);
                double width = dx == 0 ? 1 : 0.125;
                double depth = dz == 0 ? 1 : 0.125;
                RenderUtils.renderBox(x, plan.ladderPos.getY(), z, width, 1.0, depth, -21931, false, true);
            }
        }
    }

    private void startExecutionPlan() {
        PlacementPlan plan = this.buildDeterministicPlan();
        if (plan == null) {
            this.resetExecutionState(true, "no-valid-plan");
        } else {
            this.activatePlan(plan);
        }
    }

    private void activatePlan(PlacementPlan plan) {
        this.activePlan = plan;
        this.stableHit = null;
        this.stage = plan.requiresSupportPlacement ? ExecutionStage.PLACE_SUPPORT : ExecutionStage.PLACE_LADDER;
        this.stageStartTick = this.currentPlacementTick;
        this.guideStartTick = this.currentPlacementTick;
        this.guideInvalidTicks = 0;
        this.stageInvalidTicks = 0;
        if (this.isLadderBlock(plan.ladderPos)) {
            this.enterGuideState(this.currentPlacementTick);
        } else {
            this.prepareHeldItemForStage();
        }
    }

    private void tickGuideState() {
        // The tick handler already checked fall state, plan and bounds.
        if (!this.isLadderBlock(this.activePlan.ladderPos)) {
            this.resetExecutionState(true, "ladder-missing");
            return;
        }
        EntryEstimate estimate = this.estimateLadderEntry(this.activePlan.ladderPos, this.activePlan.ladderFace, 0);
        this.guideInvalidTicks = estimate.valid() ? 0 : this.guideInvalidTicks + 1;
        if (this.guideInvalidTicks > GUIDE_INVALID_LIMIT
                || this.currentPlacementTick - this.guideStartTick > GUIDE_TIMEOUT_TICKS) {
            this.resetExecutionState(true, "guide-expired");
        }
    }

    private void enterGuideState(int playerTick) {
        this.stage = ExecutionStage.GUIDE_ENTRY;
        this.guideStartTick = playerTick;
        this.guideInvalidTicks = 0;
        this.stageInvalidTicks = 0;
        this.session.restore();
    }

    private RotationHit resolveStableHit() {
        float yaw = this.session.sent().yaw;
        float pitch = this.session.sent().pitch;
        if (this.activePlan.groundCatch) {
            BlockPos anchor = this.stage == ExecutionStage.PLACE_SUPPORT
                    ? this.activePlan.supportPlacePos.down()
                    : this.activePlan.ladderSupportPos;
            Direction face = this.stage == ExecutionStage.PLACE_SUPPORT ? Direction.UP : this.activePlan.ladderFace;
            AutoLadderHelper.SentState sent = this.session.sent();
            Vec3d eye = new Vec3d(sent.x, sent.y + mc.player.getEyeHeight(), sent.z);
            boolean ready = this.session.canSwitch() && this.groundRayReaches(eye, yaw, pitch, anchor, face, null);
            Vec3d point = this.landingAim(
                    this.activePlan,
                    anchor,
                    face,
                    ready,
                    mc.player.getEyePosition(1),
                    mc.player.velocityX,
                    mc.player.velocityY,
                    mc.player.velocityZ);
            float[] aim = this.getFixedRotationsForVec(point, yaw, pitch);
            return new RotationHit(aim[0], aim[1], new HitResult(point, face, anchor), 0.0);
        }

        if (this.stableHit != null) {
            BlockPos anchor = this.stableHit.mop.getPos();
            Direction face = this.stableHit.mop.face;
            BlockPos destination = this.activePlan.ladderPos;
            float[] aim = this.getFixedRotationsForVec(this.stableHit.mop.facePos, yaw, pitch);
            HitResult hit = RotationUtils.rayCastBlock(this.getPlacementReach(), aim[0], aim[1]);
            if (this.isValidPlacementRay(hit, destination, anchor, face)) {
                return new RotationHit(aim[0], aim[1], this.stableHit.mop, 0.0);
            }
        }

        // Only direct ladder plans use the sampled face search. Ground plans aim predictively.
        PlacementPlan plan = this.activePlan;
        if (!this.canUseAsLadderSupport(plan.ladderPos, plan.ladderFace, plan.ladderSupportPos)) return null;
        return this.stableHit =
                this.findRotationHitForPlacement(plan.ladderPos, plan.ladderSupportPos, plan.ladderFace, yaw, pitch);
    }

    private PlacementPlan buildDeterministicPlan() {
        // Prefer leaving the player's forward path open. Keep that face as a fallback.
        Direction last = mc.player.getHorizontalFacing().getOpposite();
        int index = 0;
        for (Direction face : Plane.HORIZONTAL) if (face != last) this.placementFaces[index++] = face;
        this.placementFaces[index] = last;
        // Held movement can predict landing on top of a ledge or passing a wall entirely.
        // Recheck with input released before ruling out a catch we can steer into.
        PlacementPlan plan = this.findPlan(false);
        if (plan != null || Utils.forwardInput() == 0 && Utils.strafeInput() == 0) return plan;
        return this.findPlan(true);
    }

    private PlacementPlan findPlan(boolean coast) {
        this.predictFallPath(coast);
        if (this.predictedLanding && this.fallPath.size() > 1) {
            PlacementPlan wall = this.findLandingWall(false);
            if (wall != null) return wall;
            if (this.findSupportSlot() != -1) {
                PlacementPlan ground = this.findGroundPlan();
                if (ground != null) return ground;
            }
            if (coast) return null;
            wall = this.findLandingWall(true);
            if (wall != null) return wall;
        }
        return this.findDirectPlan();
    }

    private void predictFallPath(boolean coast) {
        this.fallPath.clear();
        this.predictedLanding = false;
        SimulatedPlayer simulation = SimulatedPlayer.fromClientPlayer(mc.player.input);
        // Predict from the keys, not the previous tick's steering correction.
        simulation.movementInput.movementForward = coast ? 0 : Utils.forwardInput();
        simulation.movementInput.movementSideways = coast ? 0 : Utils.strafeInput();
        simulation.movementInput.jumping = false;

        int horizon = coast ? GUIDE_TIMEOUT_TICKS : this.predictionHorizon();
        for (int tick = 0; tick <= horizon; tick++) {
            this.fallPath.add(simulation.getPos());
            if (simulation.isInWater() || simulation.isInLava()) return;
            if (simulation.onGround) {
                this.predictedLanding = true;
                return;
            }
            if (tick < horizon) simulation.tick();
        }
    }

    private int predictionHorizon() {
        int horizon = Math.max(GROUND_LOOKAHEAD_TICKS, (int) Math.ceil(180 / this.rotationSpeed.getInput()) + 4);
        // Beside a tall wall, look far enough down to avoid spending a ladder every few blocks.
        BlockPos feet = new BlockPos(mc.player.x, this.getPlayerFeetY(), mc.player.z);
        for (Direction side : Plane.HORIZONTAL) {
            BlockPos wall = feet.offset(side).down();
            if (this.isSolidLadderSupportBlock(wall)
                    && this.isSolidLadderSupportBlock(wall.down().down())) {
                return Math.max(horizon, LOOKAHEAD_TICKS);
            }
        }
        return horizon;
    }

    private PlacementPlan findLandingWall(boolean steerSideways) {
        double floor = this.fallPath.get(this.fallPath.size() - 1).y;
        BlockPos previous = null;
        // Prefer the last airborne step, so leaving the ladder won't start another damaging fall.
        for (int i = this.fallPath.size() - 2; i >= 0; i--) {
            Vec3d step = this.fallPath.get(i);
            if (step.y - floor > 3) break;
            BlockPos ladder = new BlockPos(step.x, step.y, step.z);
            if (ladder.equals(previous)) continue;
            previous = ladder;
            if (!steerSideways) {
                PlacementPlan plan = this.wallPlanAt(ladder);
                if (plan != null) return plan;
            } else {
                // Allow steering into a neighboring cell when the natural trajectory
                // skips the bottom ladder. Reject distant cells before simulating input.
                double reach = 0.5 + 0.026 * i * (i + 1) / 2;
                for (Direction direction : Plane.HORIZONTAL) {
                    BlockPos neighbor = ladder.offset(direction);
                    if (Math.abs(neighbor.getX() + 0.5 - step.x) > reach
                            || Math.abs(neighbor.getZ() + 0.5 - step.z) > reach) continue;
                    PlacementPlan plan = this.wallPlanAt(neighbor);
                    if (plan != null) return plan;
                }
            }
        }
        return null;
    }

    private PlacementPlan wallPlanAt(BlockPos ladder) {
        if (this.getHorizontalDistanceSq(ladder) > 20.25 || !this.isReplaceableOrLadder(ladder)) return null;
        for (Direction face : this.placementFaces) {
            BlockPos support = ladder.offset(face.getOpposite());
            if (!this.canUseAsLadderSupport(ladder, face, support)) continue;
            PlacementPlan plan = new PlacementPlan(ladder, support, face, false, 0, true);
            if (this.estimateGroundEntry(plan).valid()) return plan;
        }
        return null;
    }

    private PlacementPlan findGroundPlan() {
        int entry = this.fallPath.size() - 2;
        Vec3d landing = this.fallPath.get(entry + 1);
        // A raised ledge can still support a catch when the feet skip the bottom cell.
        BlockPos center = new BlockPos(landing.x, this.fallPath.get(entry).y, landing.z);
        if (entry < 1
                || this.fallPath.get(entry - 1).y + mc.player.getEyeHeight() - center.getY()
                        > this.getPlacementReach()) {
            return null;
        }

        PlacementPlan best = null;
        int attempts = 0;
        double dx = landing.x - center.getX() - 0.5;
        double dz = landing.z - center.getZ() - 0.5;
        Direction x = dx < 0 ? Direction.WEST : Direction.EAST;
        Direction z = dz < 0 ? Direction.NORTH : Direction.SOUTH;
        Direction nearest = Math.abs(dx) > Math.abs(dz) ? x : z;
        Direction other = nearest == x ? z : x;
        // Use the simulation budget on the predicted cell and the closest edges first.
        for (BlockPos ladder : new BlockPos[] {
            center,
            center.offset(nearest),
            center.offset(other),
            center.offset(x).offset(z),
            center.offset(other.getOpposite()),
            center.offset(nearest.getOpposite())
        }) {
            if (!BlockUtils.replaceable(ladder) || this.getHorizontalDistanceSq(ladder) > 20.25) continue;
            for (Direction face : this.placementFaces) {
                BlockPos support = ladder.offset(face.getOpposite());
                if (!BlockUtils.replaceable(support) || !this.canAnchorSupport(support.down(), true)) continue;
                if (++attempts > MAX_GROUND_ATTEMPTS) return best;
                EntryEstimate estimate =
                        this.estimateGroundEntry(new PlacementPlan(ladder, support, face, true, 0, true));
                if (!estimate.valid()) continue;
                double ex = ladder.getX() + 0.5 - landing.x;
                double ez = ladder.getZ() + 0.5 - landing.z;
                double cost =
                        this.computePlanCost(estimate.tickAhead, estimate.entryAlignmentErrorSq, ex * ex + ez * ez);
                best = this.pickBetterPlan(best, new PlacementPlan(ladder, support, face, true, cost, true));
                if (estimate.entryAlignmentErrorSq < 0.09) return best;
            }
        }
        return best;
    }

    private Vec3d landingAim(
            PlacementPlan plan,
            BlockPos anchor,
            Direction face,
            boolean ready,
            Vec3d eye,
            double vx,
            double vy,
            double vz) {
        Vec3d center = this.buildFaceHitVec(anchor, face, 0.5, 0.5);
        // The rotation is published together with movement, one step before it can be used.
        if (!ready) return center.add(-vx, -vy, -vz);
        if (face != Direction.UP) return center;

        // Aim the support click so the same direction from the next eye hits its side.
        // This leaves a full tick for the ladder even when there are only two clicks left.
        Vec3d side = this.buildFaceHitVec(plan.ladderSupportPos, plan.ladderFace, 0.5, 0.5);
        double drop = eye.y + vy - side.y;
        if (drop <= 0) return center;
        double scale = (eye.y - center.y) / drop;
        double x = eye.x + (side.x - eye.x - vx) * scale;
        double z = eye.z + (side.z - eye.z - vz) * scale;
        return new Vec3d(
                MathHelper.clamp(x, center.x - 0.42, center.x + 0.42),
                center.y,
                MathHelper.clamp(z, center.z - 0.42, center.z + 0.42));
    }

    private EntryEstimate estimateGroundEntry(PlacementPlan plan) {
        boolean supportPlaced = this.isSolidLadderSupportBlock(plan.ladderSupportPos);
        boolean ladderPlaced = this.isLadderBlock(plan.ladderPos);
        if (supportPlaced
                || plan.requiresSupportPlacement
                        && BlockUtils.replaceable(plan.supportPlacePos)
                        && this.canAnchorSupport(plan.supportPlacePos.down(), true)) {
            if (!this.isReplaceableOrLadder(plan.ladderPos)) {
                return EntryEstimate.INVALID;
            }

            SimulatedPlayer simulation = SimulatedPlayer.fromClientPlayer(mc.player.input);
            AutoLadderHelper.SentState sent = this.session.sent();
            float yaw = sent.yaw;
            float pitch = sent.pitch;
            Vec3d publishedEye = new Vec3d(sent.x, sent.y + mc.player.getEyeHeight(), sent.z);
            Vec3d target = this.getLadderSteerTarget(plan.ladderPos);

            for (int tick = 0; tick <= 40; tick++) {
                Vec3d pos = simulation.getPos();
                if (simulation.onGround
                        || simulation.isInWater()
                        || simulation.isInLava()
                        || pos.y < plan.ladderPos.getY()) {
                    return EntryEstimate.INVALID;
                }

                Vec3d eye = new Vec3d(pos.x, pos.y + mc.player.getEyeHeight(), pos.z);
                float nextYaw;
                float nextPitch;
                if (!ladderPlaced) {
                    BlockPos anchor = supportPlaced ? plan.ladderSupportPos : plan.supportPlacePos.down();
                    Direction face = supportPlaced ? plan.ladderFace : Direction.UP;
                    BlockPos hypothetical = supportPlaced ? plan.supportPlacePos : null;
                    boolean ready = (tick > 0 || this.session.canSwitch())
                            && this.groundRayReaches(
                                    tick == 0 ? publishedEye : eye, yaw, pitch, anchor, face, hypothetical);
                    Vec3d point = this.landingAim(
                            plan, anchor, face, ready, eye, simulation.motionX, simulation.motionY, simulation.motionZ);
                    double dx = point.x - eye.x;
                    double dy = point.y - eye.y;
                    double dz = point.z - eye.z;
                    float[] aim = RotationUtils.fixRotation(
                            yaw + MathHelper.wrapDegrees((float) Math.toDegrees(Math.atan2(dz, dx)) - 90.0F - yaw),
                            (float) (-Math.toDegrees(Math.atan2(dy, Math.sqrt(dx * dx + dz * dz)))),
                            yaw,
                            pitch);
                    float speed = (float) this.rotationSpeed.getInput();
                    float[] step = RotationUtils.fixRotation(
                            yaw + MathHelper.clamp(MathHelper.wrapDegrees(aim[0] - yaw), -speed, speed),
                            pitch + MathHelper.clamp(aim[1] - pitch, -speed, speed),
                            yaw,
                            pitch);
                    nextYaw = step[0];
                    nextPitch = step[1];
                    if (ready && this.groundRayReaches(eye, nextYaw, nextPitch, anchor, face, hypothetical)) {
                        Box player = simulation.getEntityBoundingBox();
                        if (!supportPlaced) {
                            if (player.intersects(new Box(plan.supportPlacePos, plan.supportPlacePos.add(1, 1, 1)))) {
                                return EntryEstimate.INVALID;
                            }

                            simulation.setBlockState(plan.supportPlacePos, Blocks.STONE.defaultState());
                            supportPlaced = true;
                        } else {
                            BlockState ladder = Blocks.LADDER.defaultState().set(LadderBlock.FACING, plan.ladderFace);
                            if (player.intersects(simulation.getLadderCollisionBox(plan.ladderPos, ladder))) {
                                return EntryEstimate.INVALID;
                            }
                            simulation.setBlockState(plan.ladderPos, ladder);
                            ladderPlaced = true;
                        }
                    }
                } else {
                    float speed = Math.min(45.0F, (float) this.rotationSpeed.getInput());
                    float[] step = RotationUtils.fixRotation(
                            yaw + MathHelper.clamp(MathHelper.wrapDegrees(mc.player.yaw - yaw), -speed, speed),
                            pitch + MathHelper.clamp(mc.player.pitch - pitch, -speed, speed),
                            yaw,
                            pitch);
                    nextYaw = step[0];
                    nextPitch = step[1];
                }

                if (ladderPlaced
                        && simulation.isOnLadder()
                        && this.feetOccupyLadderCell(pos.x, pos.y, pos.z, plan.ladderPos)) {
                    double entryX = pos.x - target.x;
                    double entryZ = pos.z - target.z;
                    return new EntryEstimate(tick, entryX * entryX + entryZ * entryZ);
                }

                this.session.step(simulation, target, pos, nextYaw);
                yaw = nextYaw;
                pitch = nextPitch;
            }

            return EntryEstimate.INVALID;
        } else {
            return EntryEstimate.INVALID;
        }
    }

    private boolean groundRayReaches(
            Vec3d eye, float yaw, float pitch, BlockPos anchor, Direction face, BlockPos hypotheticalSupport) {
        double reach = this.getPlacementReach();
        if (eye.y - (anchor.getY() + 1) > reach) return false;
        Vec3d look = RotationUtils.getVectorForRotation(pitch, yaw);
        Vec3d end = eye.add(look.x * reach, look.y * reach, look.z * reach);
        HitResult hit = mc.world.rayTrace(eye, end, false, false, true);
        if (hypotheticalSupport != null) {
            HitResult supportHit = new Box(hypotheticalSupport, hypotheticalSupport.add(1, 1, 1)).clip(eye, end);
            if (supportHit != null
                    && (hit == null
                            || hit.type != Type.BLOCK
                            || eye.squaredDistanceTo(supportHit.facePos) < eye.squaredDistanceTo(hit.facePos))) {
                hit = new HitResult(supportHit.facePos, supportHit.face, hypotheticalSupport);
            }
        }

        return hit != null && hit.type == Type.BLOCK && anchor.equals(hit.getPos()) && face == hit.face;
    }

    private PlacementPlan findDirectPlan() {
        PlacementPlan best = null;
        BlockPos previous = null;
        // Only cells actually visited by the predicted feet can pass the entry test.
        for (Vec3d pos : this.fallPath) {
            BlockPos ladderPos = new BlockPos(pos.x, pos.y, pos.z);
            if (ladderPos.equals(previous)) continue;
            previous = ladderPos;
            if (!this.isWithinPlacementBounds(ladderPos)
                    || !this.canReachCellBeforePassing(ladderPos)
                    || !this.isReplaceableOrLadder(ladderPos)) continue;
            PlacementPlan plan = this.buildDirectLadderPlanForCell(ladderPos);
            best = this.pickBetterPlan(best, plan);
        }

        return best;
    }

    private boolean canReachCellBeforePassing(BlockPos pos) {
        double y = this.getPlayerFeetY();
        double motionY = mc.player.velocityY;
        double speed = Math.sqrt(mc.player.velocityX * mc.player.velocityX + mc.player.velocityZ * mc.player.velocityZ);
        double distance = mc.player.width;

        for (int tick = 0; tick < 20 && y >= pos.getY(); tick++) {
            distance += speed + 0.026;
            speed = (speed + 0.026) * 0.91;
            y += motionY;
            motionY = (motionY - 0.08) * 0.98;
        }

        double dx = Math.max(0.0, Math.abs(pos.getX() + 0.5 - mc.player.x) - 0.5);
        double dz = Math.max(0.0, Math.abs(pos.getZ() + 0.5 - mc.player.z) - 0.5);
        return dx * dx + dz * dz <= distance * distance;
    }

    private PlacementPlan buildDirectLadderPlanForCell(BlockPos ladderPos) {
        PlacementPlan best = null;

        for (Direction ladderFace : this.placementFaces) {
            BlockPos ladderSupportPos = ladderPos.offset(ladderFace.getOpposite());
            if (this.isWithinPlacementBounds(ladderSupportPos)
                    && this.canUseAsLadderSupport(ladderPos, ladderFace, ladderSupportPos)) {
                RotationHit hit = this.isLadderBlock(ladderPos)
                        ? null
                        : this.findRotationHitForPlacement(
                                ladderPos,
                                ladderSupportPos,
                                ladderFace,
                                this.getPlacementBaseYaw(),
                                this.getPlacementBasePitch());
                if (hit != null || this.isLadderBlock(ladderPos)) {
                    int readyTick = hit == null
                            ? 0
                            : this.rotationTicks(
                                    hit.yaw, hit.pitch, this.getPlacementBaseYaw(), this.getPlacementBasePitch());
                    EntryEstimate estimate = this.estimateLadderEntry(ladderPos, ladderFace, readyTick);
                    if (estimate.valid()) {
                        double planCost = this.computePlanCost(
                                estimate.tickAhead,
                                estimate.entryAlignmentErrorSq,
                                this.getHorizontalDistanceSq(ladderPos));
                        PlacementPlan candidate =
                                new PlacementPlan(ladderPos, ladderSupportPos, ladderFace, false, planCost);
                        best = this.pickBetterPlan(best, candidate);
                    }
                }
            }
        }

        return best;
    }

    private PlacementPlan pickBetterPlan(PlacementPlan currentBest, PlacementPlan candidate) {
        if (candidate == null) {
            return currentBest;
        } else if (currentBest == null) {
            return candidate;
        } else if (Math.abs(candidate.planCost - currentBest.planCost) > 1.0E-6) {
            return candidate.planCost < currentBest.planCost ? candidate : currentBest;
        } else {
            return candidate.ladderPos.toLong() < currentBest.ladderPos.toLong() ? candidate : currentBest;
        }
    }

    private double computePlanCost(int entryTick, double entryAlignmentErrorSq, double horizontalDistanceSq) {
        return entryTick * ENTRY_TICK_WEIGHT
                + entryAlignmentErrorSq * ENTRY_ALIGNMENT_WEIGHT
                + horizontalDistanceSq * TARGET_DISTANCE_WEIGHT;
    }

    private RotationHit findRotationHitForPlacement(
            BlockPos placePos, BlockPos supportPos, Direction face, float baseYaw, float basePitch) {
        if (!this.isWithinReachBounds(placePos, supportPos)) return null;
        Vec3d center = new Vec3d(
                supportPos.getX() + 0.5 + face.getOffsetX() * 0.5,
                supportPos.getY() + 0.5 + face.getOffsetY() * 0.5,
                supportPos.getZ() + 0.5 + face.getOffsetZ() * 0.5);
        RotationHit best = null;
        double reach = this.getPlacementReach();
        for (double u : HIT_OFFSETS) {
            for (double v : HIT_OFFSETS) {
                float[] aim =
                        this.getFixedRotationsForVec(this.buildFaceHitVec(supportPos, face, u, v), baseYaw, basePitch);
                double yawDelta = Math.abs(MathHelper.wrapDegrees(aim[0] - baseYaw));
                double score = yawDelta + Math.abs(aim[1] - basePitch);
                // Distance can only increase the score. Skip rays that cannot win.
                if (best != null && score >= best.score) continue;
                HitResult hit = RotationUtils.rayCastBlock(reach, aim[0], aim[1]);
                if (!this.isValidPlacementRay(hit, placePos, supportPos, face)) continue;
                score += center.squaredDistanceTo(hit.facePos) * 4;
                if (best == null || score < best.score) best = new RotationHit(aim[0], aim[1], hit, score);
            }
        }
        return best;
    }

    private boolean isValidPlacementRay(
            HitResult mop, BlockPos expectedPlacePos, BlockPos expectedSupportPos, Direction expectedFace) {
        return mop != null
                && mop.type == Type.BLOCK
                && mop.facePos != null
                && expectedFace == mop.face
                && expectedSupportPos.equals(mop.getPos())
                && expectedPlacePos.equals(BlockUtils.offsetPos(mop))
                && !this.isBlacklisted(expectedSupportPos);
    }

    private boolean canUseAsLadderSupport(BlockPos ladderPos, Direction ladderFace, BlockPos supportPos) {
        return this.isSolidLadderSupportBlock(supportPos)
                && this.isReplaceableOrLadder(ladderPos)
                && Blocks.LADDER.canBePlaced(mc.world, ladderPos, ladderFace);
    }

    private boolean isSolidLadderSupportBlock(BlockPos pos) {
        return this.canAnchorSupport(pos, false);
    }

    // Wool can go on a stair or slab even when a ladder cannot attach to it.
    private boolean canAnchorSupport(BlockPos pos, boolean allowSteps) {
        Block block = BlockUtils.getBlock(pos);
        return block != Blocks.AIR
                && (block.isCube() || allowSteps && (block instanceof StairsBlock || block instanceof SlabBlock))
                && !block.canBeReplaced(mc.world, pos)
                && !BlockUtils.isInteractable(block)
                && !this.isBlacklisted(pos);
    }

    private boolean isBlacklisted(BlockPos pos) {
        if (this.blockBlacklistToggle.isToggled()
                && !this.blockBlacklist.getBlocks().isEmpty()
                && pos != null
                && mc.world != null) {
            BlockState state = mc.world.getBlockState(pos);
            Block block = state.getBlock();
            return this.isBlacklisted(block, block.getMetadataFromState(state));
        } else {
            return false;
        }
    }

    private boolean isBlacklisted(Block block, int metadata) {
        if (this.blockBlacklistToggle.isToggled() && block != null) {
            Identifier registryName = (Identifier) Block.REGISTRY.getKey(block);
            if (registryName == null) {
                return false;
            }

            String registryId = registryName.toString();
            String storageId = metadata != 0 ? registryId + ":" + metadata : registryId;
            return this.blockBlacklist.contains(storageId) || this.blockBlacklist.contains(registryId);
        } else {
            return false;
        }
    }

    private boolean isWithinReachBounds(BlockPos placePos, BlockPos supportPos) {
        if (mc.player == null) {
            return false;
        }

        Vec3d eye = mc.player.getEyePosition(1.0F);
        Vec3d placeCenter = new Vec3d(placePos.getX() + 0.5, placePos.getY() + 0.5, placePos.getZ() + 0.5);
        Vec3d supportCenter = new Vec3d(supportPos.getX() + 0.5, supportPos.getY() + 0.5, supportPos.getZ() + 0.5);
        double reach = this.getPlacementReach() + 1.0;
        return eye.distanceTo(placeCenter) <= reach || eye.distanceTo(supportCenter) <= reach;
    }

    private float[] getFixedRotationsForVec(Vec3d targetVec, float baseYaw, float basePitch) {
        if (targetVec != null && mc.player != null) {
            double dx = targetVec.x - mc.player.x;
            double dy = targetVec.y - (mc.player.y + mc.player.getEyeHeight());
            double dz = targetVec.z - mc.player.z;
            double horizontalDistance = Math.sqrt(dx * dx + dz * dz);
            float yaw = horizontalDistance < 1.0E-6 ? baseYaw : (float) Math.toDegrees(Math.atan2(dz, dx)) - 90.0F;
            float pitch = (float) (-Math.toDegrees(Math.atan2(dy, horizontalDistance)));
            yaw = baseYaw + MathHelper.wrapDegrees(yaw - baseYaw);
            pitch = MathHelper.clamp(basePitch + MathHelper.wrapDegrees(pitch - basePitch), -90.0F, 90.0F);
            return RotationUtils.fixRotation(yaw, pitch, baseYaw, basePitch);
        } else {
            return null;
        }
    }

    private Vec3d buildFaceHitVec(BlockPos pos, Direction face, double u, double v) {
        int dx = face.getOffsetX(), dy = face.getOffsetY(), dz = face.getOffsetZ();
        return new Vec3d(
                pos.getX() + (dx == 0 ? u : dx < 0 ? 0.01 : 0.99),
                pos.getY() + (dy == 0 ? v : dy < 0 ? 0.01 : 0.99),
                pos.getZ() + (dz == 0 ? (dx == 0 ? v : u) : dz < 0 ? 0.01 : 0.99));
    }

    private int rotationTicks(float yaw, float pitch, float baseYaw, float basePitch) {
        double angle = Math.max(Math.abs(MathHelper.wrapDegrees(yaw - baseYaw)), Math.abs(pitch - basePitch));
        return Math.max(1, (int) Math.ceil(angle / this.rotationSpeed.getInput()));
    }

    private EntryEstimate estimateLadderEntry(BlockPos ladderPos, Direction ladderFace, int ladderReadyTick) {
        SimulatedPlayer simulation = SimulatedPlayer.fromClientPlayer(mc.player.input);
        Vec3d target = this.getLadderSteerTarget(ladderPos);

        for (int tickAhead = 0; tickAhead <= 20; tickAhead++) {
            Vec3d pos = simulation.getPos();
            if (simulation.onGround || simulation.isInWater() || simulation.isInLava() || pos.y < ladderPos.getY()) {
                return EntryEstimate.INVALID;
            }

            if (tickAhead == ladderReadyTick && !this.isLadderBlock(ladderPos)) {
                simulation.setBlockState(ladderPos, Blocks.LADDER.defaultState().set(LadderBlock.FACING, ladderFace));
            }

            if (tickAhead >= ladderReadyTick
                    && simulation.isOnLadder()
                    && this.feetOccupyLadderCell(pos.x, pos.y, pos.z, ladderPos)) {
                double dx = target.x - pos.x;
                double dz = target.z - pos.z;
                return new EntryEstimate(tickAhead, dx * dx + dz * dz);
            }

            this.session.step(simulation, target, pos, this.getSteeringYaw());
        }

        return EntryEstimate.INVALID;
    }

    private boolean feetOccupyLadderCell(double x, double y, double z, BlockPos pos) {
        return MathHelper.floor(x) == pos.getX()
                && MathHelper.floor(y) == pos.getY()
                && MathHelper.floor(z) == pos.getZ();
    }

    private boolean isPlanStillValidForCurrentStage() {
        if (this.activePlan == null || !this.isPlanWithinPlacementBounds(this.activePlan)) {
            return false;
        }

        if (this.activePlan.groundCatch) {
            return !this.shouldAbortForMissingItems()
                    && this.estimateGroundEntry(this.activePlan).valid();
        }

        return this.findLadderSlot() != -1
                && this.canUseAsLadderSupport(
                        this.activePlan.ladderPos, this.activePlan.ladderFace, this.activePlan.ladderSupportPos)
                && this.estimateLadderEntry(this.activePlan.ladderPos, this.activePlan.ladderFace, 0)
                        .valid();
    }

    private boolean shouldAbortForMissingItems() {
        return this.findLadderSlot() == -1
                || this.stage == ExecutionStage.PLACE_SUPPORT && this.findSupportSlot() == -1;
    }

    private void prepareHeldItemForStage() {
        if (this.stage == ExecutionStage.GUIDE_ENTRY) return;
        int slot = this.stage == ExecutionStage.PLACE_SUPPORT ? this.findSupportSlot() : this.findLadderSlot();
        if (slot != -1) this.session.select(slot);
    }

    private ItemStack resolveHeldStackForCurrentStage() {
        boolean support = this.stage == ExecutionStage.PLACE_SUPPORT;
        ItemStack held = mc.player.getDisplayItemInHand();
        if (support ? this.isSupportBlockStack(held) : this.isLadderStack(held)) return held;
        this.prepareHeldItemForStage();
        held = mc.player.getDisplayItemInHand();
        return (support ? this.isSupportBlockStack(held) : this.isLadderStack(held)) ? held : null;
    }

    private int findLadderSlot() {
        return Utils.findHotbarSlot(this::isLadderStack);
    }

    private int findSupportSlot() {
        return Utils.findHotbarSlot(this::isSupportBlockStack);
    }

    private boolean isLadderStack(ItemStack stack) {
        return stack != null
                && stack.size > 0
                && stack.getItem() instanceof BlockItem
                && ((BlockItem) stack.getItem()).getBlock() == Blocks.LADDER;
    }

    private boolean isSupportBlockStack(ItemStack stack) {
        if (stack != null && stack.size > 0 && stack.getItem() instanceof BlockItem) {
            BlockItem itemBlock = (BlockItem) stack.getItem();
            Block block = itemBlock.getBlock();
            return block != Blocks.LADDER
                    && block != null
                    && block.isCube()
                    && Utils.canBePlaced(itemBlock)
                    && !this.isBlacklisted(block, itemBlock.getBlockMetadata(stack.getMetadata()));
        } else {
            return false;
        }
    }

    private void applyMovementOverride(PrePlayerInputEvent e, Vec3d target) {
        Input input = this.session.steeringInput(target, this.getSteeringYaw());
        e.setForward(input.movementForward);
        e.setStrafe(input.movementSideways);
        e.setJump(false);
        e.setSneak(false);
    }

    private Vec3d getLadderSteerTarget(BlockPos ladderPos) {
        return new Vec3d(ladderPos.getX() + 0.5, ladderPos.getY() + 0.5, ladderPos.getZ() + 0.5);
    }

    private double getHorizontalDistanceSq(BlockPos pos) {
        if (pos != null && mc.player != null) {
            double dx = pos.getX() + 0.5 - mc.player.x;
            double dz = pos.getZ() + 0.5 - mc.player.z;
            return dx * dx + dz * dz;
        } else {
            return Double.MAX_VALUE;
        }
    }

    private float getSteeringYaw() {
        Float yaw = RotationHelper.get().getServerYaw();
        return yaw == null ? this.session.sent().yaw : yaw;
    }

    private float getPlacementBaseYaw() {
        return this.session.sent().yaw;
    }

    private float getPlacementBasePitch() {
        return this.session.sent().pitch;
    }

    private boolean shouldYieldToClutch() {
        Module clutchModule = ModuleManager.getModule(Clutch.class);
        return clutchModule instanceof Clutch && ((Clutch) clutchModule).isActiveWindow();
    }

    int yieldToClutch() {
        int original = this.session.transferSlot();
        Module clutch = ModuleManager.getModule(Clutch.class);
        if (original >= 0 && clutch instanceof Clutch) {
            ((Clutch) clutch).adoptLadderSlot(original);
        }

        this.resetExecutionState(false, "yield-clutch");
        this.hasStickyRotation = false;
        return original;
    }

    private boolean hasIncompatibleModule() {
        return ModuleManager.antiVoidUsingItems() || Feral.lagHandler != null && Feral.lagHandler.isBuffering();
    }

    private boolean meetsMinimumDrop(double minimum) {
        // Count the whole fall even when control was unavailable as we left the edge.
        minimum -= mc.player.fallDistance;
        if (minimum <= 0) return true;
        Box feet = mc.player.getShape();
        Box column = new Box(
                feet.minX + 1.0E-7,
                -1.0,
                feet.minZ + 1.0E-7,
                feet.maxX - 1.0E-7,
                feet.minY + 1.0E-7,
                feet.maxZ - 1.0E-7);
        // Only collisions nearer than the threshold can disqualify the fall.
        double threshold = feet.minY - minimum + 1.0E-6;
        List<Box> boxes = new ArrayList<>();

        for (int x = MathHelper.floor(column.minX); x <= MathHelper.floor(column.maxX); x++) {
            for (int z = MathHelper.floor(column.minZ); z <= MathHelper.floor(column.maxZ); z++) {
                for (int y = MathHelper.floor(feet.minY); y >= 0 && y + 1.5 > threshold; y--) {
                    BlockPos pos = new BlockPos(x, y, z);
                    BlockState state = mc.world.getBlockState(pos);
                    boxes.clear();
                    state.getBlock().addCollisions(mc.world, pos, state, column, boxes, mc.player);

                    for (Box box : boxes) {
                        if (box.maxY <= feet.minY + 1.0E-7 && box.maxY > threshold) return false;
                    }
                }
            }
        }
        return true;
    }

    private boolean isCurrentlyFalling() {
        return mc.player != null
                && !mc.player.onGround
                && !mc.player.isClimbing()
                && mc.player.velocityY < 0.0
                && !mc.player.isInWater()
                && !mc.player.isInLava()
                && !mc.player.abilities.flying
                && !mc.player.isSpectator()
                && !mc.player.noClip
                && mc.player.isAlive()
                && !mc.player.isRiding()
                && !mc.player.hasItemInUse();
    }

    private boolean isPlanWithinPlacementBounds(PlacementPlan plan) {
        if (plan == null || plan.ladderPos == null) {
            return false;
        } else if (plan.groundCatch && this.stage != ExecutionStage.GUIDE_ENTRY) {
            return this.getPlayerFeetY() >= plan.ladderPos.getY()
                    && this.getHorizontalDistanceSq(plan.ladderPos) <= 20.25;
        } else if (this.stage == ExecutionStage.GUIDE_ENTRY) {
            double belowDelta = this.getPlayerFeetY() - plan.ladderPos.getY();
            return mc.player != null
                    && Math.abs(plan.ladderPos.getX() + 0.5 - mc.player.x) <= 4.5
                    && Math.abs(plan.ladderPos.getZ() + 0.5 - mc.player.z) <= 4.5
                    && belowDelta >= -1.0
                    && belowDelta <= MAX_PLACE_BELOW_PLAYER_Y;
        } else if (!this.isWithinPlacementBounds(plan.ladderPos)) {
            return false;
        } else {
            return plan.ladderSupportPos != null && !this.isWithinPlacementBounds(plan.ladderSupportPos)
                    ? false
                    : plan.supportPlacePos == null || this.isWithinPlacementBounds(plan.supportPlacePos);
        }
    }

    private boolean isWithinPlacementBounds(BlockPos pos) {
        if (pos != null && mc.player != null) {
            double dx = Math.abs(pos.getX() + 0.5 - mc.player.x);
            double dz = Math.abs(pos.getZ() + 0.5 - mc.player.z);
            if (dx <= MAX_PLACE_XZ_DELTA && dz <= MAX_PLACE_XZ_DELTA) {
                double belowDelta = this.getPlayerFeetY() - pos.getY();
                return belowDelta > -1.0 && belowDelta <= MAX_PLACE_BELOW_PLAYER_Y;
            } else {
                return false;
            }
        } else {
            return false;
        }
    }

    private double getPlayerFeetY() {
        if (mc.player == null) {
            return 0.0;
        } else {
            return mc.player.getShape() != null ? mc.player.getShape().minY : mc.player.y;
        }
    }

    private boolean isReplaceableOrLadder(BlockPos pos) {
        if (pos == null) {
            return false;
        }

        Block block = BlockUtils.getBlock(pos);
        return block == Blocks.LADDER || BlockUtils.replaceable(pos);
    }

    private boolean isInsideTargetLadder(BlockPos ladderPos) {
        return ladderPos != null
                && mc.player != null
                && mc.player.isClimbing()
                && this.isLadderBlock(ladderPos)
                && this.feetOccupyLadderCell(mc.player.x, this.getPlayerFeetY(), mc.player.z, ladderPos);
    }

    private boolean isLadderBlock(BlockPos pos) {
        return pos != null && BlockUtils.getBlock(pos) == Blocks.LADDER;
    }

    private boolean isModuleReady() {
        if (this.isEnabled() && Utils.nullCheck() && mc.interactionManager != null && !mc.isPaused()) {
            LocalClientPlayerEntity player = mc.player;
            return player != null && player.input != null && mc.screen == null;
        } else {
            return false;
        }
    }

    private double getPlacementReach() {
        return mc.interactionManager == null ? 4.5 : mc.interactionManager.getReach();
    }

    private void resetExecutionState(boolean restoreOriginalSlot, String reason) {
        this.releaseMovement();
        if (this.activePlan != null || "no-valid-plan".equals(reason) || "control-conflict".equals(reason)) {
            boolean searching = "no-valid-plan".equals(reason) && !this.predictedLanding && mc.player.velocityY >= -1;
            this.retryAfterTick = this.currentPlacementTick + (searching ? 3 : 1);
        }

        this.stableHit = null;
        this.stage = ExecutionStage.IDLE;
        this.activePlan = null;
        this.placementHit = null;
        this.rotationTick = Integer.MIN_VALUE;
        this.lastPlacementAttemptTick = Integer.MIN_VALUE;
        this.guideStartTick = Integer.MIN_VALUE;
        this.guideInvalidTicks = 0;
        this.stageInvalidTicks = 0;
        if (restoreOriginalSlot) {
            this.session.restore();
        }
    }

    private static final class EntryEstimate {
        private final int tickAhead;
        private final double entryAlignmentErrorSq;

        private EntryEstimate(int tickAhead, double entryAlignmentErrorSq) {
            this.tickAhead = tickAhead;
            this.entryAlignmentErrorSq = entryAlignmentErrorSq;
        }

        private static final EntryEstimate INVALID = new EntryEstimate(-1, Double.MAX_VALUE);

        private boolean valid() {
            return this.tickAhead >= 0;
        }
    }

    private enum ExecutionStage {
        IDLE,
        PLACE_SUPPORT,
        PLACE_LADDER,
        GUIDE_ENTRY;
    }

    private static final class PlacementPlan {
        private final BlockPos ladderPos;
        private final BlockPos ladderSupportPos;
        private final Direction ladderFace;
        private final boolean requiresSupportPlacement;
        private final BlockPos supportPlacePos;
        private final double planCost;
        private final boolean groundCatch;

        private PlacementPlan(
                BlockPos ladderPos,
                BlockPos supportPos,
                Direction ladderFace,
                boolean requiresSupportPlacement,
                double planCost) {
            this(ladderPos, supportPos, ladderFace, requiresSupportPlacement, planCost, false);
        }

        private PlacementPlan(
                BlockPos ladderPos,
                BlockPos supportPos,
                Direction ladderFace,
                boolean requiresSupportPlacement,
                double planCost,
                boolean groundCatch) {
            this.ladderPos = ladderPos;
            this.ladderSupportPos = supportPos;
            this.ladderFace = ladderFace;
            this.requiresSupportPlacement = requiresSupportPlacement;
            this.supportPlacePos = requiresSupportPlacement ? supportPos : null;
            this.planCost = planCost;
            this.groundCatch = groundCatch;
        }
    }

    private static final class RotationHit {
        private final float yaw;
        private final float pitch;
        private final HitResult mop;
        private final double score;

        private RotationHit(float yaw, float pitch, HitResult mop, double score) {
            this.yaw = yaw;
            this.pitch = pitch;
            this.mop = mop;
            this.score = score;
        }
    }
}
