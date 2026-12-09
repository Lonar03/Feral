// Ported from Adjust (openadjust, github.com/yxzeroo/openadjust), modified for Feral
// Source: module/impl/movement/scaffold/* (ScaffoldModule, HypixelScaffoldMode, NormalScaffoldMode, PlacementPredictor,
// PlacementFinder, RotationSolver, PlacementTracker, SafeWalkHelper and the rotation models).
// Differences: rotations go through our RotationHelper (always with movement fix), the simulation uses our
// SimulatedPlayer, Rewound/NCP modes, binds, fake clicks and the inbound packet hold while towering are left out.
package pool.party.feral.module.impl.player;

import static pool.party.feral.utility.BuilderPlacer.blockBox;
import static pool.party.feral.utility.BuilderPlacer.rayTrace;
import static pool.party.feral.utility.RotationUtils.getVectorForRotation;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;
import net.minecraft.block.AbstractPressurePlateBlock;
import net.minecraft.block.Block;
import net.minecraft.block.Blocks;
import net.minecraft.block.FallingBlock;
import net.minecraft.block.FenceBlock;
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
import net.minecraft.network.packet.c2s.play.PlayerMoveC2SPacket;
import net.minecraft.network.packet.c2s.play.PlayerUseC2SPacket;
import net.minecraft.network.packet.s2c.play.BlockUpdateS2CPacket;
import net.minecraft.network.packet.s2c.play.BlocksUpdateS2CPacket;
import net.minecraft.network.packet.s2c.play.BlocksUpdateS2CPacket.BlockUpdate;
import net.minecraft.network.packet.s2c.play.PlayerMoveS2CPacket;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.HitResult;
import net.minecraft.world.WorldSettings;
import pool.party.feral.event.DispatchPacketEvent;
import pool.party.feral.event.PostMotionEvent;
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
import pool.party.feral.utility.BuilderPlacer;
import pool.party.feral.utility.RenderUtils;
import pool.party.feral.utility.RotationUtils;
import pool.party.feral.utility.SimulatedPlayer;
import pool.party.feral.utility.Utils;
import pool.party.feral.utility.scaffold.ScaffoldSupport;

public class ScaffoldAdjust extends Module {
    private static final int ROTATION_MODE_LINEAR = 0;
    private static final int ROTATION_MODE_DISTRIBUTED = 1;
    private static final int ROTATION_MODE_STEP = 2;
    private static final int ROTATION_MODE_ORGANIC = 3;
    private static final String[] MODES = new String[] {"Normal", "Hypixel"};
    private static final String[] TELLY_MODES = new String[] {"Standard", "Legit Telly"};
    private static final String[] NO_ASCEND_MODES = new String[] {"Flat", "Buffer"};
    private static final String[] ROTATION_MODES = new String[] {"Linear", "Distributed", "Step", "Organic", "Instant"};
    private static final String[] TOWER_MOVEMENTS = new String[] {"Normal", "Stop", "Center"};
    private static final float[] BACK_WEIGHTS = new float[] {0.17F, 0.66F, 0.17F};
    private static final float[] TELLY_BACK_WEIGHTS = new float[] {0.28F, 0.72F};
    private static final RotModel INSTANT_TURN = (from, to) -> new float[] {from[0] + wrap(to[0] - from[0]), to[1]};
    private static final RotModel TELLY_SWEEP_TURN = limitedTurn(24.0);
    private static final Direction[] TOP_FACE = {Direction.UP};
    private static final float[] FORWARD_WEIGHTS = new float[] {0.4F, 0.6F};
    private static final int JUMP_TELLY_APPROACH_TICKS = 5;
    private static final int JUMP_TELLY_PLACE_TICKS = 4;
    private static final int JUMP_TELLY_LOOKAHEAD_TICKS = 8;
    private static final int DIAGONAL_AIM_CHOICES = 4;
    // Both flights draw from this stack; the handoff does not stop to refill.
    private static final int DIAGONAL_TELLY_STOCK = 12;
    // Snap, snap, slow pair, snap, slow pair.
    private static final boolean[] DIAGONAL_SLOW_CLIMBS = {false, false, true, false, true};
    private static final int DIAGONAL_SLOW_OPENER = -1;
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

    private enum TellyHop {
        LEVEL,
        HANDOFF,
        RISE
    }

    private enum TellyRelease {
        NONE,
        STOPPED,
        OUT_OF_BLOCKS
    }

    private enum Turn {
        NONE,
        PLACEMENT,
        RETURNING,
        FORWARD
    }

