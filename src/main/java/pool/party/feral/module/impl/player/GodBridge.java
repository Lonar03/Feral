package pool.party.feral.module.impl.player;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.block.Block;
import net.minecraft.client.options.KeyBinding;
import net.minecraft.entity.living.effect.StatusEffect;
import net.minecraft.item.BlockItem;
import net.minecraft.item.ItemStack;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.MathHelper;
import net.minecraft.world.HitResult;
import pool.party.feral.event.PostMouseSelectionEvent;
import pool.party.feral.event.PrePlayerInputEvent;
import pool.party.feral.event.RightClickMouseEvent;
import pool.party.feral.event.RunGameLoopEvent;
import pool.party.feral.helper.RotationHelper;
import pool.party.feral.mixin.impl.accessor.IAccessorEntityLivingBase;
import pool.party.feral.mixin.impl.accessor.IAccessorMinecraft;
import pool.party.feral.module.Module;
import pool.party.feral.module.ModuleManager;
import pool.party.feral.module.setting.impl.ButtonSetting;
import pool.party.feral.module.setting.impl.SliderSetting;
import pool.party.feral.platform.ornithe.ForgeEvents;
import pool.party.feral.utility.BlockUtils;
import pool.party.feral.utility.BridgePlanner;
import pool.party.feral.utility.BridgePlanner.Beat;
import pool.party.feral.utility.BridgePlanner.Keys;
import pool.party.feral.utility.RotationUtils;
import pool.party.feral.utility.Utils;

/** Helps with bridging without sneaking. The method follows from where you look and which keys you hold. */
public class GodBridge extends Module {
    private static final int OFF = 0, JUMP = 2;
    /** How long other keys have to be held before switching to the method they belong to. */
    private static final int SWITCH_TICKS = 8;

    /** How long to look after you once you let go. */
    private static final int STOP_TICKS = 10;
    /** Sneaking longer than this means the crosshair can't reach the side of the block. */
    private static final int STUCK_TICKS = 2;
    /** Shortest time between two small turns back to the middle of the row. */
    private static final int TURN_TICKS = 8;
    /** How long to keep sneaking after Anti Fireball's hit, so it doesn't walk off while the aim swings back. */
    private static final int FIREBALL_TICKS = 4;

    private static final float[] JUMP_PITCHES = {
        74.0F, 74.5F, 75.0F, 75.5F, 76.0F, 76.5F, 77.0F, 77.5F, 78.0F, 78.5F, 79.0F
    };
    /** Angles Breezily jump may aim at in the air. */
    private static final float[] AIR_PITCHES = {75.0F, 76.0F, 77.0F, 78.0F, 79.0F, 80.0F, 81.0F, 82.0F, 83.0F, 84.0F};
    /** S and A/D in the air: all with S, or only A/D to slow down. */
    private static final List<Keys> AIR_KEYS =
            Arrays.asList(new Keys(-1, 0), new Keys(-1, 1), new Keys(-1, -1), new Keys(0, 1), new Keys(0, -1));

    private static final double EDGE_DISTANCE = 2.5;
    /** Sideways offset that keeps the crosshair on the bridge when looking at 45 degrees. */
    private static final double ANGLED_LANE_SHIFT = 0.2;

    private enum Method {
        // These pitches show the side of the block just before you'd fall, but never the block behind you.
        DIAGONAL("Diagonal", 75.7F, 79.3F),
        BREEZILY("Breezily", 79.8F, 82.5F),
        MOONWALK("Moonwalk", 75.7F, 79.3F),
        JUMP("Jump", 75.7F, 79.3F);

        final String label;
        /** Normal angle, and the one that reaches the block while sneaking at the edge. */
        final float pitch, sneakPitch;

        Method(String label, float pitch, float sneakPitch) {
            this.label = label;
            this.pitch = pitch;
            this.sneakPitch = sneakPitch;
        }
    }

    private final ButtonSetting diagonal, breezily, breezilyJump, aim, autoPlace, autoKeys, safetySneak;
    private final SliderSetting angled, jumpEvery, aimSpeed, aimRange;
    private final Map<BlockPos, Boolean> solidBlocks = new HashMap<>();
    private final BridgePlanner planner = new BridgePlanner(new BridgePlanner.World() {
        @Override
        public boolean isSolid(int x, int y, int z) {
            return solidBlocks.computeIfAbsent(new BlockPos(x, y, z), GodBridge::isFullBlock);
        }

        @Override
        public float slipperiness(int x, int y, int z) {
            return BlockUtils.getBlock(new BlockPos(x, y, z)).slipperiness;
        }
    });

