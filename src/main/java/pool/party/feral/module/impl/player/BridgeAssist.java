package pool.party.feral.module.impl.player;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import net.minecraft.client.options.KeyBinding;
import net.minecraft.item.BlockItem;
import net.minecraft.item.ItemStack;
import net.minecraft.network.packet.c2s.play.PlayerUseC2SPacket;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.MathHelper;
import net.minecraft.world.HitResult;
import pool.party.feral.event.ClientRotationEvent;
import pool.party.feral.event.PrePlayerInputEvent;
import pool.party.feral.event.PreSlotScrollEvent;
import pool.party.feral.event.RightClickDelayTickEvent;
import pool.party.feral.event.SendPacketEvent;
import pool.party.feral.helper.RotationHelper;
import pool.party.feral.mixin.impl.accessor.IAccessorMinecraft;
import pool.party.feral.module.Module;
import pool.party.feral.module.ModuleManager;
import pool.party.feral.module.setting.impl.ButtonSetting;
import pool.party.feral.module.setting.impl.SliderSetting;
import pool.party.feral.platform.ornithe.ForgeEvents;
import pool.party.feral.utility.BlockUtils;
import pool.party.feral.utility.RotationUtils;
import pool.party.feral.utility.SimulatedPlayer;
import pool.party.feral.utility.Utils;

public class BridgeAssist extends Module {
    private static final double CORNER_TOLERANCE = 0.06;
    private static final Direction[] SIDES =
            new Direction[] {Direction.NORTH, Direction.SOUTH, Direction.EAST, Direction.WEST};
    private final SliderSetting edgeOffset;
    private final SliderSetting unsneakDelay;
    private final SliderSetting sneakOnJump;
    private final SliderSetting minimumPitch;
    private final ButtonSetting avoidDoubleSneaking;
    private final ButtonSetting onlyWhileSneaking;
    private final ButtonSetting blocksOnly;
    private final ButtonSetting disableOnForward;
    private final ButtonSetting onlyOnBackward;
    private final ButtonSetting prePlace;
    private final ButtonSetting disableHotbarScrolling;
    private final ButtonSetting fastPlace;
    private final SliderSetting fastPlaceDelay;
    private boolean sneakingFromModule;
    private boolean placed;
    private boolean forceRelease;
    private boolean prePlacing;
    private int sneakJumpDelayTicks = -1;
    private int sneakJumpStartTick = -1;
    private int unsneakDelayTicks = -1;
    private int unsneakStartTick = -1;

    public BridgeAssist() {
        super("Bridge Assist", Module.category.player);
        this.registerSetting(this.edgeOffset = new SliderSetting("Edge offset", " block", 0.0, 0.0, 0.3, 0.01));
        this.registerSetting(this.unsneakDelay = new SliderSetting("Unsneak delay", "ms", 50.0, 50.0, 300.0, 5.0));
        this.registerSetting(this.sneakOnJump = new SliderSetting("Sneak on jump", "ms", 0.0, 0.0, 500.0, 5.0));
        this.registerSetting(
                this.minimumPitch = new SliderSetting("Minimum pitch", "", "§cDisabled", 65.0, 19.0, 85.0, 1.0));
        this.registerSetting(this.avoidDoubleSneaking = new ButtonSetting("Avoid double sneaking", false));
        this.registerSetting(this.blocksOnly = new ButtonSetting("Blocks only", false));
        this.registerSetting(this.disableHotbarScrolling = new ButtonSetting("Disable hotbar scrolling", false));
        this.registerSetting(this.disableOnForward = new ButtonSetting("Disable on forward", false));
        this.registerSetting(this.onlyOnBackward = new ButtonSetting("Only on backward", false));
        this.registerSetting(this.onlyWhileSneaking = new ButtonSetting("Only while sneaking", false));
        this.registerSetting(this.prePlace = new ButtonSetting("Pre place", false));
        this.registerSetting(this.fastPlace = new ButtonSetting("Fast place", false));
        this.registerSetting(this.fastPlaceDelay = new SliderSetting("Fast place delay", " tick", 1.0, 0.0, 3.0, 1.0));
        this.closetModule = true;
        this.liteModule = true;
    }

    @Override
    public String getInfo() {
        double offset = this.edgeOffset.getInput();
        return offset == Math.rint(offset) ? Integer.toString((int) offset) : Double.toString(Utils.round(offset, 2));
    }

    @Override
    public void guiUpdate() {
        this.fastPlaceDelay.setVisible(this.fastPlace.isToggled(), this);
    }

