// Ported from Adjust (openadjust, github.com/yxzeroo/openadjust), modified for Feral
// Source: module/impl/movement/scaffold/* (ScaffoldModule, HypixelScaffoldMode, NormalScaffoldMode, PlacementPredictor,
// PlacementFinder, RotationSolver, PlacementTracker, SafeWalkHelper and the rotation models).
// Differences: rotations go through our RotationHelper (always with movement fix), the simulation uses our
// SimulatedPlayer, Rewound/NCP modes, binds, fake clicks and the inbound packet hold while towering are left out.
package pool.party.feral.module.impl.player;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.function.Predicate;
import net.minecraft.block.AbstractPressurePlateBlock;
import net.minecraft.block.Block;
import net.minecraft.block.Blocks;
import net.minecraft.block.DoorBlock;
import net.minecraft.block.FallingBlock;
import net.minecraft.block.FenceBlock;
import net.minecraft.block.FenceGateBlock;
import net.minecraft.block.LiquidBlock;
import net.minecraft.block.PlantBlock;
import net.minecraft.block.PumpkinBlock;
import net.minecraft.block.StairsBlock;
import net.minecraft.block.WallBlock;
import net.minecraft.block.state.BlockState;
import net.minecraft.client.entity.living.player.Input;
import net.minecraft.client.entity.living.player.LocalClientPlayerEntity;
import net.minecraft.client.options.KeyBinding;
import net.minecraft.client.render.Window;
import net.minecraft.entity.living.effect.StatusEffect;
import net.minecraft.item.BlockItem;
import net.minecraft.item.ItemStack;
import net.minecraft.network.packet.c2s.play.ArmSwingC2SPacket;
import net.minecraft.network.packet.c2s.play.PlayerMoveC2SPacket;
import net.minecraft.network.packet.s2c.play.BlockUpdateS2CPacket;
import net.minecraft.network.packet.s2c.play.PlayerMoveS2CPacket;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.HitResult;
import net.minecraft.world.WorldSettings;
import pool.party.feral.event.ClientRotationEvent;
import pool.party.feral.event.PreMotionEvent;
import pool.party.feral.event.PrePlayerInputEvent;
import pool.party.feral.event.PreUpdateEvent;
import pool.party.feral.event.ReceivePacketEvent;
import pool.party.feral.event.SendPacketEvent;
import pool.party.feral.helper.RotationHelper;
import pool.party.feral.mixin.impl.accessor.IAccessorEntityLivingBase;
import pool.party.feral.mixin.interfaces.IMixinItemRenderer;
import pool.party.feral.module.Module;
import pool.party.feral.module.ModuleManager;
import pool.party.feral.module.impl.movement.Stasis;
import pool.party.feral.module.setting.impl.ButtonSetting;
import pool.party.feral.module.setting.impl.DescriptionSetting;
import pool.party.feral.module.setting.impl.GroupSetting;
import pool.party.feral.module.setting.impl.SliderSetting;
import pool.party.feral.platform.ornithe.ForgeEvents;
import pool.party.feral.platform.ornithe.ForgeEvents.EventPriority;
import pool.party.feral.platform.ornithe.ForgeEvents.RenderWorldLastEvent;
import pool.party.feral.platform.ornithe.ForgeEvents.SubscribeEvent;
import pool.party.feral.platform.ornithe.ForgeEvents.TickEvent;
import pool.party.feral.utility.BlockUtils;
import pool.party.feral.utility.RenderUtils;
import pool.party.feral.utility.RotationUtils;
import pool.party.feral.utility.SimulatedPlayer;
import pool.party.feral.utility.Utils;
import pool.party.feral.utility.scaffold.ScaffoldSupport.MoveUtils;

public class ScaffoldAdjust extends Module {
    private static final int ROTATION_MODE_LINEAR = 0;
    private static final int ROTATION_MODE_DISTRIBUTED = 1;
    private static final int ROTATION_MODE_STEP = 2;
    private static final int ROTATION_MODE_ORGANIC = 3;
    private static final int ROTATION_MODE_INSTANT = 4;
    private static final String[] MODES = new String[] {"Normal", "Hypixel"};
    private static final String[] TELLY_MODES = new String[] {"Standard", "Legit Telly"};
    private static final String[] NO_ASCEND_MODES = new String[] {"Flat", "Buffer"};
    private static final String[] ROTATION_MODES = new String[] {"Linear", "Distributed", "Step", "Organic", "Instant"};
    private static final String[] TOWER_MOVEMENTS = new String[] {"Normal", "Stop", "Center"};
    private static final float[] BACK_WEIGHTS = new float[] {0.17F, 0.66F, 0.17F};
    private static final float[] TELLY_BACK_WEIGHTS = new float[] {0.28F, 0.72F};
    private static final float[] TELLY_DIAGONAL_BACK_WEIGHTS = new float[] {0.55F, 0.45F};
    private static final RotModel TELLY_APPROACH_TURN = new LinearAngle(72.0);
    private static final RotModel TELLY_SWEEP_TURN = new LinearAngle(24.0);
    private static final float[] FORWARD_WEIGHTS = new float[] {0.4F, 0.6F};
    private static final int JUMP_TELLY_APPROACH_TICKS = 5;
    private static final int JUMP_TELLY_PLACE_TICKS = 4;
    private static final int JUMP_TELLY_LOOKAHEAD_TICKS = 8;
    private static final double TELLY_TOUCHDOWN = 2.9;
    private static final Random RANDOM = new Random();
    // Adjust: ServiceUtil.movementAdjustment, a random double rolled once per session
    private static final double MOVEMENT_ADJUSTMENT = RANDOM.nextDouble();
    private static final int ROTATION_WINDOW = Math.abs(RANDOM.nextInt()) % 3 + 20;

    private enum Stage {
        NONE,
        GROUND,
        FORWARD,
        BACK,
        RETURN
    }

    // ---------------------------------------------------------------- settings
    private final SliderSetting mode;
    private final ButtonSetting jumpTelly;
    private final SliderSetting tellyMode;
    private final ButtonSetting rotationsEnabled;
    private final SliderSetting rotationMode;
    private final SliderSetting maxAngle;
    private final SliderSetting stepAngle;
    private final SliderSetting driftIntensity;
    private final SliderSetting jitterIntensity;
    private final ButtonSetting snap;
    private final ButtonSetting stableYaw;
    private final ButtonSetting raycast;
    private final ButtonSetting clientsideSwing;
    private final ButtonSetting spoofItem;
    private final ButtonSetting changeSlot;
    private final SliderSetting extend;
    private final ButtonSetting centerMovement;
    private final ButtonSetting autoStasis;
    private final ButtonSetting safeWalkEnabled;
    private final ButtonSetting safeWalkSneak;
    private final SliderSetting unSneakDelay;
    private final SliderSetting earlySneak;
    private final ButtonSetting allowSprint;
    private final ButtonSetting noAscendEnabled;
    private final SliderSetting noAscendMode;
    private final ButtonSetting autoJump;
    private final ButtonSetting ascendOnJump;
    private final ButtonSetting towerEnabled;
    private final SliderSetting towerMovement;
    private final ButtonSetting blockCount;
    private final ButtonSetting blockPlacements;

    // ---------------------------------------------------------------- state (ScaffoldModule)
    private Target placement;
    private Target lastPlacement;
    private Target renderedPlacement;
    private Target predicted;
    private float targetYaw;
    private float targetPitch;
    private float rotationJitter;
    private int ticksSincePlace = 100;
    private int validSlotTicks;
    private int baseY;
    private boolean placeReady;
    private boolean hasAngles;
    private boolean firstTurn;
    private boolean noAscendActive;
    private boolean keepBaseY;
    private boolean fastForward;
    private boolean towerKeyOnGround;
    private Float yawOffset;
    private float geometryYaw;
    private int originalSlot = -1;
    private int swappedSlot = -1;
    // rotation that gets sent this tick (null = none requested)
    private float[] nextRotation;
    private boolean requested;
    private boolean returning;
    private RotModel lastModel;
    // movement counters (Adjust keeps them on the player)
    private int offGroundTicks;
    private int onGroundTicks;
    private boolean lastMoveHadPosition;
    // Hypixel mode
    private Stage stage = Stage.NONE;
    private BlockPos lastGroundSupport;
    private int stageTicks;
    private int forwardTicks;
    private float lastForwardYaw;
    private boolean towering;
    // Normal mode tower
    private boolean placedUp;
    // Jump Telly
    private boolean jumpTellyApproach;
    private LocalClientPlayerEntity jumpTellyPlayer;
    private int jumpTellyFeetY;
    private boolean jumpTellyPlaced;
    private int jumpTellyLandingTicks;
    private Sweep sweep;
    private TellyAim tellyAim;
    // PlacementTracker
    private final List<Record> records = new ArrayList<>();
    private Vec3d pendingPos;
    private long pendingUntil;
    private int rejectTicks; // Adjust: ServerTracker.ticks
    // SafeWalkHelper
    private int unsneakTicks;
    private boolean sneaking;
    public static boolean safeWalkRequest;

    public ScaffoldAdjust() {
        super("Scaffold (Adjust)", Module.category.player);
        this.registerSetting(new DescriptionSetting("Adjust's scaffold"));
        this.registerSetting(this.mode = new SliderSetting("Mode", 1, MODES));
        this.registerSetting(this.jumpTelly = new ButtonSetting("Jump Telly", false, "Telly on jump"));
        this.registerSetting(this.tellyMode = new SliderSetting("Telly mode", 0, TELLY_MODES));
        GroupSetting rotations = new GroupSetting("Rotations");
        this.registerSetting(rotations);
        this.registerSetting(this.rotationsEnabled = new ButtonSetting(rotations, "Enabled", true));
        // Adjust: RotationSetting (Normal mode only, Hypixel uses its own rotations)
        this.registerSetting(this.rotationMode = new SliderSetting(rotations, "Rotation mode", 2, ROTATION_MODES));
        this.registerSetting(this.maxAngle = new SliderSetting(rotations, "Max angle", "°", 60.0, 10.0, 180.0, 1.0));
        this.registerSetting(this.stepAngle = new SliderSetting(rotations, "Step angle", "°", 25.0, 5.0, 180.0, 1.0));
        this.registerSetting(this.driftIntensity = new SliderSetting(rotations, "Drift intensity", 1.2, 0.5, 2.0, 0.1));
        this.registerSetting(
                this.jitterIntensity = new SliderSetting(rotations, "Jitter intensity", 0.12, 0.0, 0.3, 0.01));
        this.registerSetting(this.snap = new ButtonSetting(rotations, "Snap", false));
        this.registerSetting(this.stableYaw = new ButtonSetting(rotations, "Stable yaw", true));
        this.registerSetting(this.raycast = new ButtonSetting(rotations, "Raycast", true));
        GroupSetting addons = new GroupSetting("Addons");
        this.registerSetting(addons);
        this.registerSetting(this.clientsideSwing = new ButtonSetting(addons, "Clientside swing", true));
        this.registerSetting(this.spoofItem = new ButtonSetting(addons, "Spoof item", false));
        this.registerSetting(this.changeSlot = new ButtonSetting(addons, "Change slot", true));
        this.registerSetting(this.extend = new SliderSetting(addons, "Extend", 0.0, 0.0, 3.0, 1.0));
        this.registerSetting(this.centerMovement = new ButtonSetting(addons, "Center movement", true));
        this.registerSetting(this.autoStasis = new ButtonSetting(addons, "Auto stasis", false));
        this.registerSetting(this.allowSprint = new ButtonSetting(addons, "Allow sprint", true));
        GroupSetting safeWalk = new GroupSetting("Safe walk");
        this.registerSetting(safeWalk);
        this.registerSetting(this.safeWalkEnabled = new ButtonSetting(safeWalk, "Enabled", false));
        this.registerSetting(this.safeWalkSneak = new ButtonSetting(safeWalk, "Sneak", false));
        this.registerSetting(
                this.unSneakDelay = new SliderSetting(safeWalk, "Un-sneak delay", " ticks", 0.0, 0.0, 5.0, 1.0));
        this.registerSetting(
                this.earlySneak = new SliderSetting(safeWalk, "Early sneak", " ticks", 0.0, 0.0, 5.0, 1.0));
        GroupSetting noAscend = new GroupSetting("No ascend");
        this.registerSetting(noAscend);
        this.registerSetting(this.noAscendEnabled = new ButtonSetting(noAscend, "Enabled", false));
        this.registerSetting(this.noAscendMode = new SliderSetting(noAscend, "Mode", 0, NO_ASCEND_MODES));
        this.registerSetting(this.autoJump = new ButtonSetting(noAscend, "Auto jump", true));
        this.registerSetting(this.ascendOnJump = new ButtonSetting(noAscend, "Ascend on jump", true));
        GroupSetting tower = new GroupSetting("Tower");
        this.registerSetting(tower);
        this.registerSetting(this.towerEnabled = new ButtonSetting(tower, "Enabled", false));
        this.registerSetting(this.towerMovement = new SliderSetting(tower, "Movement", 0, TOWER_MOVEMENTS));
        GroupSetting render = new GroupSetting("Render");
        this.registerSetting(render);
        this.registerSetting(this.blockCount = new ButtonSetting(render, "Block count", true));
        this.registerSetting(this.blockPlacements = new ButtonSetting(render, "Block placements", false));
    }

    @Override
    public String getInfo() {
        return MODES[(int) this.mode.getInput()];
    }

    @Override
    public void guiUpdate() {
        int rotationMode = (int) this.rotationMode.getInput();
        this.rotationMode.setVisible(!this.isHypixel(), this);
        // Linear, Step and Organic use max angle; Distributed and Instant don't
        this.maxAngle.setVisible(
                !this.isHypixel() && (rotationMode == 0 || rotationMode == 2 || rotationMode == 3), this);
        this.stepAngle.setVisible(!this.isHypixel() && rotationMode == 2, this);
        this.driftIntensity.setVisible(!this.isHypixel() && rotationMode == 3, this);
        this.jitterIntensity.setVisible(!this.isHypixel() && rotationMode == 3, this);
        this.extend.setVisible(!this.isHypixel(), this);
        this.jumpTelly.setVisible(this.isHypixel(), this);
        this.tellyMode.setVisible(this.isHypixel() && this.jumpTelly.isToggled(), this);
        this.ascendOnJump.setVisible(!this.isHypixel() || this.jumpTelly.isToggled(), this);
        this.towerMovement.setVisible(!this.isHypixel(), this);
        this.unSneakDelay.setVisible(this.safeWalkSneak.isToggled(), this);
        this.earlySneak.setVisible(this.safeWalkSneak.isToggled(), this);
    }

    private boolean isHypixel() {
        return this.mode.getInput() == 1.0;
    }

    // ================================================================ enable / disable

    @Override
    public void onEnable() {
        this.resetState();
        if (mc.player != null) {
            this.targetYaw = this.getMovementDirection(mc.player.yaw) - (RANDOM.nextFloat() - 0.5F + 180.0F);
            this.targetPitch = RotationUtils.serverRotations[1];
            this.baseY = (int) mc.player.y;
        } else {
            this.baseY = Integer.MAX_VALUE;
        }
    }

    @Override
    public void onDisable() {
        Stasis stasis = (Stasis) ModuleManager.getModule(Stasis.class);
        if (stasis != null && stasis.isEnabled() && stasis.isAuto()) {
            stasis.disable();
        }
        this.resetState();
        this.resetHypixel();
        this.placedUp = false;
        if (this.sneaking) {
            KeyBinding.set(mc.options.sneakKey.getKeyCode(), Utils.isBindDown(mc.options.sneakKey));
        }
        this.sneaking = false;
        this.unsneakTicks = 0;
        safeWalkRequest = false;
        RotationHelper.get().forceMovementFix = false;
        if (mc.player != null && this.originalSlot >= 0 && mc.player.inventory.selectedSlot == this.swappedSlot) {
            mc.player.inventory.selectedSlot = this.originalSlot;
        }
        this.originalSlot = -1;
        this.swappedSlot = -1;
    }

    private void resetState() {
        this.jumpTellyApproach = false;
        this.jumpTellyPlayer = null;
        this.jumpTellyPlaced = false;
        this.sweep = null;
        this.tellyAim = null;
        this.placeReady = false;
        this.ticksSincePlace = 100;
        this.placement = null;
        this.lastPlacement = null;
        this.renderedPlacement = null;
        this.predicted = null;
        this.hasAngles = false;
        this.firstTurn = false;
        this.rotationJitter = 0.0F;
        this.validSlotTicks = 0;
        this.noAscendActive = false;
        this.keepBaseY = false;
        this.fastForward = false;
        this.towerKeyOnGround = false;
        this.yawOffset = null;
        this.nextRotation = null;
        this.requested = false;
        this.returning = false;
        this.records.clear();
        this.pendingPos = null;
        this.rejectTicks = 0;
    }