    private Method method;
    private int strafe;
    private float targetYaw, yawOffset, pitchOffset;
    private int otherKeysTicks;
    private Keys keys;
    private int heldTicks, sneakTicks, stopTicks, fireballTicks;
    private boolean bridging;
    private double lastJumpProgress, jumpBlocks;
    private float jumpPitch, aimPitch;
    private boolean aiming;
    /** Pitch of a Breezily jump in the air (NaN otherwise), and whether the aim hasn't settled back since. */
    private float airPitch = Float.NaN;

    private boolean jumped;
    /** True until the first block is placed. */
    private boolean starting;

    private int turnTicks;
    private long lastTurn;

    public GodBridge() {
        super("God Bridge", Module.category.player);
        this.registerSetting(this.diagonal = new ButtonSetting("Diagonal", true));
        this.registerSetting(this.breezily = new ButtonSetting("Breezily", true));
        this.registerSetting(this.breezilyJump = new ButtonSetting("Breezily jump", false));
        this.registerSetting(
                this.angled = new SliderSetting("45 degrees", 1, new String[] {"Off", "Moonwalk", "Jump"}));
        this.registerSetting(this.jumpEvery = new SliderSetting("Jump every", " blocks", 7.0, 4.0, 12.0, 1.0));
        this.registerSetting(this.aim = new ButtonSetting("Aim assist", true));
        this.registerSetting(this.aimSpeed = new SliderSetting("Aim speed", "°", 8.0, 1.0, 30.0, 1.0));
        this.registerSetting(this.aimRange = new SliderSetting("Aim range", "°", 15.0, 2.0, 22.0, 1.0));
        this.registerSetting(this.autoPlace = new ButtonSetting("Auto place", true));
        this.registerSetting(this.autoKeys = new ButtonSetting("Auto keys", true));
        this.registerSetting(this.safetySneak = new ButtonSetting("Safety sneak", true));
        this.closetModule = true;
        this.liteModule = true;
    }

    @Override
    public String getInfo() {
        return this.method == null ? "" : this.method.label;
    }

    @Override
    public void guiUpdate() {
        this.breezilyJump.setVisible(this.breezily.isToggled(), this);
        this.jumpEvery.setVisible(this.angled.getInput() == JUMP, this);
        this.aimSpeed.setVisible(this.aim.isToggled(), this);
    }

    @Override
    public void onDisable() {
        this.reset();
    }

    /** True while this module keeps you on the bridge, so the other edge modules leave it alone. */
    public boolean isBridging() {
        return this.isEnabled() && this.bridging;
    }

    @ForgeEvents.SubscribeEvent
    public void onWorldUnload(ForgeEvents.WorldEvent.Unload e) {
        this.reset();
    }

    private void reset() {
        this.method = null;
        this.keys = null;
        this.bridging = this.aiming = this.jumped = false;
        this.airPitch = Float.NaN;
        this.heldTicks = this.sneakTicks = this.stopTicks = this.otherKeysTicks = this.fireballTicks = 0;
    }