    @Override
    public void onDisable() {
        this.sneakingFromModule = false;
        this.prePlacing = false;
        this.resetUnsneak();
    }

    @ForgeEvents.SubscribeEvent
    public void onPrePlayerInput(PrePlayerInputEvent e) {
        if (!Utils.nullCheck() || mc.screen != null || mc.player.abilities.flying) return;

        boolean moving = e.getForward() != 0 || e.getStrafe() != 0;
        boolean manualSneak = this.isManualSneak();
        boolean requireSneak = this.onlyWhileSneaking.isToggled();
        if (manualSneak && !requireSneak) {
            this.resetUnsneak();
            return;
        }
        if (requireSneak && (!manualSneak || !moving)) {
            if (!manualSneak) this.resetUnsneak();
            this.repressSneak(e);
            return;
        }
        if (!this.meetsBridgeChecks(e.getForward())) {
            this.clearSneak(e);
            return;
        }

        boolean silent = !this.prePlacing && (RotationHelper.get().isActive() || hasDetachedAim());
        if (silent && moving && e.isJump() && mc.player.onGround && mc.options.useKey.isPressed()) {
            ItemStack held = mc.player.getDisplayItemInHand();
            if (held != null && held.getItem() instanceof BlockItem && !canLandJump(e)) {
                e.setJump(false);
            }
        }
        boolean sneakOnJump = e.isJump() && moving && this.sneakOnJump.getInput() > 0;
        if (sneakOnJump && mc.player.onGround && (!requireSneak || this.forceRelease)) {
            this.sneakJumpStartTick = mc.player.ticks;
            double raw = this.sneakOnJump.getInput() / 50.0;
            int base = (int) raw;
            this.sneakJumpDelayTicks = base + (Math.random() < raw - base ? 1 : 0);
            this.pressSneak(e, true);
            return;
        }
        this.updateEdgeSneak(e, sneakOnJump, silent);
    }

    @ForgeEvents.SubscribeEvent
    public void onRightClickDelayTick(RightClickDelayTickEvent e) {
        if (!this.fastPlace.isToggled()
                || !mc.focused
                || !Utils.isBindDown(mc.options.useKey)
                || !this.isAssistActive()) return;
        ItemStack held = mc.player.getDisplayItemInHand();
        if (held == null || held.size <= 0 || !(held.getItem() instanceof BlockItem)) return;

        IAccessorMinecraft client = (IAccessorMinecraft) mc;
        int delay = (int) this.fastPlaceDelay.getInput();
        if (client.getRightClickDelayTimer() > delay) client.setRightClickDelayTimer(delay);
    }

    private static SimulatedPlayer movementPreview(PrePlayerInputEvent e) {
        SimulatedPlayer sim = SimulatedPlayer.fromClientPlayer(mc.player.input);
        sim.movementInput.movementForward = e.getForward();
        sim.movementInput.movementSideways = e.getStrafe();
        sim.movementInput.jumping = e.isJump();
        sim.movementInput.sneaking = false;
        // The pitch and direction checks use the player's own look, never Freelook.
        // Only the physics preview follows the yaw used by Movement Fix.
        RotationHelper rotations = RotationHelper.get();
        Float yaw = rotations.fixMovement() ? rotations.getServerYaw() : null;
        if (yaw != null && Float.isFinite(yaw)) {
            if (!rotations.ownsServerRelativeMovement()) {
                RotationHelper.remapMovement(sim.movementInput, mc.player.yaw, yaw);
            }
            sim.rotationYaw = yaw;
        }
        return sim;
    }

    // Sneak can't stop a jump in midair. While another module owns the pick,
    // require a landing on existing blocks rather than assuming a placement.
    private static boolean canLandJump(PrePlayerInputEvent e) {
        SimulatedPlayer sim = movementPreview(e);
        double floor = mc.player.getShape().minY;
        for (int tick = 0; tick < 16; tick++) {
            sim.tick();
            Box feet = sim.getEntityBoundingBox();
            if (feet.minY < floor) return false;
            if (sim.onGround) return !Double.isNaN(computeEdgeOffset(feet));
            sim.movementInput.jumping = false;
        }
        return false;
    }