    private void resetHypixel() {
        this.stage = Stage.NONE;
        this.stageTicks = 0;
        this.forwardTicks = 0;
        this.lastGroundSupport = null;
        this.towering = false;
    }

    // ================================================================ main tick

    @SubscribeEvent(priority = EventPriority.HIGH)
    public void onPreUpdate(PreUpdateEvent e) {
        if (!Utils.nullCheck()) {
            return;
        }
        LocalClientPlayerEntity player = mc.player;
        if (player.onGround) {
            this.onGroundTicks++;
            this.offGroundTicks = 0;
        } else {
            this.offGroundTicks++;
            this.onGroundTicks = 0;
        }
        if (mc.interactionManager.getGameMode() == WorldSettings.GameMode.ADVENTURE
                || mc.interactionManager.getGameMode() == WorldSettings.GameMode.SPECTATOR) {
            this.disable();
            return;
        }
        this.requested = false;
        this.nextRotation = null;
        boolean continuingTelly = this.jumpTellyApproach
                || this.jumpTellyPlayer == player && player.onGround && player.y >= this.jumpTellyFeetY;
        this.jumpTellyApproach = false;
        boolean tellyFlight = this.isJumpTellyFlight();
        boolean legitTelly = this.isLegitTelly();
        if (!tellyFlight) {
            LocalClientPlayerEntity previousTellyPlayer = this.jumpTellyPlayer;
            boolean correct = previousTellyPlayer == player && this.needsTellyCorrection(player);
            this.jumpTellyPlayer = null;
            this.jumpTellyPlaced = false;
            this.jumpTellyApproach = this.approachesJumpTellyEdge(player, continuingTelly);
            if (!this.jumpTellyApproach || !legitTelly) {
                this.tellyAim = null;
            } else if (this.tellyAim == null || previousTellyPlayer != null) {
                this.tellyAim = new TellyAim(this.targetPitch, correct);
            }
        } else if (this.voidRescueActive()) {
            this.jumpTellyPlayer = null;
            this.tellyAim = null;
            return;
        } else if (!legitTelly) {
            this.tellyAim = null;
        } else if (this.tellyAim != null) {
            this.tellyAim.airborneFootprint = player.getShape();
        }
        if (tellyFlight || this.jumpTellyApproach) {
            this.towering = false;
            this.towerKeyOnGround = false;
        } else {
            this.tickTower();
        }
        this.onTick();
        this.finishRotation();
        this.onPlaceStage();
    }

    private boolean needsTellyCorrection(LocalClientPlayerEntity player) {
        if (this.tellyAim == null || this.tellyAim.airborneFootprint == null || !player.onGround) {
            return false;
        }
        if (player.y == this.jumpTellyFeetY) {
            return true;
        }
        if (player.y != this.jumpTellyFeetY + 1) {
            return false;
        }
        // Only a narrow contact at touchdown counts. Forward motion afterward can leave the step normally.
        Box footprint = this.tellyAim.airborneFootprint;
        double overlap = 0.0;
        for (BlockPos block : this.tellyAim.raisedBlocks) {
            if (hasCollision(block)) {
                overlap = Math.max(overlap, landingOverlap(footprint, block));
            }
        }
        return overlap > 0.0 && overlap < 0.05;
    }

    private static double landingOverlap(Box footprint, BlockPos step) {
        double overlapX = Math.min(footprint.maxX, step.getX() + 1.0) - Math.max(footprint.minX, step.getX());
        double overlapZ = Math.min(footprint.maxZ, step.getZ() + 1.0) - Math.max(footprint.minZ, step.getZ());
        return Math.min(overlapX, overlapZ);
    }

    private boolean isJumpTellyAvailable() {
        return this.autoJump.isToggled() && this.ascendOnJump.isToggled() && this.canControlBridge();
    }

    private boolean canControlBridge() {
        return this.isEnabled()
                && this.isHypixel()
                && this.jumpTelly.isToggled()
                && this.rotationsEnabled.isToggled()
                && Utils.nullCheck()
                && mc.focused
                && mc.screen == null
                && Freecam.freeEntity == null
                && mc.player.vehicle == null
                && !mc.player.abilities.flying
                && !mc.player.isInWater()
                && !mc.player.isInLava();
    }

    private boolean isLegitTelly() {
        return this.isHypixel() && this.jumpTelly.isToggled() && this.tellyMode.getInput() == 1.0;
    }

    private boolean approachesJumpTellyEdge(LocalClientPlayerEntity player, boolean continuing) {
        if (!player.onGround
                || !mc.options.jumpKey.isPressed()
                || !this.isMoving()
                || !this.isJumpTellyAvailable()
                || this.rejectTicks >= 1
                || !this.canPlaceNow()
                || player.hasStatusEffect(StatusEffect.SPEED)
                || player.hasStatusEffect(StatusEffect.JUMP_BOOST)
                || this.voidRescueActive()) {
            return false;
        }
        double feetY = player.getShape().minY;
        int level = (int) Math.round(feetY);
        if (level >= 255
                || Math.abs(feetY - level) > 1.0E-6
                || isColliding(player.getShape().moved(0.0, 1.0, 0.0))) {
            return false;
        }
        if (!this.isUsableBlock(player.getDisplayItemInHand())
                && (!this.changeSlot.isToggled() || this.getBlockCount() == 0)) {
            return false;
        }
        // Walk the intended route without jumping to see if Scaffold has a gap to extend across.
        SimulatedPlayer sim = SimulatedPlayer.forWalkingPreview(tellyMovementKeys());
        int lookahead = continuing ? JUMP_TELLY_LOOKAHEAD_TICKS : JUMP_TELLY_APPROACH_TICKS;
        for (int tick = 0; tick < lookahead; tick++) {
            sim.tick();
        }
        Box next = sim.getEntityBoundingBox();
        Vec3d pos = sim.getPos();
        if (next.minY > level + 1.0E-6 || !canReplace(new BlockPos(pos.x, level - 1, pos.z))) {
            return false;
        }
        // Keep a chain armed when the intended path leaves the deck even if slowed feet still overlap it.
        if (continuing) {
            return true;
        }
        // Check the final horizontal footprint, since onGround is resolved before that movement.
        Box support = new Box(next.minX, level - 1.0E-6, next.minZ, next.maxX, level, next.maxZ);
        return !isColliding(support);
    }

    private boolean hasManualJumpInput() {
        // The bind arms the landing step, but the normal auto-jump still decides when to jump.
        return mc.options.jumpKey.isPressed() && !this.isJumpTellyActive();
    }

    boolean isJumpTellyFlight() {
        return this.jumpTellyPlayer != null
                && this.jumpTellyPlayer == mc.player
                && !mc.player.onGround
                && mc.player.getShape().minY > this.jumpTellyFeetY
                && this.isJumpTellyAvailable();
    }

    public boolean isJumpTellyActive() {
        return this.isJumpTellyFlight()
                || this.jumpTellyApproach
                        && mc.options.jumpKey.isPressed()
                        && this.isJumpTellyAvailable()
                        && mc.player.onGround;
    }

    private boolean voidRescueActive() {
        Clutch clutch = (Clutch) ModuleManager.getModule(Clutch.class);
        return clutch != null && clutch.ownsVoidRescue();
    }

    // Adjust: ScaffoldModule.onTick (PreClientTickEvent)
    private void onTick() {
        LocalClientPlayerEntity player = mc.player;
        this.placement = null;
        this.removeExpired();
        this.noAscendActive = this.isNoAscendActive(true);
        // Pick a stack before takeoff so the five placements can share it.
        boolean sweptSlot = this.tellyAim != null
                && this.canPlaceNow()
                && this.selectBlock(
                        true,
                        !player.abilities.creativeMode
                                        && this.tellyAim.foundation == null
                                        && this.isStraightTellyInput()
                                ? 5
                                : 1);
        Integer ground = this.predict();
        boolean hasBlock = sweptSlot || this.selectBlock(ground != null && ground < 5);
        if (hasBlock) {
            this.validSlotTicks++;
            // Adjust waits one extra tick after switching on Hypixel
            this.placeReady = this.validSlotTicks >= 2;
        } else {
            this.validSlotTicks = 0;
            this.placeReady = false;
        }
        if (this.placeReady) {
            this.hasAngles = true;
            this.updateSafeWalk(ground);
            if (ground == null) {
                this.ticksSincePlace++;
            }
            if (this.canPlaceNow()) {
                if (this.safeWalkEnabled.isToggled() && this.safeWalkSneak.isToggled()) {
                    BlockPos below = new BlockPos(player.x, player.y - 1.0, player.z);
                    if (mc.world.getBlockState(below).getBlock().canBeReplaced(mc.world, below)) {
                        this.startSneak();
                    }
                }
                if (ground != null
                        && ground <= this.getExtend()
                        && !(this.jumpTellyApproach && this.isStraightSprintTelly())) {
                    this.placement = this.predicted;
                    if (this.placement != null) {
                        this.renderedPlacement = this.placement;
                    }
                }
            }
        } else {
            this.updateSafeWalk(null);
        }

        boolean rotatedThisTick = false;
        if (this.isRotationWindowActive()
                && this.rotationsEnabled.isToggled()
                && !(this.isLegitTelly() && player.hasItemInUse())) {
            boolean tellyTarget = this.sweep != null || this.jumpTellyLandingTicks > 0 && this.placement != null;
            boolean needsBackTurn = tellyTarget && (this.tellyAim != null || !this.isJumpTellyStep(this.placement));
            boolean lookForward = this.shouldLookForward(needsBackTurn);
            boolean airborne = player.onGround || this.willLandOnBlock(player.velocityY) || lookForward;
            if (player.onGround) {
                this.firstTurn = true;
            }
            boolean forward = this.shouldRotateForward(!airborne);
            if (this.sweep != null && (!this.sweep.ready || this.placement != null)) {
                Target aim = this.sweep.target;
                // Ready and queued rays both already include the sweep's turn limit.
                this.rotateTo(Instant.INSTANCE, aim.yaw, aim.pitch);
                if (!this.sweep.ready) {
                    this.targetYaw = this.nextRotation[0];
                    this.targetPitch = this.nextRotation[1];
                }
                rotatedThisTick = true;
            } else if (forward && airborne && !tellyTarget) {
                this.rotateTowardsMovement(this.getForwardRotationModel());
                if (this.tellyAim != null && this.isJumpTellyFlight() && !this.canTurnAwayFromTelly()) {
                    this.rotateTo(Instant.INSTANCE, this.serverYaw(), this.serverPitch());
                    this.startBackTurn();
                    this.fastForward = false;
                    rotatedThisTick = true;
                } else {
                    this.fastForward = true;
                }
            } else {
                if (!forward) {
                    this.fastForward = false;
                }
                boolean snapGuard = this.snap.isToggled() && !this.isHypixel();
                if (!snapGuard || this.placement != null) {
                    this.rotateToPlacement(snapGuard);
                    rotatedThisTick = true;
                }
            }
        }
        // Adjust: mode.onPostRotation()
        if (this.isHypixel()) {
            this.stageTicks++;
            if (this.stage != Stage.BACK && this.stage != Stage.NONE) {
                this.forwardTicks++;
            }
        }
        if (this.placeReady && !rotatedThisTick) {
            this.placement = this.recompute(this.placement, null);
        }
    }

    // Adjust: ScaffoldModule.onPreUpdate (IngameActionEvent): place with the rotation that gets sent this tick
    private void onPlaceStage() {
        Target current = this.placement;
        if (current != null) {
            float[] rot =
                    this.nextRotation != null ? this.nextRotation : new float[] {this.serverYaw(), this.serverPitch()};
            Target hit = this.traceTarget(mc.player.getEyePosition(1.0F), rot[0], rot[1]);
            if (current.sameFace(hit)) {
                this.placement = hit;
            } else if (this.useRaycast()) {
                this.placement = null;
            }
        }
        if (this.placeReady && this.placement != null && this.canPlaceNow()) {
            this.renderedPlacement = this.placement;
            this.handlePlacement(this.placement);
        }
    }

    private void handlePlacement(Target target) {
        LocalClientPlayerEntity player = mc.player;
        ItemStack held = player.getDisplayItemInHand();
        if (held == null || !(held.getItem() instanceof BlockItem)) {
            return;
        }
        if (!BlockUtils.canPlaceBlockOnSide(held, target.pos, target.facing)) {
            return;
        }
        BlockItem item = (BlockItem) held.getItem();
        BlockPos placedPos = target.placedPos;
        boolean swept = this.sweep != null && this.sweep.ready;
        boolean highTop = swept && placedPos.getY() > this.jumpTellyFeetY;
        boolean raised;
        if (swept && !highTop) {
            TellyPlacement.Landing landing =
                    this.predictTellySweep(this.newJumpTellySim(target.yaw, target.pitch, placedPos), target, item);
            if (landing == null) {
                return;
            }
            raised = landing.landsOver(placedPos);
        } else {
            raised = this.isJumpTellyStep(target);
            if (raised && !this.willLandOnJumpTellyBlock(target, item)) {
                return;
            }
        }
        boolean placed =
                mc.interactionManager.useBlock(player, mc.world, held, target.pos, target.facing, target.facePos);
        if (placed) {
            if ((raised || this.tellyAim != null) && hasCollision(placedPos)) {
                this.jumpTellyPlaced |= raised;
                if (highTop) {
                    this.tellyAim.capPlaced = true;
                } else if (this.tellyAim != null && (swept || raised)) {
                    this.tellyAim.raisedBlocks.add(placedPos);
                } else if (this.tellyAim != null
                        && placedPos.getY() == this.jumpTellyFeetY - 1
                        && this.isJumpTellyFlight()) {
                    this.tellyAim.foundation = placedPos;
                }
            }
            if (this.clientsideSwing.isToggled()) {
                player.swingArm();
            } else {
                mc.getNetworkHandler().sendPacket(new ArmSwingC2SPacket());
            }
        }
        if (!swept || placed) {
            if (!highTop) {
                this.lastPlacement = target;
            }
            if (!this.isHypixel() && this.canTowerNow() && target.facing == Direction.UP) {
                this.placedUp = true;
            }
            this.trackPlacement(target);
        }
    }

    // ================================================================ rotation handling

    private float serverYaw() {
        return RotationUtils.serverRotations[0];
    }

    private float serverPitch() {
        return RotationUtils.serverRotations[1];
    }

    private boolean isRotationWindowActive() {
        return this.hasAngles && ROTATION_WINDOW > this.ticksSincePlace;
    }

    private void rotateTo(RotModel model, float yaw, float pitch) {
        float[] from = new float[] {this.serverYaw(), this.serverPitch()};
        this.nextRotation = applyModel(model, from, new float[] {yaw, pitch});
        this.requested = true;
        this.lastModel = model;
    }