    private enum SweepProof {
        RAY,
        PATH,
        TOUCHDOWN,
        FOOTING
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
    private BlockPos lastPlacedPos;
    private Target renderedPlacement;
    private PlacementPlan plan;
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
    private int originalSlot = -1;
    private int swappedSlot = -1;
    private int bridgeSlot = -1;
    private boolean manualHand;
    private int refillCount;
    // rotation that gets sent this tick (null = none requested)
    private float[] nextRotation;
    private boolean requested;
    private boolean returningTelly;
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
    private boolean finishingTelly;
    private boolean jumpHeld;
    private TellyRelease tellyRelease = TellyRelease.NONE;
    private TellyAim tellyAim;
    private int diagonalClimb;
    private Flick flatFlick;
    private float lastBridgeYaw = Float.NaN;
    private float bridgeTurn;
    // PlacementTracker
    private final Map<BlockPos, Record> records = new HashMap<>();
    private Target tellyBlockUse;
    private PlayerUseC2SPacket tellyUsePacket;
    private boolean tellyUseDispatched;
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
            this.targetYaw = this.isLegitTelly()
                    ? this.serverYaw()
                    : this.getMovementDirection(mc.player.yaw) - (RANDOM.nextFloat() - 0.5F + 180.0F);
            this.targetPitch = RotationUtils.serverRotations[1];
            this.baseY = (int) mc.player.y;
        } else {
            this.baseY = Integer.MAX_VALUE;
        }
    }

    @Override
    public void onDisable() {
        this.returnTellyAim();
        Stasis stasis = (Stasis) ModuleManager.getModule(Stasis.class);
        if (stasis != null && stasis.isEnabled() && stasis.isAuto()) {
            stasis.disable();
        }
        this.resetState();
        RotationHelper.get().forceMovementFix = false;
        if (mc.player != null && this.originalSlot >= 0 && mc.player.inventory.selectedSlot == this.swappedSlot) {
            mc.player.inventory.selectedSlot = this.originalSlot;
        }
        this.originalSlot = -1;
        this.swappedSlot = -1;
    }

    private void resetTellyAim() {
        this.jumpTellyApproach = false;
        this.jumpTellyPlayer = null;
        this.tellyAim = null;
        this.diagonalClimb = 0;
        this.flatFlick = null;
    }

    private void resetState() {
        this.resetTellyAim();
        this.resetTurn(Stage.NONE);
        this.lastGroundSupport = null;
        this.towering = this.placedUp = safeWalkRequest = false;
        this.unsneakTicks = 0;
        this.stopSneak();
        this.jumpTellyPlaced = false;
        this.finishingTelly = this.jumpHeld = false;
        this.tellyRelease = TellyRelease.NONE;
        this.lastBridgeYaw = Float.NaN;
        this.bridgeTurn = 0.0F;
        this.bridgeSlot = -1;
        this.manualHand = false;
        this.refillCount = 0;
        this.placeReady = false;
        this.ticksSincePlace = 100;
        this.placement = null;
        this.lastPlacedPos = null;
        this.renderedPlacement = null;
        this.plan = null;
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
        this.lastModel = null;
        this.records.clear();
        this.pendingPos = null;
        this.rejectTicks = 0;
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
        this.refillCount = 0;
        boolean continuingTelly = this.jumpTellyApproach
                || this.jumpTellyPlayer == player && player.onGround && player.y >= this.jumpTellyFeetY;
        this.jumpTellyApproach = false;
        boolean legitTelly = this.isLegitTelly();
        if (legitTelly) {
            this.updateBridgeHand(player);
        } else {
            this.bridgeSlot = -1;
            this.manualHand = false;
        }
        boolean moving = this.isMoving();
        boolean jump = mc.options.jumpKey.isPressed();
        if (!legitTelly
                || !this.canControlBridge()
                || this.jumpTellyPlayer != player && (moving || jump && !this.jumpHeld)) {
            this.finishingTelly = false;
        } else if (this.tellyAim != null && this.jumpTellyPlayer == player && !moving) {
            this.finishingTelly = true;
        }
        this.jumpHeld = jump;
        if (this.finishingTelly
                && player.onGround
                && this.jumpTellyPlayer == player
                && this.unsteadyFootprint(newSim(new Input())) == null) {
            this.jumpTellyPlayer = null;
        }
        boolean tellyFlight = this.isJumpTellyFlight();
        if (legitTelly && this.hasRunOutOfTellyStock(player, tellyFlight)) {
            this.tellyRelease = TellyRelease.OUT_OF_BLOCKS;
        } else {
            this.tellyRelease = this.finishingTelly && !tellyFlight ? TellyRelease.STOPPED : TellyRelease.NONE;
        }
        if (this.tellyRelease != TellyRelease.NONE) {
            this.releaseTelly();
            return;
        }
        boolean keepAim = this.keepDiagonalAim(player, legitTelly, tellyFlight);
        if (keepAim) {
            this.jumpTellyApproach = !tellyFlight;
        } else if (!tellyFlight) {
            LocalClientPlayerEntity previousTellyPlayer = this.jumpTellyPlayer;
            if (legitTelly && previousTellyPlayer == player && player.onGround && player.y == this.jumpTellyFeetY + 1) {
                this.finishTellyClimb();
            }
            boolean correct = previousTellyPlayer == player && this.needsTellyCorrection(player);
            this.jumpTellyPlayer = null;
            this.jumpTellyPlaced = false;
            this.jumpTellyApproach = this.approachesJumpTellyEdge(player, continuingTelly);
            if (!this.jumpTellyApproach || !legitTelly) {
                this.tellyAim = null;
                this.diagonalClimb = 0;
            } else if (this.tellyAim == null || previousTellyPlayer != null) {
                Float heading =
                        previousTellyPlayer == player && this.tellyAim != null ? this.tellyAim.flick.takeoffYaw : null;
                this.tellyAim = new TellyAim(correct, heading);
            }
        } else if (this.voidRescueActive()) {
            this.resetTellyAim();
            return;
        } else if (!legitTelly) {
            this.tellyAim = null;
            this.diagonalClimb = 0;
        }
        if (tellyFlight && this.tellyAim != null) {
            this.tellyAim.airborneFootprint = player.getShape();
        }
        if (!legitTelly || this.tellyAim != null || !this.canControlBridge() || !moving || this.handBusy(player)) {
            this.flatFlick = null;
        } else if (this.flatFlick == null) {
            this.flatFlick = new Flick(null);
        }
        float yaw = this.serverYaw();
        boolean trackTurn = this.flick() != null && !this.handBusy(player);
        float turn = trackTurn && !Float.isNaN(this.lastBridgeYaw) ? wrap(yaw - this.lastBridgeYaw) : 0.0F;
        this.bridgeTurn = !trackTurn || turn * this.bridgeTurn < 0.0F ? turn : this.bridgeTurn + turn;
        this.lastBridgeYaw = trackTurn ? yaw : Float.NaN;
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

    private void releaseTelly() {
        this.resetTellyAim();
        this.placement = null;
        this.plan = null;
        this.resetTurn(Stage.NONE);
        this.unsneakTicks = 0;
        this.noAscendActive = this.hasAngles = this.towering = safeWalkRequest = false;
        this.stopSneak();
        this.returnTellyAim();
    }

    private boolean keepDiagonalAim(LocalClientPlayerEntity player, boolean legit, boolean flight) {
        TellyAim aim = this.tellyAim;
        if (aim == null || aim.hop == null) {
            return false;
        }
        if (this.finishingTelly && flight && !this.voidRescueActive()) {
            return true;
        }
        if (!legit
                || !mc.options.jumpKey.isPressed()
                || !this.isJumpTellyAvailable()
                || !this.canPlaceNow()
                || aim.hop == TellyHop.LEVEL
                        && aim.runwayStart.equals(aim.foundation)
                        && !this.hasDiagonalStock(player.getDisplayItemInHand())
                || this.voidRescueActive()) {
            if (flight) {
                this.tellyAim = new TellyAim(aim.correcting, aim.flick.takeoffYaw);
            }
            return false;
        }
        if (flight) {
            return true;
        }
        if (this.jumpTellyPlayer == player
                && aim.hop == TellyHop.LEVEL
                && player.onGround
                && player.y == this.jumpTellyFeetY
                && this.levelHopContact(aim) > 0.0) {
            aim.hop = TellyHop.HANDOFF;
            aim.approach = null;
            return true;
        }
        return false;
    }

    private void finishTellyClimb() {
        TellyAim aim = this.tellyAim;
        if (aim == null || aim.flick.takeoffYaw == null) {
            return;
        }
        if (aim.takeoffDirection != null && raisedLandingOverlap(aim) > 0.0) {
            this.diagonalClimb = DIAGONAL_SLOW_OPENER;
        } else if (isOffAxis(aim.flick.takeoffYaw) && aim.hop == (this.isSlowDiagonalClimb() ? TellyHop.RISE : null)) {
            this.diagonalClimb = (this.diagonalClimb + 1) % DIAGONAL_SLOW_CLIMBS.length;
        }
    }

    private boolean isSlowDiagonalClimb() {
        return this.diagonalClimb == DIAGONAL_SLOW_OPENER || DIAGONAL_SLOW_CLIMBS[this.diagonalClimb];
    }

    private boolean needsTellyCorrection(LocalClientPlayerEntity player) {
        if (this.tellyAim == null || this.tellyAim.airborneFootprint == null || !player.onGround) {
            return false;
        }
        if (player.y == this.jumpTellyFeetY) {
            if (this.isLevelHop()) {
                return this.levelHopContact(this.tellyAim) < 0.05;
            }
            return true;
        }
        if (player.y != this.jumpTellyFeetY + 1) {
            return false;
        }
        // Only a narrow contact at touchdown counts. Forward motion afterward can leave the step normally.
        double overlap = raisedLandingOverlap(this.tellyAim);
        return overlap > 0.0 && overlap < 0.05;
    }

    private static double raisedLandingOverlap(TellyAim aim) {
        Box footprint = aim.airborneFootprint;
        if (footprint == null) {
            return 0.0;
        }
        double overlap = 0.0;
        for (BlockPos block : aim.raisedBlocks) {
            if (hasCollision(block)) {
                overlap = Math.max(overlap, landingOverlap(footprint, block));
            }
        }
        return overlap;
    }

    private double levelHopContact(TellyAim aim) {
        return aim.airborneFootprint != null && !aim.foundation.equals(aim.runwayStart) && hasCollision(aim.foundation)
                ? landingOverlap(aim.airborneFootprint, aim.foundation)
                : 0.0;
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
                && this.tellyEnabled()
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
        return this.tellyEnabled() && this.tellyMode.getInput() == 1.0;
    }

    private boolean tellyEnabled() {
        return this.isHypixel() && this.jumpTelly.isToggled() && this.rotationsEnabled.isToggled();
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
        if (!(continuing && this.isLegitTelly())
                && !this.isUsableBlock(player.getDisplayItemInHand())
                && (!this.changeSlot.isToggled() || this.bestBlockSlot() == -1)) {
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
        // An existing chain stays armed even if the final horizontal footprint still brushes the deck.
        return continuing || !hasFooting(next, level);
    }

    private boolean hasManualJumpInput() {
        // The bind arms the landing step, but the normal auto-jump still decides when to jump.
        return mc.options.jumpKey.isPressed() && !this.isJumpTellyActive();
    }

    boolean isJumpTellyFlight() {
        LocalClientPlayerEntity player = mc.player;
        return player != null
                && this.jumpTellyPlayer == player
                && (this.finishingTelly
                        ? player.y >= this.jumpTellyFeetY - 1
                        : !player.onGround && player.getShape().minY > this.jumpTellyFeetY)
                && this.isJumpTellyAvailable();
    }

    public boolean isJumpTellyActive() {
        return this.isJumpTellyFlight()
                || this.jumpTellyApproach
                        && mc.options.jumpKey.isPressed()
                        && this.isJumpTellyAvailable()
                        && mc.player.onGround;
    }

    public boolean isDiagonalHandoff() {
        return this.tellyAim != null
                && this.tellyAim.hop == TellyHop.RISE
                && this.isJumpTellyActive()
                && mc.player.onGround;
    }

    private boolean voidRescueActive() {
        Clutch clutch = (Clutch) ModuleManager.getModule(Clutch.class);
        return clutch != null && clutch.ownsVoidRescue();
    }

    private void onTick() {
        this.placement = null;
        this.removeExpired();
        this.noAscendActive = this.isNoAscendActive(true);
        boolean legit = this.isLegitTelly();
        this.plan = this.predict(new float[] {this.targetYaw, this.targetPitch});
        Integer ground = null;
        if (this.plan != null && this.plan.hasPlacement()) {
            ground = this.plan.wait;
            this.ticksSincePlace = 0;
            this.rememberAim(this.plan.target);
            if (this.plan.landingTicks > 0) {
                this.yawOffset = null;
            }
        }
        if (!legit) {
            this.updateSlotReadiness(this.selectBlock(ground != null && ground < 5, 1));
        }
        this.preparePlacement(ground, legit);
        int stock = legit ? this.bridgeRefillStock() : 0;
        Turn turn = this.planRotation(ground, stock, legit);
        if (this.isHypixel()) {
            this.stageTicks++;
            if (legit && (turn == Turn.PLACEMENT || turn == Turn.NONE)) {
                this.forwardTicks = 0;
            } else if (this.stage != Stage.BACK && this.stage != Stage.NONE) {
                this.forwardTicks++;
            }
        }
        if (this.placeReady && turn != Turn.PLACEMENT) {
            this.placement = this.recompute(this.placement, null);
        }
        if (turn == Turn.FORWARD) {
            if (this.flatFlick != null) {
                this.flatFlick.returned = true;
            }
            // PostMotion can refill after final ray validation, on a tick with no placement.
            this.refillCount = stock;
        }
    }

    private void preparePlacement(Integer ground, boolean legit) {
        if (!this.placeReady) {
            this.updateSafeWalk(null);
            return;
        }
        this.hasAngles = true;
        this.updateSafeWalk(ground);
        if (ground == null) {
            this.ticksSincePlace++;
        }
        if (!this.canPlaceNow()) {
            return;
        }
        LocalClientPlayerEntity player = mc.player;
        if (this.safeWalkEnabled.isToggled() && this.safeWalkSneak.isToggled()) {
            BlockPos below = new BlockPos(player.x, player.y - 1.0, player.z);
            if (mc.world.getBlockState(below).getBlock().canBeReplaced(mc.world, below)) {
                this.startSneak();
            }
        }
        if (ground != null
                && ground <= this.getExtend()
                && !(this.jumpTellyApproach
                        && (this.isStraightSprintTelly() || legit && !this.hasTellyTakeoffStock(player)))) {
            this.placement = this.renderedPlacement = this.plan.target;
        }
    }

    private Turn planRotation(Integer ground, int stock, boolean legit) {
        LocalClientPlayerEntity player = mc.player;
        boolean holdingAim = this.finishingTelly
                ? this.placement == null
                : this.tellyAim != null
                        && this.tellyAim.hop != null
                        && (this.tellyAim.hop != TellyHop.RISE || !this.jumpTellyPlaced);
        boolean flatRefill = stock > 0 && this.placement == null && this.canReturnOnRunway(ground, true);
        if (!this.rotationsEnabled.isToggled()
                || legit && this.handBusy(player)
                || !(this.isRotationWindowActive() || flatRefill || holdingAim || legit && this.jumpTellyApproach)) {
            return Turn.NONE;
        }

        boolean swept = this.plan != null && this.plan.swept;
        boolean tellyTarget = swept || this.placement != null && this.plan.landingTicks > 0;
        boolean needsBackTurn = tellyTarget && (this.tellyAim != null || !this.isJumpTellyStep(this.placement));
        if (holdingAim && this.stage != Stage.BACK) {
            this.resetTurn(Stage.BACK);
        }
        boolean lookForward = !holdingAim && this.shouldLookForward(needsBackTurn);
        boolean canFaceForward = player.onGround || this.willLandOnBlock() || lookForward;
        if (player.onGround) {
            this.firstTurn = true;
        }
        boolean forward = this.shouldRotateForward(!canFaceForward);
        boolean sprintReturn = forward && canFaceForward;
        if (swept && (!this.plan.hasPlacement() || this.placement != null)) {
            Target aim = this.plan.target;
            // Ready and queued rays already include the sweep's turn limit.
            this.rotateTo(INSTANT_TURN, aim.yaw, aim.pitch);
            if (!this.plan.hasPlacement()) {
                this.targetYaw = this.nextRotation[0];
                this.targetPitch = this.nextRotation[1];
            }
            return Turn.PLACEMENT;
        }
        if (holdingAim) {
            this.rotateTo(INSTANT_TURN, this.serverYaw(), this.serverPitch());
            return Turn.PLACEMENT;
        }
        if (!flatRefill && !sprintReturn && this.trackFlatPlacement(ground)) {
            return Turn.PLACEMENT;
        }
        if (!tellyTarget
                && (this.flatFlick == null || this.placement == null)
                && (flatRefill
                        || sprintReturn
                        || this.canReturnWithoutSprint()
                        || this.canReturnOnRunway(ground, false))) {
            boolean walking = this.flatFlick != null && !flatRefill && !sprintReturn;
            boolean initialRefill = stock > 0 && !this.placeReady && this.jumpTellyApproach;
            this.rotateTowardsMovement(
                    flatRefill || initialRefill ? INSTANT_TURN : this.getForwardRotationModel(), walking, stock > 0);
            if (this.canTurnAwayFromTelly()) {
                this.fastForward = true;
                float remaining = Math.abs(wrap(this.nextRotation[0] - this.lastForwardYaw));
                // A diagonal return can refill anywhere in the native input's forward sector.
                boolean diagonalRefill = stock > 0
                        && player.onGround
                        && this.tellyAim != null
                        && isOffAxis(this.lastForwardYaw)
                        && remaining < 22.5F;
                return !walking && (remaining < 2.0F || diagonalRefill) ? Turn.FORWARD : Turn.RETURNING;
            }
            this.resetTurn(Stage.BACK);
            this.fastForward = false;
            if (this.flatFlick == null) {
                this.rotateTo(INSTANT_TURN, this.serverYaw(), this.serverPitch());
            } else if (!this.trackFlatPlacement(ground)) {
                this.rotateToPlacement(false);
            }
            return Turn.PLACEMENT;
        }
        if (!forward) {
            this.fastForward = false;
        }
        boolean snapGuard = this.snap.isToggled() && !this.isHypixel();
        if (snapGuard && this.placement == null) {
            return Turn.NONE;
        }
        this.rotateToPlacement(snapGuard);
        return Turn.PLACEMENT;
    }

    // Place with the rotation that gets sent this tick.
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
        boolean legit = this.isLegitTelly();
        if (legit
                && (target.isInvalidHitVec()
                        || canReplace(target.pos)
                        || BlockUtils.isInteractable(
                                mc.world.getBlockState(target.pos).getBlock())
                        || !canReplace(target.placedPos))) {
            return;
        }
        if (!BlockUtils.canPlaceBlockOnSide(held, target.pos, target.facing)) {
            return;
        }
        BlockItem item = (BlockItem) held.getItem();
        BlockPos placedPos = target.placedPos;
        boolean swept = this.plan != null && this.plan.swept;
        boolean diagonal = swept && this.tellyAim.hop != null;
        boolean highTop = swept && placedPos.getY() > this.jumpTellyFeetY;
        boolean raised;
        if (swept && (diagonal || !highTop)) {
            TellyPlacement.Landing landing =
                    this.predictTellySweep(this.newJumpTellySim(target.yaw, target.pitch, placedPos), target, item);
            if (landing == null) {
                return;
            }
            raised = !this.isLevelHop() && landing.landsOver(placedPos);
        } else {
            raised = this.isJumpTellyStep(target);
            if (raised && !this.willLandOnJumpTellyBlock(target, item)) {
                return;
            }
        }
        boolean placed;
        this.tellyBlockUse = legit ? target : null;
        this.tellyUseDispatched = false;
        try {
            placed = mc.interactionManager.useBlock(player, mc.world, held, target.pos, target.facing, target.facePos);
        } finally {
            this.tellyBlockUse = null;
            this.tellyUsePacket = null;
        }
        if (placed ? legit && mc.world.getBlockState(placedPos).getBlock() != item.getBlock() : legit || swept) {
            return;
        }
        if (placed) {
            if (this.flatFlick != null) {
                this.flatFlick.placed = true;
            }
            if ((raised || this.tellyAim != null) && hasCollision(placedPos)) {
                this.jumpTellyPlaced |= raised;
                if (highTop) {
                    this.tellyAim.capPlaced = true;
                } else if (this.tellyAim != null) {
                    if (placedPos.getY() == this.jumpTellyFeetY - 1
                            && (diagonal || !swept && !raised && this.isJumpTellyFlight())) {
                        this.tellyAim.foundation = placedPos;
                    } else if (swept || raised) {
                        this.tellyAim.raisedBlocks.add(placedPos);
                    }
                }
            }
            ScaffoldSupport.PlayerUtils.swing(!this.clientsideSwing.isToggled(), false);
        }
        if (!highTop && !(diagonal && this.isLevelHop() && target.facing == Direction.UP)) {
            this.lastPlacedPos = placedPos;
        }
        if (!this.isHypixel() && this.canTowerNow() && target.facing == Direction.UP) {
            this.placedUp = true;
        }
        this.trackPlacement(target);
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

    private void finishRotation() {
        if (this.requested) {
            this.returningTelly = this.isLegitTelly();
        } else if (this.returningTelly) {
            this.returnTellyAim();
        } else if (this.lastModel != null) {
            float[] camera = {mc.player.yaw, mc.player.pitch};
            float[] next = applyModel(this.lastModel, RotationUtils.serverRotations, camera);
            if (Math.abs(MathHelper.wrapDegrees(next[0] - camera[0])) < 1.0F && Math.abs(next[1] - camera[1]) < 1.0F) {
                this.lastModel = null;
            } else {
                this.nextRotation = next;
            }
        }
        if (this.nextRotation != null) {
            BuilderPlacer.aimPlacement(this.nextRotation);
        }
    }

    private void returnTellyAim() {
        if (this.returningTelly) {
            this.returningTelly = false;
            this.lastModel = null;
            RotationHelper.get().returnToCamera();
        }
    }

    private static float wrap(float f) {
        return MathHelper.wrapDegrees(f);
    }

    private static float[] applyModel(RotModel model, float[] from, float[] to) {
        return RotationUtils.quantizeStep(from, model.apply(from, to), true);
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
        return instant ? INSTANT_TURN : model;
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

    private void rotateToPlacement(boolean instant) {
        if (this.flatFlick != null && this.flatFlick.returned && this.plan != null && this.plan.hasPlacement()) {
            this.flatFlick = new Flick(this.flatFlick.takeoffYaw);
        }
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
                && this.plan.landingTicks > 0
                && this.plan.landingTicks <= (this.isJumpTellyStep(planned) ? 1 : 2)) {
            // A face can become reachable one tick before the block is needed. Finish the turn
            // only if the new ray hits the planned cell; the landing check still controls the click.
            this.placement = this.recompute(planned, rot -> applyModel(INSTANT_TURN, current, rot));
        }
        if (this.placement == null) {
            Flick flick = this.flick();
            if (flick != null && !this.towering) {
                if (this.plan == null || !this.plan.hasPlacement()) {
                    this.rotateTo(INSTANT_TURN, current[0], current[1]);
                    return;
                }
                float turn = wrap(this.targetYaw - current[0]);
                // Leave room for the first sweep turns as well as the opening.
                float sweepRoom = this.flatFlick != null ? 45.0F : 15.0F;
                if (flick.takeoffYaw != null
                        && (this.offGroundTicks == 1
                                || this.flatFlick != null && this.stage == Stage.FORWARD && this.offGroundTicks > 1)
                        && Math.abs(turn) >= 135.0F
                        && turn * this.bridgeTurn > 0.0F
                        && Math.abs(this.bridgeTurn + turn) + sweepRoom >= 360.0F) {
                    float reverse = turn - Math.copySign(360.0F, turn);
                    this.rotateTo(
                            INSTANT_TURN,
                            current[0] + reverse / 3.0F,
                            current[1] + (this.targetPitch - current[1]) / 3.0F);
                    return;
                }
            }
        } else if (this.useRaycast()) {
            if (this.flatFlick != null
                    || this.tellyAim != null && !this.tellyAim.correcting && !this.isStraightTellyInput()) {
                this.placement = this.adjustPlacementAim(this.placement, current);
            }
            this.rememberAim(this.placement);
            this.rotateTo(INSTANT_TURN, this.targetYaw, this.targetPitch);
            return;
        }
        this.rotateTo(model, this.targetYaw, this.targetPitch);
    }

    private Flick flick() {
        return this.tellyAim != null ? this.tellyAim.flick : this.flatFlick;
    }

    private boolean trackFlatPlacement(Integer wait) {
        LocalClientPlayerEntity player = mc.player;
        if (wait == null
                || wait <= 0
                || !this.placeReady
                || !this.isFlatSweep()
                || this.plan.target.placedPos.getY() != this.baseY - 1
                || this.hasManualJumpInput()
                || mc.options.sneakKey.isPressed()
                || !this.canPlaceNow()) {
            return false;
        }
        float[] current = {this.serverYaw(), this.serverPitch()};
        float[] next = stepToward(current, this.plan.target, 1.0F / (wait + 1));
        BlockPos center = this.lastPlacedPos;
        if (!this.sameMovement(current[0], next[0], center)) {
            return false;
        }
        SimulatedPlayer stride = this.newFlatSim(next[0], next[1], center);
        stride.tick();
        if (stride.isCollidedHorizontally || player.onGround && !isOnRunway(stride, player.y)) {
            return false;
        }
        this.rotateTo(INSTANT_TURN, next[0], next[1]);
        return true;
    }

    private boolean sameMovement(float yaw, float varied, BlockPos center) {
        Input original = this.jumpTellyMovement(yaw, center);
        Input next = this.jumpTellyMovement(varied, center);
        return original.movementForward == next.movementForward && original.movementSideways == next.movementSideways;
    }

    private Target adjustPlacementAim(Target target, float[] current) {
        LocalClientPlayerEntity player = mc.player;
        if (this.towering || mc.options.sneakKey.isPressed() || !this.canControlBridge()) {
            return target;
        }
        Vec3d eyes = player.getEyePosition(1.0F);
        boolean step = this.isJumpTellyStep(target);
        ItemStack held = player.getDisplayItemInHand();
        if (!this.isUsableBlock(held)) {
            return target;
        }
        BlockItem item = (BlockItem) held.getItem();
        boolean level = this.tellyAim == null && target.placedPos.getY() == this.baseY - 1;
        if (level && (!this.flatFlick.placed || !player.onGround)) {
            // Pitch does not change the takeoff or the airborne movement remap.
            current = new float[] {target.yaw, current[1]};
        }
        Predicate<Target> safe = hit -> {
            if (!this.sameMovement(target.yaw, hit.yaw, target.placedPos)) {
                return false;
            }
            if (step) {
                return this.willLandOnJumpTellyBlock(hit, item);
            }
            if (level && player.onGround && hit.yaw != target.yaw) {
                SimulatedPlayer sim = this.newFlatSim(hit.yaw, hit.pitch, hit.placedPos);
                sim.movementInput.jumping = false;
                sim.setBlockState(hit.placedPos, item.getBlock().defaultState());
                sim.tick();
                sim.tick();
                return isOnRunway(sim, player.y);
            }
            return true;
        };
        return this.trimTurn(eyes, target, current, null, safe);
    }

    private int simulateRotationTicks(float[] target) {
        boolean first = mc.player.onGround || this.firstTurn;
        float jitter = this.rotationJitter;
        float[] current = new float[] {this.serverYaw(), this.serverPitch()};
        for (int ticks = 0; ticks < 4; ticks++) {
            RotModel model = this.getRotationModel(false, first, true, current[0], target[0], jitter);
            jitter = first ? 0.0F : updateJitter(true, current[0], target[0], jitter);
            first = false;
            float[] desired = applyModel(INSTANT_TURN, current, target);
            float[] next = applyModel(model, current, target);
            if (Math.abs(wrap(next[0] - desired[0])) < 1.0E-3F && Math.abs(next[1] - desired[1]) < 1.0E-3F) {
                return ticks;
            }
            current = next;
        }
        return 4;
    }

    private void rotateTowardsMovement(RotModel model, boolean walking, boolean refilling) {
        Flick flick = this.flick();
        if (flick != null) {
            this.lastForwardYaw = this.runwayHeading(walking);
            if (flick.takeoffYaw != null && !walking) {
                this.rotateTellyForward(flick.takeoffYaw, refilling, model == INSTANT_TURN);
            } else {
                this.rotateTo(model, this.lastForwardYaw, this.serverPitch());
            }
            return;
        }
        float yaw = mc.player.yaw;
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
        yaw += randomFloat(-0.3F, 0.3F);
        this.lastForwardYaw = yaw;
        this.rotateTo(model, yaw, this.targetPitch + randomFloat(-0.015F, 0.015F));
    }

    private void rotateTellyForward(float heading, boolean refilling, boolean immediate) {
        LocalClientPlayerEntity player = mc.player;
        float yaw = this.serverYaw();
        float pitch = this.serverPitch();
        this.lastForwardYaw = heading + wrap(this.lastForwardYaw - heading);
        boolean steered = Math.abs(this.lastForwardYaw - heading) > 22.5F;
        BlockPos center = this.lastPlacedPos;
        boolean raised = this.tellyAim != null;
        boolean canShorten = raised
                ? !steered && !this.isStraightTellyInput() && Utils.strafeInput() == 0.0F && !this.tellyAim.correcting
                : isDiagonalYaw(this.lastForwardYaw);
        if (!refilling && canShorten) {
            float room = raised ? 30.0F : 18.0F;
            float diagonal = this.lastForwardYaw + MathHelper.clamp(yaw - this.lastForwardYaw, -room, room);
            if (this.jumpTellyMovement(diagonal, center).movementForward > 0.0F
                    && (raised || this.hasFlatReturnSupport(diagonal, pitch, center))) {
                this.lastForwardYaw = diagonal;
            }
        }
        // Keep the takeoff's turn direction unless the heading changed or there is no deck to wait on.
        float turn = this.lastForwardYaw - yaw;
        if (Math.abs(turn) > 180.0F
                && (steered
                        || refilling
                                && raised
                                && player.onGround
                                && !this.isStraightTellyInput()
                                && !hasFooting(player.getShape(), player.y))) {
            turn = wrap(turn);
            this.lastForwardYaw = yaw + turn;
        }
        int ticks = immediate ? 1 : this.forwardRotationTicks();
        if (!raised) {
            // Use the flat landing window, but keep the return on the takeoff's revolution.
            if (Math.abs(turn) >= 180.0F) {
                ticks = Math.max(ticks, 2);
            }
        } else if (!player.onGround) {
            Integer landing = this.stage == Stage.RETURN ? null : this.predictLandingTick();
            ticks += landing == null ? 0 : landing;
        } else {
            // A grounded return gets extra ticks only if the runway preview finds room to wait.
            ticks = 1;
            for (int window = (this.isStraightTellyInput() ? 2 : 3) - this.forwardTicks; window > 1; window--) {
                SimulatedPlayer sim = this.newFlatSim(yaw, pitch, center);
                sim.movementInput.jumping = false;
                int step = 1;
                for (; step < window; step++) {
                    this.setTellyMovement(sim, yaw + turn * step / window, pitch, center);
                    sim.tick();
                    if (!this.canWaitOnTellyRunway(sim, player.y)) {
                        break;
                    }
                }
                if (step == window) {
                    ticks = window;
                    break;
                }
            }
        }
        // A single step never crosses the opposite heading.
        float step = MathHelper.clamp(turn / ticks, -179.999F, 179.999F);
        this.rotateTo(INSTANT_TURN, yaw + step, pitch);
    }

    private boolean hasFlatReturnSupport(float yaw, float pitch, BlockPos center) {
        LocalClientPlayerEntity player = mc.player;
        SimulatedPlayer runway = this.newFlatSim(yaw, pitch, center);
        runway.movementInput.jumping = false;
        if (player.onGround) {
            runway.tick();
            return this.canWaitOnTellyRunway(runway, player.y);
        }
        return this.hasFlatLanding(runway);
    }

    private boolean canWaitOnTellyRunway(SimulatedPlayer sim, double y) {
        // A straight return only waits one tick, then the native jump runs before the next movement.
        return isOnRunway(sim, y) && (this.isStraightSprintTelly() || hasFooting(sim.getEntityBoundingBox(), y));
    }

    private float runwayHeading(boolean walking) {
        float heading = this.getMovementDirection(mc.player.yaw);
        if (!walking || this.isSprintKeyDown() || mc.player.isSprinting()) {
            return heading;
        }
        // A walking direction can use any of the eight vanilla key combinations.
        float current = this.serverYaw();
        float delta = wrap((float) this.optimizeMoveDirection(heading) - current);
        return current + delta - 45.0F * Math.round(delta / 45.0F);
    }

    // ================================================================ checks

    private boolean canPlaceNow() {
        LocalClientPlayerEntity player = mc.player;
        return !this.hasPending()
                && !this.handBusy(player)
                && player.vehicle == null
                && !mc.options.attackKey.isPressed();
    }

    private boolean handBusy(LocalClientPlayerEntity player) {
        return this.manualHand || player.hasItemInUse();
    }

    private boolean canTurnAwayFromTelly() {
        LocalClientPlayerEntity player = mc.player;
        if (this.flatFlick != null
                && this.isFlatAutoJump()
                && !player.onGround
                && player.velocityY < 0.0
                && this.stage != Stage.FORWARD) {
            return this.hasFlatLanding(this.newFlatSim(this.nextRotation[0], this.nextRotation[1], this.lastPlacedPos));
        }
        if (this.stage != Stage.RETURN || this.tellyAim == null || !this.isJumpTellyFlight()) {
            return true;
        }
        TellyPlacement.Landing landing = TellyPlacement.predict(
                this.newJumpTellySim(this.nextRotation[0], this.nextRotation[1], this.lastPlacedPos),
                this.jumpTellyFeetY + 1,
                JUMP_TELLY_PLACE_TICKS);
        // A return must keep the player on the row if the next takeoff might have to wait for stock.
        return landing != null
                && landing.supported
                && (!this.needsRefillFooting() && (this.tellyAim.hop != TellyHop.RISE || landing.ticks == 1)
                        || hasLandingFooting(landing));
    }

    private boolean needsRefillFooting() {
        ItemStack held = mc.player.getDisplayItemInHand();
        return !(this.isStraightTellyInput() ? this.hasSingleTellyStock(held) : this.hasDiagonalStock(held));
    }

    private boolean canReturnWithoutSprint() {
        if (this.tellyAim == null || this.shouldRotateForward(false)) {
            return false;
        }
        if (this.jumpTellyApproach) {
            return true;
        }
        if (!this.isJumpTellyFlight() || !this.jumpTellyPlaced || this.predictLandingTick() == null) {
            return false;
        }
        if (this.stage != Stage.RETURN) {
            this.stage = Stage.RETURN;
            this.forwardTicks = 0;
        }
        return true;
    }

    private boolean isFlatAutoJump() {
        return this.noAscendActive && this.autoJump.isToggled();
    }

    private boolean canReturnOnRunway(Integer ground, boolean refilling) {
        LocalClientPlayerEntity player = mc.player;
        boolean hopping = this.isFlatAutoJump();
        int ticks = refilling ? 3 : 4;
        if (this.flatFlick == null
                || !player.onGround && !hopping
                || this.towering
                || hopping && !refilling
                || this.hasManualJumpInput()
                || player.velocityY < 0.0 && player.y < this.baseY
                || mc.options.sneakKey.isPressed()
                || ground != null && ground < (hopping ? 1 : ticks)) {
            return false;
        }
        float heading = this.runwayHeading(!refilling);
        float[] current = {this.serverYaw(), this.serverPitch()};
        BlockPos center = this.lastPlacedPos;
        float yaw = applyModel(INSTANT_TURN, current, new float[] {heading, current[1]})[0];
        if (!refilling && yaw == current[0]) {
            return false;
        }
        SimulatedPlayer runway = this.newFlatSim(yaw, current[1], center);
        if (!player.onGround) {
            // Being above the bridge for a few more ticks doesn't mean the current jump has a landing.
            return this.hasFlatLanding(runway);
        }
        runway.movementInput.jumping = false;
        // Check the time it takes to bring placement aim back after this idle tick.
        for (int tick = 0; tick < ticks; tick++) {
            runway.tick();
            if (!isOnRunway(runway, player.y)) {
                return false;
            }
        }
        return true;
    }

    private boolean hasFlatLanding(SimulatedPlayer sim) {
        return hasLandingFooting(TellyPlacement.predict(sim, this.baseY, JUMP_TELLY_LOOKAHEAD_TICKS, true));
    }

    private static boolean hasLandingFooting(TellyPlacement.Landing landing) {
        return landing != null
                && landing.supported
                && landing.cells.stream().anyMatch(cell -> hasCollision(cell) && landing.overlapsAfter(cell));
    }

    private boolean willLandOnBlock() {
        LocalClientPlayerEntity player = mc.player;
        double dy = player.velocityY;
        if (dy >= 0.0) {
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
        return RotationHelper.moveYaw(yaw, Utils.forwardInput(), Utils.strafeInput());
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
        if (player == null
                || this.tellyRelease != TellyRelease.NONE
                || this.stableYaw.isToggled() && player.onGround && !this.isJumpingInput()) {
            return desired;
        }
        return this.optimizeMoveDirection(desired, this.lastPlacedPos, player.x, player.z);
    }

    private double optimizeMoveDirection(double desired, BlockPos pos, double x, double z) {
        if (!this.centerMovement.isToggled() || pos == null || this.tellyAim != null && this.tellyAim.hop != null) {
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
            if (this.stage == Stage.RETURN && this.tellyAim != null && this.isJumpTellyFlight()) {
                return true;
            }
            this.resetTurn(Stage.NONE);
            return false;
        }
        LocalClientPlayerEntity player = mc.player;
        if (player.onGround) {
            if (this.stage != Stage.GROUND) {
                this.stage = Stage.GROUND;
                this.stageTicks = 0;
            }
            BlockPos below = new BlockPos(player.x, player.y - 1.0, player.z);
            if (!mc.world.getBlockState(below).getBlock().canBeReplaced(mc.world, below)) {
                this.lastGroundSupport = below;
            }
            return false;
        }
        if (needsTellySupport || this.isStraightSprintTelly() && this.tellyAim.isOpening()) {
            if (this.stage != Stage.BACK) {
                this.resetTurn(Stage.BACK);
            }
            return false;
        }
        if (this.stage == Stage.BACK || this.stage == Stage.RETURN) {
            if (this.predictLandingTick() != null) {
                if (this.stage == Stage.BACK) {
                    this.stage = Stage.RETURN;
                    this.stageTicks = 0;
                }
                return true;
            }
            if (this.stage == Stage.RETURN) {
                this.resetTurn(Stage.BACK);
            }
            return false;
        }
        if (this.noAscendActive && this.hasTimeForForwardTurn(player)) {
            this.stage = Stage.FORWARD;
            return true;
        }
        this.resetTurn(Stage.BACK);
        return false;
    }

    private boolean hasTimeForForwardTurn(LocalClientPlayerEntity player) {
        BlockPos lastPlaced = this.lastPlacedPos;
        double reach = mc.interactionManager.getReach() - 0.5;
        SimulatedPlayer sim = newSim(player.input);
        Set<BlockPos> gaps = new HashSet<>();
        for (int tick = 1; tick <= 20; tick++) {
            sim.tick();
            Vec3d pos = sim.getPos();
            if (tick == 3 && (lastPlaced != null || this.lastGroundSupport != null)) {
                Vec3d eyes = pos.add(0.0, player.getEyeHeight(), 0.0);
                if (centerDistance(lastPlaced, eyes) > reach && centerDistance(this.lastGroundSupport, eyes) > reach) {
                    return false;
                }
            }
            if (sim.onGround || pos.y < this.baseY) {
                return tick > gaps.size() + 5;
            }
            for (double dz = -0.3; dz <= 0.3; dz += 0.6) {
                for (double dx = -0.3; dx <= 0.3; dx += 0.6) {
                    BlockPos cell = new BlockPos(pos.x + dx, this.baseY - 1, pos.z + dz);
                    if (mc.world.getBlockState(cell).getBlock().canBeReplaced(mc.world, cell)) {
                        gaps.add(cell);
                    }
                }
            }
        }
        return 20 > gaps.size() + 5;
    }

    private static double centerDistance(BlockPos pos, Vec3d eyes) {
        return pos == null
                ? Double.MAX_VALUE
                : new Vec3d(pos).add(0.5, 0.5, 0.5).distanceTo(eyes);
    }

    private void resetTurn(Stage stage) {
        this.stage = stage;
        this.stageTicks = this.forwardTicks = 0;
    }

    private RotModel getForwardRotationModel() {
        if (!this.isHypixel() || mc.player.onGround && this.willStepOffGround()) {
            return INSTANT_TURN;
        }
        if (this.flick() != null) {
            return turnOver(this.forwardRotationTicks());
        }
        int remaining = 2 - this.forwardTicks;
        return remaining >= 2 ? weightedTurn(FORWARD_WEIGHTS, remaining) : INSTANT_TURN;
    }

    private int forwardRotationTicks() {
        Integer landing = this.stage == Stage.RETURN ? this.predictLandingTick() : null;
        return landing != null ? landing + 1 : this.stage == Stage.NONE ? 1 : Math.max(1, 2 - this.forwardTicks);
    }

    private RotModel getPlaceRotationModel() {
        if (!this.isHypixel() || this.stage != Stage.BACK || mc.player.onGround) {
            return null;
        }
        if (this.tellyAim != null && this.tellyAim.isOpening()) {
            return turnOver((this.isStraightTellyInput() ? 4 : 3) - this.offGroundTicks);
        }
        float[] weights = this.tellyAim != null ? TELLY_BACK_WEIGHTS : BACK_WEIGHTS;
        int remaining = weights.length - this.stageTicks;
        if (remaining <= 0) {
            return null;
        }
        return this.flatFlick != null ? turnOver(remaining) : weightedTurn(weights, remaining);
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
        if (this.finishingTelly || this.tellyRelease != TellyRelease.NONE) {
            if (this.tellyRelease != TellyRelease.OUT_OF_BLOCKS) {
                e.setJump(false);
            }
            return;
        }
        boolean tellyRequested = mc.options.jumpKey.isPressed() && this.isJumpTellyActive();
        ItemStack refill = null;
        if (tellyRequested) {
            e.setJump(false);
            if (!player.onGround && this.shouldBrakeForTellyRefill(player)) {
                e.setForward(-e.getForward());
                e.setStrafe(-e.getStrafe());
            }
            if (player.onGround
                    && this.tellyAim != null
                    && this.tellyAim.hop != TellyHop.HANDOFF
                    && !this.hasTellyTakeoffStock(player)) {
                refill = this.queuedBridgeStack();
                // A native touchdown can move past the supporting block before the next jump input.
                // Wait for the swap anywhere we can stand; at that lip, check the actual queued stack.
                boolean canRefill = this.hasSingleTellyStock(refill);
                boolean canTakeOff =
                        canRefill || this.placeReady && this.hasSingleTellyStock(player.getDisplayItemInHand());
                if (hasFooting(player.getShape(), player.y) || !canTakeOff) {
                    // A usable refill only needs one tick. Keep the stride, clipped to the deck.
                    safeWalkRequest = true;
                    if (!canRefill) {
                        e.setForward(!canTakeOff && this.needsStraightRunup(player) ? -1.0F : 0.0F);
                        e.setStrafe(0.0F);
                    }
                    return;
                }
            }
        }
        boolean canAutoJump = this.isHypixel() ? this.rejectTicks < 1 : player.onGround && this.onGroundTicks >= 1;
        boolean tellyTakeoff = tellyRequested
                && this.isLegitTelly()
                && player.onGround
                && this.placeReady
                && this.nextRotation != null
                && (this.isStraightSprintTelly()
                        || !this.hasFlatReturnSupport(this.nextRotation[0], this.nextRotation[1], this.lastPlacedPos));
        boolean autoJumping = (this.isRotationWindowActive() || tellyTakeoff)
                && this.noAscendActive
                && !this.hasPending()
                && (!this.isLegitTelly() || !this.handBusy(player))
                && !player.abilities.flying
                && this.autoJump.isToggled()
                && canAutoJump;
        if (autoJumping) {
            ((IAccessorEntityLivingBase) player).setJumpTicks(0);
            e.setJump(true);
        }
        // Hold the jump until the sent aim matches the forward turn.
        if (this.isHypixel()
                && e.isJump()
                && player.onGround
                && this.stage == Stage.GROUND
                && this.shouldRotateForward(false)
                && this.requested) {
            float target = this.lastForwardYaw;
            boolean serverAligned = this.forwardTicks >= 2 || Math.abs(wrap(this.serverYaw() - target)) < 2.0F;
            if (!serverAligned || Math.abs(wrap(this.nextRotation[0] - target)) >= 2.0F) {
                boolean canWait = this.tellyAim == null
                        ? !this.willStepOffGround()
                        : this.hasFlatReturnSupport(this.nextRotation[0], this.nextRotation[1], this.lastPlacedPos);
                if (canWait) {
                    e.setJump(false);
                }
            }
        }
        if (this.isHypixel() && this.towering) {
            e.setForward(0.0F);
            e.setStrafe(0.0F);
        }
        if (autoJumping && e.isJump() && player.onGround) {
            if (tellyRequested && !this.voidRescueActive()) {
                if (this.tellyAim != null && this.tellyAim.hop == TellyHop.HANDOFF) {
                    this.tellyAim.hop = TellyHop.RISE;
                    this.jumpTellyPlaced = false;
                    return;
                }
                if (this.shouldWaitForTellyTakeoff(e)) {
                    e.setJump(false);
                    return;
                }
                this.jumpTellyPlayer = player;
                this.jumpTellyFeetY = (int) Math.round(player.getShape().minY);
                this.jumpTellyPlaced = false;
                if (this.tellyAim != null) {
                    float heading = this.getMovementDirection(player.yaw);
                    if (this.isStraightTellyInput()) {
                        this.tellyAim.takeoffDirection = player.getHorizontalFacing();
                    }
                    if (!isOffAxis(heading)) {
                        if (this.diagonalClimb != DIAGONAL_SLOW_OPENER) {
                            this.diagonalClimb = 0;
                        }
                    } else if (this.isSlowDiagonalClimb()) {
                        this.beginDiagonalTelly(player, heading, refill);
                    }
                }
            }
            Flick flick = this.flick();
            if (flick != null) {
                float yaw = this.nextRotation == null ? this.serverYaw() : this.nextRotation[0];
                flick.takeoffYaw = yaw + wrap(this.getMovementDirection(player.yaw) - yaw);
            }
        }
    }

    private void beginDiagonalTelly(LocalClientPlayerEntity player, float heading, ItemStack refill) {
        if (!this.hasDiagonalStock(player.getDisplayItemInHand()) && !this.hasDiagonalStock(refill)) {
            return;
        }
        Vec3d travel = getVectorForRotation(0.0F, heading);
        Direction[] sides = diagonalSides(travel.x, travel.z);
        Box feet = player.getShape();
        BlockPos support = null;
        double advance = Double.NEGATIVE_INFINITY;
        int y = this.jumpTellyFeetY - 1;
        for (int bx = MathHelper.floor(feet.minX); bx <= MathHelper.floor(feet.maxX); bx++) {
            for (int bz = MathHelper.floor(feet.minZ); bz <= MathHelper.floor(feet.maxZ); bz++) {
                BlockPos pos = new BlockPos(bx, y, bz);
                Box shape = getCollisionBox(pos);
                double progress = (bx - player.x) * travel.x + (bz - player.z) * travel.z;
                if (shape != null
                        && shape.maxY == feet.minY
                        && landingOverlap(feet, pos) > 0.0
                        && progress > advance
                        && (canReplace(pos.offset(sides[0])) || canReplace(pos.offset(sides[1])))) {
                    support = pos;
                    advance = progress;
                }
            }
        }
        BlockPos previous = this.lastPlacedPos;
        if (support == null
                && nearTellyRunway(previous, player, y)
                && (canReplace(previous.offset(sides[0])) || canReplace(previous.offset(sides[1])))
                && hasCollision(previous)) {
            // The touchdown can leave the feet just past the last block before the jump input runs.
            support = previous;
        }
        if (support != null) {
            this.tellyAim.runwayStart = this.tellyAim.foundation = support;
            this.tellyAim.diagonalSides = sides;
            this.tellyAim.hop = TellyHop.LEVEL;
        }
    }

    private static boolean nearTellyRunway(BlockPos pos, LocalClientPlayerEntity player, int y) {
        return pos != null
                && pos.getY() == y
                && Math.abs(pos.getX() + 0.5 - player.x) < 1.2
                && Math.abs(pos.getZ() + 0.5 - player.z) < 1.2;
    }

    private boolean hasDiagonalStock(ItemStack stack) {
        return this.hasTellyStock(stack, DIAGONAL_TELLY_STOCK);
    }

    private boolean hasSingleTellyStock(ItemStack stack) {
        return this.hasTellyStock(stack, this.singleTellyStock());
    }

    private boolean needsStraightRunup(LocalClientPlayerEntity player) {
        BlockPos tip = this.lastPlacedPos;
        if (!this.isStraightSprintTelly() || tip == null || tip.getY() + 1 != player.y || !hasCollision(tip)) {
            return false;
        }
        // Leave enough deck to accelerate again before the five-click sprint sweep.
        Vec3d offset = new Vec3d(player.x - tip.getX() - 0.5, 0.0, player.z - tip.getZ() - 0.5);
        return tellyAlong(offset, player.getHorizontalFacing()) > 0.85;
    }

    private boolean shouldBrakeForTellyRefill(LocalClientPlayerEntity player) {
        if (this.tellyAim == null
                || !this.isStraightTellyInput()
                || !this.jumpTellyPlaced
                || this.isLevelHop()
                || this.nextRotation == null
                || this.hasSingleTellyStock(player.getDisplayItemInHand())
                || this.changeSlot.isToggled() && this.hasSingleTellyStock(this.bestBlockStack())) {
            return false;
        }
        // A touchdown isn't a place to stop if the same tick carries the player off the block.
        TellyPlacement.Landing landing = this.predictTellyLanding(
                this.newJumpTellySim(this.nextRotation[0], this.nextRotation[1], this.lastPlacedPos), false);
        return landing != null && landing.supported && !hasLandingFooting(landing);
    }

    private ItemStack queuedBridgeStack() {
        return this.refillCount != 0 && this.canRefillBridge() ? this.bestBlockStack() : null;
    }

    private boolean hasTellyTakeoffStock(LocalClientPlayerEntity player) {
        ItemStack held = player.getDisplayItemInHand();
        return this.placeReady
                && this.hasSingleTellyStock(held)
                && (this.hasDiagonalStock(held)
                        || !this.isSlowDiagonalClimb()
                        || !isOffAxis(this.getMovementDirection(player.yaw))
                        || !this.mayChangeBridgeSlot()
                        || !this.hasDiagonalStock(this.bestBlockStack()));
    }

    private boolean hasRunOutOfTellyStock(LocalClientPlayerEntity player, boolean flight) {
        ItemStack held = player.getDisplayItemInHand();
        boolean needsRunway = !flight
                && (this.tellyRelease == TellyRelease.OUT_OF_BLOCKS
                        || this.isMoving() && mc.options.jumpKey.isPressed() && !this.isStraightTellyInput());
        int reserve = needsRunway ? this.singleTellyStock() : 1;
        return !this.hasTellyStock(held, reserve)
                && (!this.mayChangeBridgeSlot()
                        || this.handBusy(player)
                        || !this.hasTellyStock(this.bestBlockStack(), reserve));
    }

    private boolean hasTellyStock(ItemStack stack, int reserve) {
        return this.isUsableBlock(stack) && (mc.player.abilities.creativeMode || stack.size >= reserve);
    }

    private int singleTellyStock() {
        return this.isStraightTellyInput() || !this.isSprintKeyDown() ? 5 : 7;
    }

    private static boolean isOffAxis(float heading) {
        return Math.abs(wrap(heading - 90.0F * Math.round(heading / 90.0F))) > 5.0F;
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
            BlockPos landedOn = this.lastPlacedPos;
            if (!hasCollision(support) && nearTellyRunway(landedOn, player, support.getY())) {
                // A diagonal landing can carry the center off two edges in the landing tick.
                support = landedOn;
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
        Input input = this.jumpTellyMovement(yaw, this.lastPlacedPos);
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
        if (!waitInward) {
            this.tellyAim.takeoffGap = foundation;
        }
        return waitInward;
    }

    private static boolean isOnRunway(SimulatedPlayer sim, double y) {
        return sim.onGround && !sim.isCollidedHorizontally && sim.getPos().y == y;
    }

    private static boolean hasFooting(Box feet, double y) {
        return isColliding(new Box(feet.minX, y - 1.0E-6, feet.minZ, feet.maxX, y, feet.maxZ));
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
        // A short jump can still reach the last side, but the footprint must stay on the same row.
        double offRow = Math.max(0.0, across - 0.75);
        return Math.abs(along - TELLY_TOUCHDOWN)
                + Math.max(0.0, across - 0.25)
                + 2.0 * (offRow + Math.max(0.0, 2.65 - along));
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
                || block instanceof FenceBlock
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

    private void updateSlotReadiness(boolean usable) {
        this.validSlotTicks = usable ? Math.min(this.validSlotTicks + 1, 2) : 0;
        this.placeReady = this.validSlotTicks >= 2;
    }

    private void updateBridgeHand(LocalClientPlayerEntity player) {
        int selected = player.inventory.selectedSlot;
        boolean usable = this.isUsableBlock(player.getDisplayItemInHand());
        if (this.bridgeSlot != selected) {
            this.manualHand = this.bridgeSlot != -1;
            this.bridgeSlot = selected;
            if (selected != this.swappedSlot) {
                this.swappedSlot = -1;
            }
            this.validSlotTicks = 0;
        }
        this.manualHand &= !usable;
        this.updateSlotReadiness(usable);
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
        int best = this.bestBlockSlot();
        if (best == -1 || best == current || usable && player.inventory.getItem(best).size <= held.size) {
            return usable;
        }
        if (this.swappedSlot == -1) {
            this.originalSlot = current;
        }
        this.swappedSlot = best;
        player.inventory.selectedSlot = best;
        return true;
    }

    private int bestBlockSlot() {
        return Utils.bestHotbarSlot(this::isUsableBlock, stack -> stack.size);
    }

    private ItemStack bestBlockStack() {
        int slot = this.bestBlockSlot();
        return slot == -1 ? null : mc.player.inventory.getItem(slot);
    }

    private int bridgeRefillStock() {
        if (!this.canChooseBridgeRefill() || !this.isMoving()) {
            return 0;
        }
        LocalClientPlayerEntity player = mc.player;
        ItemStack held = player.getDisplayItemInHand();
        int count = this.isUsableBlock(held) ? held.size : 0;
        int reserve = player.abilities.creativeMode ? 1 : this.bridgeReserve(player.yaw);
        ItemStack best = count < reserve ? this.bestBlockStack() : null;
        return best != null && best.size > count ? reserve : 0;
    }

    private int bridgeReserve(float yaw) {
        if (this.tellyAim == null) {
            return this.isFlatAutoJump() ? 6 : 3;
        }
        boolean slowClimb = this.tellyAim.hop != null || this.jumpTellyApproach && this.isSlowDiagonalClimb();
        return slowClimb && isOffAxis(this.getMovementDirection(yaw)) ? DIAGONAL_TELLY_STOCK : this.singleTellyStock();
    }

    @SubscribeEvent
    public void onPostMotion(PostMotionEvent event) {
        int stock = this.refillCount;
        this.refillCount = 0;
        if (stock == 0
                || !this.canRefillBridge()
                || this.nextRotation != null
                        && (Math.abs(wrap(this.serverYaw() - this.nextRotation[0])) > 1.0E-3F
                                || Math.abs(this.serverPitch() - this.nextRotation[1]) > 1.0E-3F)) {
            return;
        }
        int slot = mc.player.inventory.selectedSlot;
        this.selectBlock(true, stock);
        this.bridgeSlot = mc.player.inventory.selectedSlot;
        if (slot != this.bridgeSlot) {
            // The return rotation has now been sent, and there is no block use on this tick.
            Utils.switchSlot(this.bridgeSlot, true);
            this.validSlotTicks = 1;
        }
    }

    private boolean canRefillBridge() {
        return this.canChooseBridgeRefill()
                && this.placement == null
                && (this.plan == null || !this.plan.swept)
                && mc.player.inventory.selectedSlot == this.bridgeSlot;
    }

    private boolean canChooseBridgeRefill() {
        return this.mayChangeBridgeSlot() && this.canControlBridge() && this.canPlaceNow();
    }

    private boolean mayChangeBridgeSlot() {
        return this.changeSlot.isToggled() && !mc.options.useKey.isPressed();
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
        boolean tellyActive = this.isJumpTellyActive();
        if (tellyActive) {
            this.unsneakTicks = 0;
        }
        if (tellyActive || ground == null) {
            this.stopSneak();
            return;
        }
        int delay = jitter((int) this.earlySneak.getInput());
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
            this.unsneakTicks = Math.max(0, jitter((int) this.unSneakDelay.getInput()));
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
        return delay >= 1 && RANDOM.nextBoolean() && RANDOM.nextBoolean() ? delay + 1 : delay;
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
        Record prior = this.records.get(placed);
        if (prior == null || prior.confirmed) {
            this.records.put(placed, new Record(mc.player.getCommandSourcePos()));
        }
    }

    private void removeExpired() {
        long fade = 550L + this.getPing();
        long now = System.currentTimeMillis();
        this.records.values().removeIf(r -> now - r.time >= fade);
    }

    private int getPing() {
        net.minecraft.client.network.PlayerInfo info = Utils.info(mc.player);
        return info == null ? 0 : Math.max(0, info.getPing());
    }

    @SubscribeEvent
    public void onReceivePacket(ReceivePacketEvent e) {
        if (e.getPacket() instanceof BlockUpdateS2CPacket) {
            final BlockUpdateS2CPacket packet = (BlockUpdateS2CPacket) e.getPacket();
            mc.executeTask(() -> this.onBlockChange(packet.getPos(), packet.getBlockState()));
        } else if (e.getPacket() instanceof BlocksUpdateS2CPacket && this.isLegitTelly()) {
            final BlocksUpdateS2CPacket packet = (BlocksUpdateS2CPacket) e.getPacket();
            mc.executeTask(() -> {
                for (BlockUpdate update : packet.getUpdates()) {
                    this.onBlockChange(update.getBlockPos(), update.getBlockState());
                }
            });
        } else if (e.getPacket() instanceof PlayerMoveS2CPacket) {
            mc.executeTask(() -> {
                this.towering = false;
                this.resetTellyAim();
            });
        }
    }

    @SubscribeEvent
    public void onSendPacket(SendPacketEvent e) {
        if (e.getPacket() instanceof PlayerMoveC2SPacket) {
            this.lastMoveHadPosition = ((PlayerMoveC2SPacket) e.getPacket()).hasPos();
        } else if (this.tellyBlockUse != null && e.getPacket() instanceof PlayerUseC2SPacket) {
            PlayerUseC2SPacket use = (PlayerUseC2SPacket) e.getPacket();
            if (this.tellyBlockUse.pos.equals(use.getPos()) && this.tellyBlockUse.facing.getId() == use.getFace()) {
                this.tellyUsePacket = use;
            }
        }
    }

    @SubscribeEvent
    public void onDispatchPacket(DispatchPacketEvent e) {
        if (e.getPacket() == this.tellyUsePacket) {
            this.tellyUseDispatched = true;
        }
    }

    public boolean isBlockUsePredictionBlocked(BlockPos support, Direction face) {
        return this.tellyBlockUse != null
                && this.tellyBlockUse.pos.equals(support)
                && this.tellyBlockUse.facing == face
                && !this.tellyUseDispatched;
    }

    private void onBlockChange(BlockPos pos, BlockState state) {
        if (mc.player == null || !this.isEnabled()) {
            return;
        }
        Record entry = this.records.get(pos);
        if (entry == null) {
            return;
        }
        boolean wasConfirmed = entry.confirmed;
        entry.confirmed = true;
        boolean accepted = this.isLegitTelly() ? !canReplace(state.getBlock(), pos) : state.getBlock() != Blocks.AIR;
        if (accepted) {
            if (!wasConfirmed && this.rejectTicks >= 1) {
                this.rejectTicks--;
            }
            return;
        }
        if (this.isLegitTelly() && pos.equals(this.lastPlacedPos)) {
            this.lastPlacedPos = null;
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

    private PlacementPlan predict(float[] rotation) {
        BlockPos center = this.lastPlacedPos;
        boolean flight = this.isJumpTellyFlight();
        boolean canPlanTelly = flight && this.placeReady && this.canPlaceNow();
        TellyAim aim = this.tellyAim;
        if (this.finishingTelly) {
            return canPlanTelly ? this.predictTellyStop(rotation, center) : null;
        }
        if (aim != null && aim.hop != null) {
            return canPlanTelly ? this.findDiagonalSweep(center) : null;
        }
        boolean hasRaisedRow = flight && aim != null && aim.lastRaised() != null;
        BlockPos opening = canPlanTelly
                        && aim != null
                        && aim.isOpening()
                        && this.isStraightTellyInput()
                        && mc.player.getHorizontalFacing() == aim.takeoffDirection
                ? aim.takeoffGap
                : null;
        TellyPlacement.Landing landing = canPlanTelly && (!this.jumpTellyPlaced || aim != null)
                ? this.predictTellyLanding(this.newJumpTellySim(this.serverYaw(), this.serverPitch(), center), false)
                : null;
        if (landing != null) {
            if (aim != null) {
                if (landing.supported) {
                    // A speed change can move touchdown back onto an earlier part of the row.
                    this.jumpTellyPlaced |= !this.jumpTellyPlaced
                            && landing.cells.stream()
                                    .anyMatch(block -> aim.raisedBlocks.contains(block) && hasCollision(block));
                }
                PlacementPlan sweep = this.findJumpTellySweep(landing, center);
                if (sweep != null || landing.supported) {
                    return sweep;
                }
            }
            if (!landing.supported && !hasRaisedRow) {
                Target target = opening == null
                        ? this.findJumpTellyTarget(rotation, landing)
                        : this.findBestPlacement(
                                mc.player.getEyePosition(1.0F), opening, rotation, null, aim.takeoffDirection);
                if (target != null) {
                    return new PlacementPlan(target, 0, landing.ticks, false);
                }
            }
        }
        // Stay on the takeoff gap and its raised row even if lower terrain offers a closer ray.
        return hasRaisedRow || opening != null ? null : this.planBridge(rotation, center, flight);
    }

    private PlacementPlan planBridge(float[] rotation, BlockPos center, boolean tellyFlight) {
        LocalClientPlayerEntity player = mc.player;
        int bridgeY = this.jumpTellyFeetY - 1;
        // one simulation gives every future state: state[t] = player after t ticks
        List<State> states = new ArrayList<>(10);
        states.add(new State(player));
        SimulatedPlayer sim = this.flatFlick != null
                        && !this.towering
                        && !this.hasManualJumpInput()
                        && !mc.options.sneakKey.isPressed()
                        && !player.hasItemInUse()
                ? this.newFlatSim(this.serverYaw(), this.serverPitch(), center)
                : newSim(player.input);
        for (int i = 0; i < 8; i++) {
            sim.tick();
            states.add(new State(sim));
        }
        int mode = (int) this.noAscendMode.getInput();
        boolean jumpKey = this.hasManualJumpInput();
        boolean noAscend = !this.towering && this.noAscendActive;
        boolean canBuffer = noAscend && !this.keepBaseY;
        boolean stationaryJump = jumpKey && !this.isMoving() && Math.hypot(player.velocityX, player.velocityZ) < 0.035;
        boolean stable = this.rotationsEnabled.isToggled() && this.useStableYaw(jumpKey);
        List<List<BlockPos>> stableTargets = stable ? new ArrayList<>(5) : null;
        for (int tick = 0; tick < 5; tick++) {
            State current = states.get(tick);
            List<State> path = states.subList(tick, tick + 5);
            State second = path.get(1);
            float travelYaw = yawBetween(second.pos(), current.pos());
            double heightAbove = current.y - this.baseY;
            boolean airborneOk = canBuffer && (int) current.y - 1 >= 255;
            boolean falling = canBuffer && mode == 1 && current.fallDistance > 0.0F;
            boolean buffering = airborneOk || falling;
            boolean downward = noAscend && !buffering;
            double nextLevel = this.baseY + 1;
            boolean lowOnly = this.towering && this.isHypixel()
                    || falling && !airborneOk && current.y >= nextLevel && current.y + current.velocityY < nextLevel;

            Vec3d position = new Vec3d(current.x, downward ? (double) this.baseY : current.y, current.z);
            BlockPos playerBlock = new BlockPos(position);
            Box playerBox = playerBoundsAt(position);
            Set<BlockPos> supports = new LinkedHashSet<>();
            BlockPos referencePos =
                    center != null && second.y - current.y < -0.5 && center.getY() <= current.y ? center : null;
            double nearestSupport = Double.POSITIVE_INFINITY;
            for (int dx = -4; dx < 4; dx++) {
                for (int dy = -3; dy < 0; dy++) {
                    for (int dz = -4; dz < 4; dz++) {
                        BlockPos candidate =
                                new BlockPos((int) Math.floor(position.x + dx), (int) Math.floor(position.y + dy), (int)
                                        Math.floor(position.z + dz));
                        if (!hasCollision(candidate)) {
                            continue;
                        }
                        // After a raised landing, extend the new deck instead of finding a closer
                        // attachment on the lower bridge from the previous jump.
                        if (!stable && (!tellyFlight || candidate.getY() == bridgeY)) {
                            nearestSupport =
                                    Math.min(nearestSupport, distanceTo(position, candidate, travelYaw, false));
                        }
                        for (Direction facing : Direction.values()) {
                            BlockPos neighbour = candidate.offset(facing);
                            if (tellyFlight && neighbour.getY() != bridgeY
                                    || lowOnly && neighbour.getY() != (int) position.y - 1) {
                                continue;
                            }
                            if (facing == Direction.UP
                                    ? current.onGround
                                            || neighbour.getX() != playerBlock.getX()
                                            || neighbour.getZ() != playerBlock.getZ()
                                    : stationaryJump && current.velocityY > -0.2) {
                                continue;
                            }
                            double cx = neighbour.getX() + 0.5;
                            double cz = neighbour.getZ() + 0.5;
                            double horizontal = Math.sqrt(
                                    (cx - position.x) * (cx - position.x) + (cz - position.z) * (cz - position.z));
                            float angle =
                                    (float) (Math.atan2(position.z - cz, position.x - cx) * 180.0 / Math.PI) - 90.0F;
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
                        }
                    }
                }
            }

            List<BlockPos> sorted = new ArrayList<>(supports);
            sorted.sort(Comparator.comparingDouble(pos -> distanceTo(position, pos, travelYaw, true)));

            if (stable) {
                List<BlockPos> nearby = this.findStableTargets(sorted, path);
                Target solved = this.solve(current, nearby, rotation, false, tick, null);
                if (solved != null) {
                    return this.bridgePlan(solved, tick, current);
                }
                stableTargets.add(nearby);
                continue;
            }

            this.yawOffset = null;
            double minimumDistance = nearestSupport == Double.POSITIVE_INFINITY ? 0.0 : nearestSupport;
            for (BlockPos pos : sorted) {
                double distance = distanceTo(position, pos, travelYaw, false);
                if (minimumDistance < distance) {
                    continue;
                }
                Target target = this.findBestPlacement(current.eyes(), pos, rotation, null, null);
                if (target == null) {
                    continue;
                }
                boolean markPending = lowOnly && current.velocityY < 0.0;
                if (target.facing == Direction.UP) {
                    if (!buffering && pos.getY() >= 255) {
                        continue;
                    }
                    if (noAscend && !lowOnly) {
                        if (!buffering || heightAbove < 1.0 || heightAbove >= 2.0) {
                            continue;
                        }
                        if (current.velocityY < 0.0) {
                            if (!airborneOk) {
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
                } else if (buffering && !canReplace(new BlockPos(current.x, this.baseY - 1, current.z))) {
                    break;
                }
                if (markPending) {
                    this.keepBaseY = true;
                }
                return this.bridgePlan(target, tick, current);
            }
        }
        if (stable && this.yawOffset != null) {
            for (int tick = 0; tick < stableTargets.size(); tick++) {
                State state = states.get(tick);
                Target solved = this.solve(state, stableTargets.get(tick), rotation, true, tick, null);
                if (solved != null) {
                    return this.bridgePlan(solved, tick, state);
                }
            }
        }
        return null;
    }

    private PlacementPlan predictTellyStop(float[] rotation, BlockPos center) {
        SimulatedPlayer drift = this.newJumpTellySim(this.serverYaw(), this.serverPitch(), center);
        int highest = this.jumpTellyFeetY + (this.isLevelHop() ? 0 : 1);
        ItemStack held = mc.player.getDisplayItemInHand();
        int stock = mc.player.abilities.creativeMode ? 4 : held.size;
        Vec3d eyes = mc.player.getEyePosition(1.0F);
        for (int y = highest; y >= this.jumpTellyFeetY - 1; y--) {
            SimulatedPlayer touchdown = drift.fork();
            TellyPlacement.Landing landing = TellyPlacement.predict(touchdown, y, 12);
            if (landing == null) {
                continue;
            }
            Box edge = landing.supported ? this.unsteadyFootprint(touchdown) : null;
            if (landing.supported && edge == null) {
                return null;
            }
            List<BlockPos> cells = edge == null ? landing.cells : TellyPlacement.landingCells(edge, edge, y - 1);
            Target target =
                    this.findLandingExtension(eyes, rotation, cells, Math.min(stock, Math.min(4, landing.ticks)), true);
            if (target != null) {
                return new PlacementPlan(target, 0, landing.ticks, false);
            }
        }
        return null;
    }

    // On a movement release the native drag can carry the feet off even after a successful touchdown.
    private Box unsteadyFootprint(SimulatedPlayer drift) {
        double y = drift.getPos().y;
        for (int tick = 0; tick < JUMP_TELLY_LOOKAHEAD_TICKS; tick++) {
            Box feet = drift.getEntityBoundingBox();
            if (!drift.onGround || !hasFooting(feet, y)) {
                return feet;
            }
            if (Math.abs(drift.motionX) < 0.005 && Math.abs(drift.motionZ) < 0.005) {
                break;
            }
            drift.tick();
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
                    || box.maxY != landingY - 1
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
        List<BlockPos> floors = new ArrayList<>(landing.cells.size());
        for (BlockPos cell : landing.cells) {
            floors.add(cell.down());
        }
        return this.findLandingExtension(eyes, rotation, floors, landing.ticks > 2 ? 2 : 1, false);
    }

    // Search outwards from the feet until a live face can start a connected extension.
    private Target findLandingExtension(
            Vec3d eyes, float[] rotation, List<BlockPos> cells, int budget, boolean stopping) {
        // A regular climb searches at most one layer past the projected feet.
        Set<BlockPos> seen = budget > 2 ? new HashSet<>() : null;
        for (int step = 0; step < budget && !cells.isEmpty(); step++) {
            Set<BlockPos> next = step + 1 < budget ? new LinkedHashSet<>() : null;
            for (BlockPos cell : cells) {
                if (seen != null && !seen.add(cell) || !canReplace(cell) && (step == 0 || stopping)) {
                    continue;
                }
                Target target = this.findBestPlacement(eyes, cell, rotation, null, null);
                if (target != null) {
                    return target;
                }
                if (next != null) {
                    for (Direction side : Direction.values()) {
                        if (side.getOffsetY() == 0) {
                            next.add(cell.offset(side));
                        }
                    }
                }
            }
            if (next == null) {
                break;
            }
            cells = new ArrayList<>(next);
            cells.sort(Comparator.comparingDouble(pos -> BlockUtils.dist2PointAABB(eyes, pos)));
        }
        return null;
    }

    private SimulatedPlayer newJumpTellySim(float yaw, float pitch, BlockPos center) {
        SimulatedPlayer sim = newSim(this.jumpTellyMovement(yaw, center), yaw, pitch);
        sim.setSprintRequested(this.isSprintKeyDown());
        return sim;
    }

    private SimulatedPlayer newFlatSim(float yaw, float pitch, BlockPos center) {
        Input input = this.jumpTellyMovement(yaw, center);
        input.jumping = this.isFlatAutoJump() && mc.player.input.jumping;
        SimulatedPlayer sim = SimulatedPlayer.forWalkingPreview(input);
        sim.rotationYaw = yaw;
        sim.rotationPitch = pitch;
        return sim;
    }

    private Input jumpTellyMovement(float yaw, BlockPos center) {
        LocalClientPlayerEntity player = mc.player;
        return this.jumpTellyMovement(yaw, center, player.x, player.z);
    }

    private Input jumpTellyMovement(float yaw, BlockPos center, double x, double z) {
        Input input = tellyMovementKeys();
        float direction = RotationHelper.moveYaw(mc.player.yaw, input.movementForward, input.movementSideways);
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
        return Utils.forwardInput() > 0.0F && Utils.strafeInput() == 0.0F && !isOffAxis(wrap(mc.player.yaw));
    }

    private boolean isLevelHop() {
        return this.tellyAim != null && this.tellyAim.hop == TellyHop.LEVEL;
    }

    private PlacementPlan findDiagonalSweep(BlockPos center) {
        TellyAim aim = this.tellyAim;
        boolean level = this.isLevelHop();
        ItemStack held = mc.player.getDisplayItemInHand();
        if (!this.isUsableBlock(held) || !hasCollision(aim.foundation)) {
            return null;
        }
        float[] current = {this.serverYaw(), this.serverPitch()};
        SimulatedPlayer stride = this.newJumpTellySim(current[0], current[1], center);
        TellyPlacement.Landing landing = this.predictTellyLanding(stride.fork(), false);
        if (landing == null) {
            return null;
        }
        if (!level && hasLandingFooting(landing)) {
            this.jumpTellyPlaced = true;
            return null;
        }
        BlockPos floor = aim.foundation;
        BlockPos touchdown = landing.cells.get(0);
        Direction[] sides = aim.diagonalSides;
        float heading = this.getMovementDirection(mc.player.yaw);
        boolean steered = Math.abs(wrap(heading - aim.flick.takeoffYaw)) > 22.5F;
        Direction across = sides[1];
        boolean driftingAcross = (touchdown.getX() - floor.getX()) * across.getOffsetX()
                        + (touchdown.getZ() - floor.getZ()) * across.getOffsetZ()
                < 0;
        if (steered) {
            // A sprint impulse or a manual turn can move the landing across the other side of the row.
            Vec3d travel = getVectorForRotation(0.0F, heading);
            int dx = touchdown.getX() - floor.getX();
            int dz = touchdown.getZ() - floor.getZ();
            sides = diagonalSides(dx == 0 ? travel.x : dx, dz == 0 ? travel.z : dz);
        } else if (driftingAcross) {
            sides = new Direction[] {sides[0], across.getOpposite()};
        }
        DiagonalRow row = new DiagonalRow(floor, aim.lastRaised(), sides, steered || driftingAcross, null);
        int steps = landing.stepsFrom(floor);
        boolean opening = level && floor.equals(aim.runwayStart);
        int horizon = diagonalClickWindow(landing, floor);
        if (opening) {
            horizon = Math.min(horizon, Math.max(1, 5 - this.offGroundTicks));
        }
        // Lead toward the footpath behind the predicted touchdown rather than the nearest corner.
        float[] lead = opening && steps > 1
                ? new float[] {yawBetween(new Vec3d(floor), new Vec3d(touchdown)), current[1]}
                : null;
        BlockItem item = (BlockItem) held.getItem();
        int stock = mc.player.abilities.creativeMode ? Integer.MAX_VALUE : held.size;
        List<DiagonalClick> choices =
                this.diagonalClickChoices(stride.fork(), row, landing, current, item, stock, horizon, lead);
        int remaining = aim.approachTick - this.offGroundTicks;
        DiagonalClick previous = aim.approach != null && remaining >= 0 && remaining < horizon
                ? new DiagonalClick(aim.approach, remaining)
                : null;
        aim.approach = null;
        if (choices.isEmpty()) {
            return null;
        }
        DiagonalClick fallback =
                Collections.min(choices, Comparator.comparingDouble(click -> click.cost(current, lead)));
        if (level && row.upper == null && choices.get(0).wait == 0 && choices.get(0).target.facing == Direction.UP) {
            // Secure the first raised block while the level hop can still open the upper row.
            return new PlacementPlan(choices.get(0).target, 0, landing.ticks, true);
        }
        // Keep the selected deadline as long as the ray and its continuation still work.
        if (previous != null
                && choices.stream()
                        .anyMatch(click -> click.wait == previous.wait && click.target.sameFace(previous.target))) {
            DiagonalRoute route = this.previewDiagonalRoute(stride, current, row, previous, item, stock);
            if (route != null) {
                return this.followDiagonalRoute(route, current, landing.ticks);
            }
        }
        choices.sort(Comparator.comparingDouble(click -> click.speed(current)));
        DiagonalRoute best = this.previewDiagonalRoute(stride, current, row, fallback, item, stock);
        for (int i = 0; i < Math.min(DIAGONAL_AIM_CHOICES, choices.size()); i++) {
            DiagonalClick click = choices.get(i);
            if (click != fallback) {
                DiagonalRoute route = this.previewDiagonalRoute(stride, current, row, click, item, stock);
                if (route != null && route.betterThan(best)) {
                    best = route;
                }
            }
        }
        return best == null
                ? PlacementPlan.sweep(fallback.target, current, fallback.wait, landing.ticks)
                : this.followDiagonalRoute(best, current, landing.ticks);
    }

    private PlacementPlan followDiagonalRoute(DiagonalRoute route, float[] current, int landingTicks) {
        DiagonalClick click = route.first;
        DiagonalClick queued = click.wait == 0 ? route.second : click;
        if (queued != null) {
            this.tellyAim.approach = queued.target;
            this.tellyAim.approachTick = this.offGroundTicks + queued.wait + (click.wait == 0 ? 1 : 0);
        }
        return PlacementPlan.sweep(click.target, current, click.wait, landingTicks);
    }

    private static int diagonalClickWindow(TellyPlacement.Landing landing, BlockPos floor) {
        return Math.min(JUMP_TELLY_PLACE_TICKS, Math.max(1, landing.ticks - landing.stepsFrom(floor)));
    }

    private List<DiagonalClick> diagonalClickChoices(
            SimulatedPlayer stride,
            DiagonalRow row,
            TellyPlacement.Landing landing,
            float[] current,
            BlockItem item,
            int stock,
            int horizon,
            float[] lead) {
        List<DiagonalClick> choices = new ArrayList<>();
        boolean level = this.isLevelHop();
        BlockPos floor = row.floor;
        BlockPos upper = row.upper;
        int steps = landing.stepsFrom(floor);
        boolean floorAhead = upper != null && followsDiagonal(floor, upper, row.sides);
        boolean upperAhead = upper != null && followsDiagonal(upper, floor, row.sides);
        if (upper != null && (row.steered || !floorAhead && !upperAhead)) {
            // After the rows diverge, a stale upper block must not block a top from the closer floor.
            floorAhead = steps < landing.stepsFrom(upper);
            upperAhead = !floorAhead;
        }
        boolean extend = !landing.supported || !landing.overlapsAfter(floor);
        boolean spareTop = !floor.equals(this.tellyAim.runwayStart) && stock > steps + 3;
        for (int wait = 0; wait < horizon && !stride.onGround; wait++) {
            if ((upper == null || floorAhead) && (!level || spareTop && landing.ticks - wait > steps + 1)) {
                Target top = this.aimDiagonalFace(stride, floor.up(), Direction.UP, current, item, null, row.preview);
                if (top != null) {
                    choices.add(new DiagonalClick(top, wait));
                }
            }
            if (!level && upper != null && (!row.steered || upperAhead)) {
                this.addDiagonalSides(choices, stride, row, upper, current, null, item, landing, wait);
            }
            if (extend && (level || !upperAhead)) {
                this.addDiagonalSides(choices, stride, row, floor, current, lead, item, landing, wait);
            }
            stride.tick();
            if (stride.isCollidedHorizontally) {
                break;
            }
        }
        return choices;
    }

    private void addDiagonalSides(
            List<DiagonalClick> choices,
            SimulatedPlayer stride,
            DiagonalRow row,
            BlockPos anchor,
            float[] current,
            float[] lead,
            BlockItem item,
            TellyPlacement.Landing landing,
            int wait) {
        int distance = landing.stepsFrom(anchor);
        for (Direction side : row.sides) {
            BlockPos next = anchor.offset(side);
            boolean progresses = landing.stepsFrom(next) < distance;
            if (!followsDiagonal(next, row.floor, row.sides)
                    || !progresses && !(landing.supported && landing.overlapsAfter(next))) {
                continue;
            }
            Target candidate = this.aimDiagonalFace(stride, next, side, current, item, lead, row.preview);
            if (candidate != null && (progresses || this.canSweepTo(stride, candidate, item, SweepProof.FOOTING))) {
                choices.add(new DiagonalClick(candidate, wait));
            }
        }
    }

    private Target aimDiagonalFace(
            SimulatedPlayer stride,
            BlockPos next,
            Direction side,
            float[] current,
            BlockItem item,
            float[] lead,
            BlockPos placed) {
        if (placed == null) {
            return this.aimTellySweep(stride, next, side, current, item, null, SweepProof.PATH, INSTANT_TURN, lead);
        }
        if (next.equals(placed)
                || !canReplace(next)
                || stride.getEntityBoundingBox().intersects(blockBox(next))) {
            return null;
        }
        BlockPos support = next.offset(side.getOpposite());
        if (support.equals(placed)) {
            return this.aimPreviewFace(this.tellyEyes(stride), support, side, current, Collections.emptyList());
        }
        return this.aimTellySweep(
                stride, next, side, current, item, blockBox(placed), SweepProof.RAY, INSTANT_TURN, null);
    }

    private DiagonalRoute previewDiagonalRoute(
            SimulatedPlayer stride, float[] current, DiagonalRow row, DiagonalClick click, BlockItem item, int stock) {
        DiagonalPreview first = this.previewDiagonalClick(stride, current, row, click, item);
        if (first == null) {
            return null;
        }
        DiagonalRow nextRow = row.after(click.target.placedPos);
        float[] nextAim = {click.target.yaw, click.target.pitch};
        double travel = turnFrom(current, click.target);
        if (this.finishesDiagonalHop(first.landing, nextRow)) {
            return new DiagonalRoute(click, null, true, first.peak, travel);
        }
        first.sim.tick();
        if (stock < 2 || first.sim.onGround || first.sim.isCollidedHorizontally || first.landing.ticks <= 1) {
            return null;
        }
        TellyPlacement.Landing landing = this.predictTellyLanding(first.sim.fork(), false);
        if (landing == null) {
            return null;
        }
        int horizon = Math.min(first.landing.ticks - 1, diagonalClickWindow(landing, nextRow.floor));
        List<DiagonalClick> choices =
                this.diagonalClickChoices(first.sim.fork(), nextRow, landing, nextAim, item, stock - 1, horizon, null);
        choices.sort(Comparator.comparingDouble(next -> next.speed(nextAim)));
        DiagonalRoute best = null;
        for (int i = 0; i < Math.min(DIAGONAL_AIM_CHOICES, choices.size()); i++) {
            DiagonalClick next = choices.get(i);
            DiagonalPreview second = this.previewDiagonalClick(first.sim, nextAim, nextRow, next, item);
            if (second != null) {
                boolean supported = this.finishesDiagonalHop(second.landing, nextRow.after(next.target.placedPos));
                double total = travel + turnFrom(nextAim, next.target);
                double excess = total - turnFrom(current, next.target);
                DiagonalRoute route =
                        new DiagonalRoute(click, next, supported, Math.max(first.peak, second.peak), total + excess);
                if (route.betterThan(best)) {
                    best = route;
                }
            }
        }
        return best;
    }

    private boolean finishesDiagonalHop(TellyPlacement.Landing landing, DiagonalRow row) {
        if (this.isLevelHop()) {
            return row.upper != null && landing.landsOver(row.floor) && !row.floor.equals(this.tellyAim.runwayStart);
        }
        return row.upper != null && landing.catches(row.upper) || hasLandingFooting(landing);
    }

    private DiagonalPreview previewDiagonalClick(
            SimulatedPlayer stride, float[] current, DiagonalRow row, DiagonalClick click, BlockItem item) {
        SimulatedPlayer sim = stride.fork();
        double peak = 0.0;
        for (int remaining = click.wait; remaining >= 0; remaining--) {
            float[] next = stepToward(current, click.target, 1.0F / (remaining + 1));
            peak = Math.max(peak, turnFrom(current, next[0], next[1]));
            current = next;
            if (remaining > 0) {
                this.setTellyMovement(sim, current[0], current[1], row.floor);
                sim.tick();
                if (sim.onGround || sim.isCollidedHorizontally) {
                    return null;
                }
            }
        }
        Target target = click.target;
        Vec3d eyes = this.tellyEyes(sim);
        BlockPos placed = row.preview;
        boolean synthetic = target.pos.equals(placed);
        Target hit = synthetic
                ? this.tracePreviewFace(eyes, placed, target.facing, blockBox(placed), current, Collections.emptyList())
                : this.raycastFace(
                        eyes, current, target.placedPos, target.facing, placed == null ? null : blockBox(placed));
        if (!target.sameFace(hit)
                || synthetic && hit.isInvalidHitVec()
                || !this.previewBlock(sim, hit, hit.placedPos, item)) {
            return null;
        }
        BlockPos tip = this.isLevelHop() && hit.facing == Direction.UP ? row.floor : hit.placedPos;
        TellyPlacement.Landing landing = this.predictSweepLanding(sim.fork(), tip);
        return landing == null ? null : new DiagonalPreview(sim, landing, peak);
    }

    private static boolean followsDiagonal(BlockPos pos, BlockPos floor, Direction[] sides) {
        int dx = pos.getX() - floor.getX();
        int dz = pos.getZ() - floor.getZ();
        return dx * sides[0].getOffsetX() + dz * sides[0].getOffsetZ() >= 0
                && dx * sides[1].getOffsetX() + dz * sides[1].getOffsetZ() >= 0;
    }

    private static Direction[] diagonalSides(double dx, double dz) {
        Direction x = dx > 0.0 ? Direction.EAST : Direction.WEST;
        Direction z = dz > 0.0 ? Direction.SOUTH : Direction.NORTH;
        return Math.abs(dx) > Math.abs(dz) ? new Direction[] {x, z} : new Direction[] {z, x};
    }

    private PlacementPlan findJumpTellySweep(TellyPlacement.Landing landing, BlockPos center) {
        ItemStack held = mc.player.getDisplayItemInHand();
        if (!this.isMoving() || !this.isUsableBlock(held)) {
            return null;
        }
        BlockItem item = (BlockItem) held.getItem();
        List<BlockPos> raised = this.tellyAim.raisedBlocks;
        boolean rising = raised.isEmpty();
        BlockPos anchor = rising ? this.tellyAim.foundation : this.tellyAim.lastRaised();
        if (anchor == null || !hasCollision(anchor)) {
            return null;
        }
        float[] current = {this.serverYaw(), this.serverPitch()};
        Direction forward = this.isStraightTellyInput() ? mc.player.getHorizontalFacing() : null;
        if (anchor.equals(center)
                && !this.tellyAim.capPlaced
                && this.stage != Stage.RETURN
                && (forward != null
                        ? raised.contains(anchor.offset(forward.getOpposite()))
                        : raised.size() > 1
                                && !landing.supported
                                && (mc.player.abilities.creativeMode || held.size >= 7))) {
            PlacementPlan top = this.followTellyRay(landing, anchor, forward, current, held);
            if (top != null) {
                return top;
            }
        }
        boolean needsLandingExit = landing.supported
                && !rising
                && (forward == null ? this.needsRefillFooting() : forward != this.tellyAim.takeoffDirection)
                && !hasLandingFooting(landing);
        if (landing.supported && !needsLandingExit) {
            return null;
        }
        SimulatedPlayer stride = this.newJumpTellySim(current[0], current[1], forward == null ? center : anchor);
        if (forward == null && !needsLandingExit) {
            int stock = mc.player.abilities.creativeMode ? landing.ticks : held.size;
            AngledRoute route =
                    this.findAngledRoute(stride.fork(), anchor, current, landing, held, stock, new ArrayList<>(4));
            if (route != null) {
                return PlacementPlan.sweep(route.target, current, route.wait, landing.ticks);
            }
        }
        Direction[] faces = rising ? TOP_FACE : Direction.BY_ID_HORIZONTAL;
        int horizon = forward != null
                ? Math.min(2, landing.ticks)
                : Math.min(rising ? 2 : JUMP_TELLY_PLACE_TICKS, diagonalClickWindow(landing, anchor));
        PlacementPlan choice = null;
        double approachTurn = Double.POSITIVE_INFINITY;
        int remaining = landing.stepsFrom(anchor);
        for (int tick = 0; tick < horizon && !stride.onGround; tick++) {
            Target best = null;
            double bestTurn = Double.POSITIVE_INFINITY;
            boolean waiting = choice != null && choice.hasPlacement();
            for (Direction side : faces) {
                BlockPos next = anchor.offset(side);
                boolean extendsRow =
                        needsLandingExit ? landing.overlapsAfter(next) : landing.stepsFrom(next) < remaining;
                if (!rising && !extendsRow
                        || !canReplace(next)
                        || tick == 0 && !BlockUtils.canPlaceBlockOnSide(held, anchor, side)) {
                    continue;
                }
                // Once the remaining clicks fill the window, the first face needs to be reached now.
                RotModel turnModel = forward == null && (tick != 0 || horizon == 1) ? INSTANT_TURN : TELLY_SWEEP_TURN;
                Target target = waiting
                        ? this.raycastFace(this.tellyEyes(stride), current, next, side, null)
                        : this.aimTellySweep(stride, next, side, current, item, null, SweepProof.PATH, turnModel, null);
                if (target == null || waiting && !this.canSweepTo(stride, target, item, SweepProof.FOOTING)) {
                    continue;
                }
                double turn = side == forward ? -1.0 : turnFrom(current, target);
                if (turn < bestTurn) {
                    best = target;
                    bestTurn = turn;
                }
            }
            if (best != null) {
                if (waiting || forward != null) {
                    return new PlacementPlan(best, tick, landing.ticks, true);
                }
                if (tick == 0) {
                    choice = new PlacementPlan(best, 0, landing.ticks, true);
                    horizon = Math.min(horizon, 2);
                } else if (bestTurn / (tick + 1) < approachTurn) {
                    approachTurn = bestTurn / (tick + 1);
                    choice = PlacementPlan.sweep(best, current, tick, landing.ticks);
                }
            }
            // Stay on the next face as it comes into view instead of starting another flat extension.
            stride.tick();
            if (stride.isCollidedHorizontally) {
                break;
            }
        }
        return choice;
    }

    /** Compare connected routes through touchdown, using the last block as the only attachment. */
    private AngledRoute findAngledRoute(
            SimulatedPlayer stride,
            BlockPos anchor,
            float[] current,
            TellyPlacement.Landing landing,
            ItemStack held,
            int stock,
            List<BlockPos> preview) {
        if (stock <= 0) {
            return null;
        }
        boolean rising = anchor.getY() < this.jumpTellyFeetY;
        Direction[] faces = rising ? TOP_FACE : Direction.BY_ID_HORIZONTAL;
        BlockItem item = (BlockItem) held.getItem();
        int remaining = landing.stepsFrom(anchor);
        int horizon = diagonalClickWindow(landing, anchor);
        AngledRoute best = null;
        for (int wait = 0; wait < horizon && !stride.onGround; wait++) {
            Vec3d eyes = this.tellyEyes(stride);
            for (Direction side : faces) {
                BlockPos next = anchor.offset(side);
                if (!canReplace(next)
                        || preview.contains(next)
                        || !rising && landing.stepsFrom(next) >= remaining
                        || preview.isEmpty() && wait == 0 && !BlockUtils.canPlaceBlockOnSide(held, anchor, side)) {
                    continue;
                }
                if (stride.getEntityBoundingBox().intersects(blockBox(next))) {
                    continue;
                }
                Target target = preview.isEmpty()
                        ? this.aimTellySweep(
                                stride,
                                next,
                                side,
                                current,
                                item,
                                null,
                                SweepProof.PATH,
                                wait == 0 && horizon > 1 ? TELLY_SWEEP_TURN : INSTANT_TURN,
                                null)
                        : this.aimPreviewFace(eyes, anchor, side, current, preview);
                if (target == null) {
                    continue;
                }
                double turn = turnFrom(current, target);
                if (best != null && turn >= best.turn) {
                    continue;
                }
                SimulatedPlayer placed = stride.fork();
                if (!this.previewBlock(placed, target, next, item)) {
                    continue;
                }
                TellyPlacement.Landing finish =
                        TellyPlacement.predict(placed.fork(), this.jumpTellyFeetY + 1, landing.ticks - wait, true);
                if (finish == null) {
                    continue;
                }
                if (!finish.catches(next)) {
                    if (finish.supported || finish.stepsFrom(next) >= finish.ticks) {
                        continue;
                    }
                    placed.tick();
                    preview.add(next);
                    AngledRoute continuation = this.findAngledRoute(
                            placed, next, new float[] {target.yaw, target.pitch}, finish, held, stock - 1, preview);
                    preview.remove(preview.size() - 1);
                    if (continuation == null) {
                        continue;
                    }
                    turn += continuation.turn;
                }
                if (best == null || turn < best.turn) {
                    best = new AngledRoute(target, wait, turn);
                }
            }
            // Once support is available, keep the last airborne tick free for the forward turn.
            if (best != null && (best.turn == 0.0 || landing.ticks - wait <= 2)) {
                break;
            }
            stride.tick();
            if (stride.isCollidedHorizontally || stride.getPos().y < this.jumpTellyFeetY) {
                break;
            }
        }
        return best;
    }

    private Target aimPreviewFace(
            Vec3d eyes, BlockPos anchor, Direction side, float[] current, List<BlockPos> preview) {
        Box support = blockBox(anchor);
        Target hit = this.tracePreviewFace(eyes, anchor, side, support, current, preview);
        if (hit != null) {
            return hit;
        }
        List<Candidate> samples = new ArrayList<>();
        this.sampleFace(eyes, support, side.getOpposite(), samples);
        samples.sort(Comparator.comparingDouble(candidate -> turnFrom(current, candidate.yaw, candidate.pitch)));
        return firstTarget(
                samples,
                this.sweepRotation(INSTANT_TURN, current, side),
                aim -> this.tracePreviewFace(eyes, anchor, side, support, aim, preview));
    }

    private Target tracePreviewFace(
            Vec3d eyes, BlockPos anchor, Direction side, Box support, float[] rotation, List<BlockPos> preview) {
        Vec3d look = getVectorForRotation(rotation[1], rotation[0]);
        double reach = mc.interactionManager.getReach();
        Vec3d end = eyes.add(look.x * reach, look.y * reach, look.z * reach);
        HitResult hit = support.clip(eyes, end);
        if (hit == null || hit.face != side) {
            return null;
        }
        double distance = eyes.squaredDistanceTo(hit.facePos);
        HitResult obstruction = mc.world.rayTrace(eyes, hit.facePos, false, false, true);
        if (obstruction != null
                && obstruction.type == HitResult.Type.BLOCK
                && eyes.squaredDistanceTo(obstruction.facePos) < distance) {
            return null;
        }
        for (BlockPos block : preview) {
            if (!block.equals(anchor)) {
                HitResult occupied = blockBox(block).clip(eyes, hit.facePos);
                if (occupied != null && eyes.squaredDistanceTo(occupied.facePos) < distance) {
                    return null;
                }
            }
        }
        return new Target(anchor, side, hit.facePos, rotation[0], rotation[1], anchor.offset(side));
    }

    private PlacementPlan followTellyRay(
            TellyPlacement.Landing landing, BlockPos anchor, Direction forward, float[] rotation, ItemStack held) {
        BlockPos above = anchor.up();
        if (landing.ticks < 2 || !canReplace(above) || !mc.player.abilities.creativeMode && held.size < 2) {
            return null;
        }
        SimulatedPlayer stride = this.newJumpTellySim(rotation[0], rotation[1], anchor);
        Target immediate = null;
        // The stride can carry the same ray from the side to the top and back onto the side.
        for (int tick = 0; tick <= Math.min(2, landing.ticks - 2); tick++) {
            Target hit = this.raycastFace(this.tellyEyes(stride), rotation, above, Direction.UP, null);
            if (hit != null
                    && !stride.getEntityBoundingBox().intersects(blockBox(above))
                    && this.previewTellyFinish(
                            stride.fork(), hit, forward, (BlockItem) held.getItem(), immediate != null)) {
                if (tick != 0) {
                    return new PlacementPlan(hit, tick, landing.ticks, true);
                }
                // Keep this click in reserve while looking for a later hit with a supported exit.
                immediate = hit;
            }
            stride.tick();
            if (stride.onGround || stride.isCollidedHorizontally) {
                break;
            }
        }
        return immediate == null ? null : new PlacementPlan(immediate, 0, landing.ticks, true);
    }

    private Target aimTellySweep(
            SimulatedPlayer stride,
            BlockPos next,
            Direction side,
            float[] current,
            BlockItem item,
            Box obstruction,
            SweepProof proof,
            RotModel model,
            float[] lead) {
        boolean diagonal = this.tellyAim.hop != null;
        if (diagonal
                && proof != SweepProof.RAY
                && (!canReplace(next) || stride.getEntityBoundingBox().intersects(blockBox(next)))) {
            return null;
        }
        Vec3d eyes = this.tellyEyes(stride);
        Predicate<Target> safe = hit -> proof == SweepProof.RAY || this.canSweepTo(stride, hit, item, proof);
        Target target = this.raycastFace(eyes, current, next, side, obstruction);
        if (target != null && safe.test(target)) {
            return target;
        }
        UnaryOperator<float[]> rotation = this.sweepRotation(model, current, side);
        if (lead != null) {
            target = this.findBestPlacement(eyes, next, lead, rotation, side, obstruction, safe);
            if (target != null) {
                return target;
            }
        }
        target = this.findBestPlacement(eyes, next, current, rotation, side, obstruction, safe);
        // Keep the straight lead-in ray intact so player motion carries it onto the higher top.
        boolean trim = proof != SweepProof.RAY
                && (diagonal || obstruction != null || this.tellyAim.capPlaced || !this.isStraightTellyInput());
        return target != null && trim ? this.trimTurn(eyes, target, current, obstruction, safe) : target;
    }

    private UnaryOperator<float[]> sweepRotation(RotModel model, float[] current, Direction face) {
        // A level-hop top continues the vertical sweep without introducing a yaw change.
        boolean holdYaw = this.isLevelHop() && face == Direction.UP;
        return wanted -> applyModel(model, current, holdYaw ? new float[] {current[0], wanted[1]} : wanted);
    }

    private Target trimTurn(Vec3d eyes, Target target, float[] current, Box obstruction, Predicate<Target> safe) {
        Box support = getCollisionBox(target.pos);
        if (support == null || turnFrom(current, target) == 0.0) {
            return target;
        }
        Target held = this.raycastFace(eyes, current, target.placedPos, target.facing, obstruction);
        if (target.sameFace(held) && held.hasFaceMargin(support) && safe.test(held)) {
            return held;
        }
        Target desired = target;
        float low = 0.0F;
        float high = 1.0F;
        for (int step = 0; step < 5; step++) {
            float scale = (low + high) * 0.5F;
            Target closer = this.raycastFace(
                    eyes, stepToward(current, desired, scale), target.placedPos, target.facing, obstruction);
            if (desired.sameFace(closer) && closer.hasFaceMargin(support) && safe.test(closer)) {
                target = closer;
                high = scale;
            } else {
                low = scale;
            }
        }
        return target;
    }

    private static double turnFrom(float[] rotation, Target target) {
        return turnFrom(rotation, target.yaw, target.pitch);
    }

    private static double turnFrom(float[] rotation, float yaw, float pitch) {
        return Math.hypot(wrap(yaw - rotation[0]), pitch - rotation[1]);
    }

    private static float[] stepToward(float[] current, Target target, float fraction) {
        return applyModel(INSTANT_TURN, current, interpolateTurn(current, target.yaw, target.pitch, fraction));
    }

    private boolean canSweepTo(SimulatedPlayer stride, Target target, BlockItem item, SweepProof proof) {
        TellyPlacement.Landing landing = this.predictTellySweep(stride.fork(), target, item);
        BlockPos pos = target.placedPos;
        return landing != null
                && (proof == SweepProof.PATH
                        || landing.landsOver(pos) && (proof != SweepProof.FOOTING || landing.overlapsAfter(pos)));
    }

    private boolean previewTellyFinish(
            SimulatedPlayer sim, Target top, Direction forward, BlockItem item, boolean delayed) {
        BlockPos middle = top.pos;
        if (!this.previewBlock(sim, top, middle, item)) {
            return false;
        }
        Box obstruction = blockBox(top.placedPos);
        float[] current = {top.yaw, top.pitch};
        Vec3d direction = getVectorForRotation(0.0F, this.getMovementDirection(mc.player.yaw));
        for (int tick = 1; tick < JUMP_TELLY_PLACE_TICKS; tick++) {
            sim.tick();
            if (sim.onGround
                    || sim.isCollidedHorizontally
                    || sim.getEntityBoundingBox().minY < this.jumpTellyFeetY + 1) {
                break;
            }
            for (Direction side : Direction.BY_ID_HORIZONTAL) {
                if (forward != null
                        ? side != forward
                        : direction.x * side.getOffsetX() + direction.z * side.getOffsetZ() <= 1.0E-4) {
                    continue;
                }
                BlockPos end = middle.offset(side);
                if (canReplace(end)
                        && this.aimTellySweep(
                                        sim,
                                        end,
                                        side,
                                        current,
                                        item,
                                        obstruction,
                                        delayed || forward == null ? SweepProof.FOOTING : SweepProof.TOUCHDOWN,
                                        TELLY_SWEEP_TURN,
                                        null)
                                != null) {
                    return true;
                }
            }
        }
        return false;
    }

    private Vec3d tellyEyes(SimulatedPlayer sim) {
        return sim.getPos().add(0.0, mc.player.getEyeHeight(), 0.0);
    }

    private boolean previewBlock(SimulatedPlayer sim, Target target, BlockPos center, BlockItem item) {
        if (sim.getEntityBoundingBox().intersects(blockBox(target.placedPos))) {
            return false;
        }
        this.setTellyMovement(sim, target.yaw, target.pitch, center);
        sim.setBlockState(target.placedPos, item.getBlock().defaultState());
        return true;
    }

    private void setTellyMovement(SimulatedPlayer sim, float yaw, float pitch, BlockPos center) {
        Vec3d pos = sim.getPos();
        Input input = this.jumpTellyMovement(yaw, center, pos.x, pos.z);
        sim.movementInput.movementForward = input.movementForward;
        sim.movementInput.movementSideways = input.movementSideways;
        sim.rotationYaw = yaw;
        sim.rotationPitch = pitch;
    }

    private TellyPlacement.Landing predictTellySweep(SimulatedPlayer sim, Target target, BlockItem item) {
        if (!this.previewBlock(sim, target, target.placedPos, item)) {
            return null;
        }
        BlockPos tip = this.isLevelHop() && target.facing == Direction.UP ? this.tellyAim.foundation : target.placedPos;
        return this.predictSweepLanding(sim, tip);
    }

    private TellyPlacement.Landing predictSweepLanding(SimulatedPlayer sim, BlockPos tip) {
        TellyPlacement.Landing landing = this.predictTellyLanding(sim, true);
        return landing != null && (landing.supported || landing.stepsFrom(tip) < landing.ticks) ? landing : null;
    }

    private TellyPlacement.Landing predictTellyLanding(SimulatedPlayer sim, boolean clearPath) {
        boolean level = this.isLevelHop();
        return TellyPlacement.predict(
                sim, this.jumpTellyFeetY + (level ? 0 : 1), level ? 12 : JUMP_TELLY_LOOKAHEAD_TICKS, clearPath);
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
        return landing != null && landing.catches(target.placedPos);
    }

    private void rememberAim(Target target) {
        this.targetYaw = target.yaw;
        this.targetPitch = target.pitch;
    }

    private PlacementPlan bridgePlan(Target target, int tick, State state) {
        if (tick > 0 && this.isFlatSweep() && target.placedPos.getY() == this.baseY - 1) {
            float[] current = {this.serverYaw(), this.serverPitch()};
            Target held = this.raycastFace(state.eyes(), current, target.placedPos, target.facing, null);
            if (held != null && this.sameMovement(target.yaw, held.yaw, target.placedPos)) {
                target = held;
            }
        }
        return new PlacementPlan(target, tick, 0, false);
    }

    private boolean isFlatSweep() {
        return this.flatFlick != null && this.flatFlick.placed && !this.flatFlick.returned && !this.towering;
    }

    // ================================================================ geometry (PlacementFinder)

    private static double distanceTo(Vec3d from, BlockPos pos, float travelYaw, boolean horizontalOnly) {
        double radians = Math.toRadians(travelYaw);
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

    private Target recompute(Target previous, UnaryOperator<float[]> aim) {
        if (previous == null) {
            return null;
        }
        if (!this.useRaycast()) {
            return previous;
        }
        LocalClientPlayerEntity player = mc.player;
        final float[] current = new float[] {this.serverYaw(), this.serverPitch()};
        UnaryOperator<float[]> filter = aim != null ? aim : ignored -> current;
        BlockPos target = previous.placedPos;
        if (this.yawOffset != null && this.useStableYaw(this.hasManualJumpInput())) {
            State self = new State(player);
            Target result = this.solve(self, Collections.singletonList(target), current, false, 0, filter);
            return result != null
                    ? result
                    : this.solve(self, Collections.singletonList(target), current, true, 0, filter);
        }
        Direction face = this.finishingTelly
                        || this.isJumpTellyStep(previous)
                        || this.tellyAim != null && target.equals(this.tellyAim.takeoffGap) && this.isJumpTellyFlight()
                ? previous.facing
                : null;
        return this.findBestPlacement(player.getEyePosition(1.0F), target, current, filter, face);
    }

    private boolean useStableYaw(boolean jumpKey) {
        return this.stableYaw.isToggled() && mc.player.onGround && !jumpKey && !this.towering && !this.noAscendActive;
    }

    private List<Candidate> findPlacementCandidates(Vec3d eyes, BlockPos pos, Direction requiredFace) {
        List<Candidate> candidates = new ArrayList<>();
        Box box = blockBox(pos);
        if (!mc.world.isUnobstructed(box, mc.player) || getCollisionBox(pos) != null) {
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

    private void sampleFace(Vec3d eyes, Box box, Direction facing, List<Candidate> out) {
        Direction side = facing.getOpposite();
        Flick flick = this.flick();
        double horizontalInset = flick == null ? faceInset() : flick.horizontalInset;
        double verticalInset = flick == null ? faceInset() : flick.verticalInset;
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

    private static double faceInset() {
        return Math.random() * 0.045 + 0.9;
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

    private Target findBestPlacement(
            Vec3d eyes, BlockPos target, float[] current, UnaryOperator<float[]> aim, Direction requiredFace) {
        return this.findBestPlacement(eyes, target, current, aim, requiredFace, null, hit -> true);
    }

    private Target findBestPlacement(
            Vec3d eyes,
            BlockPos target,
            float[] current,
            UnaryOperator<float[]> aim,
            Direction requiredFace,
            Box obstruction,
            Predicate<Target> valid) {
        List<Candidate> candidates = this.findPlacementCandidates(eyes, target, requiredFace);
        candidates.sort(Comparator.comparingDouble(c -> {
            float yawDelta = Math.abs(wrap(current[0] - c.yaw));
            float pitchDelta = Math.abs(current[1] - c.pitch);
            return pitchDelta * pitchDelta + yawDelta * yawDelta;
        }));
        return firstTarget(candidates, aim, rotation -> {
            Target hit = this.raycastFace(eyes, rotation, target, requiredFace, obstruction);
            return hit != null && valid.test(hit) ? hit : null;
        });
    }

    private static Target firstTarget(
            List<Candidate> candidates, UnaryOperator<float[]> aim, Function<float[], Target> trace) {
        for (Candidate candidate : candidates) {
            float[] rotation = {candidate.yaw, candidate.pitch};
            Target target = trace.apply(aim == null ? rotation : aim.apply(rotation));
            if (target != null) {
                return target;
            }
        }
        return null;
    }

    private Target raycastFace(Vec3d eyes, float[] rotation, BlockPos target, Direction face, Box obstruction) {
        Target hit = this.raycastPlacement(eyes, rotation, target::equals);
        return hit != null
                        && (face == null || hit.facing == face)
                        && (obstruction == null || obstruction.clip(eyes, hit.facePos) == null)
                ? hit
                : null;
    }

    private Target raycastSide(Vec3d eyes, float[] rotation, Collection<BlockPos> targets) {
        Target hit = this.raycastPlacement(eyes, rotation, targets::contains);
        return hit != null && hit.facing.getOffsetY() == 0 ? hit : null;
    }

    private Target raycastPlacement(Vec3d eyes, float[] rotation, Predicate<BlockPos> destination) {
        Target hit = this.traceTarget(eyes, rotation[0], MathHelper.clamp(rotation[1], -90.0F, 90.0F));
        return hit != null
                        && destination.test(hit.placedPos)
                        && !hit.placedPos.equals(hit.pos)
                        && getCollisionBox(hit.pos) != null
                        && !hit.isInvalidHitVec()
                ? hit
                : null;
    }

    private Target traceTarget(Vec3d eyes, float yaw, float pitch) {
        HitResult hit = rayTrace(eyes, yaw, pitch);
        return hit != null && hit.type == HitResult.Type.BLOCK
                ? new Target(hit.getPos(), hit.face, hit.facePos, yaw, pitch)
                : null;
    }

    // ================================================================ stable yaw (RotationSolver)

    private Target solve(
            State player,
            Collection<BlockPos> positions,
            float[] current,
            boolean strict,
            int maxBlocks,
            UnaryOperator<float[]> aim) {
        int belowY = (int) Math.floor(mc.player.y) - 1;
        List<BlockPos> candidates = new ArrayList<>();
        for (BlockPos pos : positions) {
            if (pos.getY() == belowY
                    && getCollisionBox(pos) == null
                    && canReplace(pos)
                    && mc.world.isUnobstructed(blockBox(pos), mc.player)) {
                candidates.add(pos);
            }
        }
        if (candidates.isEmpty()) {
            return null;
        }
        float cameraYaw = mc.player.yaw;
        List<Float> yaws = new ArrayList<>(8);
        for (int i = 0; i < 8; i++) {
            yaws.add(cameraYaw + i * 45.0F);
        }
        float moveYaw = this.getMovementDirection(cameraYaw);
        boolean moveDiagonal = isDiagonalYaw(moveYaw);
        boolean preferDiagonal = !isDiagonalYaw(cameraYaw);
        Float offset = this.yawOffset;
        float preferredYaw = offset != null ? cameraYaw + offset : current[0];
        float absDeviation = Math.abs(wrap(moveYaw - Math.round(moveYaw / 90.0F) * 90.0F));
        float backward = moveYaw + 180.0F;
        float diagonalTarget =
                absDeviation <= 1.0F ? preferredYaw : Math.round((backward - 45.0F) / 90.0F) * 90.0F + 45.0F;
        float nearest45 = Math.round(wrap(backward - cameraYaw) / 45.0F) * 45.0F + cameraYaw;
        boolean keepYaw = strict && offset != null;
        yaws.sort(Comparator.<Float>comparingDouble(yaw -> keepYaw ? Math.abs(wrap(preferredYaw - yaw)) : 0.0)
                .thenComparingInt(yaw -> {
                    if (moveDiagonal && Math.abs(wrap(yaw - nearest45)) < 0.01F) {
                        return -1;
                    }
                    return isDiagonalYaw(yaw - cameraYaw) == preferDiagonal ? 0 : 1;
                })
                .thenComparingDouble(yaw -> Math.abs(wrap(diagonalTarget - yaw)))
                .thenComparingDouble(yaw -> Math.abs(wrap(preferredYaw - yaw))));

        List<FaceBox> faces = new ArrayList<>();
        for (BlockPos candidate : candidates) {
            for (Direction facing : Direction.BY_ID_HORIZONTAL) {
                Box box = getCollisionBox(candidate.offset(facing));
                if (box != null) {
                    faces.add(new FaceBox(box, facing.getOpposite()));
                }
            }
        }

        if (absDeviation <= 7.5F || keepYaw) {
            yaws.removeIf(yaw -> Math.abs(wrap(yaw - nearest45)) < 0.01F);
            if (absDeviation > 7.5F) {
                yaws.add(0, nearest45);
            }
        }

        if (this.yawOffset != null && !strict && !yaws.isEmpty()) {
            float chosen = nearest45;
            if (!moveDiagonal) {
                float snapped = Math.round(wrap(preferredYaw - cameraYaw) / 45.0F) * 45.0F + cameraYaw;
                boolean useSnapped = (absDeviation > 7.5F || Math.abs(wrap(snapped - nearest45)) >= 0.01F)
                        && isDiagonalYaw(snapped - cameraYaw) == preferDiagonal;
                chosen = useSnapped ? snapped : yaws.get(0);
            }
            yaws = Collections.singletonList(chosen);
        }

        Target result = null;
        if (keepYaw && Math.abs(wrap(preferredYaw - current[0])) < 45.0F) {
            result = this.solvePitch(player, candidates, faces, current, aim, current[0]);
        }
        if (result == null && keepYaw) {
            Vec3d eyes = player.eyes();
            List<Candidate> rotations = new ArrayList<>();
            for (BlockPos candidate : candidates) {
                rotations.addAll(this.findPlacementCandidates(eyes, candidate, null));
            }
            rotations.removeIf(c -> Math.abs(wrap(preferredYaw - c.yaw)) >= 45.0F);
            rotations.sort(Comparator.<Candidate>comparingDouble(c -> Math.abs(wrap(current[0] - c.yaw)))
                    .thenComparingDouble(c -> Math.abs(current[1] - c.pitch)));
            result = firstTarget(rotations, aim, rotation -> this.raycastSide(eyes, rotation, candidates));
        }
        boolean fromCurrent = result != null;
        float chosenYaw = 0.0F;
        if (result == null) {
            for (Float yaw : yaws) {
                result = this.solvePitch(player, candidates, faces, current, aim, yaw);
                if (result != null) {
                    chosenYaw = yaw;
                    break;
                }
            }
        }
        if (result == null) {
            return null;
        }
        if (aim == null
                && keepYaw
                && maxBlocks > this.simulateRotationTicks(new float[] {result.yaw, result.pitch}) + this.getExtend()) {
            return null;
        }
        float difference = Math.abs(wrap(preferredYaw - chosenYaw));
        if (!fromCurrent
                && (this.yawOffset == null
                        || !(difference > 0.01F && difference < 45.0F)
                                && (moveDiagonal || Math.abs(wrap(chosenYaw - nearest45)) >= 0.01F))) {
            this.yawOffset = wrap(chosenYaw - cameraYaw);
        }
        return result;
    }

    private List<BlockPos> findStableTargets(List<BlockPos> blocks, List<State> path) {
        int belowY = (int) Math.floor(mc.player.y) - 1;
        Box gap = null;
        for (State position : path) {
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
            return Collections.emptyList();
        }
        List<BlockPos> nearby = new ArrayList<>();
        for (BlockPos pos : blocks) {
            if (gap.intersects(blockBox(pos))) {
                nearby.add(pos);
            }
        }
        if (nearby.isEmpty()) {
            for (BlockPos pos : blocks) {
                if (pos.getY() != belowY || getCollisionBox(pos) != null || !canReplace(pos)) {
                    continue;
                }
                for (Direction facing : Direction.BY_ID_HORIZONTAL) {
                    BlockPos shifted = pos.offset(facing);
                    if (gap.intersects(blockBox(shifted)) && canReplace(shifted)) {
                        nearby.add(pos);
                        break;
                    }
                }
            }
        }
        return nearby;
    }

    private Target solvePitch(
            State player,
            Collection<BlockPos> positions,
            List<FaceBox> faces,
            float[] current,
            UnaryOperator<float[]> aim,
            float yaw) {
        float serverYaw = this.serverYaw();
        float lookYaw = serverYaw + wrap(yaw - serverYaw);
        float basePitch = MathHelper.clamp(current[1], 0.0F, 90.0F);
        double reach = mc.interactionManager.getReach();
        Vec3d eyes = player.eyes();
        double playerX = eyes.x;
        double eyeY = eyes.y;
        double playerZ = eyes.z;
        Vec3d look = getVectorForRotation(0.0F, lookYaw);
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
            float[] rotation = {lookYaw, pitch};
            Target ray = this.raycastSide(eyes, aim == null ? rotation : aim.apply(rotation), positions);
            if (ray != null) {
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

    private static Box playerBoundsAt(Vec3d position) {
        return new Box(
                position.x - 0.3F,
                position.y,
                position.z - 0.3F,
                position.x + 0.3F,
                position.y + 1.8F,
                position.z + 0.3F);
    }

    private static float yawBetween(Vec3d target, Vec3d origin) {
        double x = target.x - origin.x;
        double z = target.z - origin.z;
        return (float) (Math.atan2(z, x) * 180.0 / Math.PI - 90.0);
    }

    private static boolean isDiagonalYaw(float yaw) {
        float normalized = yaw % 360.0F;
        float sector = (normalized < 0.0F ? normalized + 360.0F : normalized) % 90.0F;
        return sector >= 22.5F && sector <= 67.5F;
    }

    private static float randomFloat(float min, float max) {
        return min + RANDOM.nextFloat() * (max - min);
    }

    // ================================================================ small types

    private interface RotModel {
        float[] apply(float[] from, float[] to);
    }

    private RotModel createSettingModel() {
        double max = this.maxAngle.getInput();
        switch ((int) this.rotationMode.getInput()) {
            case ROTATION_MODE_LINEAR:
                return limitedTurn(max + randomFloat(0.01F, 0.05F));
            case ROTATION_MODE_DISTRIBUTED:
                return Distributed.INSTANCE;
            case ROTATION_MODE_STEP:
                return residualTurn(max, Math.min(Math.max(max - 5.0, 5.0), this.stepAngle.getInput()));
            case ROTATION_MODE_ORGANIC:
                return new Organic(max, this.driftIntensity.getInput(), this.jitterIntensity.getInput());
            default:
                return INSTANT_TURN;
        }
    }

    private static RotModel limitedTurn(double speed) {
        return (from, to) -> limitTurn(from, to, speed, speed);
    }

    private static float[] limitTurn(float[] from, float[] to, double yawSpeed, double pitchSpeed) {
        float dx = wrap(to[0] - from[0]);
        float dy = to[1] - from[1];
        float length = (float) Math.sqrt(dx * dx + dy * dy);
        if (length == 0.0F) {
            return new float[] {from[0] + dx, from[1] + dy};
        }
        double maxYaw = Math.abs(dx / length) * yawSpeed;
        double maxPitch = Math.abs(dy / length) * pitchSpeed;
        return new float[] {
            from[0] + (float) Math.max(-maxYaw, Math.min(maxYaw, dx)),
            from[1] + (float) Math.max(-maxPitch, Math.min(maxPitch, dy))
        };
    }

    // The Step model turns instantly below its threshold; a larger turn keeps a residual angle.
    private static RotModel residualTurn(double threshold, double residual) {
        return (from, to) -> {
            float distance = Math.abs(wrap(from[0] - to[0]));
            if (distance <= threshold) {
                return INSTANT_TURN.apply(from, to);
            }
            double speed = distance - residual + randomFloat(0.01F, 0.05F);
            return limitTurn(from, to, speed, speed);
        };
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
            return limitTurn(from, to, yawSpeed, pitchSpeed);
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

    private static RotModel turnOver(int ticks) {
        float fraction = 1.0F / Math.max(1, ticks);
        return (from, to) -> interpolateTurn(from, to[0], to[1], fraction);
    }

    private static RotModel weightedTurn(float[] weights, int remainingTicks) {
        int start = weights.length - remainingTicks;
        float sum = 0.0F;
        for (int i = start; i < weights.length; i++) {
            sum += weights[i];
        }
        float fraction = weights[start] / sum;
        return (from, to) -> interpolateTurn(from, to[0], to[1], fraction);
    }

    private static float[] interpolateTurn(float[] from, float yaw, float pitch, float fraction) {
        return new float[] {from[0] + wrap(yaw - from[0]) * fraction, from[1] + (pitch - from[1]) * fraction};
    }

    private static final class Candidate {
        final float yaw;
        final float pitch;

        Candidate(float yaw, float pitch) {
            this.yaw = yaw;
            this.pitch = pitch;
        }
    }

    private static final class PlacementPlan {
        final Target target;
        final int wait;
        final int landingTicks;
        final boolean swept;

        PlacementPlan(Target target, int wait, int landingTicks, boolean swept) {
            this.target = target;
            this.wait = wait;
            this.landingTicks = landingTicks;
            this.swept = swept;
        }

        static PlacementPlan sweep(Target target, float[] current, int wait, int landingTicks) {
            return new PlacementPlan(wait == 0 ? target : target.stepFrom(current, wait), wait, landingTicks, true);
        }

        boolean hasPlacement() {
            return !this.swept || this.wait == 0;
        }
    }

    private static final class AngledRoute {
        final Target target;
        final int wait;
        final double turn;

        AngledRoute(Target target, int wait, double turn) {
            this.target = target;
            this.wait = wait;
            this.turn = turn;
        }
    }

    private static final class DiagonalRow {
        final BlockPos floor;
        final BlockPos upper;
        final Direction[] sides;
        final boolean steered;
        final BlockPos preview;

        DiagonalRow(BlockPos floor, BlockPos upper, Direction[] sides, boolean steered, BlockPos preview) {
            this.floor = floor;
            this.upper = upper;
            this.sides = sides;
            this.steered = steered;
            this.preview = preview;
        }

        DiagonalRow after(BlockPos placed) {
            return placed.getY() == this.floor.getY()
                    ? new DiagonalRow(placed, this.upper, this.sides, this.steered, placed)
                    : new DiagonalRow(this.floor, placed, this.sides, this.steered, placed);
        }
    }

    private static final class DiagonalClick {
        final Target target;
        final int wait;

        DiagonalClick(Target target, int wait) {
            this.target = target;
            this.wait = wait;
        }

        double speed(float[] current) {
            return turnFrom(current, this.target) / (this.wait + 1);
        }

        double cost(float[] current, float[] lead) {
            double turn = turnFrom(current, this.target);
            if (lead != null) {
                turn += Math.abs(wrap(this.target.yaw - lead[0]));
            }
            return turn + turn / (this.wait + 1);
        }
    }

    private static final class DiagonalPreview {
        final SimulatedPlayer sim;
        final TellyPlacement.Landing landing;
        final double peak;

        DiagonalPreview(SimulatedPlayer sim, TellyPlacement.Landing landing, double peak) {
            this.sim = sim;
            this.landing = landing;
            this.peak = peak;
        }
    }

    private static final class DiagonalRoute {
        final DiagonalClick first;
        final DiagonalClick second;
        final boolean supported;
        final double peak;
        final double travel;

        DiagonalRoute(DiagonalClick first, DiagonalClick second, boolean supported, double peak, double travel) {
            this.first = first;
            this.second = second;
            this.supported = supported;
            this.peak = peak;
            this.travel = travel;
        }

        boolean betterThan(DiagonalRoute other) {
            if (other == null || this.supported != other.supported) {
                return other == null || this.supported;
            }
            return this.peak < other.peak || this.peak == other.peak && this.travel < other.travel;
        }
    }

    private static final class Flick {
        final double horizontalInset = faceInset();
        final double verticalInset = faceInset();
        boolean placed;
        boolean returned;
        Float takeoffYaw;

        Flick(Float takeoffYaw) {
            this.takeoffYaw = takeoffYaw;
        }
    }

    /** One aim profile from the grounded handoff through the end of the jump. */
    private static final class TellyAim {
        final Flick flick;
        final boolean correcting;
        BlockPos foundation;
        final List<BlockPos> raisedBlocks = new ArrayList<>(4);
        BlockPos takeoffGap;
        Direction takeoffDirection;
        TellyHop hop;
        Direction[] diagonalSides;
        BlockPos runwayStart;
        Target approach;
        int approachTick;
        boolean capPlaced;
        Box airborneFootprint;

        TellyAim(boolean correcting, Float takeoffYaw) {
            this.correcting = correcting;
            this.flick = new Flick(takeoffYaw);
        }

        BlockPos lastRaised() {
            return this.raisedBlocks.isEmpty() ? null : this.raisedBlocks.get(this.raisedBlocks.size() - 1);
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
            this(pos, facing, facePos, yaw, pitch, canReplace(pos) ? pos : pos.offset(facing));
        }

        Target(BlockPos pos, Direction facing, Vec3d facePos, float yaw, float pitch, BlockPos placedPos) {
            this.pos = pos;
            this.facing = facing;
            this.facePos = facePos;
            this.yaw = yaw;
            this.pitch = pitch;
            this.placedPos = placedPos;
        }

        boolean sameFace(Target target) {
            return target != null && this.facing == target.facing && this.pos.equals(target.pos);
        }

        Target stepFrom(float[] current, int wait) {
            float[] step = stepToward(current, this, 1.0F / (wait + 1));
            return new Target(this.pos, this.facing, this.facePos, step[0], step[1], this.placedPos);
        }

        boolean hasFaceMargin(Box support) {
            double margin = 0.01;
            return (this.facing.getOffsetX() != 0
                            || this.facePos.x > support.minX + margin && this.facePos.x < support.maxX - margin)
                    && (this.facing.getOffsetY() != 0
                            || this.facePos.y > support.minY + margin && this.facePos.y < support.maxY - margin)
                    && (this.facing.getOffsetZ() != 0
                            || this.facePos.z > support.minZ + margin && this.facePos.z < support.maxZ - margin);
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
        final Vec3d playerPos;
        final long time = System.currentTimeMillis();
        boolean confirmed;

        Record(Vec3d playerPos) {
            this.playerPos = playerPos;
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
            this(player.x, player.y, player.z, player.onGround, player.velocityY, player.fallDistance);
        }

        State(SimulatedPlayer sim) {
            this(sim.getPos(), sim.onGround, sim.motionY, sim.fallDistance);
        }

        private State(Vec3d pos, boolean onGround, double velocityY, float fallDistance) {
            this(pos.x, pos.y, pos.z, onGround, velocityY, fallDistance);
        }

        private State(double x, double y, double z, boolean onGround, double velocityY, float fallDistance) {
            this.x = x;
            this.y = y;
            this.z = z;
            this.onGround = onGround;
            this.velocityY = velocityY;
            this.fallDistance = fallDistance;
        }

        Vec3d pos() {
            return new Vec3d(this.x, this.y, this.z);
        }

        Vec3d eyes() {
            return new Vec3d(this.x, this.y + mc.player.getEyeHeight(), this.z);
        }
    }
}