    private void updateEdgeSneak(PrePlayerInputEvent e, boolean sneakOnJump, boolean silent) {
        SimulatedPlayer sim = movementPreview(e);
        sim.tick();
        Box next = sim.getEntityBoundingBox();
        double offset = computeEdgeOffset(next);
        boolean atEdge = Double.isNaN(offset)
                ? mc.player.onGround && (!e.isJump() || sneakOnJump)
                : offset > this.edgeOffset.getInput();

        if (!silent && this.isDiagonalBridge(e)) {
            float yaw = mc.player.yaw * (float) Math.PI / 180;
            float sin = MathHelper.sin(yaw), cos = MathHelper.cos(yaw);
            // Stay at walking speed until the whole footprint would leave support.
            atEdge = Double.isNaN(offset) || offset > 0 && missesBothSides(sin, cos);
            // The first side may support the next step but leave the diagonal open.
            if (!atEdge && this.sneakingFromModule) {
                Box ahead = next.moved(mc.player.width * sin, 0, -mc.player.width * cos);
                atEdge = Double.isNaN(computeEdgeOffset(ahead));
            }
            if (atEdge) centerCorner(e, sin, cos);
        }

        if (atEdge) this.pressSneak(e, true);
        else if (this.sneakingFromModule) this.tryReleaseSneak(e);
    }

    private static boolean missesBothSides(float sin, float cos) {
        // If even the longer axis of the look ray would pass underneath the
        // block at full overhang, start sneaking at the center crossing.
        double reach = (mc.player.getEyeHeight() + 1) / Math.tan(Math.toRadians(mc.player.pitch));
        return reach * Math.max(Math.abs(sin), Math.abs(cos)) < mc.player.width / 2;
    }

    private boolean isDiagonalBridge(PrePlayerInputEvent e) {
        if (!this.avoidDoubleSneaking.isToggled()
                || !mc.focused
                || !mc.player.onGround
                || mc.player.pitch <= 0
                || e.isJump()
                || e.getForward() >= 0
                || e.getStrafe() != 0
                || !mc.options.backKey.isPressed()
                || mc.options.forwardKey.isPressed()
                || mc.options.leftKey.isPressed()
                || mc.options.rightKey.isPressed()
                || !mc.options.useKey.isPressed()
                || Math.abs(Math.abs(mc.player.yaw % 90) - 45) > 15) {
            return false;
        }
        ItemStack held = mc.player.getDisplayItemInHand();
        return held != null && held.size > 0 && held.getItem() instanceof BlockItem;
    }

    private static void centerCorner(PrePlayerInputEvent e, float sin, float cos) {
        // Compare progress along both axes in the direction of backward travel.
        // Correct only during the edge sneak, where strafe is scaled by vanilla.
        double x = Math.signum(sin) * (mc.player.x + mc.player.velocityX);
        double z = -Math.signum(cos) * (mc.player.z + mc.player.velocityZ);
        x -= Math.rint(x);
        z -= Math.rint(z);
        // Once the trailing foot is one sneak step from the edge, let it
        // advance instead of steering into the edge clip.
        if (Math.max(x, z) > 0.4 && Math.min(x, z) > mc.player.width / 2 - 0.05) return;
        double drift = x - z + 0.45 * (Math.abs(sin) - Math.abs(cos));
        if (Math.abs(drift) > CORNER_TOLERANCE) e.setStrafe((float) -Math.signum(drift * sin * cos));
    }

    @ForgeEvents.SubscribeEvent
    public void onSendPacket(SendPacketEvent e) {
        if (e.getPacket() instanceof PlayerUseC2SPacket) {
            PlayerUseC2SPacket c08 = (PlayerUseC2SPacket) e.getPacket();
            if (c08.getFace() != 255 && this.sneakingFromModule && this.onlyWhileSneaking.isToggled()) {
                this.placed = true;
            }
        }
    }

    @ForgeEvents.SubscribeEvent
    public void onSlotScroll(PreSlotScrollEvent e) {
        if (this.disableHotbarScrolling.isToggled() && this.isAssistActive()) {
            e.setCanceled(true);
        }
    }

    private boolean isAssistActive() {
        if (!this.isEnabled() || !Utils.nullCheck() || mc.screen != null || mc.player.abilities.flying) return false;
        boolean requireSneak = this.onlyWhileSneaking.isToggled();
        if (this.isManualSneak() != requireSneak) return false;
        float forward = mc.player.input.movementForward;
        if (requireSneak && forward == 0 && mc.player.input.movementSideways == 0) return false;
        return this.meetsBridgeChecks(forward);
    }

    // Aim Assist can keep the player's own view separately while it turns the
    // player. Freelook is just an observer camera and never supplies bridge aim.
    private static boolean hasDetachedAim() {
        return ModuleManager.aimAssist != null && ModuleManager.aimAssist.isDetachedCameraActive();
    }