    // sends the rotation; when nothing was requested, turns back to the camera like Adjust's RotationHandler
    private void finishRotation() {
        RotationHelper helper = RotationHelper.get();
        if (this.requested && this.nextRotation != null) {
            this.returning = true;
        } else if (this.returning) {
            float[] from = new float[] {this.serverYaw(), this.serverPitch()};
            float[] camera = new float[] {mc.player.yaw, mc.player.pitch};
            RotModel model = this.lastModel != null ? this.lastModel : new Linear(43.0);
            float[] next = applyModel(model, from, camera);
            if (Math.abs(MathHelper.wrapDegrees(next[0] - camera[0])) < 1.0F && Math.abs(next[1] - camera[1]) < 1.0F) {
                this.returning = false;
                return;
            }
            this.nextRotation = next;
        }
        if (this.nextRotation != null) {
            this.nextRotation[1] = RotationUtils.clampPitch(this.nextRotation[1]);
            helper.setRotations(this.nextRotation[0], this.nextRotation[1]);
            helper.forceMovementFix = true;
        }
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public void onClientRotation(ClientRotationEvent e) {
        if (this.nextRotation != null
                && Utils.nullCheck()
                && !(this.jumpTellyPlayer == mc.player && this.voidRescueActive())) {
            e.claimExactRotations(this.nextRotation[0], this.nextRotation[1], false);
        }
    }

    private static float wrap(float f) {
        return MathHelper.wrapDegrees(f);
    }

    private static float[] applyModel(RotModel model, float[] from, float[] to) {
        float[] stepped = model.apply(from, to);
        float sensitivity = mc.options.mouseSensitivity * 0.6F + 0.2F;
        double gcd = (double) sensitivity * sensitivity * sensitivity * 8.0 * 0.15F;
        float yaw = (float) (Math.round((stepped[0] - from[0]) / gcd) * gcd + from[0]);
        float pitch = (float) (Math.round((stepped[1] - from[1]) / gcd) * gcd + from[1]);
        return new float[] {yaw, MathHelper.clamp(pitch, -90.0F, 90.0F)};
    }

    private boolean useFastRotations() {
        return this.fastForward || this.isHypixel();
    }

    private RotModel getRotationModel(
            boolean instant, boolean first, boolean dryRun, float playerYaw, float targetYaw, float jitter) {
        if (!dryRun) {
            RotModel modeModel = this.getPlaceRotationModel();
            if (modeModel != null) {
                return modeModel;
            }
        }
        RotModel model;
        if (this.useFastRotations()) {
            float limit = first ? 73.0F : 43.0F;
            if (!first && Math.abs(wrap(playerYaw - targetYaw)) >= 1.0F) {
                limit -= jitter;
            }
            float sub =
                    dryRun ? (float) MOVEMENT_ADJUSTMENT + 1.0F : randomFloat(0.1F, (float) MOVEMENT_ADJUSTMENT + 1.0F);
            model = new Linear(limit - sub);
        } else {
            model = this.createSettingModel();
        }
        return instant ? Instant.INSTANCE : model;
    }

    private static float updateJitter(boolean dryRun, float playerYaw, float targetYaw, float jitter) {
        if (Math.abs(wrap(playerYaw - targetYaw)) < 1.0F) {
            return 0.0F;
        }
        if (jitter < 10.0F) {
            return jitter + (dryRun ? 4.0F : randomFloat(3.0F, 4.0F));
        }
        return jitter;
    }

    // Adjust: ScaffoldModule.k()
    private void rotateToPlacement(boolean instant) {
        RotModel model = this.getRotationModel(
                instant, this.firstTurn, false, this.serverYaw(), this.targetYaw, this.rotationJitter);
        final float[] current = new float[] {this.serverYaw(), this.serverPitch()};
        if (this.useFastRotations()) {
            if (this.firstTurn) {
                this.fastForward = false;
                this.rotationJitter = 0.0F;
                this.firstTurn = false;
            } else {
                this.rotationJitter = updateJitter(false, this.serverYaw(), this.targetYaw, this.rotationJitter);
            }
        } else {
            this.firstTurn = true;
        }
        Target planned = this.placement;
        this.placement = this.recompute(planned, rot -> applyModel(model, current, rot));
        if (this.placement == null
                && planned != null
                && this.tellyAim != null
                && this.jumpTellyLandingTicks > 0
                && this.jumpTellyLandingTicks <= (this.isJumpTellyStep(planned) ? 1 : 2)) {
            // A face can become reachable one tick before the block is needed. Finish the turn
            // only if the new ray hits the planned cell; the landing check still controls the click.
            this.placement = this.recompute(planned, rot -> applyModel(Instant.INSTANCE, current, rot));
        }
        if (this.placement == null) {
            this.rotateTo(model, this.targetYaw, this.targetPitch);
            return;
        }
        if (this.useRaycast()) {
            if (this.paceFlatPlacement(current)) {
                return;
            }
            if (this.tellyAim != null && this.isJumpTellyFlight()) {
                this.placement = this.varyTellyPlacement(this.placement, current);
            }
            this.targetYaw = this.placement.yaw;
            this.targetPitch = this.placement.pitch;
            this.rotateTo(Instant.INSTANCE, this.targetYaw, this.targetPitch);
        } else {
            this.rotateTo(model, this.targetYaw, this.targetPitch);
        }
    }

    private Target varyTellyPlacement(Target target, float[] current) {
        if (this.tellyAim.correcting) {
            return target;
        }
        Vec3d eyes = mc.player.getEyePosition(1.0F);
        boolean step = this.isJumpTellyStep(target);
        ItemStack held = mc.player.getDisplayItemInHand();
        Input originalInput = this.jumpTellyMovement(target.yaw, target.placedPos);
        Set<BlockPos> targets = Collections.singleton(target.placedPos);
        for (float scale = 1.0F; scale >= 0.25F; scale *= 0.5F) {
            float[] wanted = {
                target.yaw + this.tellyAim.placementYaw * scale, target.pitch + this.tellyAim.placementPitch * scale
            };
            Target varied = this.raycastPlacement(eyes, applyModel(Instant.INSTANCE, current, wanted), targets, null);
            if (!target.sameFace(varied)) {
                continue;
            }
            Input variedInput = this.jumpTellyMovement(varied.yaw, target.placedPos);
            if (variedInput.movementForward != originalInput.movementForward
                    || variedInput.movementSideways != originalInput.movementSideways) {
                continue;
            }
            if (!step
                    || held != null
                            && held.getItem() instanceof BlockItem
                            && this.willLandOnJumpTellyBlock(varied, (BlockItem) held.getItem())) {
                return varied;
            }
        }
        return target;
    }

    private int simulateRotationTicks(float[] target) {
        boolean first = mc.player.onGround || this.firstTurn;
        float jitter = this.rotationJitter;
        float[] current = new float[] {this.serverYaw(), this.serverPitch()};
        for (int ticks = 0; ticks < 4; ticks++) {
            RotModel model = this.getRotationModel(false, first, true, current[0], target[0], jitter);
            jitter = first ? 0.0F : updateJitter(true, current[0], target[0], jitter);
            first = false;
            float[] desired = applyModel(Instant.INSTANCE, current, target);
            float[] next = applyModel(model, current, target);
            if (Math.abs(wrap(next[0] - desired[0])) < 1.0E-3F && Math.abs(next[1] - desired[1]) < 1.0E-3F) {
                return ticks;
            }
            current = next;
        }
        return 4;
    }

    private void rotateTowardsMovement(RotModel model) {
        float yaw = mc.player.yaw;
        float pitch = this.targetPitch;
        if (this.tellyAim != null) {
            yaw = this.getMovementDirection(yaw) + this.tellyAim.forwardYaw;
            pitch = this.tellyAim.forwardPitch;
        } else {
            if (mc.options.backKey.isPressed()) {
                yaw += 180.0F;
            } else if (!mc.options.forwardKey.isPressed()) {
                if (mc.options.leftKey.isPressed()) {
                    yaw -= 90.0F;
                }
                if (mc.options.rightKey.isPressed()) {
                    yaw += 90.0F;
                }
            }
            yaw += (RANDOM.nextFloat() * 2.0F - 1.0F) * 0.3F;
            pitch += (RANDOM.nextFloat() - 0.5F) * 0.03F;
        }
        this.lastForwardYaw = yaw;
        this.rotateTo(model, yaw, pitch);
    }

    // ================================================================ checks

    private boolean canPlaceNow() {
        LocalClientPlayerEntity player = mc.player;
        return !this.hasPending()
                && !player.hasItemInUse()
                && player.vehicle == null
                && !mc.options.attackKey.isPressed();
    }

    private boolean canTurnAwayFromTelly() {
        if (this.stage != Stage.RETURN) {
            return true;
        }
        TellyPlacement.Landing landing = TellyPlacement.predict(
                this.newJumpTellySim(this.nextRotation[0], this.nextRotation[1], this.lastPlacedPos()),
                this.jumpTellyFeetY + 1,
                JUMP_TELLY_PLACE_TICKS);
        return landing != null && landing.supported;
    }

    private boolean willLandOnBlock(double dy) {
        LocalClientPlayerEntity player = mc.player;
        if (player.velocityY >= 0.0 || player.onGround) {
            return false;
        }
        int level = this.noAscendActive ? this.baseY : (int) player.y;
        if (level <= player.y + dy) {
            return false;
        }
        return isColliding(player.getShape().expanded(0.0, dy, 0.0));
    }

    private boolean isSprintKeyDown() {
        if (mc.options.sprintKey.isPressed()) {
            return true;
        }
        Module sprint = ModuleManager.getModule(pool.party.feral.module.impl.movement.Sprint.class);
        return sprint != null && sprint.isEnabled();
    }

    private boolean shouldRotateForward(boolean checkSneak) {
        if (!this.allowForwardTurn() || !this.allowSprint.isToggled()) {
            return false;
        }
        LocalClientPlayerEntity player = mc.player;
        if (checkSneak && player.input != null && player.input.sneaking) {
            return false;
        }
        if (isColliding(player.getShape().moved(0.0, 1.0, 0.0))) {
            return false;
        }
        if (!this.hasManualJumpInput() && (!this.isNoAscendActive(false) || !this.autoJump.isToggled())) {
            return false;
        }
        if (!this.isMoving() || !this.isSprintKeyDown() || this.rejectTicks >= 1) {
            return false;
        }
        return this.noAscendEnabled.isToggled() || this.isJumpTellyActive();
    }

    private boolean allowForwardTurn() {
        if (!this.isHypixel()) {
            return true;
        }
        // Hypixel mode: no ascend on jump is forced, so holding jump never turns forward
        if (this.hasManualJumpInput()) {
            return false;
        }
        if (!this.snap.isToggled()) {
            return true;
        }
        float direction = Math.abs(this.getMovementDirection(mc.player.yaw) % 90.0F);
        return direction <= 5.0F || direction >= 85.0F;
    }

    private boolean isNoAscendActive(boolean retainAirborne) {
        if ((!this.noAscendEnabled.isToggled() && !this.isJumpTellyActive()) || this.hasPending()) {
            return false;
        }
        LocalClientPlayerEntity player = mc.player;
        if (this.isHypixel() && player.hasStatusEffect(StatusEffect.SPEED)) {
            return false;
        }
        boolean force = retainAirborne && this.noAscendActive && !player.onGround;
        if (this.hasManualJumpInput() && (this.isHypixel() || this.ascendOnJump.isToggled())) {
            return false;
        }
        if (this.towering) {
            return false;
        }
        if (this.towerEnabled.isToggled() && this.towerKeyOnGround) {
            return false;
        }
        if ((int) player.y - 1 >= 255) {
            return false;
        }
        if (!this.isMoving() && !force) {
            return false;
        }
        return !player.hasStatusEffect(StatusEffect.JUMP_BOOST);
    }

    private boolean isMoving() {
        return Utils.forwardInput() != 0.0F || Utils.strafeInput() != 0.0F;
    }

    private float getMovementDirection(float yaw) {
        return MoveUtils.moveYaw(yaw, Utils.forwardInput(), Utils.strafeInput());
    }

    private boolean useRaycast() {
        return this.raycast.isToggled() || this.isHypixel();
    }

    // ================================================================ Hypixel mode (HypixelScaffoldMode)

    // The movement input was remapped by the movement fix relative to the last sent yaw, so simulate with that yaw
    // (Adjust's player.rotationYaw is the server rotation).
    private static SimulatedPlayer newSim(Input input) {
        return newSim(input, RotationUtils.serverRotations[0], RotationUtils.serverRotations[1]);
    }

    private static SimulatedPlayer newSim(Input input, float yaw, float pitch) {
        SimulatedPlayer sim = SimulatedPlayer.fromClientPlayer(input);
        sim.rotationYaw = yaw;
        sim.rotationPitch = pitch;
        return sim;
    }

    private Integer predictLandingTick() {
        int targetY = this.baseY;
        if (!this.noAscendActive) {
            targetY++;
        }
        SimulatedPlayer sim = newSim(mc.player.input);
        for (int tick = 1; tick <= 20; tick++) {
            sim.tick();
            double y = sim.getPos().y;
            if (sim.onGround) {
                return y >= targetY - 0.01 ? tick : null;
            }
            if (targetY - 1.0 > y) {
                return null;
            }
        }
        return null;
    }

    /**
     * Adjust: MovementFixModule "Optimize scaffold". Called by RotationHelper's movement fix with the camera move
     * direction; pulls it toward the center of the last placed block when that is 10-55° off.
     */
    public double optimizeMoveDirection(double desired) {
        LocalClientPlayerEntity player = mc.player;
        if (player == null || this.stableYaw.isToggled() && player.onGround && !this.isJumpingInput()) {
            return desired;
        }
        return this.optimizeMoveDirection(desired, this.lastPlacedPos(), player.x, player.z);
    }

    private BlockPos lastPlacedPos() {
        return this.lastPlacement == null ? null : this.lastPlacement.placedPos;
    }

    private double optimizeMoveDirection(double desired, BlockPos pos, double x, double z) {
        if (!this.centerMovement.isToggled() || pos == null) {
            return desired;
        }
        double dx = x - (pos.getX() + 0.5);
        double dz = z - (pos.getZ() + 0.5);
        if (this.tellyAim != null && this.isJumpTellyFlight() && this.isStraightTellyInput()) {
            // Stay in the row's lane even after passing the center of the last block.
            return tellyLaneYaw(desired, dx, dz, mc.player.getHorizontalFacing());
        }
        if (Math.sqrt(dx * dx + dz * dz) <= 0.001) {
            return desired;
        }
        float towardCenter =
                yawBetween(new Vec3d(pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5), new Vec3d(x, 0.0, z));
        double difference = Math.abs(MathHelper.wrapDegrees(towardCenter - desired));
        return difference > 10.0 && difference <= 55.0 ? towardCenter : desired;
    }

    private boolean isJumpingInput() {
        return this.hasManualJumpInput() || mc.player.input != null && mc.player.input.jumping;
    }

    // Adjust: ScaffoldSettings.getExtend, Hypixel mode has no extend
    private int getExtend() {
        return this.isHypixel() ? 0 : (int) this.extend.getInput();
    }

    private boolean willStepOffGround() {
        Input input = new Input();
        Input real = mc.player.input;
        input.movementForward = real.movementForward > 0.0F
                ? MathHelper.ceil(real.movementForward)
                : MathHelper.floor(real.movementForward);
        input.movementSideways = real.movementSideways > 0.0F
                ? MathHelper.ceil(real.movementSideways)
                : MathHelper.floor(real.movementSideways);
        input.jumping = false;
        input.sneaking = real.sneaking;
        SimulatedPlayer sim = newSim(input);
        sim.tick();
        return !sim.onGround;
    }

    private boolean shouldLookForward(boolean needsTellySupport) {
        if (!this.isHypixel()) {
            return false;
        }
        if (!this.shouldRotateForward(false)) {
            // Releasing sprint mid-jump should not interrupt an already-started placement turn.
            if (this.tellyAim != null
                    && !mc.player.onGround
                    && this.stage == Stage.BACK
                    && this.stageTicks < TELLY_BACK_WEIGHTS.length) {
                return false;
            }
            this.stage = Stage.NONE;
            this.stageTicks = 0;
            this.forwardTicks = 0;
            return false;
        }
        LocalClientPlayerEntity player = mc.player;
        if (player.onGround) {
            if (this.stage != Stage.GROUND) {
                this.stage = Stage.GROUND;
                this.stageTicks = 0;
            }
            BlockPos below = new BlockPos(
                    MathHelper.floor(player.x), MathHelper.floor(player.y - 1.0), MathHelper.floor(player.z));
            if (!mc.world.getBlockState(below).getBlock().canBeReplaced(mc.world, below)) {
                this.lastGroundSupport = below;
            }
            return false;
        }
        if (needsTellySupport || this.isStraightSprintTelly() && this.tellyAim.isOpening()) {
            if (this.stage != Stage.BACK) {
                this.startBackTurn();
            }
            return false;
        }
        switch (this.stage) {
            case BACK:
                if (this.predictLandingTick() != null) {
                    this.stage = Stage.RETURN;
                    this.stageTicks = 0;
                    return true;
                }
                return false;
            case RETURN:
                if (this.predictLandingTick() == null) {
                    this.startBackTurn();
                    return false;
                }
                return true;
            default:
                boolean outOfReach = !this.noAscendActive;
                if (this.noAscendActive) {
                    BlockPos lastPlaced = this.lastPlacedPos();
                    double reach = mc.interactionManager.getReach();
                    SimulatedPlayer sim = newSim(player.input);
                    Set<BlockPos> airColumns = new HashSet<>();
                    int simTicks = 0;
                    while (simTicks < 20) {
                        sim.tick();
                        simTicks++;
                        Vec3d pos = sim.getPos();
                        if (simTicks == 3) {
                            Vec3d eyes = pos.add(0.0, player.getEyeHeight(), 0.0);
                            double minDistance = Double.MAX_VALUE;
                            if (lastPlaced != null) {
                                minDistance =
                                        new Vec3d(lastPlaced).add(0.5, 0.5, 0.5).distanceTo(eyes);
                            }
                            if (this.lastGroundSupport != null) {
                                minDistance = Math.min(
                                        minDistance,
                                        new Vec3d(this.lastGroundSupport)
                                                .add(0.5, 0.5, 0.5)
                                                .distanceTo(eyes));
                            }
                            if (minDistance != Double.MAX_VALUE && minDistance > reach - 0.5) {
                                outOfReach = true;
                                break;
                            }
                        }
                        if (sim.onGround || pos.y < this.baseY) {
                            break;
                        }
                        for (double dz = -0.3; dz <= 0.3; dz += 0.6) {
                            for (double dx = -0.3; dx <= 0.3; dx += 0.6) {
                                BlockPos check = new BlockPos(pos.x + dx, this.baseY - 1, pos.z + dz);
                                if (mc.world.getBlockState(check).getBlock().canBeReplaced(mc.world, check)) {
                                    airColumns.add(check);
                                }
                            }
                        }
                    }
                    if (simTicks > airColumns.size() + 5 && !outOfReach) {
                        this.stage = Stage.FORWARD;
                        return true;
                    }
                }
                this.startBackTurn();
                return false;
        }
    }

    private void startBackTurn() {
        this.stage = Stage.BACK;
        this.stageTicks = 0;
        this.forwardTicks = 0;
    }

    private RotModel getForwardRotationModel() {
        if (!this.isHypixel()) {
            return Instant.INSTANCE;
        }
        if (mc.player.onGround && this.willStepOffGround()) {
            return Instant.INSTANCE;
        }
        int remaining = 2 - this.forwardTicks;
        if (remaining >= 2) {
            return new Weighted(FORWARD_WEIGHTS, remaining);
        }
        if (this.tellyAim != null && !mc.player.onGround && this.stage == Stage.RETURN) {
            return TELLY_APPROACH_TURN;
        }
        return Instant.INSTANCE;
    }

    private RotModel getPlaceRotationModel() {
        if (!this.isHypixel() || this.stage != Stage.BACK || mc.player.onGround) {
            return null;
        }
        float[] weights = this.tellyAim != null ? TELLY_BACK_WEIGHTS : BACK_WEIGHTS;
        if (this.tellyAim != null && this.tellyAim.isOpening()) {
            if (!this.isStraightTellyInput()) {
                weights = TELLY_DIAGONAL_BACK_WEIGHTS;
            } else if (this.stageTicks > 0) {
                return TELLY_APPROACH_TURN;
            }
        }
        return this.stageTicks < weights.length ? new Weighted(weights, weights.length - this.stageTicks) : null;
    }

    private boolean canTowerNow() {
        if (!this.towerEnabled.isToggled()) {
            return false;
        }
        LocalClientPlayerEntity player = mc.player;
        if (player.isInWater() || player.isInLava() || player.hasStatusEffect(StatusEffect.JUMP_BOOST)) {
            return false;
        }
        return this.hasManualJumpInput();
    }

    // Adjust: HypixelScaffoldMode.onMotion (MoveFlyingEvent post) / NormalScaffoldMode.onMotion
    private void tickTower() {
        LocalClientPlayerEntity player = mc.player;
        if (this.isHypixel()) {
            if (player.onGround || this.offGroundTicks >= 11) {
                this.towering = false;
            }
            if (!this.towerEnabled.isToggled() || this.offGroundTicks != 6 || this.lastMoveHadPosition) {
                return;
            }
            BlockPos below = new BlockPos(player.x, player.y - 2.0, player.z);
            if (mc.world.getBlockState(below).getBlock().canBeReplaced(mc.world, below)) {
                return;
            }
            // Adjust only pulls down on Hypixel; other anticheats (Grim) flag it as Simulation/GroundSpoof
            if (Utils.isHypixel() || Boolean.getBoolean("meower.forcehypixeltower")) {
                player.velocityY -= 0.25 - MOVEMENT_ADJUSTMENT * 0.001F;
            }
            this.towering = true;
            return;
        }
        if (!this.canTowerNow()) {
            this.towering = false;
            this.placedUp = false;
            return;
        }
        if (this.placedUp) {
            double jumpMotion = 0.42F;
            if (player.hasStatusEffect(StatusEffect.JUMP_BOOST)) {
                jumpMotion += (player.getEffectInstance(StatusEffect.JUMP_BOOST).getAmplifier() + 1) * 0.1F;
            }
            if (!isColliding(player.getShape().moved(0.0, jumpMotion, 0.0))) {
                player.velocityY = jumpMotion;
            }
            this.towering = true;
        }
        int movement = (int) this.towerMovement.getInput();
        if (movement == 1) {
            player.velocityX = 0.0;
            player.velocityZ = 0.0;
        } else if (movement == 2) {
            double cx = Math.floor(player.x) + 0.5;
            double cz = Math.floor(player.z) + 0.5;
            player.velocityX = MathHelper.clamp(cx - player.x, -0.2, 0.2);
            player.velocityZ = MathHelper.clamp(cz - player.z, -0.2, 0.2);
        }
        this.placedUp = false;
    }

    @SubscribeEvent(priority = EventPriority.LOW)
    public void onPlayerInput(PrePlayerInputEvent e) {
        if (!Utils.nullCheck()) {
            return;
        }
        LocalClientPlayerEntity player = mc.player;
        boolean tellyRequested = mc.options.jumpKey.isPressed() && this.isJumpTellyActive();
        if (tellyRequested) {
            e.setJump(false);
        }
        // Adjust: ScaffoldModule.onMoveInput: auto jump while going flat (runs before the Hypixel jump hold below)
        boolean canAutoJump = this.isHypixel() ? this.rejectTicks < 1 : player.onGround && this.onGroundTicks >= 1;
        boolean autoJumping = this.isRotationWindowActive()
                && this.noAscendActive
                && !this.hasPending()
                && !player.abilities.flying
                && this.autoJump.isToggled()
                && canAutoJump;
        if (autoJumping) {
            ((IAccessorEntityLivingBase) player).setJumpTicks(0);
            e.setJump(true);
        }
        // Adjust: HypixelScaffoldMode.onMoveInput: hold the jump until the server yaw matches the forward yaw
        if (this.isHypixel()
                && e.isJump()
                && player.onGround
                && this.stage == Stage.GROUND
                && this.shouldRotateForward(false)
                && this.requested
                && this.nextRotation != null) {
            float target = this.lastForwardYaw;
            boolean serverAligned = this.forwardTicks >= 2 || Math.abs(wrap(this.serverYaw() - target)) < 2.0F;
            if ((!serverAligned || Math.abs(wrap(this.nextRotation[0] - target)) >= 2.0F)
                    && !this.willStepOffGround()) {
                e.setJump(false);
            }
        }
        if (this.isHypixel() && this.towering) {
            e.setForward(0.0F);
            e.setStrafe(0.0F);
        }
        if (tellyRequested && autoJumping && e.isJump() && player.onGround && !this.voidRescueActive()) {
            if (this.shouldWaitForTellyTakeoff(e)) {
                e.setJump(false);
                return;
            }
            this.jumpTellyPlayer = player;
            this.jumpTellyFeetY = (int) Math.round(player.getShape().minY);
            this.jumpTellyPlaced = false;
            if (this.tellyAim != null && this.isStraightTellyInput()) {
                this.tellyAim.takeoffDirection = player.getHorizontalFacing();
            }
        }
    }

    private boolean shouldWaitForTellyTakeoff(PrePlayerInputEvent e) {
        if (!this.isStraightSprintTelly() || this.nextRotation == null) {
            return false;
        }
        LocalClientPlayerEntity player = mc.player;
        Direction forward = player.getHorizontalFacing();
        BlockPos support = new BlockPos(player.x, player.y - 1.0, player.z);
        if (!hasCollision(support)) {
            support = support.offset(forward.getOpposite());
            BlockPos landedOn = this.lastPlacedPos();
            if (!hasCollision(support) && landedOn != null) {
                // A diagonal landing can carry the center off two edges in the landing tick.
                if (landedOn.getY() == support.getY()
                        && Math.abs(landedOn.getX() + 0.5 - player.x) < 1.2
                        && Math.abs(landedOn.getZ() + 0.5 - player.z) < 1.2) {
                    support = landedOn;
                }
            }
        }
        for (int step = 0; step < JUMP_TELLY_APPROACH_TICKS && hasCollision(support); step++) {
            BlockPos gap = support.offset(forward);
            if (canReplace(gap)) {
                return this.prepareTellyTakeoff(gap, forward, e);
            }
            support = gap;
        }
        return false;
    }

    private boolean isStraightSprintTelly() {
        return this.tellyAim != null && this.isStraightTellyInput() && this.shouldRotateForward(false);
    }

    private boolean prepareTellyTakeoff(BlockPos foundation, Direction forward, PrePlayerInputEvent e) {
        float yaw = this.nextRotation[0];
        Input input = this.jumpTellyMovement(yaw, this.lastPlacedPos());
        SimulatedPlayer runway = SimulatedPlayer.forWalkingPreview(input);
        runway.rotationYaw = yaw;
        float backward = mc.player.yaw + (wrap(this.targetYaw - yaw) < 0.0F ? -1.0F : 1.0F) * 165.0F;
        Vec3d center = new Vec3d(foundation).add(0.5, 0.0, 0.5);
        Vec3d touchdown = this.previewTellyTakeoff(runway.fork(), center, forward, backward);
        double error = tellyTakeoffError(touchdown, forward);
        LocalClientPlayerEntity player = mc.player;
        double approachAcross = tellyAcross(
                player.x + 2.0 * player.velocityX - foundation.getX() - 0.5,
                player.z + 2.0 * player.velocityZ - foundation.getZ() - 0.5,
                forward);
        double landingAcross = touchdown == null ? 0.0 : tellyAcross(touchdown.x, touchdown.z, forward);
        boolean offLane = Math.abs(approachAcross) > 0.45;
        double waitInwardError = Double.POSITIVE_INFINITY;
        float inwardStrafe = 0.0F;
        float takeoffStrafe = 0.0F;
        if (touchdown != null
                && (tellyAlong(touchdown, forward) > 3.12 || Math.abs(landingAcross) > 0.30 || offLane)
                && input.movementForward > 0.0F
                && input.movementSideways == 0.0F
                && e.getStrafe() == 0.0F
                && Math.abs(wrap(yaw - player.yaw)) < 5.0F) {
            // A forward-diagonal stride can shorten the jump and pull it back into the lane.
            double across = offLane ? approachAcross : landingAcross;
            inwardStrafe = across > 0.0 ? -1.0F : 1.0F;
            SimulatedPlayer inward = runway.fork();
            inward.movementInput.movementSideways = inwardStrafe;
            double direction = Math.toDegrees(RotationHelper.getDirection(player.yaw, e.getForward(), inwardStrafe));
            RotationHelper.remapMovementToDirection(inward.movementInput, yaw, this.optimizeMoveDirection(direction));
            if (inward.movementInput.movementForward > 0.0F) {
                Vec3d adjusted = this.previewTellyTakeoff(inward.fork(), center, forward, backward);
                double adjustedError = tellyTakeoffError(adjusted, forward) + 0.05;
                if (adjustedError < error) {
                    error = adjustedError;
                    takeoffStrafe = inwardStrafe;
                }
                if (offLane) {
                    inward.tick();
                    if (isOnRunway(inward, player.y)) {
                        inward.movementInput.movementSideways = input.movementSideways;
                        inward.movementInput.movementForward = input.movementForward;
                        Vec3d later = this.previewTellyTakeoff(inward, center, forward, backward);
                        waitInwardError = tellyTakeoffError(later, forward) + 0.07;
                    }
                }
            }
        }
        for (int wait = 1; wait <= JUMP_TELLY_APPROACH_TICKS; wait++) {
            runway.tick();
            if (!isOnRunway(runway, player.y)) {
                break;
            }
            Vec3d later = this.previewTellyTakeoff(runway.fork(), center, forward, backward);
            if (tellyTakeoffError(later, forward) + 0.05 * wait < Math.min(error, waitInwardError)) {
                return true;
            }
        }
        boolean waitInward = waitInwardError < error;
        if (waitInward || takeoffStrafe != 0.0F) {
            e.setStrafe(waitInward ? inwardStrafe : takeoffStrafe);
        }
        return waitInward;
    }

    private static boolean isOnRunway(SimulatedPlayer sim, double y) {
        return sim.onGround && !sim.isCollidedHorizontally && sim.getPos().y == y;
    }

    private Vec3d previewTellyTakeoff(SimulatedPlayer sim, Vec3d center, Direction forward, float backward) {
        double landingY = sim.getPos().y + 1.0;
        sim.movementInput.jumping = true;
        sim.tick();
        sim.movementInput.jumping = false;
        for (int tick = 0; tick < JUMP_TELLY_LOOKAHEAD_TICKS && !sim.onGround; tick++) {
            Vec3d before = sim.getPos();
            float delta = wrap(backward - sim.rotationYaw);
            float turn = tick == 0 ? delta * TELLY_BACK_WEIGHTS[0] : MathHelper.clamp(delta, -72.0F, 72.0F);
            sim.rotationYaw += turn;
            sim.movementInput.movementForward = 1.0F;
            sim.movementInput.movementSideways = 0.0F;
            Vec3d offset = before.subtract(center);
            double moveYaw = this.centerMovement.isToggled()
                    ? tellyLaneYaw(mc.player.yaw, offset.x, offset.z, forward)
                    : mc.player.yaw;
            RotationHelper.remapMovementToDirection(sim.movementInput, sim.rotationYaw, moveYaw);
            sim.tick();
            if (sim.isCollidedHorizontally) {
                break;
            }
            if (before.y >= landingY && sim.getPos().y <= landingY) {
                return offset;
            }
        }
        return null;
    }

    private static double tellyTakeoffError(Vec3d offset, Direction forward) {
        if (offset == null) {
            return Double.POSITIVE_INFINITY;
        }
        double along = tellyAlong(offset, forward);
        double across = Math.abs(tellyAcross(offset.x, offset.z, forward));
        // Favor reaching the last side over narrowing lateral drift on a short launch.
        return Math.abs(along - TELLY_TOUCHDOWN) + Math.max(0.0, across - 0.25) + 2.0 * Math.max(0.0, 2.65 - along);
    }

    private static double tellyAlong(Vec3d offset, Direction forward) {
        return offset.x * forward.getOffsetX() + offset.z * forward.getOffsetZ() + 0.5;
    }

    private static double tellyAcross(double dx, double dz, Direction forward) {
        return dx * forward.getOffsetZ() - dz * forward.getOffsetX();
    }

    private static double tellyLaneYaw(double desired, double dx, double dz, Direction forward) {
        return desired + MathHelper.clamp(tellyAcross(dx, dz, forward) * 55.0, -27.0, 27.0);
    }

    @SubscribeEvent
    public void onPreMotion(PreMotionEvent e) {
        if (!Utils.nullCheck()) {
            return;
        }
        LocalClientPlayerEntity player = mc.player;
        if (player.onGround) {
            this.towerKeyOnGround = this.towerEnabled.isToggled() && this.hasManualJumpInput();
        }
        if (player.collidingVertically && !player.onGround) {
            this.keepBaseY = false;
        }
        if (player.onGround || this.baseY > player.y || this.towering) {
            if (this.keepBaseY) {
                this.keepBaseY = false;
            } else {
                this.baseY = (int) player.y;
            }
        }
    }

    // ================================================================ slot

    private boolean isUsableBlock(ItemStack stack) {
        if (stack == null || stack.size <= 0 || !(stack.getItem() instanceof BlockItem)) {
            return false;
        }
        Block block = ((BlockItem) stack.getItem()).getBlock();
        if (BlockUtils.isInteractable(block)
                || block instanceof DoorBlock
                || block instanceof FenceBlock
                || block instanceof FenceGateBlock
                || block instanceof StairsBlock
                || block instanceof WallBlock
                || block instanceof PumpkinBlock
                || block instanceof AbstractPressurePlateBlock
                || block instanceof PlantBlock
                || block instanceof FallingBlock
                || block == Blocks.TNT
                || block == Blocks.WEB
                || block == Blocks.LADDER) {
            return false;
        }
        return block.getMaxZ() - block.getMinZ() == 1.0
                && block.getMaxX() - block.getMinX() == 1.0
                && block.getMaxY() - block.getMinY() == 1.0;
    }

    private boolean selectBlock(boolean force) {
        return this.selectBlock(force, 1);
    }

    private boolean selectBlock(boolean force, int preferredCount) {
        LocalClientPlayerEntity player = mc.player;
        int current = player.inventory.selectedSlot;
        if (current != this.swappedSlot) {
            this.swappedSlot = -1;
        }
        ItemStack held = player.inventory.getItem(current);
        boolean usable = this.isUsableBlock(held);
        if (usable && held.size >= preferredCount) {
            return true;
        }
        if (!this.changeSlot.isToggled() || !force || player.hasItemInUse()) {
            return usable;
        }
        int best = Utils.bestHotbarSlot(this::isUsableBlock, stack -> stack.size);
        if (best == -1 || best == current) {
            return usable;
        }
        if (this.swappedSlot == -1) {
            this.originalSlot = current;
        }
        this.swappedSlot = best;
        player.inventory.selectedSlot = best;
        return true;
    }

    @SubscribeEvent
    public void onRenderTick(TickEvent.RenderTickEvent e) {
        if (e.phase == TickEvent.Phase.START
                && Utils.nullCheck()
                && this.spoofItem.isToggled()
                && this.swappedSlot == mc.player.inventory.selectedSlot) {
            ((IMixinItemRenderer) mc.getItemInHandRenderer()).setCancelUpdate(true);
            ((IMixinItemRenderer) mc.getItemInHandRenderer()).setCancelReset(true);
        }
    }

    private int getBlockCount() {
        return Utils.countHotbar(this::isUsableBlock);
    }

    // ================================================================ safe walk (SafeWalkHelper)

    private void updateSafeWalk(Integer ground) {
        safeWalkRequest = this.safeWalkEnabled.isToggled()
                && !this.safeWalkSneak.isToggled()
                && (this.noAscendActive ? 1 : 0) < this.onGroundTicks;
        if (this.isJumpTellyActive()) {
            this.unsneakTicks = 0;
            this.stopSneak();
            return;
        }
        if (ground == null) {
            this.stopSneak();
            return;
        }
        int delay = (int) this.earlySneak.getInput();
        if (delay >= 1) {
            delay = jitter(delay);
        }
        if (!this.safeWalkEnabled.isToggled() || !this.safeWalkSneak.isToggled() || ground + 1 > delay) {
            this.stopSneak();
            return;
        }
        LocalClientPlayerEntity player = mc.player;
        BlockPos below = new BlockPos(player.x, player.y - 2.0, player.z);
        if (canReplace(below)) {
            this.startSneak();
        }
    }

    private void startSneak() {
        if (this.isJumpTellyActive()) {
            return;
        }
        if (this.unsneakTicks == 0) {
            int delay = (int) this.unSneakDelay.getInput();
            this.unsneakTicks = delay < 1 ? 0 : jitter(delay);
        }
        KeyBinding.set(mc.options.sneakKey.getKeyCode(), true);
        this.sneaking = true;
    }

    private void stopSneak() {
        if (!this.sneaking) {
            return;
        }
        if (this.unsneakTicks != 0) {
            this.unsneakTicks--;
            return;
        }
        KeyBinding.set(mc.options.sneakKey.getKeyCode(), Utils.isBindDown(mc.options.sneakKey));
        this.sneaking = false;
    }

    private static int jitter(int delay) {
        if (RANDOM.nextBoolean()) {
            return delay + (RANDOM.nextBoolean() ? 1 : 0);
        }
        return delay;
    }

    // ================================================================ placement tracker

    private boolean hasPending() {
        if (this.pendingPos == null) {
            return false;
        }
        if (System.currentTimeMillis() >= this.pendingUntil
                || this.pendingPos.distanceTo(mc.player.getCommandSourcePos()) > 3.0) {
            this.pendingPos = null;
            return false;
        }
        return true;
    }

    private void trackPlacement(Target target) {
        BlockPos placed = target.pos.offset(target.facing);
        Iterator<Record> it = this.records.iterator();
        while (it.hasNext()) {
            Record r = it.next();
            if (r.pos.equals(placed)) {
                if (!r.confirmed) {
                    return;
                }
                it.remove();
                break;
            }
        }
        this.records.add(new Record(placed, mc.player.getCommandSourcePos(), mc.player.inventory.selectedSlot));
    }

    private void removeExpired() {
        long fade = 550L + this.getPing();
        long now = System.currentTimeMillis();
        this.records.removeIf(r -> now - r.time >= fade);
    }

    private int getPing() {
        if (mc.getNetworkHandler() == null) {
            return 0;
        }
        net.minecraft.client.network.PlayerInfo info = mc.getNetworkHandler().getOnlinePlayer(mc.player.getUuid());
        return info == null ? 0 : Math.max(0, info.getPing());
    }

    @SubscribeEvent
    public void onReceivePacket(ReceivePacketEvent e) {
        if (e.getPacket() instanceof BlockUpdateS2CPacket) {
            final BlockUpdateS2CPacket packet = (BlockUpdateS2CPacket) e.getPacket();
            mc.executeTask(() -> this.onBlockChange(packet));
        } else if (e.getPacket() instanceof PlayerMoveS2CPacket) {
            mc.executeTask(() -> {
                this.towering = false;
                this.jumpTellyApproach = false;
                this.jumpTellyPlayer = null;
                this.tellyAim = null;
            });
        }
    }

    @SubscribeEvent
    public void onSendPacket(SendPacketEvent e) {
        if (e.getPacket() instanceof PlayerMoveC2SPacket) {
            this.lastMoveHadPosition = ((PlayerMoveC2SPacket) e.getPacket()).hasPos();
        }
    }

    private void onBlockChange(BlockUpdateS2CPacket packet) {
        if (mc.player == null || !this.isEnabled()) {
            return;
        }
        Record entry = null;
        for (Record r : this.records) {
            if (r.pos.equals(packet.getPos())) {
                entry = r;
                break;
            }
        }
        if (entry == null) {
            return;
        }
        boolean wasConfirmed = entry.confirmed;
        entry.confirmed = true;
        boolean accepted = packet.getBlockState().getBlock() != Blocks.AIR;
        if (accepted) {
            if (!wasConfirmed && this.rejectTicks >= 1) {
                this.rejectTicks--;
            }
            return;
        }
        if (this.isHypixel()) {
            this.rejectTicks = 9;
            this.pendingPos = entry.playerPos;
            this.pendingUntil = System.currentTimeMillis() + 750L;
        }
        if (this.autoStasis.isToggled()) {
            Stasis stasis = (Stasis) ModuleManager.getModule(Stasis.class);
            if (stasis != null && !stasis.isEnabled()) {
                stasis.enableAuto();
                Utils.sendMessage("&7[Scaffold] &cBlock rejected, Stasis on");
            }
        }
    }

    // ================================================================ placement prediction (PlacementPredictor)

    private boolean paceFlatPlacement(float[] current) {
        LocalClientPlayerEntity player = mc.player;
        ItemStack held = player.getDisplayItemInHand();
        Target planned = this.placement;
        if (!this.isLegitTelly()
                || !this.canControlBridge()
                || !player.onGround
                || this.towering
                || this.noAscendActive && this.autoJump.isToggled()
                || mc.options.jumpKey.isPressed()
                || mc.options.sneakKey.isPressed()
                || !this.isMoving()
                || player.getShape().minY != planned.placedPos.getY() + 1.0
                || !this.isUsableBlock(held)) {
            return false;
        }
        BlockPos center = this.lastPlacedPos();
        SimulatedPlayer now = this.newJumpTellySim(current[0], current[1], center);
        Vec3d eyes = this.tellyEyes(now);
        Set<BlockPos> targets = Collections.singleton(planned.placedPos);
        Target closest = this.raycastFace(eyes, current, targets, null, null);
        if (closest == null || !this.supportsFlat(now, closest, held)) {
            closest = this.trimTurn(eyes, planned, current, null, hit -> this.supportsFlat(now, hit, held));
        }
        this.placement = closest;
        SimulatedPlayer wait = now.fork();
        wait.tick();
        if (!isOnRunway(wait, player.y)) {
            return false;
        }
        Target next = this.aimPlacement(
                this.tellyEyes(wait),
                closest.placedPos,
                null,
                current,
                Instant.INSTANCE,
                null,
                hit -> this.supportsFlat(wait, hit, held),
                true);
        if (next == null || turnFrom(current, next) > 2.0 * turnFrom(current, closest)) {
            return false;
        }
        float[] halfway = stepToward(current, next, 0.5F);
        SimulatedPlayer preview = this.newJumpTellySim(halfway[0], halfway[1], center);
        preview.tick();
        Target hit = this.raycastFace(this.tellyEyes(preview), new float[] {next.yaw, next.pitch}, targets, null, null);
        if (!isOnRunway(preview, player.y) || hit == null || !this.supportsFlat(preview, hit, held)) {
            return false;
        }
        this.placement = null;
        this.targetYaw = hit.yaw;
        this.targetPitch = hit.pitch;
        this.rotateTo(Instant.INSTANCE, halfway[0], halfway[1]);
        return true;
    }

    private boolean supportsFlat(SimulatedPlayer stride, Target target, ItemStack held) {
        if (!canReplace(target.placedPos) || !BlockUtils.canPlaceBlockOnSide(held, target.pos, target.facing)) {
            return false;
        }
        SimulatedPlayer preview = stride.fork();
        this.previewBlock(preview, target, target.placedPos, (BlockItem) held.getItem());
        preview.tick();
        if (!isOnRunway(preview, target.placedPos.getY() + 1.0)) {
            return false;
        }
        preview.tick();
        return isOnRunway(preview, target.placedPos.getY() + 1.0);
    }

    private Integer predict() {
        float[] rotation = {this.targetYaw, this.targetPitch};
        this.predicted = null;
        this.jumpTellyLandingTicks = 0;
        this.sweep = null;
        LocalClientPlayerEntity player = mc.player;
        boolean tellyFlight = this.isJumpTellyFlight();
        boolean hasRaisedRow = tellyFlight && this.tellyAim != null && !this.tellyAim.raisedBlocks.isEmpty();
        TellyPlacement.Landing landing = null;
        BlockPos center = this.lastPlacedPos();
        if (tellyFlight && this.placeReady && this.canPlaceNow() && (!this.jumpTellyPlaced || this.tellyAim != null)) {
            landing = TellyPlacement.predict(
                    this.newJumpTellySim(this.serverYaw(), this.serverPitch(), center),
                    this.jumpTellyFeetY + 1,
                    JUMP_TELLY_LOOKAHEAD_TICKS);
        }
        if (landing != null) {
            if (this.tellyAim != null) {
                if (landing.supported && !this.jumpTellyPlaced) {
                    // A speed change can move touchdown back onto an earlier part of the row.
                    for (BlockPos block : landing.cells) {
                        if (this.tellyAim.raisedBlocks.contains(block) && hasCollision(block)) {
                            this.jumpTellyPlaced = true;
                            break;
                        }
                    }
                }
                this.sweep = this.findJumpTellySweep(landing, center);
            }
            Target target = this.sweep != null
                    ? this.sweep.target
                    : !landing.supported && !hasRaisedRow ? this.findJumpTellyTarget(rotation, landing) : null;
            if (target != null) {
                this.jumpTellyLandingTicks = landing.ticks;
                if (this.sweep != null && !this.sweep.ready) {
                    return null;
                }
                this.yawOffset = null;
                return this.accept(target, 0);
            }
            if (landing.supported && this.tellyAim != null) {
                return null;
            }
        }
        if (hasRaisedRow) {
            // Wait for the next raised face to clear instead of adding a second foundation below the row.
            return null;
        }
        int bridgeY = this.jumpTellyFeetY - 1;
        // one simulation gives every future state: state[t] = player after t ticks
        List<State> states = new ArrayList<>(10);
        states.add(new State(player));
        SimulatedPlayer sim = newSim(player.input);
        for (int i = 0; i < 8; i++) {
            sim.tick();
            states.add(new State(sim));
        }
        int mode = (int) this.noAscendMode.getInput();
        boolean jumpKey = this.hasManualJumpInput();
        for (int pass = 0; pass < 2; pass++) {
            boolean secondPass = pass != 0;
            for (int tick = 0; tick < 5; tick++) {
                State current = states.get(tick);
                List<State> path = states.subList(tick, tick + 5);
                State second = path.get(1);
                this.geometryYaw = yawBetween(second.pos(), current.pos());
                double heightAbove = current.y - this.baseY;
                boolean noAscend = !this.towering && this.noAscendActive;
                boolean canBuffer = noAscend && !this.keepBaseY;
                boolean airborneOk = canBuffer && (int) current.y - 1 >= 255;
                boolean falling = canBuffer && mode == 1 && current.fallDistance > 0.0F;
                boolean buffering = airborneOk || falling;
                boolean downward = noAscend && !buffering;
                double nextLevel = this.baseY + 1;
                boolean lowOnly = this.towering && this.isHypixel()
                        || falling
                                && !airborneOk
                                && current.y >= nextLevel
                                && current.y + current.velocityY < nextLevel;

                Vec3d position = new Vec3d(current.x, downward ? (double) this.baseY : current.y, current.z);
                BlockPos playerBlock = new BlockPos(position);
                Box playerBox = playerBoundsAt(position);
                Set<BlockPos> supports = new LinkedHashSet<>();
                Target pendingTarget = this.lastPlacement;
                BlockPos referencePos = null;
                if (second.y - current.y < -0.5
                        && pendingTarget != null
                        && pendingTarget.placedPos.getY() <= current.y) {
                    referencePos = pendingTarget.placedPos;
                }
                List<BlockPos> free = new ArrayList<>();
                List<BlockPos> preferred = new ArrayList<>();
                double speed = Math.hypot(player.velocityX, player.velocityZ);
                for (int dx = -4; dx < 4; dx++) {
                    for (int dy = -3; dy < 0; dy++) {
                        for (int dz = -4; dz < 4; dz++) {
                            BlockPos candidate = new BlockPos(
                                    (int) Math.floor(position.x + dx), (int) Math.floor(position.y + dy), (int)
                                            Math.floor(position.z + dz));
                            if (!hasCollision(candidate)) {
                                continue;
                            }
                            // After a raised landing, extend the new deck instead of finding a closer
                            // attachment on the lower bridge from the previous jump.
                            if (!tellyFlight || candidate.getY() == bridgeY) {
                                free.add(candidate);
                            }
                            for (Direction facing : Direction.values()) {
                                BlockPos neighbour = candidate.offset(facing);
                                if (tellyFlight && neighbour.getY() != bridgeY
                                        || lowOnly && neighbour.getY() != (int) position.y - 1) {
                                    continue;
                                }
                                if (facing == Direction.UP) {
                                    if (current.onGround
                                            || neighbour.getX() != playerBlock.getX()
                                            || neighbour.getZ() != playerBlock.getZ()) {
                                        continue;
                                    }
                                } else if (jumpKey && !this.isMoving() && speed < 0.035 && current.velocityY > -0.2) {
                                    continue;
                                }
                                double cx = neighbour.getX() + 0.5;
                                double cz = neighbour.getZ() + 0.5;
                                double horizontal = Math.sqrt(
                                        (cx - position.x) * (cx - position.x) + (cz - position.z) * (cz - position.z));
                                float angle = (float) (Math.atan2(position.z - cz, position.x - cx) * 180.0 / Math.PI)
                                        - 90.0F;
                                double factor = isDiagonalYaw(angle) ? 1.5 : 1.0;
                                int id = Math.min((int) (horizontal * factor + 0.7), path.size() - 1);
                                State expected = path.get(id);
                                if (neighbour.getY() > expected.y
                                        && (referencePos == null || !candidate.equals(referencePos))) {
                                    continue;
                                }
                                Box cell = blockBox(neighbour);
                                if (cell.intersects(playerBox)) {
                                    continue;
                                }
                                supports.add(neighbour);
                                if (referencePos != null && candidate.equals(referencePos)) {
                                    preferred.add(candidate);
                                } else if (pendingTarget != null
                                        && pendingTarget.facing != Direction.UP
                                        && facing == Direction.UP
                                        && candidate.equals(pendingTarget.placedPos)) {
                                    preferred.add(candidate);
                                }
                            }
                        }
                    }
                }

                List<BlockPos> sorted = new ArrayList<>(supports);
                sorted.sort(Comparator.comparingDouble(pos -> {
                    double distance = this.distanceTo(position, pos, true);
                    return preferred.contains(pos) ? distance * 0.01 : distance;
                }));

                if (this.stableYaw.isToggled()
                        && this.rotationsEnabled.isToggled()
                        && player.onGround
                        && !jumpKey
                        && !this.towering
                        && !noAscend) {
                    List<Vec3d> pathPositions = new ArrayList<>();
                    for (State s : path) {
                        pathPositions.add(s.pos());
                    }
                    Target solved = this.solveAlongPath(current, sorted, pathPositions, rotation, secondPass, tick);
                    if (solved == null) {
                        continue;
                    }
                    return this.accept(solved, tick);
                }

                this.yawOffset = null;
                double minimumDistance = 0.0;
                boolean any = false;
                for (BlockPos pos : free) {
                    double d = this.distanceTo(position, pos, false);
                    if (!any || d < minimumDistance) {
                        minimumDistance = d;
                        any = true;
                    }
                }

                for (BlockPos pos : sorted) {
                    double distance = this.distanceTo(position, pos, false);
                    if (minimumDistance < distance) {
                        continue;
                    }
                    Target target = this.findBestPlacement(current.eyes(), pos, rotation, null);
                    if (target == null) {
                        continue;
                    }
                    boolean markPending = lowOnly && current.velocityY < 0.0;
                    if (target.facing == Direction.UP) {
                        if (!buffering && pos.getY() >= 255) {
                            continue;
                        }
                        if (noAscend && !lowOnly) {
                            if (heightAbove < 1.0 || heightAbove >= 2.0 || this.keepBaseY || !buffering) {
                                continue;
                            }
                            if (current.velocityY < 0.0) {
                                if (!airborneOk && mode == 1) {
                                    Vec3d next = new Vec3d(
                                            current.x + player.velocityX,
                                            current.y + player.velocityY,
                                            current.z + player.velocityZ);
                                    if (!blockBox(pos).intersects(playerBoundsAt(next))) {
                                        continue;
                                    }
                                }
                                markPending = true;
                            }
                        }
                    } else if (noAscend
                            && !downward
                            && !canReplace(new BlockPos(current.x, this.baseY - 1, current.z))) {
                        break;
                    }
                    if (markPending) {
                        this.keepBaseY = true;
                    }
                    return this.accept(target, tick);
                }
            }
            if (!(this.stableYaw.isToggled() && this.yawOffset != null)) {
                return null;
            }
        }
        return null;
    }

    private Target findJumpTellyTarget(float[] rotation, TellyPlacement.Landing landing) {
        int landingY = this.jumpTellyFeetY + 1;
        LocalClientPlayerEntity player = mc.player;
        Vec3d eyes = player.getEyePosition(1.0F);
        for (BlockPos cell : landing.cells) {
            if (!landing.canCatch(cell)) {
                continue;
            }
            BlockPos support = cell.down();
            Box box = getCollisionBox(support);
            if (box == null
                    || box.maxY != this.jumpTellyFeetY
                    || !canReplace(cell)
                    || BlockUtils.isInteractable(mc.world.getBlockState(support).getBlock())) {
                continue;
            }
            boolean readyForStep = landing.ticks <= JUMP_TELLY_PLACE_TICKS && player.getShape().minY >= landingY;
            boolean canPreAim =
                    this.tellyAim != null && landing.ticks <= JUMP_TELLY_PLACE_TICKS + TELLY_BACK_WEIGHTS.length;
            if (!readyForStep && !canPreAim) {
                return null;
            }
            // Legit Telly can start turning early. The final landing check still controls the click.
            Target top = this.findBestPlacement(eyes, cell, rotation, null, Direction.UP);
            if (top != null) {
                return top;
            }
        }

        if (landing.ticks == 1) {
            return null;
        }
        // Keep the extension at the takeoff level until there's a foundation for the step.
        Set<BlockPos> approach = new LinkedHashSet<>();
        for (BlockPos cell : landing.cells) {
            BlockPos support = cell.down();
            if (!canReplace(support)) {
                continue;
            }
            Target flat = this.findBestPlacement(eyes, support, rotation, null);
            if (flat != null) {
                return flat;
            }
            if (landing.ticks > 2) {
                for (Direction side : Direction.values()) {
                    if (side.getOffsetY() == 0) {
                        approach.add(support.offset(side));
                    }
                }
            }
        }
        List<BlockPos> closest = new ArrayList<>(approach);
        closest.sort(Comparator.comparingDouble(pos -> BlockUtils.dist2PointAABB(eyes, pos)));
        for (BlockPos pos : closest) {
            Target flat = this.findBestPlacement(eyes, pos, rotation, null);
            if (flat != null) {
                return flat;
            }
        }
        return null;
    }

    private SimulatedPlayer newJumpTellySim(float yaw, float pitch, BlockPos center) {
        SimulatedPlayer sim = newSim(this.jumpTellyMovement(yaw, center), yaw, pitch);
        sim.setSprintRequested(this.isSprintKeyDown());
        return sim;
    }

    private Input jumpTellyMovement(float yaw, BlockPos center) {
        LocalClientPlayerEntity player = mc.player;
        return this.jumpTellyMovement(yaw, center, player.x, player.z);
    }

    private Input jumpTellyMovement(float yaw, BlockPos center, double x, double z) {
        Input input = tellyMovementKeys();
        float direction = MoveUtils.moveYaw(mc.player.yaw, input.movementForward, input.movementSideways);
        boolean steady = this.stableYaw.isToggled() && mc.player.onGround && !this.isJumpingInput();
        RotationHelper.remapMovementToDirection(
                input, yaw, steady ? direction : this.optimizeMoveDirection(direction, center, x, z));
        return input;
    }

    private static Input tellyMovementKeys() {
        Input input = new Input();
        input.movementForward = Utils.forwardInput();
        input.movementSideways = Utils.strafeInput();
        return input;
    }

    private boolean isJumpTellyStep(Target target) {
        return target != null
                && this.isJumpTellyFlight()
                && target.facing == Direction.UP
                && target.placedPos.getY() == this.jumpTellyFeetY;
    }

    private boolean isStraightTellyInput() {
        float yaw = wrap(mc.player.yaw);
        return Utils.forwardInput() > 0.0F
                && Utils.strafeInput() == 0.0F
                && Math.abs(yaw - 90.0F * Math.round(yaw / 90.0F)) <= 5.0F;
    }

    private Sweep findJumpTellySweep(TellyPlacement.Landing landing, BlockPos center) {
        ItemStack held = mc.player.getDisplayItemInHand();
        if (!this.isMoving() || !this.isUsableBlock(held)) {
            return null;
        }
        BlockItem item = (BlockItem) held.getItem();
        List<BlockPos> raised = this.tellyAim.raisedBlocks;
        boolean rising = raised.isEmpty();
        BlockPos anchor = rising ? this.tellyAim.foundation : raised.get(raised.size() - 1);
        if (anchor == null || !hasCollision(anchor)) {
            return null;
        }
        float[] current = {this.serverYaw(), this.serverPitch()};
        Direction forward = this.isStraightTellyInput() ? mc.player.getHorizontalFacing() : null;
        if (forward != null
                && anchor.equals(center)
                && !this.tellyAim.capPlaced
                && this.stage != Stage.RETURN
                && raised.contains(anchor.offset(forward.getOpposite()))) {
            Sweep top = this.followTellyRay(landing, anchor, forward, current, held);
            if (top != null) {
                return top;
            }
        }
        boolean needsLandingExit = landing.supported
                && forward != null
                && forward != this.tellyAim.takeoffDirection
                && !rising
                && landing.cells.stream().noneMatch(cell -> hasCollision(cell) && landing.overlapsAfter(cell));
        if (landing.supported && !needsLandingExit) {
            return null;
        }
        SimulatedPlayer stride = this.newJumpTellySim(current[0], current[1], forward == null ? center : anchor);
        List<BlockPos> anchors = rising || forward != null ? Collections.singletonList(anchor) : raised;
        Direction[] faces = rising ? new Direction[] {Direction.UP} : Direction.BY_ID_HORIZONTAL;
        int horizon = Math.min(forward != null || rising ? 2 : JUMP_TELLY_PLACE_TICKS, landing.ticks);
        Target immediate = null;
        Target approach = null;
        double approachTurn = Double.POSITIVE_INFINITY;
        for (int tick = 0; tick < horizon && !stride.onGround; tick++) {
            Target best = null;
            double bestTurn = Double.POSITIVE_INFINITY;
            boolean waiting = immediate != null;
            for (BlockPos block : anchors) {
                if (!hasCollision(block)) {
                    continue;
                }
                int remaining = landing.stepsFrom(block);
                for (Direction side : faces) {
                    BlockPos next = block.offset(side);
                    boolean extendsRow =
                            needsLandingExit ? landing.overlapsAfter(next) : landing.stepsFrom(next) < remaining;
                    if (!rising && !extendsRow
                            || !canReplace(next)
                            || tick == 0 && !BlockUtils.canPlaceBlockOnSide(held, block, side)) {
                        continue;
                    }
                    Target target = waiting
                            ? this.raycastFace(this.tellyEyes(stride), current, Collections.singleton(next), side, null)
                            : this.aimTellySweep(
                                    stride,
                                    next,
                                    side,
                                    current,
                                    item,
                                    null,
                                    false,
                                    tick != 0 && forward == null ? Instant.INSTANCE : TELLY_SWEEP_TURN);
                    if (target == null || waiting && !this.canSweepTo(stride, target, item, true, true)) {
                        continue;
                    }
                    double turn = side == forward ? -1.0 : turnFrom(current, target);
                    if (turn < bestTurn) {
                        best = target;
                        bestTurn = turn;
                    }
                }
            }
            if (best != null) {
                if (waiting || forward != null) {
                    return new Sweep(best, tick == 0);
                }
                if (tick == 0) {
                    immediate = best;
                    horizon = Math.min(horizon, 2);
                } else {
                    double perTick = bestTurn / (tick + 1);
                    if (perTick < approachTurn) {
                        approachTurn = perTick;
                        float[] turn = stepToward(current, best, 1.0F / (tick + 1));
                        approach = new Target(best.pos, best.facing, best.facePos, turn[0], turn[1]);
                    }
                }
            }
            // Stay on the next face as it comes into view instead of starting another flat extension.
            stride.tick();
            if (stride.isCollidedHorizontally) {
                break;
            }
        }
        return immediate != null ? new Sweep(immediate, true) : approach == null ? null : new Sweep(approach, false);
    }

    private Sweep followTellyRay(
            TellyPlacement.Landing landing, BlockPos anchor, Direction forward, float[] rotation, ItemStack held) {
        BlockPos above = anchor.up();
        if (landing.ticks < 2
                || !canReplace(above)
                || !mc.player.abilities.creativeMode
                        && held.size == 1
                        && (!this.changeSlot.isToggled() || this.getBlockCount() < 2)) {
            return null;
        }
        SimulatedPlayer stride = this.newJumpTellySim(rotation[0], rotation[1], anchor);
        Target immediate = null;
        // A straight stride can carry the same ray from the side to the top and back onto the side.
        for (int tick = 0; tick <= Math.min(2, landing.ticks - 2); tick++) {
            Target hit = this.raycastFace(
                    this.tellyEyes(stride), rotation, Collections.singleton(above), Direction.UP, null);
            if (hit != null
                    && !stride.getEntityBoundingBox().intersects(blockBox(above))
                    && this.previewTellyFinish(
                            stride.fork(), hit, forward, (BlockItem) held.getItem(), immediate != null)) {
                if (tick != 0) {
                    return new Sweep(hit, false);
                }
                // Keep this click in reserve while looking for a later hit with a supported exit.
                immediate = hit;
            }
            stride.tick();
            if (stride.onGround || stride.isCollidedHorizontally) {
                break;
            }
        }
        return immediate == null ? null : new Sweep(immediate, true);
    }

    private Target aimTellySweep(
            SimulatedPlayer stride,
            BlockPos next,
            Direction side,
            float[] current,
            BlockItem item,
            Box obstruction,
            boolean delayed,
            RotModel model) {
        // Keep the straight lead-in ray intact so player motion carries it onto the higher top.
        boolean trim = obstruction != null || this.tellyAim.capPlaced || !this.isStraightTellyInput();
        return this.aimPlacement(
                this.tellyEyes(stride),
                next,
                side,
                current,
                model,
                obstruction,
                hit -> this.canSweepTo(stride, hit, item, obstruction != null, delayed),
                trim);
    }

    private Target aimPlacement(
            Vec3d eyes,
            BlockPos next,
            Direction side,
            float[] current,
            RotModel model,
            Box obstruction,
            Predicate<Target> safe,
            boolean trim) {
        Set<BlockPos> targets = Collections.singleton(next);
        Target target = this.raycastFace(eyes, current, targets, side, obstruction);
        if (target != null && safe.test(target)) {
            return target;
        }
        target = this.findBestPlacement(
                eyes, next, current, wanted -> applyModel(model, current, wanted), side, obstruction, safe);
        return target != null && trim ? this.trimTurn(eyes, target, current, obstruction, safe) : target;
    }

    private Target trimTurn(Vec3d eyes, Target target, float[] current, Box obstruction, Predicate<Target> safe) {
        if (turnFrom(current, target) == 0.0) {
            return target;
        }
        Target desired = target;
        Set<BlockPos> targets = Collections.singleton(target.placedPos);
        float low = 0.0F;
        float high = 1.0F;
        for (int step = 0; step < 5; step++) {
            float scale = (low + high) * 0.5F;
            Target closer =
                    this.raycastFace(eyes, stepToward(current, desired, scale), targets, target.facing, obstruction);
            if (target.sameFace(closer) && safe.test(closer)) {
                target = closer;
                high = scale;
            } else {
                low = scale;
            }
        }
        return target;
    }

    private static double turnFrom(float[] rotation, Target target) {
        return Math.hypot(wrap(target.yaw - rotation[0]), target.pitch - rotation[1]);
    }

    private static float[] stepToward(float[] current, Target target, float fraction) {
        return applyModel(Instant.INSTANCE, current, new float[] {
            current[0] + wrap(target.yaw - current[0]) * fraction, current[1] + (target.pitch - current[1]) * fraction
        });
    }

    private boolean canSweepTo(SimulatedPlayer stride, Target target, BlockItem item, boolean finish, boolean delayed) {
        TellyPlacement.Landing landing = this.predictTellySweep(stride.fork(), target, item);
        BlockPos pos = target.placedPos;
        return landing != null && (!finish || landing.landsOver(pos) && (!delayed || landing.overlapsAfter(pos)));
    }

    private boolean previewTellyFinish(
            SimulatedPlayer sim, Target top, Direction forward, BlockItem item, boolean delayed) {
        BlockPos middle = top.pos;
        BlockPos end = middle.offset(forward);
        if (!canReplace(end)) {
            return false;
        }
        this.previewBlock(sim, top, middle, item);
        Box obstruction = blockBox(top.placedPos);
        float[] current = {top.yaw, top.pitch};
        for (int tick = 1; tick < JUMP_TELLY_PLACE_TICKS; tick++) {
            sim.tick();
            if (sim.onGround
                    || sim.isCollidedHorizontally
                    || sim.getEntityBoundingBox().minY < this.jumpTellyFeetY + 1) {
                break;
            }
            if (this.aimTellySweep(sim, end, forward, current, item, obstruction, delayed, TELLY_SWEEP_TURN) != null) {
                return true;
            }
        }
        return false;
    }

    private Vec3d tellyEyes(SimulatedPlayer sim) {
        return sim.getPos().add(0.0, mc.player.getEyeHeight(), 0.0);
    }

    private void previewBlock(SimulatedPlayer sim, Target target, BlockPos center, BlockItem item) {
        Vec3d pos = sim.getPos();
        Input input = this.jumpTellyMovement(target.yaw, center, pos.x, pos.z);
        sim.movementInput.movementForward = input.movementForward;
        sim.movementInput.movementSideways = input.movementSideways;
        sim.rotationYaw = target.yaw;
        sim.rotationPitch = target.pitch;
        sim.setBlockState(target.placedPos, item.getBlock().defaultState());
    }

    private TellyPlacement.Landing predictTellySweep(SimulatedPlayer sim, Target target, BlockItem item) {
        if (sim.getEntityBoundingBox().intersects(blockBox(target.placedPos))) {
            return null;
        }
        this.previewBlock(sim, target, target.placedPos, item);
        TellyPlacement.Landing landing =
                TellyPlacement.predict(sim, this.jumpTellyFeetY + 1, JUMP_TELLY_LOOKAHEAD_TICKS, true);
        return landing != null && (landing.supported || landing.stepsFrom(target.placedPos) < landing.ticks)
                ? landing
                : null;
    }

    private boolean willLandOnJumpTellyBlock(Target target, BlockItem item) {
        Box playerBox = mc.player.getShape();
        int landingY = this.jumpTellyFeetY + 1;
        if (this.jumpTellyPlaced && this.tellyAim == null
                || playerBox.minY < landingY
                || playerBox.intersects(blockBox(target.placedPos))) {
            return false;
        }
        // The placement becomes the movement-centering target before the next physics step.
        SimulatedPlayer sim = this.newJumpTellySim(target.yaw, target.pitch, target.placedPos);
        sim.setBlockState(target.placedPos, item.getBlock().defaultState());
        TellyPlacement.Landing landing = TellyPlacement.predict(sim, landingY, JUMP_TELLY_PLACE_TICKS);
        return landing != null && landing.landsOver(target.placedPos) && landing.canCatch(target.placedPos);
    }

    private Integer accept(Target target, int tick) {
        this.ticksSincePlace = 0;
        this.targetYaw = target.yaw;
        this.targetPitch = target.pitch;
        this.predicted = target;
        return tick;
    }

    // ================================================================ geometry (PlacementFinder)

    private double distanceTo(Vec3d from, BlockPos pos, boolean horizontalOnly) {
        double radians = Math.toRadians(this.geometryYaw);
        double sx = pos.getX() + 0.5 - Math.sin(radians) * 0.2;
        double sy = pos.getY() + 0.5;
        double sz = pos.getZ() + 0.5 + Math.cos(radians) * 0.2;
        double dx = from.x - sx;
        double dz = from.z - sz;
        if (!horizontalOnly) {
            double dy = from.y - sy;
            return Math.sqrt(dx * dx + dy * dy + dz * dz);
        }
        return Math.sqrt(dx * dx + dz * dz);
    }

    private Target recompute(Target previous, RotFn fn) {
        if (previous == null) {
            return null;
        }
        if (!this.useRaycast()) {
            return previous;
        }
        LocalClientPlayerEntity player = mc.player;
        final float[] current = new float[] {this.serverYaw(), this.serverPitch()};
        RotFn filter = fn != null ? fn : ignored -> current;
        BlockPos target = previous.placedPos;
        if (this.stableYaw.isToggled()
                && this.yawOffset != null
                && player.onGround
                && !this.hasManualJumpInput()
                && !this.towering
                && !this.noAscendActive) {
            State self = new State(player);
            Target result = this.solve(self, Collections.singletonList(target), current, false, 0, filter);
            if (result != null) {
                return result;
            }
            return this.solve(self, Collections.singletonList(target), current, true, 0, filter);
        }
        Direction face = this.isJumpTellyStep(previous) ? Direction.UP : null;
        return this.findBestPlacement(player.getEyePosition(1.0F), target, current, filter, face);
    }

    private List<Candidate> findPlacementCandidates(Vec3d eyes, BlockPos pos, Direction requiredFace) {
        List<Candidate> candidates = new ArrayList<>();
        Box box = blockBox(pos);
        if (!mc.world.isUnobstructed(box, mc.player)) {
            return candidates;
        }
        if (getCollisionBox(pos) != null) {
            return candidates;
        }
        for (Direction facing : Direction.values()) {
            if (requiredFace != null && facing != requiredFace.getOpposite()) {
                continue;
            }
            BlockPos neighbour = pos.offset(facing);
            BlockState state = mc.world.getBlockState(neighbour);
            Block block = state.getBlock();
            if (!canReplace(block, neighbour)) {
                Box neighbourBox = block.getCollisionShape(mc.world, neighbour, state);
                if (neighbourBox != null) {
                    sampleFace(eyes, neighbourBox, facing, candidates);
                }
            }
        }
        return candidates;
    }

    private static void sampleFace(Vec3d eyes, Box box, Direction facing, List<Candidate> out) {
        Direction side = facing.getOpposite();
        double horizontalInset = Math.random() * 0.045 + 0.9;
        double verticalInset = Math.random() * 0.045 + 0.9;
        int xNormal = side.getOffsetX(), yNormal = side.getOffsetY(), zNormal = side.getOffsetZ();
        double midX = (box.minX + box.maxX) * 0.5;
        double midY = (box.minY + box.maxY) * 0.5;
        double midZ = (box.minZ + box.maxZ) * 0.5;
        double[] xs = faceSamples(box.minX, box.maxX, xNormal, horizontalInset);
        double[] ys = faceSamples(box.minY, box.maxY, yNormal, verticalInset);
        double[] zs = faceSamples(box.minZ, box.maxZ, zNormal, horizontalInset);
        for (double x : xs) {
            for (double y : ys) {
                for (double z : zs) {
                    if ((xNormal != 0 || Math.abs(x - midX) < 0.2)
                            && (yNormal != 0 || Math.abs(y - midY) < 0.2)
                            && (zNormal != 0 || Math.abs(z - midZ) < 0.2)) {
                        continue;
                    }
                    double dx = x - eyes.x;
                    double dy = y - eyes.y;
                    double dz = z - eyes.z;
                    double horizontal = Math.sqrt(dx * dx + dz * dz);
                    float yaw = (float) (Math.atan2(dz, dx) * 180.0 / Math.PI) - 90.0F;
                    float pitch = (float) -(Math.atan2(dy, horizontal) * 180.0 / Math.PI);
                    out.add(new Candidate(yaw, pitch));
                }
            }
        }
    }

    private static double[] faceSamples(double min, double max, int normal, double inset) {
        if (normal != 0) {
            return new double[] {normal > 0 ? max : min};
        }
        double low = 1.0 - inset + min;
        double span = (max - min) * inset + min - low;
        double[] samples = new double[8];
        for (int i = 0; i < samples.length; i++) {
            samples[i] = low + i * span / (samples.length - 1);
        }
        return samples;
    }

    private Target findBestPlacement(Vec3d eyes, BlockPos target, final float[] current, RotFn fn) {
        return this.findBestPlacement(eyes, target, current, fn, null);
    }

    private Target findBestPlacement(
            Vec3d eyes, BlockPos target, final float[] current, RotFn fn, Direction requiredFace) {
        return this.findBestPlacement(eyes, target, current, fn, requiredFace, null, hit -> true);
    }

    private Target findBestPlacement(
            Vec3d eyes,
            BlockPos target,
            float[] current,
            RotFn fn,
            Direction requiredFace,
            Box obstruction,
            Predicate<Target> valid) {
        List<Candidate> candidates = this.findPlacementCandidates(eyes, target, requiredFace);
        candidates.sort(Comparator.comparingDouble(c -> {
            float yawDelta = Math.abs(wrap(current[0] - c.yaw));
            float pitchDelta = Math.abs(current[1] - c.pitch);
            return pitchDelta * pitchDelta + yawDelta * yawDelta;
        }));
        Set<BlockPos> targets = Collections.singleton(target);
        for (Candidate candidate : candidates) {
            float[] rotation = {candidate.yaw, candidate.pitch};
            Target placement = this.raycastFace(
                    eyes, fn == null ? rotation : fn.apply(rotation), targets, requiredFace, obstruction);
            if (placement != null && valid.test(placement)) {
                return placement;
            }
        }
        return null;
    }

    private Target raycastFace(Vec3d eyes, float[] rotation, Set<BlockPos> targets, Direction face, Box obstruction) {
        Target hit = this.raycastPlacement(eyes, rotation, targets, null);
        return hit != null
                        && (face == null || hit.facing == face)
                        && (obstruction == null || obstruction.clip(eyes, hit.facePos) == null)
                ? hit
                : null;
    }

    private HitResult rayTrace(Vec3d eyes, float yaw, float pitch) {
        double reach = mc.interactionManager.getReach();
        Vec3d look = getRotationVector(pitch, yaw);
        Vec3d end = eyes.add(look.x * reach, look.y * reach, look.z * reach);
        return mc.world.rayTrace(eyes, end, false, false, true);
    }

    private Target raycastPlacement(Vec3d eyes, float[] rotation, Collection<BlockPos> targets, RotFn fn) {
        float[] rot = fn == null ? rotation : fn.apply(rotation);
        Target hit = this.traceTarget(eyes, rot[0], MathHelper.clamp(rot[1], -90.0F, 90.0F));
        return hit != null
                        && targets.contains(hit.placedPos)
                        && !hit.placedPos.equals(hit.pos)
                        && getCollisionBox(hit.pos) != null
                        && !hit.isInvalidHitVec()
                ? hit
                : null;
    }

    private Target traceTarget(Vec3d eyes, float yaw, float pitch) {
        HitResult hit = this.rayTrace(eyes, yaw, pitch);
        return hit != null && hit.type == HitResult.Type.BLOCK
                ? new Target(hit.getPos(), hit.face, hit.facePos, yaw, pitch)
                : null;
    }

    // ================================================================ stable yaw (RotationSolver)

    private Target solve(
            State player, Collection<BlockPos> positions, float[] current, boolean strict, int maxBlocks, RotFn fn) {
        int belowY = (int) Math.floor(mc.player.y) - 1;
        List<BlockPos> candidates = new ArrayList<>();
        for (BlockPos pos : positions) {
            if (pos.getY() != belowY || getCollisionBox(pos) != null) {
                continue;
            }
            if (!canReplace(pos)) {
                continue;
            }
            if (mc.world.isUnobstructed(blockBox(pos), mc.player)) {
                candidates.add(pos);
            }
        }
        if (candidates.isEmpty()) {
            return null;
        }
        float f1 = mc.player.yaw; // camera yaw
        List<Float> yaws = new ArrayList<>(8);
        for (int i = 0; i < 8; i++) {
            yaws.add(f1 + i * 45.0F);
        }
        float moveYaw = this.getMovementDirection(f1);
        boolean moveDiagonal = isDiagonalYaw(moveYaw);
        boolean f1Diagonal = isDiagonalYaw(f1);
        float preferredYaw = this.yawOffset != null ? f1 + this.yawOffset : current[0];
        float axisDeviation = wrap(moveYaw - Math.round(moveYaw / 90.0F) * 90.0F);
        float backward = moveYaw + 180.0F;
        float backwardDelta = wrap(backward - f1);
        float absDeviation = Math.abs(axisDeviation);
        float diagonalTarget =
                absDeviation <= 1.0F ? preferredYaw : Math.round((backward - 45.0F) / 90.0F) * 90.0F + 45.0F;
        float nearest45 = Math.round(backwardDelta / 45.0F) * 45.0F + f1;
        boolean notF1Diagonal = !f1Diagonal;
        final float preferredYawF = preferredYaw;
        final Float offset = this.yawOffset;
        Comparator<Float> order = Comparator.<Float>comparingDouble(yaw -> {
                    if (strict && offset != null) {
                        return Math.abs(wrap(preferredYawF - yaw));
                    }
                    return 0.0;
                })
                .thenComparingInt(yaw -> {
                    if (moveDiagonal && Math.abs(wrap(yaw - nearest45)) < 0.01F) {
                        return -1;
                    }
                    float relative = (yaw - f1) % 360.0F;
                    if (relative < 0.0F) {
                        relative += 360.0F;
                    }
                    boolean oddMultiple = angularDistance(relative, 45.0F) <= 22.5F
                            || angularDistance(relative, 135.0F) <= 22.5F
                            || angularDistance(relative, 225.0F) <= 22.5F
                            || angularDistance(relative, 315.0F) <= 22.5F;
                    return oddMultiple == notF1Diagonal ? 0 : 1;
                })
                .thenComparingDouble(yaw -> Math.abs(wrap(diagonalTarget - yaw)))
                .thenComparingDouble(yaw -> Math.abs(wrap(preferredYawF - yaw)));
        yaws.sort(order);

        List<FaceBox> faces = new ArrayList<>();
        for (BlockPos candidate : candidates) {
            for (Direction facing : Direction.BY_ID_HORIZONTAL) {
                BlockPos neighbour = candidate.offset(facing);
                BlockState state = mc.world.getBlockState(neighbour);
                Box box = state.getBlock().getCollisionShape(mc.world, neighbour, state);
                if (box != null) {
                    faces.add(new FaceBox(box, facing.getOpposite()));
                }
            }
        }

        if (absDeviation > 7.5F) {
            if (strict && this.yawOffset != null) {
                yaws.removeIf(yaw -> Math.abs(wrap(yaw - nearest45)) < 0.01F);
                yaws.add(0, nearest45);
            }
        } else {
            yaws.removeIf(yaw -> Math.abs(wrap(yaw - nearest45)) < 0.01F);
        }

        float yawDelta = wrap(preferredYaw - f1);
        if (this.yawOffset != null && !strict && !yaws.isEmpty()) {
            float chosen;
            if (!moveDiagonal) {
                float snapped = Math.round(yawDelta / 45.0F) * 45.0F + f1;
                boolean useSnapped = false;
                if (absDeviation > 7.5F || Math.abs(wrap(snapped - nearest45)) >= 0.01F) {
                    useSnapped = isDiagonalYaw(snapped - f1) == notF1Diagonal;
                }
                chosen = useSnapped ? snapped : yaws.get(0);
            } else {
                chosen = nearest45;
            }
            yaws.clear();
            yaws.add(chosen);
        }

        Target result = null;
        float chosenYaw = 0.0F;
        boolean fromCurrent = false;
        boolean tryCandidates = false;
        if (strict && this.yawOffset != null) {
            float diff = wrap(preferredYaw - current[0]);
            if (45.0F > Math.abs(diff)) {
                result = this.solvePitch(player, candidates, faces, current, fn, current[0]);
                if (result != null) {
                    fromCurrent = true;
                    chosenYaw = current[0];
                } else {
                    tryCandidates = true;
                }
            } else {
                tryCandidates = true;
            }
        }
        if (result == null && tryCandidates) {
            List<Candidate> rotations = new ArrayList<>();
            for (BlockPos candidate : candidates) {
                rotations.addAll(this.findPlacementCandidates(player.eyes(), candidate, null));
            }
            rotations.removeIf(c -> Math.abs(wrap(preferredYawF - c.yaw)) >= 45.0F);
            rotations.sort(Comparator.<Candidate>comparingDouble(c -> Math.abs(wrap(current[0] - c.yaw)))
                    .thenComparingDouble(c -> Math.abs(current[1] - c.pitch)));
            for (Candidate candidate : rotations) {
                Target ray = this.raycastPlacement(
                        player.eyes(), new float[] {candidate.yaw, candidate.pitch}, candidates, fn);
                if (ray != null && ray.facing != Direction.UP && ray.facing != Direction.DOWN) {
                    result = ray;
                    fromCurrent = true;
                    chosenYaw = candidate.yaw;
                    break;
                }
            }
        }
        if (result == null) {
            for (Float yaw : yaws) {
                result = this.solvePitch(player, candidates, faces, current, fn, yaw);
                if (result != null) {
                    fromCurrent = false;
                    chosenYaw = yaw;
                    break;
                }
            }
        }
        if (result == null) {
            return null;
        }
        if (fn == null && strict && this.yawOffset != null) {
            if (maxBlocks > this.simulateRotationTicks(new float[] {result.yaw, result.pitch}) + this.getExtend()) {
                return null;
            }
        }
        float difference = wrap(preferredYaw - chosenYaw);
        boolean farFromPreferred = Math.abs(difference) > 0.01F && 45.0F > Math.abs(difference);
        if (this.yawOffset == null) {
            farFromPreferred = false;
        }
        if (farFromPreferred || fromCurrent) {
            return result;
        }
        if (!moveDiagonal && this.yawOffset != null && Math.abs(wrap(chosenYaw - nearest45)) < 0.01F) {
            return result;
        }
        this.yawOffset = wrap(chosenYaw - f1);
        return result;
    }

    private Target solveAlongPath(
            State player, List<BlockPos> blocks, List<Vec3d> path, float[] current, boolean strict, int maxBlocks) {
        int belowY = (int) Math.floor(mc.player.y) - 1;
        Box gap = null;
        for (Vec3d position : path) {
            Box candidateGap = new Box(
                    position.x - 0.3F,
                    belowY + 0.99,
                    position.z - 0.3F,
                    position.x + 0.3F,
                    belowY + 1.0,
                    position.z + 0.3F);
            if (!isColliding(candidateGap)) {
                gap = candidateGap;
                break;
            }
        }
        if (gap == null) {
            return null;
        }
        List<BlockPos> nearby = new ArrayList<>();
        for (BlockPos pos : blocks) {
            if (gap.intersects(blockBox(pos))) {
                nearby.add(pos);
            }
        }
        if (nearby.isEmpty()) {
            for (BlockPos pos : blocks) {
                if (pos.getY() != belowY) {
                    continue;
                }
                BlockState state = mc.world.getBlockState(pos);
                Block block = state.getBlock();
                if (block.getCollisionShape(mc.world, pos, state) != null || !canReplace(block, pos)) {
                    continue;
                }
                for (Direction facing : Direction.BY_ID_HORIZONTAL) {
                    BlockPos shifted = pos.offset(facing);
                    if (!gap.intersects(blockBox(shifted))) {
                        continue;
                    }
                    if (canReplace(shifted)) {
                        nearby.add(pos);
                        break;
                    }
                }
            }
        }
        return this.solve(player, nearby, current, strict, maxBlocks, null);
    }

    private Target solvePitch(
            State player, Collection<BlockPos> positions, List<FaceBox> faces, float[] current, RotFn fn, float yaw) {
        float yawDelta = wrap(yaw - this.serverYaw());
        float basePitch = MathHelper.clamp(current[1], 0.0F, 90.0F);
        double reach = mc.interactionManager.getReach();
        float lookYaw = yawDelta + this.serverYaw();
        double playerX = player.x;
        double eyeY = player.y + mc.player.getEyeHeight();
        double playerZ = player.z;
        Vec3d look = getRotationVector(0.0F, lookYaw);
        double dx = reach * look.x;
        double dy = reach * look.y;
        double dz = reach * look.z;
        List<Float> pitches = new ArrayList<>();
        pitches.add(basePitch);
        for (FaceBox face : faces) {
            Box box = face.box;
            double centerY = (box.minY + box.maxY) * 0.5;
            Vec3d start = new Vec3d(playerX, centerY, playerZ);
            Vec3d end = new Vec3d(playerX + dx, centerY + dy, playerZ + dz);
            HitResult hit = box.clip(start, end);
            if (hit == null || hit.face != face.facing) {
                continue;
            }
            float distF = (float) Math.sqrt((hit.facePos.x - playerX) * (hit.facePos.x - playerX)
                    + (hit.facePos.z - playerZ) * (hit.facePos.z - playerZ));
            if (0.0F >= distF || distF >= (float) reach) {
                continue;
            }
            float lo = Math.max(0.0F, (float) Math.toDegrees(Math.atan2(eyeY - box.maxY, distF)));
            float upperByBox = (float) Math.toDegrees(Math.atan2(eyeY - box.minY, distF));
            float upperByReach = (float) Math.toDegrees(Math.acos(distF / reach));
            float hi = Math.min(upperByBox, upperByReach);
            if (lo >= hi) {
                continue;
            }
            float margin = Math.min((hi - lo) * 0.1F, 0.05F);
            float hiInner = hi - margin;
            float loInner = lo + margin;
            float firstPitch = loInner > basePitch ? loInner : basePitch > hiInner ? hiInner : basePitch;
            pitches.add(firstPitch);
            float span = hiInner - loInner;
            for (int i = 0; i <= 8; i++) {
                pitches.add(span * i / 8.0F + loInner);
            }
        }
        pitches.sort(Comparator.comparingDouble(p -> Math.abs(p - basePitch)));
        for (Float pitch : pitches) {
            Target ray = this.raycastPlacement(player.eyes(), new float[] {lookYaw, pitch}, positions, fn);
            if (ray != null && ray.facing != Direction.UP && ray.facing != Direction.DOWN) {
                return ray;
            }
        }
        return null;
    }

    // ================================================================ render

    @SubscribeEvent
    public void onRenderWorld(RenderWorldLastEvent e) {
        if (!Utils.nullCheck() || !this.blockPlacements.isToggled() || this.renderedPlacement == null) {
            return;
        }
        RenderUtils.renderBlock(this.renderedPlacement.placedPos, 0x3CC87820, true, true);
        RenderUtils.renderBlock(this.renderedPlacement.pos, 0x3C0ADC20, true, true);
    }

    @SubscribeEvent
    public void onRenderOverlay(ForgeEvents.TickEvent.RenderTickEvent e) {
        // Feral has no RenderGameOverlayEvent: drawn at the end of the render tick (like Scaffold's block count).
        if (e.phase != ForgeEvents.TickEvent.Phase.END
                || !Utils.nullCheck()
                || mc.options.hideGui
                || !this.blockCount.isToggled()
                || mc.screen != null) {
            return;
        }
        Window sr = new Window(mc);
        int count = this.getBlockCount();
        String text = count + " blocks";
        int color = count > 64 ? 0xFF55FF55 : count > 16 ? 0xFFFFFF55 : 0xFFFF5555;
        mc.textRenderer.drawWithShadow(
                text,
                sr.getWidth() / 2.0F - mc.textRenderer.getWidth(text) / 2.0F,
                sr.getHeight() / 2.0F + 12.0F,
                color);
    }

    // ================================================================ world helpers

    private static boolean canReplace(BlockPos pos) {
        return canReplace(mc.world.getBlockState(pos).getBlock(), pos);
    }

    private static boolean canReplace(Block block, BlockPos pos) {
        return block instanceof LiquidBlock || block.canBeReplaced(mc.world, pos);
    }

    private static Box getCollisionBox(BlockPos pos) {
        BlockState state = mc.world.getBlockState(pos);
        return state.getBlock().getCollisionShape(mc.world, pos, state);
    }

    private static boolean hasCollision(BlockPos pos) {
        Box box = getCollisionBox(pos);
        return box != null && box.maxY - box.minY != 0.0;
    }

    private static boolean isColliding(Box box) {
        for (int x = MathHelper.floor(box.minX); x < MathHelper.floor(box.maxX + 1.0); x++) {
            for (int z = MathHelper.floor(box.minZ); z < MathHelper.floor(box.maxZ + 1.0); z++) {
                for (int y = MathHelper.floor(box.minY) - 1; y < MathHelper.floor(box.maxY + 1.0); y++) {
                    BlockPos pos = new BlockPos(x, y, z);
                    BlockState state = mc.world.getBlockState(pos);
                    List<Box> collisions = new ArrayList<>(1);
                    state.getBlock().addCollisions(mc.world, pos, state, box, collisions, null);
                    if (!collisions.isEmpty()) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static Box blockBox(BlockPos pos) {
        return new Box(pos.getX(), pos.getY(), pos.getZ(), pos.getX() + 1.0, pos.getY() + 1.0, pos.getZ() + 1.0);
    }

    private static Box playerBoundsAt(Vec3d position) {
        return new Box(
                position.x - 0.3F,
                position.y,
                position.z - 0.3F,
                position.x + 0.3F,
                position.y + 1.8F,
                position.z + 0.3F);
    }

    private static Vec3d getRotationVector(float pitch, float yaw) {
        float f = MathHelper.cos(-yaw * 0.017453292F - (float) Math.PI);
        float f1 = MathHelper.sin(-yaw * 0.017453292F - (float) Math.PI);
        float f2 = -MathHelper.cos(-pitch * 0.017453292F);
        float f3 = MathHelper.sin(-pitch * 0.017453292F);
        return new Vec3d(f1 * f2, f3, f * f2);
    }

    private static float yawBetween(Vec3d target, Vec3d origin) {
        double x = target.x - origin.x;
        double z = target.z - origin.z;
        return (float) (Math.atan2(z, x) * 180.0 / Math.PI - 90.0);
    }

    private static boolean isDiagonalYaw(float yaw) {
        float normalized = yaw % 360.0F;
        if (normalized < 0.0F) {
            normalized += 360.0F;
        }
        for (float diagonal : new float[] {45.0F, 135.0F, 225.0F, 315.0F}) {
            float delta = Math.abs(normalized - diagonal);
            if (Math.min(delta, 360.0F - delta) <= 22.5F) {
                return true;
            }
        }
        return false;
    }

    private static float angularDistance(float a, float b) {
        float d = Math.abs(a - b);
        return Math.min(d, 360.0F - d);
    }

    private static float randomFloat(float min, float max) {
        return min + RANDOM.nextFloat() * (max - min);
    }

    // ================================================================ small types

    private interface RotFn {
        float[] apply(float[] rotation);
    }

    private interface RotModel {
        float[] apply(float[] from, float[] to);
    }

    private static final class Instant implements RotModel {
        static final Instant INSTANCE = new Instant();

        @Override
        public float[] apply(float[] from, float[] to) {
            return new float[] {from[0] + wrap(to[0] - from[0]), to[1]};
        }
    }

    // Adjust: RotationMode factories (rotation/RotationMode.java)
    private RotModel createSettingModel() {
        double max = this.maxAngle.getInput();
        switch ((int) this.rotationMode.getInput()) {
            case ROTATION_MODE_LINEAR:
                return new LinearAngle(max + randomFloat(0.01F, 0.05F));
            case ROTATION_MODE_DISTRIBUTED:
                return Distributed.INSTANCE;
            case ROTATION_MODE_STEP:
                return new Step(max, Math.min(Math.max(max - 5.0, 5.0), this.stepAngle.getInput()));
            case ROTATION_MODE_ORGANIC:
                return new Organic(max, this.driftIntensity.getInput(), this.jitterIntensity.getInput());
            default:
                return Instant.INSTANCE;
        }
    }

    // Adjust: LinearRotationModel, limits yaw and pitch together
    private static final class LinearAngle implements RotModel {
        private final double speed;

        LinearAngle(double speed) {
            this.speed = speed;
        }

        @Override
        public float[] apply(float[] from, float[] to) {
            float dx = wrap(to[0] - from[0]);
            float dy = to[1] - from[1];
            float length = (float) Math.sqrt(dx * dx + dy * dy);
            if (length == 0.0F) {
                return new float[] {from[0] + dx, from[1] + dy};
            }
            double maxYaw = Math.abs(dx / length) * this.speed;
            double maxPitch = Math.abs(dy / length) * this.speed;
            return new float[] {
                from[0] + (float) Math.max(-maxYaw, Math.min(maxYaw, dx)),
                from[1] + (float) Math.max(-maxPitch, Math.min(maxPitch, dy))
            };
        }
    }

    // Adjust: RandomizedLinearRotationModel ("Step"): instant below the threshold, otherwise stops short by residual
    private static final class Step implements RotModel {
        private final double threshold;
        private final double residual;

        Step(double threshold, double residual) {
            this.threshold = threshold;
            this.residual = residual;
        }

        @Override
        public float[] apply(float[] from, float[] to) {
            float distance = Math.abs(wrap(from[0] - to[0]));
            if (distance <= this.threshold) {
                return Instant.INSTANCE.apply(from, to);
            }
            return new LinearAngle(distance - this.residual + randomFloat(0.01F, 0.05F)).apply(from, to);
        }
    }

    // Adjust: DistributedRotationModel, speed scales with the angle, faster after repeated corrections
    private static final class Distributed implements RotModel {
        static final Distributed INSTANCE = new Distributed();
        private long lastBig;
        private float corrections;

        @Override
        public float[] apply(float[] from, float[] to) {
            float yaw = Math.abs(wrap(from[0] - to[0]));
            float pitch = Math.abs(from[1] - to[1]);
            long now = System.currentTimeMillis();
            this.corrections = now - this.lastBig < 70L ? this.corrections + 1.0F : 0.0F;
            if (yaw > 11.0F) {
                this.lastBig = now;
            }
            float extra = this.corrections <= 5.0F ? this.corrections * 8.0F : 40.0F;
            float base = (1.0F - yaw / 360.0F) * 35.0F + 57.0F + extra;
            double yawSpeed = Math.max(yaw / 317.0F * base, 8.5 + 2.5 * (Math.random() - 0.5));
            double pitchSpeed = Math.max(pitch / 75.0F * base, 3.5 + 0.5 * (Math.random() - 0.5));
            yawSpeed += randomFloat(0.01F, 0.05F);
            pitchSpeed += randomFloat(0.01F, 0.05F);
            float[] yawStep = new LinearAngle(yawSpeed).apply(from, to);
            float[] pitchStep = new LinearAngle(pitchSpeed).apply(from, to);
            return new float[] {yawStep[0], pitchStep[1]};
        }
    }

    // Adjust: OrganicRotationModel, linear step plus sine drift and random jitter (new instance per tick like Adjust)
    private static final class Organic implements RotModel {
        private final double speed;
        private final double drift;
        private final double jitter;

        Organic(double speed, double drift, double jitter) {
            this.speed = speed;
            this.drift = drift;
            this.jitter = jitter;
        }

        @Override
        public float[] apply(float[] from, float[] to) {
            java.util.Random rng = new java.util.Random();
            double yawFrequency1 = rng.nextDouble() * 0.3 + 0.1;
            double yawFrequency2 = rng.nextDouble() * 0.5 + 0.5;
            double pitchFrequency1 = rng.nextDouble() * 0.3 + 0.1;
            double pitchFrequency2 = rng.nextDouble() * 0.5 + 0.5;
            double yawPhase1 = rng.nextDouble() * Math.PI * 2.0;
            double yawPhase2 = rng.nextDouble() * Math.PI * 2.0;
            double pitchPhase1 = rng.nextDouble() * Math.PI * 2.0;
            double pitchPhase2 = rng.nextDouble() * Math.PI * 2.0;
            float dx = wrap(to[0] - from[0]);
            float dy = to[1] - from[1];
            double distance = Math.hypot(dx, dy);
            if (this.drift > distance) {
                return new float[] {from[0] + dx, from[1] + dy};
            }
            if (distance > 0.0) {
                float yawLimit = (float) (Math.abs(dx) / distance * this.speed);
                float pitchLimit = (float) (Math.abs(dy) / distance * this.speed);
                dx = Math.max(-yawLimit, Math.min(yawLimit, dx));
                dy = Math.max(-pitchLimit, Math.min(pitchLimit, dy));
            }
            double time = 1.0;
            double yawWave = Math.sin(time * yawFrequency1 + yawPhase1)
                    + randomFloat(0.45F, 0.55F) * Math.sin(time * yawFrequency2 + yawPhase2);
            double pitchWave = Math.sin(time * pitchFrequency1 + pitchPhase1)
                    + randomFloat(0.45F, 0.55F) * Math.sin(time * pitchFrequency2 + pitchPhase2);
            float yawJitter = (float) ((rng.nextDouble() * 2.0 - 1.0) * this.jitter);
            float pitchJitter = (float) ((rng.nextDouble() * 2.0 - 1.0) * this.jitter);
            return new float[] {
                (float) (yawWave * this.drift) + dx + yawJitter + from[0],
                (float) (pitchWave * this.drift) + dy + pitchJitter + from[1]
            };
        }
    }

    // Adjust: ScaffoldLinearRotationModel, limits the yaw step only
    private static final class Linear implements RotModel {
        private final double speed;

        Linear(double speed) {
            this.speed = speed + randomFloat(0.01F, 0.05F);
        }

        @Override
        public float[] apply(float[] from, float[] to) {
            float dx = wrap(to[0] - from[0]);
            float dy = to[1] - from[1];
            double length = Math.sqrt(dx * dx + dy * dy);
            if (length == 0.0) {
                return new float[] {from[0] + dx, from[1] + dy};
            }
            double maxYaw = Math.abs(dx / length) * this.speed;
            double yaw = Math.max(-maxYaw, Math.min(maxYaw, dx));
            return new float[] {(float) yaw + from[0], from[1] + dy};
        }
    }

    // Adjust: ScaffoldWeightedRotationModel
    private static final class Weighted implements RotModel {
        private final float factor;

        Weighted(float[] weights, int remainingTicks) {
            float sum = 0.0F;
            for (int i = weights.length - remainingTicks; i < weights.length; i++) {
                sum += weights[i];
            }
            this.factor = weights[weights.length - remainingTicks] / sum;
        }

        @Override
        public float[] apply(float[] from, float[] to) {
            return new float[] {from[0] + wrap(to[0] - from[0]) * this.factor, from[1] + (to[1] - from[1]) * this.factor
            };
        }
    }

    private static final class Candidate {
        final float yaw;
        final float pitch;

        Candidate(float yaw, float pitch) {
            this.yaw = yaw;
            this.pitch = pitch;
        }
    }

    private static final class Sweep {
        final Target target;
        final boolean ready;

        Sweep(Target target, boolean ready) {
            this.target = target;
            this.ready = ready;
        }
    }

    /** One aim profile from the grounded handoff through the end of the jump. */
    private static final class TellyAim {
        final boolean correcting;
        final float forwardYaw;
        final float forwardPitch;
        final float placementYaw;
        final float placementPitch;
        BlockPos foundation;
        final List<BlockPos> raisedBlocks = new ArrayList<>(4);
        Direction takeoffDirection;
        boolean capPlaced;
        Box airborneFootprint;

        TellyAim(float pitch, boolean correcting) {
            this.correcting = correcting;
            float yawRange = correcting ? 0.4F : 1.2F;
            float pitchRange = correcting ? 2.5F : 6.0F;
            this.forwardYaw = randomFloat(-yawRange, yawRange);
            this.forwardPitch = randomFloat(Math.max(-88.0F, pitch - pitchRange), Math.min(88.0F, pitch + pitchRange));
            this.placementYaw = randomFloat(-4.0F, 4.0F);
            this.placementPitch = randomFloat(-4.0F, 4.0F);
        }

        boolean isOpening() {
            return this.foundation == null && this.raisedBlocks.isEmpty();
        }
    }

    private static final class FaceBox {
        final Box box;
        final Direction facing;

        FaceBox(Box box, Direction facing) {
            this.box = box;
            this.facing = facing;
        }
    }

    private static final class Target {
        final BlockPos pos;
        final Direction facing;
        final Vec3d facePos;
        final float yaw;
        final float pitch;
        final BlockPos placedPos;

        Target(BlockPos pos, Direction facing, Vec3d facePos, float yaw, float pitch) {
            this.pos = pos;
            this.facing = facing;
            this.facePos = facePos;
            this.yaw = yaw;
            this.pitch = pitch;
            this.placedPos = canReplace(pos) ? pos : pos.offset(facing);
        }

        boolean sameFace(Target target) {
            return target != null && this.facing == target.facing && this.pos.equals(target.pos);
        }

        boolean isInvalidHitVec() {
            double x = this.facePos.x - this.pos.getX();
            double y = this.facePos.y - this.pos.getY();
            double z = this.facePos.z - this.pos.getZ();
            if (x < 0 || x > 1 || y < 0 || y > 1 || z < 0 || z > 1) {
                return true;
            }
            switch (this.facing) {
                case NORTH:
                    return z != 0;
                case EAST:
                    return x != 1;
                case SOUTH:
                    return z != 1;
                case WEST:
                    return x != 0;
                case UP:
                    return y != 1;
                case DOWN:
                    return y != 0;
                default:
                    return false;
            }
        }
    }

    private static final class Record {
        final BlockPos pos;
        final Vec3d playerPos;
        final int slot;
        final long time = System.currentTimeMillis();
        boolean confirmed;

        Record(BlockPos pos, Vec3d playerPos, int slot) {
            this.pos = pos;
            this.playerPos = playerPos;
            this.slot = slot;
        }
    }

    // snapshot of the real or a simulated player
    private static final class State {
        final double x;
        final double y;
        final double z;
        final boolean onGround;
        final double velocityY;
        final float fallDistance;

        State(LocalClientPlayerEntity player) {
            this.x = player.x;
            this.y = player.y;
            this.z = player.z;
            this.onGround = player.onGround;
            this.velocityY = player.velocityY;
            this.fallDistance = player.fallDistance;
        }

        State(SimulatedPlayer sim) {
            Vec3d pos = sim.getPos();
            this.x = pos.x;
            this.y = pos.y;
            this.z = pos.z;
            this.onGround = sim.onGround;
            this.velocityY = sim.motionY;
            this.fallDistance = sim.fallDistance;
        }

        Vec3d pos() {
            return new Vec3d(this.x, this.y, this.z);
        }

        Vec3d eyes() {
            return new Vec3d(this.x, this.y + mc.player.getEyeHeight(), this.z);
        }
    }
}