    @ForgeEvents.SubscribeEvent(priority = ForgeEvents.EventPriority.LOW)
    public void onPrePlayerInput(PrePlayerInputEvent e) {
        if (Utils.isLocalPlayerSubUpdate()) return;
        if (this.yieldsToFireball()) {
            // Anti Fireball cancels the clicks and moves silently: sneak on the edge until it has hit.
            this.aiming = false;
            this.keys = null;
            this.heldTicks = 0;
            e.setSneak(true);
            e.setJump(false);
            return;
        }
        if (!this.canBridge(e)
                || !this.updateMethod(e)
                || e.isJump() && this.method != Method.BREEZILY
                || !this.updateLevel()
                || !this.isNearEdge()) {
            if (this.canStop(e)) this.stop(e);
            else this.reset();
            return;
        }

        this.stopTicks = 0;
        if (mc.player.onGround && !Float.isNaN(this.airPitch)) {
            // Landed: back to the normal angle and rhythm.
            this.airPitch = Float.NaN;
            this.planner.restartRhythm();
        }
        boolean aimed = this.updateAim();
        this.updatePlanner();
        BridgePlanner.State state = currentState();
        BridgePlanner.Plan plan;
        if (!aimed || !this.autoKeys.isToggled()) {
            this.keys = null;
            this.heldTicks = 0;
            plan = this.planner.hold(state, new Keys((int) e.getForward(), (int) e.getStrafe()), true);
        } else if (this.method == Method.JUMP) {
            plan = this.jumpBridge(e, state);
        } else {
            boolean air = this.method == Method.BREEZILY
                    && this.breezilyJump.isToggled()
                    && (!mc.player.onGround || e.isJump());
            plan = air ? this.airBridge(e, state) : this.tapBridge(state);
            this.heldTicks = plan.keys.sameDirection(this.keys) ? this.heldTicks + 1 : 1;
            this.keys = plan.keys;
            e.setForward(plan.keys.forward);
            e.setStrafe(plan.keys.strafe);
        }

        // Counts on your clicks when Auto place is off.
        boolean sneak = this.safetySneak.isToggled() && mc.player.onGround && !plan.safe && plan.ticks <= 2;
        this.sneakTicks = sneak ? this.sneakTicks + 1 : 0;
        if (sneak) {
            e.setSneak(true);
            e.setJump(false);
        }
        this.bridging = true;
    }

    /** Diagonal only corrects when needed, the straight methods tap in their own rhythm. */
    private BridgePlanner.Plan tapBridge(BridgePlanner.State state) {
        if (this.method != Method.DIAGONAL && mc.player.onGround) {
            Keys tapped = this.planner.tap(state);
            if (tapped != null) return BridgePlanner.Plan.safe(tapped);
        }
        Keys back = new Keys(-1, 0);
        List<Keys> options = this.strafe == 0
                ? Arrays.asList(back, new Keys(-1, 1), new Keys(-1, -1))
                : Arrays.asList(new Keys(-1, this.strafe), back, new Keys(0, this.strafe));
        return this.planner.plan(state, options, this.keys, this.heldTicks);
    }

    /**
     * Breezily with jumps of your own: holds a jump back until it can land on the bridge again, and steers with S and A/D
     * (and the pitch) in the air so the blocks keep coming.
     */
    private BridgePlanner.Plan airBridge(PrePlayerInputEvent e, BridgePlanner.State state) {
        boolean jumpNow = mc.player.onGround;
        if (jumpNow && this.sneakTicks > STUCK_TICKS) {
            e.setJump(false);
            return this.tapBridge(state);
        }
        BridgePlanner.AirPlan air = this.planner.planAir(state, AIR_KEYS, this.airPitches(), this.keys, jumpNow);
        if (jumpNow) {
            if (!air.safe) {
                // Not now, maybe next tick.
                e.setJump(false);
                return this.tapBridge(state);
            }
            this.jumped = true;
        }
        if (this.aim.isToggled()) this.airPitch = this.aimPitch = this.planner.pitch = air.pitch;
        return BridgePlanner.Plan.safe(air.keys);
    }

    /** The angles a Breezily jump can turn to by the next tick. */
    private float[] airPitches() {
        float yaw = mc.player.yaw, pitch = mc.player.pitch;
        if (!this.aim.isToggled()) return new float[] {pitch};
        float[] pitches = new float[AIR_PITCHES.length + 1];
        int count = 0;
        pitches[count++] = pitch;
        for (float wanted : AIR_PITCHES) {
            if (Math.abs(wanted - pitch) > this.aimSpeed.getInput()) continue;
            pitches[count++] = RotationUtils.fixRotation(yaw, wanted, yaw, pitch)[1];
        }
        return Arrays.copyOf(pitches, count);
    }