    private boolean meetsBridgeChecks(float forward) {
        if (this.disableOnForward.isToggled() && forward > 0) return false;
        if (this.onlyOnBackward.isToggled() && !mc.options.backKey.isPressed()) return false;
        float pitch = hasDetachedAim() ? ModuleManager.aimAssist.getCameraPitch() : mc.player.pitch;
        if (this.minimumPitch.getInput() > this.minimumPitch.getMin() && pitch < this.minimumPitch.getInput())
            return false;
        if (!this.blocksOnly.isToggled()) return true;
        ItemStack held = mc.player.getDisplayItemInHand();
        return held != null && held.getItem() instanceof BlockItem;
    }

    @ForgeEvents.SubscribeEvent(priority = ForgeEvents.EventPriority.LAST)
    public void onClientRotation(ClientRotationEvent e) {
        this.prePlacing = false;
        if (!this.prePlace.isToggled()
                || e.scriptRotations
                || e.yaw != null
                || e.pitch != null
                || !Utils.nullCheck()
                || mc.screen != null
                || mc.player.abilities.flying
                || hasDetachedAim()
                || ModuleManager.bedAura != null && ModuleManager.bedAura.shouldOverrideMouseOver()
                || !this.meetsBridgeChecks(mc.player.input.movementForward)) return;
        ItemStack held = mc.player.getDisplayItemInHand();
        if (held == null || !(held.getItem() instanceof BlockItem)) return;
        float[] sent = RotationUtils.serverRotations;
        TargetResult target = this.findTarget(sent[1], mc.interactionManager.getReach());
        if (target == null) return;
        float[] sm = RotationUtils.smoothRotation(sent[0], sent[1], target.yaw, target.pitch, 15, 20.0F);
        e.setYaw(sm[0]);
        e.setPitch(sm[1]);
        this.prePlacing = true;
    }

    private void pressSneak(PrePlayerInputEvent e, boolean resetDelay) {
        e.setSneak(true);
        this.sneakingFromModule = true;
        if (resetDelay) {
            this.unsneakStartTick = -1;
        }

        this.repressSneak(e);
    }

    private void tryReleaseSneak(PrePlayerInputEvent e) {
        int existed = mc.player.ticks;
        if (this.unsneakStartTick == -1 && this.sneakJumpStartTick == -1) {
            this.unsneakStartTick = existed;
            double raw = (this.unsneakDelay.getInput() - 50.0) / 50.0;
            int base = (int) raw;
            this.unsneakDelayTicks = base + (Math.random() < raw - base ? 1 : 0);
        }

        if (this.sneakJumpStartTick != -1 && existed - this.sneakJumpStartTick < this.sneakJumpDelayTicks) {
            this.pressSneak(e, false);
        } else if (this.unsneakStartTick != -1 && existed - this.unsneakStartTick < this.unsneakDelayTicks) {
            this.pressSneak(e, false);
        } else {
            this.releaseSneak(e);
        }
    }

    private void releaseSneak(PrePlayerInputEvent e) {
        if (!this.onlyWhileSneaking.isToggled()) {
            e.setSneak(false);
        } else if (!this.sneakingFromModule || !this.isManualSneak() || !this.placed && mc.player.onGround) {
            if (this.forceRelease) {
                e.setSneak(false);
            }
        } else {
            KeyBinding.set(mc.options.sneakKey.getKeyCode(), false);
            e.setSneak(false);
            this.forceRelease = true;
        }

        this.sneakingFromModule = false;
        this.placed = false;
        this.resetUnsneak();
    }

    private void repressSneak(PrePlayerInputEvent e) {
        if (this.forceRelease && this.isManualSneak()) {
            KeyBinding.set(mc.options.sneakKey.getKeyCode(), true);
            e.setSneak(true);
        }

        this.forceRelease = false;
    }

    private void clearSneak(PrePlayerInputEvent e) {
        this.sneakingFromModule = false;
        this.resetUnsneak();
        if (this.onlyWhileSneaking.isToggled()) {
            this.repressSneak(e);
        }
    }

    private void resetUnsneak() {
        this.unsneakStartTick = -1;
        this.sneakJumpStartTick = -1;
        this.sneakJumpDelayTicks = -1;
        this.unsneakDelayTicks = -1;
    }

    private boolean isManualSneak() {
        return Utils.isBindDown(mc.options.sneakKey);
    }