    /** Never lets go of a key: only the jumps and small corrections of the aim keep you on. */
    private BridgePlanner.Plan jumpBridge(PrePlayerInputEvent e, BridgePlanner.State state) {
        Keys held = new Keys(-1, this.strafe);
        e.setForward(held.forward);
        e.setStrafe(held.strafe);
        if (mc.player.onGround && this.sneakTicks <= STUCK_TICKS) {
            this.centerAim(state, held);
            float[] pitches = this.jumpPitches();
            if (this.starting) {
                // Still on solid ground: get the steps in line with the blocks, so the bridge itself needs no
                // corrections.
                Keys lineUp = this.planner.planStart(
                        state, held, new Keys[] {new Keys(-1, 0), new Keys(0, this.strafe)}, pitches);
                if (lineUp != held) {
                    e.setForward(lineUp.forward);
                    e.setStrafe(lineUp.strafe);
                    return this.planner.hold(state, lineUp, true);
                }
            }
            double progress = this.progress();
            if (Double.isNaN(this.lastJumpProgress)) this.lastJumpProgress = progress;
            BridgePlanner.JumpPlan jump =
                    this.planner.planJump(state, held, pitches, progress - this.lastJumpProgress, this.jumpBlocks);
            if (jump.pitch != mc.player.pitch) {
                // There by the next click.
                this.jumpPitch = this.aimPitch = this.planner.pitch = jump.pitch;
            }
            if (jump.jump) {
                e.setJump(true);
                this.lastJumpProgress = progress;
                this.jumpBlocks = this.randomJumpBlocks();
                return BridgePlanner.Plan.safe(held);
            }
        }
        return this.planner.hold(state, held, true);
    }

    /** The angles a jump bridge can work with, as far as the mouse can land on them. */
    private float[] jumpPitches() {
        float yaw = mc.player.yaw, pitch = mc.player.pitch;
        if (!this.aim.isToggled()) return new float[] {pitch};
        float[] pitches = new float[JUMP_PITCHES.length];
        for (int i = 0; i < pitches.length; i++)
            pitches[i] = RotationUtils.fixRotation(yaw, JUMP_PITCHES[i], yaw, pitch)[1];
        return pitches;
    }

    /** Turns a little to drift back to the middle of the row, only when that doesn't cost a block. */
    private void centerAim(BridgePlanner.State state, Keys held) {
        if (!this.aim.isToggled() || ++this.turnTicks < TURN_TICKS) return;
        float yaw = mc.player.yaw;
        float turned = RotationUtils.fixRotation(
                this.targetYaw + this.planner.centerYaw(state), mc.player.pitch, yaw, mc.player.pitch)[0];
        if (Math.abs(turned - yaw) <= 0.3F || !this.planner.canTurn(state, held, turned)) return;
        this.yawOffset = turned - this.targetYaw;
        this.planner.yaw = turned;
        this.turnTicks = 0;
    }

    private double randomJumpBlocks() {
        // The steps line up less often with Speed II and up, so jump sooner.
        double scale = mc.player.getSpeed() > 0.13F ? 0.65 : 1.0;
        return this.jumpEvery.getInput() * scale + Math.random();
    }

    private void updatePlanner() {
        this.planner.yaw = mc.player.yaw;
        this.planner.pitch = mc.player.pitch;
        this.planner.speed = mc.player.getSpeed();
        this.planner.reach = mc.interactionManager.getReach();
        this.planner.jumpVelocity = 0.42F
                + (mc.player.hasStatusEffect(StatusEffect.JUMP_BOOST)
                        ? (mc.player.getEffectInstance(StatusEffect.JUMP_BOOST).getAmplifier() + 1) * 0.1F
                        : 0.0F);
        this.solidBlocks.clear();
    }

    private boolean yieldsToFireball() {
        if (ModuleManager.antiFireball != null && ModuleManager.antiFireball.reservingHit()) {
            this.fireballTicks = FIREBALL_TICKS;
        } else if (this.fireballTicks > 0) {
            this.fireballTicks--;
        } else return false;
        return this.isBridging() && Utils.isBindDown(mc.options.useKey);
    }

    /** Whether you just let go and may still slide off, stand past the edge or hang in the middle of a jump. */
    private boolean canStop(PrePlayerInputEvent e) {
        if (!this.isBridging()
                || !this.safetySneak.isToggled()
                || !Utils.nullCheck()
                || mc.screen != null
                || Utils.isBindDown(mc.options.sneakKey)
                || e.getForward() > 0
                || e.isJump()
                || mc.player.abilities.flying) return false;
        if (this.stopTicks == 0 || mc.player.onGround) this.stopTicks++;
        return this.stopTicks <= STOP_TICKS && this.updateLevel();
    }

    private void stop(PrePlayerInputEvent e) {
        if (!mc.player.onGround) {
            // Finish the jump, there's no bridge to land on yet.
            if (this.autoKeys.isToggled()) {
                e.setForward(-1);
                e.setStrafe(this.strafe);
            }
            return;
        }
        this.aiming = false;
        this.updatePlanner();
        Keys held = new Keys((int) Math.signum(e.getForward()), (int) Math.signum(e.getStrafe()));
        BridgePlanner.Plan plan = this.planner.hold(currentState(), held, false);
        if (!plan.safe && plan.ticks <= 2) e.setSneak(true);
    }

    /** Clicks as soon as the crosshair is on the side of the last block. */
    @ForgeEvents.SubscribeEvent
    public void onPostMouseSelection(PostMouseSelectionEvent e) {
        if (!this.isBridging() || !Utils.nullCheck() || !this.isGoodClick()) return;
        this.starting = false;
        if (!this.controlsClicks()) return;
        if (mc.world
                .getCollisions(mc.player, mc.player.getShape().moved(0, -0.5, 0))
                .isEmpty()) {
            // Past the edge: queue the click itself, so letting go in this same tick can't drop the block.
            KeyBinding.click(mc.options.useKey.getKeyCode());
        } else if (this.stopTicks == 0) {
            ((IAccessorMinecraft) mc).setRightClickDelayTimer(0);
        }
    }

    @ForgeEvents.SubscribeEvent
    public void onRightClickMouse(RightClickMouseEvent e) {
        if (e.isVanillaInput() && this.controlsClicks() && !this.isGoodClick()) e.setCanceled(true);
    }

    private boolean controlsClicks() {
        return this.isBridging()
                && this.fireballTicks == 0
                && this.autoPlace.isToggled()
                && Utils.nullCheck()
                && mc.screen == null
                && isHoldingBlock();
    }

    private boolean isGoodClick() {
        HitResult hit = mc.crosshairTarget;
        if (hit == null || hit.type != HitResult.Type.BLOCK || hit.face == null) return false;
        // A jump may have just landed one higher.
        if (!this.updateLevel()) return false;
        Direction face = hit.face;
        BlockPos pos = hit.getPos();
        return BlockUtils.replaceable(pos.offset(face))
                && this.planner.extendsBridge(
                        currentState(), pos.getY(), face.getOffsetX(), face.getOffsetY(), face.getOffsetZ());
    }

    private boolean canBridge(PrePlayerInputEvent e) {
        return Utils.nullCheck()
                && mc.screen == null
                && Utils.isBindDown(mc.options.useKey)
                && (e.getForward() < 0
                        || this.strafe != 0
                                && this.method != null
                                && e.getForward() == 0
                                && e.getStrafe() == this.strafe)
                && !e.isSneak()
                // Held sneak that Bridge Assist lets go of: it bridges, not this module.
                && !Utils.isBindDown(mc.options.sneakKey)
                && (!e.isJump() || this.breezily.isToggled() && this.breezilyJump.isToggled())
                && !mc.player.abilities.flying
                && !mc.player.isRiding()
                && !mc.player.isInWater()
                && !mc.player.isInLava()
                && Freecam.freeEntity == null
                && isHoldingBlock()
                && !RotationHelper.get().isActive()
                && !Scaffold.ownsPlacement()
                && (ModuleManager.scaffoldAdjust == null || !ModuleManager.scaffoldAdjust.isEnabled());
    }

    private static boolean isHoldingBlock() {
        ItemStack held = mc.player.getDisplayItemInHand();
        return held != null
                && held.size > 0
                && held.getItem() instanceof BlockItem
                && BlockUtils.isSuitableBridgeBlock(((BlockItem) held.getItem()).getBlock());
    }

    /** Works out the method from the view and the held keys. False when you aren't looking close enough to one. */
    private boolean updateMethod(PrePlayerInputEvent e) {
        int heldStrafe = (int) Math.signum(e.getStrafe());
        float yaw = mc.player.yaw;
        float straightYaw = Math.round(yaw / 90.0F) * 90.0F;
        float angledYaw = MathHelper.floor(yaw / 90.0F) * 90.0F + 45.0F;
        boolean isAngled = Math.abs(yaw - angledYaw) < Math.abs(yaw - straightYaw);

        Method wanted;
        if (!isAngled) {
            wanted = this.breezily.isToggled() ? Method.BREEZILY : null;
        } else if (heldStrafe == 0) {
            wanted = this.diagonal.isToggled() ? Method.DIAGONAL : null;
        } else {
            int mode = (int) this.angled.getInput();
            wanted = mode == OFF ? null : mode == JUMP ? Method.JUMP : Method.MOONWALK;
        }

        // Tapping the strafe key yourself is part of moonwalking, so don't switch right away.
        float newYaw = isAngled ? angledYaw : straightYaw;
        boolean sameView = this.method != null && Math.abs(newYaw - this.targetYaw) < 1.0F;
        boolean sameKeys = wanted == this.method && (this.method == Method.BREEZILY || heldStrafe == this.strafe);
        if (sameView && !sameKeys && ++this.otherKeysTicks < SWITCH_TICKS) {
            wanted = this.method;
        } else if (wanted != null && !(sameView && sameKeys)) {
            this.start(wanted, newYaw, heldStrafe);
        } else {
            this.otherKeysTicks = 0;
        }
        return wanted != null
                && Math.abs(yaw - this.targetYaw) <= this.aimRange.getInput()
                && Math.abs(mc.player.pitch - wanted.pitch) <= this.aimRange.getInput();
    }