    private static double computeEdgeOffset(Box simBox) {
        Box groundCheck = new Box(simBox.minX, simBox.minY - 0.51, simBox.minZ, simBox.maxX, simBox.minY, simBox.maxZ);
        List<Box> groundBoxes = mc.world.getCollisions(mc.player, groundCheck);
        if (groundBoxes.isEmpty()) {
            return Double.NaN;
        }

        double feetX = (simBox.minX + simBox.maxX) / 2.0;
        double feetZ = (simBox.minZ + simBox.maxZ) / 2.0;
        double minDist = Double.MAX_VALUE;

        for (Box box : groundBoxes) {
            double closestX = Math.max(box.minX, Math.min(feetX, box.maxX));
            double closestZ = Math.max(box.minZ, Math.min(feetZ, box.maxZ));
            double dx = Math.abs(feetX - closestX);
            double dz = Math.abs(feetZ - closestZ);
            double dist = Math.max(dx, dz);
            minDist = Math.min(minDist, dist);
        }

        return minDist;
    }

    private BridgeAssist.TargetResult findTarget(float currentPitch, double reach) {
        float yaw = mc.player.yaw;
        Box bbox = mc.player.getShape();
        int standY = MathHelper.floor(bbox.minY) - 1;
        int minX = MathHelper.floor(bbox.minX);
        int maxX = MathHelper.floor(bbox.maxX);
        int minZ = MathHelper.floor(bbox.minZ);
        int maxZ = MathHelper.floor(bbox.maxZ);
        ArrayList<BridgeAssist.FaceTarget> targets = new ArrayList<>();

        for (int x = minX; x <= maxX; x++) {
            for (int z = minZ; z <= maxZ; z++) {
                BlockPos standBlock = new BlockPos(x, standY, z);
                if (!BlockUtils.replaceable(standBlock)) {
                    for (Direction face : SIDES) {
                        BlockPos placed = standBlock.offset(face);
                        if (BlockUtils.replaceable(placed)) {
                            targets.add(new BridgeAssist.FaceTarget(standBlock, face));
                        }
                    }
                }
            }
        }

        if (targets.isEmpty()) {
            return null;
        }

        float bestDelta = Float.MAX_VALUE;
        float bestPitch = Float.NaN;
        BlockPos bestSupport = null;
        Direction bestFace = null;
        float randScale = 0.2F;
        float pitch = 60.0F;

        while (pitch <= 90.0F) {
            float step = 1.0F + (float) (Math.random() * 2.0 - 1.0) * (0.3F + randScale * 0.4F);
            if (step < 0.4F) {
                step = 0.4F;
            }

            if (step > 1.8F) {
                step = 1.8F;
            }

            pitch += step;
            float samplePitch = Math.min(pitch, 90.0F);
            HitResult mop = RotationUtils.rayCastBlock(reach, yaw, samplePitch);
            if (mop != null) {
                Direction hitFace = mop.face;
                if (hitFace != Direction.UP && hitFace != Direction.DOWN) {
                    BlockPos hitBlock = mop.getPos();
                    Iterator var23 = targets.iterator();

                    while (true) {
                        if (var23.hasNext()) {
                            BridgeAssist.FaceTarget t = (BridgeAssist.FaceTarget) var23.next();
                            if (!hitBlock.equals(t.block) || hitFace != t.face) {
                                continue;
                            }

                            float delta = Math.abs(samplePitch - currentPitch);
                            if (delta < bestDelta) {
                                bestDelta = delta;
                                bestPitch = samplePitch;
                                bestSupport = t.block;
                                bestFace = t.face;
                            }
                        }

                        if (pitch >= 90.0F) {
                            return bestSupport != null && bestFace != null && !Float.isNaN(bestPitch)
                                    ? new BridgeAssist.TargetResult(yaw, bestPitch, bestSupport, bestFace)
                                    : null;
                        }
                        break;
                    }
                }
            }
        }

        return bestSupport != null && bestFace != null && !Float.isNaN(bestPitch)
                ? new BridgeAssist.TargetResult(yaw, bestPitch, bestSupport, bestFace)
                : null;
    }

    private static class FaceTarget {
        final BlockPos block;
        final Direction face;

        FaceTarget(BlockPos block, Direction face) {
            this.block = block;
            this.face = face;
        }
    }

    private static class TargetResult {
        final float yaw;
        final float pitch;
        final BlockPos support;
        final Direction face;

        TargetResult(float yaw, float pitch, BlockPos support, Direction face) {
            this.yaw = yaw;
            this.pitch = pitch;
            this.support = support;
            this.face = face;
        }
    }
}