    private void start(Method method, float yaw, int strafe) {
        this.method = method;
        this.targetYaw = yaw;
        this.strafe = method == Method.BREEZILY ? 0 : strafe;
        this.otherKeysTicks = 0;
        this.keys = null;
        this.heldTicks = 0;
        this.yawOffset = Utils.randomizeInt(-40, 40) / 100.0F;
        this.pitchOffset = Utils.randomizeInt(-15, 15) / 100.0F;
        this.lastJumpProgress = Double.NaN;
        this.jumpBlocks = this.randomJumpBlocks();
        this.starting = true;
        this.turnTicks = 0;
        this.jumpPitch = method.pitch;
        if (method == Method.BREEZILY) {
            // A/D switch every block, sometimes with a tick of only S in between.
            Beat gap = new Beat(new Keys(-1, 0), 0, 1, 0.6);
            this.planner.setRhythm(
                    new Beat(new Keys(-1, 1), 4, 8, 5.5), gap, new Beat(new Keys(-1, -1), 4, 8, 5.5), gap);
        } else if (method == Method.MOONWALK) {
            // Lets go of S and A/D in turn.
            Beat both = new Beat(new Keys(-1, strafe), 1, 3, 2.0);
            this.planner.setRhythm(
                    both, new Beat(new Keys(-1, 0), 1, 3, 2.0), both, new Beat(new Keys(0, strafe), 1, 3, 2.0));
        }

        // Holding back walks away from the view, a strafe key turns that by 45 degrees.
        double travel = Math.toRadians(yaw + 180.0F + 45.0F * this.strafe);
        this.planner.directionX = (int) Math.round(-Math.sin(travel));
        this.planner.directionZ = (int) Math.round(Math.cos(travel));
        this.planner.lane = Double.NaN;
        this.bridging = false;
    }

    /** Follows the height and row of the bridge. False when there's nothing (level) to bridge from. */
    private boolean updateLevel() {
        double y = mc.player.getShape().minY;
        if (!this.bridging && !mc.player.onGround) return false;
        if (mc.player.onGround) {
            if (Math.abs(y - Math.rint(y)) > 0.01) return false;
            this.planner.level = (int) Math.rint(y) - 1;
        } else if (y < this.planner.level + 1 - 0.01) {
            return false;
        }
        double lateral = this.planner.lateral(mc.player.x, mc.player.z);
        if (Double.isNaN(this.planner.lane) || Math.abs(lateral - this.planner.lane) > 0.9) {
            this.planner.lane = this.findLane(lateral);
        }
        return true;
    }

    private double findLane(double lateral) {
        BridgePlanner planner = this.planner;
        if (this.method == Method.DIAGONAL) return MathHelper.floor(lateral) + 0.5;

        int row = MathHelper.floor(lateral);
        if (!this.hasSupport(row)) {
            int neighbor = lateral - row < 0.5 ? row - 1 : row + 1;
            if (this.hasSupport(neighbor)) row = neighbor;
        }
        if (this.method == Method.BREEZILY) return row + 0.5;
        // Stand on the side you look from, so the crosshair ends up in the middle of the row.
        double yaw = Math.toRadians(this.targetYaw);
        double look = planner.directionX != 0 ? Math.cos(yaw) : -Math.sin(yaw);
        return row + 0.5 - Math.signum(look) * ANGLED_LANE_SHIFT;
    }

    /** Whether the player stands on this row of blocks. */
    private boolean hasSupport(int row) {
        Box box = mc.player.getShape();
        boolean alongX = this.planner.directionX != 0;
        int from = MathHelper.floor(alongX ? box.minX : box.minZ), to = MathHelper.floor(alongX ? box.maxX : box.maxZ);
        for (int i = from; i <= to; i++) {
            BlockPos pos = alongX ? new BlockPos(i, this.planner.level, row) : new BlockPos(row, this.planner.level, i);
            if (!BlockUtils.replaceable(pos)) return true;
        }
        return false;
    }

    /** Only take over close to where the blocks end, not while walking around on an island. */
    private boolean isNearEdge() {
        if (!mc.player.onGround) return true;
        for (double distance = 0; distance <= EDGE_DISTANCE; distance += 0.5) {
            BlockPos pos = new BlockPos(
                    mc.player.x + this.planner.directionX * distance,
                    this.planner.level,
                    mc.player.z + this.planner.directionZ * distance);
            if (BlockUtils.replaceable(pos)) return true;
        }
        return false;
    }

    /** Picks the angle to turn to. True once the camera is there (or when you aim yourself). */
    private boolean updateAim() {
        this.aiming = this.aim.isToggled();
        if (!this.aiming) return true;
        boolean jumping = this.method == Method.JUMP || this.jumped;
        if (this.sneakTicks > STUCK_TICKS) this.aimPitch = this.method.sneakPitch;
        else if (!Float.isNaN(this.airPitch)) this.aimPitch = this.airPitch;
        else this.aimPitch = this.method == Method.JUMP ? this.jumpPitch : this.method.pitch + this.pitchOffset;
        float yawError = Math.abs(this.targetYaw + this.yawOffset - mc.player.yaw);
        float pitchError = Math.abs(this.aimPitch - mc.player.pitch);
        // After a Breezily jump: keep going while the camera turns back.
        if (this.jumped && Float.isNaN(this.airPitch) && yawError < 1.0F && pitchError < 1.0F) this.jumped = false;
        return yawError < (jumping ? 3.0F : 1.0F) && pitchError < (jumping ? 5.5F : 1.0F);
    }

    /** Turns the camera between ticks, like the mouse does, so every click matches the angle sent with it. */
    @ForgeEvents.SubscribeEvent
    public void onRunGameLoop(RunGameLoopEvent e) {
        long now = System.nanoTime();
        if (!this.aiming || !this.isBridging() || !Utils.nullCheck() || mc.screen != null) {
            this.lastTurn = now;
            return;
        }
        float yaw = this.targetYaw + this.yawOffset;
        float currentYaw = mc.player.yaw, currentPitch = mc.player.pitch;
        if (Math.abs(yaw - currentYaw) <= 0.1F && Math.abs(this.aimPitch - currentPitch) <= 0.02F) {
            this.lastTurn = now;
            return;
        }
        float ticks = Math.min(2.0F, (now - this.lastTurn) / 5.0E7F);
        float[] step = RotationUtils.stepRotation(
                currentYaw, currentPitch, yaw, this.aimPitch, (float) this.aimSpeed.getInput() * ticks);
        step = RotationUtils.fixRotation(step[0], step[1], currentYaw, currentPitch);
        // Less than the smallest mouse step: wait for the next frame.
        if (step[0] == currentYaw && step[1] == currentPitch) return;
        mc.player.yaw = step[0];
        mc.player.pitch = step[1];
        mc.player.lastYaw += step[0] - currentYaw;
        mc.player.lastPitch += step[1] - currentPitch;
        this.lastTurn = now;
    }

    private double progress() {
        return mc.player.x * this.planner.directionX + mc.player.z * this.planner.directionZ;
    }

    private static BridgePlanner.State currentState() {
        BridgePlanner.State state = new BridgePlanner.State();
        state.x = mc.player.x;
        state.y = mc.player.getShape().minY;
        state.z = mc.player.z;
        state.velocityX = mc.player.velocityX;
        state.velocityY = mc.player.velocityY;
        state.velocityZ = mc.player.velocityZ;
        state.onGround = mc.player.onGround;
        state.jumpTicks = ((IAccessorEntityLivingBase) mc.player).getJumpTicks();
        return state;
    }

    private static boolean isFullBlock(BlockPos pos) {
        if (BlockUtils.replaceable(pos)) return false;
        Block block = BlockUtils.getBlock(pos);
        return block.isCube() || BlockUtils.isNormalBlock(block);
    }
}
