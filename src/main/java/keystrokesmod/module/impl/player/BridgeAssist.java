package keystrokesmod.module.impl.player;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;
import keystrokesmod.event.ClientRotationEvent;
import keystrokesmod.event.GameTickEvent;
import keystrokesmod.event.PostPlayerInputEvent;
import keystrokesmod.event.PrePlayerInputEvent;
import keystrokesmod.event.RightClickMouseEvent;
import keystrokesmod.module.Module;
import keystrokesmod.module.ModuleManager;
import keystrokesmod.module.setting.impl.ButtonSetting;
import keystrokesmod.module.setting.impl.SliderSetting;
import keystrokesmod.platform.ornithe.ForgeEvents;
import keystrokesmod.utility.BlockUtils;
import keystrokesmod.utility.RotationUtils;
import keystrokesmod.utility.Utils;
import net.minecraft.block.AbstractPressurePlateBlock;
import net.minecraft.block.AbstractRailBlock;
import net.minecraft.block.Block;
import net.minecraft.block.ButtonBlock;
import net.minecraft.block.CactusBlock;
import net.minecraft.block.CarpetBlock;
import net.minecraft.block.CobwebBlock;
import net.minecraft.block.DiodeBlock;
import net.minecraft.block.DoorBlock;
import net.minecraft.block.EndPortalFrameBlock;
import net.minecraft.block.FallingBlock;
import net.minecraft.block.FenceBlock;
import net.minecraft.block.LadderBlock;
import net.minecraft.block.LeverBlock;
import net.minecraft.block.PaneBlock;
import net.minecraft.block.PlantBlock;
import net.minecraft.block.PumpkinBlock;
import net.minecraft.block.RedstoneWireBlock;
import net.minecraft.block.SlabBlock;
import net.minecraft.block.SlimeBlock;
import net.minecraft.block.SnowLayerBlock;
import net.minecraft.block.StairsBlock;
import net.minecraft.block.TntBlock;
import net.minecraft.block.TorchBlock;
import net.minecraft.block.TripwireBlock;
import net.minecraft.block.TripwireHookBlock;
import net.minecraft.block.VineBlock;
import net.minecraft.block.WallBlock;
import net.minecraft.block.material.Material;
import net.minecraft.client.entity.living.player.Input;
import net.minecraft.client.options.KeyBinding;
import net.minecraft.item.BlockItem;
import net.minecraft.item.ItemStack;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.MathHelper;
import net.minecraft.world.HitResult;

public class BridgeAssist extends Module {
    private static final int CLICK_GRACE_TICKS = 4;
    private static final Direction[] PRE_PLACE_SIDES = {Direction.NORTH, Direction.SOUTH, Direction.EAST, Direction.WEST
    };
    private final SliderSetting minDelay, maxDelay, offset;
    private final ButtonSetting align, directionCheck, pitchCheck, blocksOnly, whileSneaking, prePlace;
    private int delayTicksRemaining;
    private int useClickTicks;

    public BridgeAssist() {
        super("Bridge Assist", Module.category.player);
        this.registerSetting(this.minDelay = new DelaySetting("Min delay", 2.0));
        this.registerSetting(this.maxDelay = new DelaySetting("Max delay", 3.0));
        this.registerSetting(this.offset = new SliderSetting("Offset", "%", 100.0, 0.0, 100.0, 1.0));
        this.registerSetting(this.align = new ButtonSetting("Align", true));
        this.registerSetting(this.directionCheck = new ButtonSetting("Direction check", true));
        this.registerSetting(this.pitchCheck = new ButtonSetting("Pitch check", true));
        this.registerSetting(this.blocksOnly = new ButtonSetting("Blocks only", true));
        this.registerSetting(this.whileSneaking = new ButtonSetting("While sneaking", false));
        this.registerSetting(this.prePlace = new ButtonSetting("Pre place", false));
        this.closetModule = true;
        this.liteModule = true;
    }

    @Override
    public String getInfo() {
        int min = (int) this.minDelay.getInput(), max = (int) this.maxDelay.getInput();
        return min == max ? Integer.toString(min) : min + "-" + max;
    }

    @Override
    public void onDisable() {
        this.reset();
    }

    @ForgeEvents.SubscribeEvent
    public void onWorldUnload(ForgeEvents.WorldEvent.Unload e) {
        this.useClickTicks = 0;
    }

    @ForgeEvents.SubscribeEvent
    public void onGameTick(GameTickEvent e) {
        if (!Utils.nullCheck()) {
            this.reset();
            return;
        }
        if (this.useClickTicks > 0) this.useClickTicks--;
        if (this.delayTicksRemaining > 0) this.delayTicksRemaining--;
        if (this.delayTicksRemaining == 0 && this.isNearEdge()) {
            this.delayTicksRemaining = ThreadLocalRandom.current()
                    .nextInt((int) this.minDelay.getInput(), (int) this.maxDelay.getInput() + 1);
        }
    }

    @ForgeEvents.SubscribeEvent(priority = ForgeEvents.EventPriority.LAST)
    public void onPrePlayerInput(PrePlayerInputEvent e) {
        if (this.useClickTicks == 0 && !mc.options.useKey.isPressed()) return;
        if (!this.whileSneaking.isToggled()
                || !isMoving(e.getForward(), e.getStrafe())
                || !this.meetsBridgeChecks(true)) {
            this.useClickTicks = 0;
            return;
        }

        // Skip manual slowdown; the ordinary post-input handler still controls edge sneak.
        if (!safeWalkOwnsSneak()) e.setSneak(false);
    }

    private static boolean safeWalkOwnsSneak() {
        SafeWalk safeWalk = ModuleManager.safeWalk;
        return safeWalk != null && safeWalk.isEnabled() && safeWalk.sneak.isToggled() && safeWalk.isSneaking;
    }

    private void reset() {
        this.delayTicksRemaining = 0;
        this.useClickTicks = 0;
    }

    @ForgeEvents.SubscribeEvent(priority = ForgeEvents.EventPriority.LOWEST)
    public void onPostPlayerInput(PostPlayerInputEvent e) {
        if (!this.canActivate()) return;
        Input input = mc.player.input;
        if (input.sneaking || !this.shouldEdgeSneak()) return;

        input.sneaking = true;
        input.movementForward *= 0.3F;
        input.movementSideways *= 0.3F;
    }

    @ForgeEvents.SubscribeEvent
    public void onRightClickMouse(RightClickMouseEvent e) {
        if (this.whileSneaking.isToggled() && isMoving(forwardInput(), strafeInput()) && this.meetsBridgeChecks(true)) {
            // Count placement intent even if Align cancels this click.
            this.useClickTicks = CLICK_GRACE_TICKS;
        }
        if (this.align.isToggled()
                && this.canActivate()
                && (this.whileSneaking.isToggled() || !mc.options.sneakKey.isPressed())
                && this.shouldEdgeSneak()
                && isMisaligned(forwardInput(), strafeInput())) {
            e.setCanceled(true);
        }
    }

    private boolean canActivate() {
        return this.meetsBridgeChecks(false) && mc.player.onGround;
    }

    private boolean meetsBridgeChecks(boolean placing) {
        if (!this.isEnabled()
                || !Utils.nullCheck()
                || mc.screen != null
                || this.directionCheck.isToggled() && mc.options.forwardKey.isPressed()
                || this.pitchCheck.isToggled() && mc.player.pitch < 69.0F
                || this.whileSneaking.isToggled() && !Utils.isBindDown(mc.options.sneakKey)) return false;
        boolean requireSuitableBlock = this.blocksOnly.isToggled();
        if (!placing && !requireSuitableBlock) return true;
        ItemStack held = mc.player.getDisplayItemInHand();
        return held != null
                && held.size > 0
                && held.getItem() instanceof BlockItem
                && (!requireSuitableBlock || isSuitableBridgeBlock(((BlockItem) held.getItem()).getBlock()));
    }

    private boolean shouldEdgeSneak() {
        return this.delayTicksRemaining > 0 || this.isNearEdge();
    }

    private boolean isNearEdge() {
        Box box = mc.player.getShape();
        float strafe = strafeInput() * 0.98F, forward = forwardInput() * 0.98F;
        float lengthSquared = strafe * strafe + forward * forward;
        float accelerationX = 0.0F, accelerationZ = 0.0F;
        if (lengthSquared >= 1.0E-4F) {
            float friction =
                    BlockUtils.getBlock(mc.player.x, MathHelper.floor(box.minY) - 1, mc.player.z).slipperiness * 0.91F;
            float scale = mc.player.getSpeed()
                    * (0.16277136F / (friction * friction * friction))
                    / Math.max(1.0F, MathHelper.sqrt(lengthSquared));
            strafe *= scale;
            forward *= scale;
            float yaw = mc.player.yaw * (float) Math.PI / 180.0F;
            float sin = MathHelper.sin(yaw), cos = MathHelper.cos(yaw);
            accelerationX = strafe * cos - forward * sin;
            accelerationZ = forward * cos + strafe * sin;
        }

        double inset = mc.player.width / -2.0F * (1.0F - (float) this.offset.getInput() / 100.0F);
        Box support = box.moved(mc.player.velocityX + accelerationX, -1.0, mc.player.velocityZ + accelerationZ)
                .grown(inset, 0.0, inset);
        return mc.world.getCollisions(mc.player, support).isEmpty();
    }

    private static boolean isMisaligned(int forward, int strafe) {
        float yaw = mc.player.yaw;
        if (forward < 0) yaw += 180.0F;
        if (strafe != 0) yaw -= (forward == 0 ? 90.0F : 45.0F * forward) * strafe;

        // Compare the sides of the feet facing the placement, opposite the movement direction.
        float radians = (MathHelper.wrapDegrees(yaw) - 180.0F) / 180.0F * (float) Math.PI;
        float xDirection = -MathHelper.sin(radians);
        float zDirection = MathHelper.cos(radians);
        if (Math.abs(xDirection) < 0.1F || Math.abs(zDirection) < 0.1F) return false;

        Box box = mc.player.getShape();
        double x = xDirection >= 0.0F ? box.maxX : box.minX;
        double z = zDirection >= 0.0F ? box.maxZ : box.minZ;
        return Math.abs(Math.abs(x - Math.rint(x)) - Math.abs(z - Math.rint(z))) > 0.125;
    }

    private static int forwardInput() {
        return axis(mc.options.forwardKey, mc.options.backKey);
    }

    private static int strafeInput() {
        return axis(mc.options.leftKey, mc.options.rightKey);
    }

    private static int axis(KeyBinding positive, KeyBinding negative) {
        return (positive.isPressed() ? 1 : 0) - (negative.isPressed() ? 1 : 0);
    }

    private static boolean isMoving(float forward, float strafe) {
        return forward != 0.0F || strafe != 0.0F;
    }

    @ForgeEvents.SubscribeEvent
    public void onClientRotation(ClientRotationEvent e) {
        if (!this.prePlace.isToggled()
                || !Utils.nullCheck()
                || mc.screen != null
                || mc.player.abilities.flying
                || mc.player.pitch < 65.0F
                || ModuleManager.bedAura != null && ModuleManager.bedAura.shouldOverrideMouseOver()) return;
        ItemStack held = mc.player.getDisplayItemInHand();
        if (held == null || !(held.getItem() instanceof BlockItem)) return;

        float basePitch = e.pitch != null ? e.pitch : RotationUtils.serverRotations[1];
        float yaw = mc.player.yaw;
        float targetPitch = findPrePlacePitch(yaw, basePitch, mc.interactionManager.getReach());
        if (Float.isNaN(targetPitch)) return;

        float baseYaw = e.yaw != null ? e.yaw : RotationUtils.serverRotations[0];
        float[] rotation = RotationUtils.smoothRotation(baseYaw, basePitch, yaw, targetPitch, 15, 20.0F);
        e.setYaw(rotation[0]);
        e.setPitch(rotation[1]);
    }

    private static float findPrePlacePitch(float yaw, float currentPitch, double reach) {
        Box box = mc.player.getShape();
        int y = MathHelper.floor(box.minY) - 1;
        int maxX = MathHelper.floor(box.maxX), maxZ = MathHelper.floor(box.maxZ);
        List<BlockPos> supports = new ArrayList<>();
        for (int x = MathHelper.floor(box.minX); x <= maxX; x++) {
            for (int z = MathHelper.floor(box.minZ); z <= maxZ; z++) {
                BlockPos pos = new BlockPos(x, y, z);
                if (!BlockUtils.replaceable(pos)) {
                    for (Direction side : PRE_PLACE_SIDES) {
                        if (BlockUtils.replaceable(pos.offset(side))) {
                            supports.add(pos);
                            break;
                        }
                    }
                }
            }
        }
        if (supports.isEmpty()) return Float.NaN;

        float bestPitch = Float.NaN, bestDelta = Float.MAX_VALUE;
        float pitch = 60.0F;
        while (pitch <= 90.0F) {
            pitch += MathHelper.clamp(1.0F + (float) (Math.random() * 2.0 - 1.0) * (0.3F + 0.2F * 0.4F), 0.4F, 1.8F);
            float sample = Math.min(pitch, 90.0F);
            HitResult hit = RotationUtils.rayCastBlock(reach, yaw, sample);
            if (hit == null || hit.face == Direction.UP || hit.face == Direction.DOWN) continue;
            if (supports.contains(hit.getPos())
                    && BlockUtils.replaceable(hit.getPos().offset(hit.face))) {
                float delta = Math.abs(sample - currentPitch);
                if (delta < bestDelta) {
                    bestDelta = delta;
                    bestPitch = sample;
                }
            }
            if (pitch >= 90.0F) break;
        }
        return bestPitch;
    }

    private static boolean isSuitableBridgeBlock(Block block) {
        return block != null
                && (!BlockUtils.isInteractable(block)
                        || block instanceof DoorBlock && block.getMaterial() == Material.IRON)
                && !(block instanceof FenceBlock
                        || block instanceof ButtonBlock
                        || block instanceof LeverBlock
                        || block instanceof StairsBlock
                        || block instanceof SlabBlock
                        || block instanceof EndPortalFrameBlock
                        || block instanceof VineBlock
                        || block instanceof PumpkinBlock
                        || block instanceof CactusBlock
                        || block instanceof PlantBlock
                        || block instanceof FallingBlock
                        || block instanceof CobwebBlock
                        || block instanceof PaneBlock
                        || block instanceof CarpetBlock
                        || block instanceof SnowLayerBlock
                        || block instanceof WallBlock
                        || block instanceof LadderBlock
                        || block instanceof TorchBlock
                        || block instanceof RedstoneWireBlock
                        || block instanceof DiodeBlock
                        || block instanceof AbstractPressurePlateBlock
                        || block instanceof TripwireBlock
                        || block instanceof TripwireHookBlock
                        || block instanceof AbstractRailBlock
                        || block instanceof SlimeBlock
                        || block instanceof TntBlock);
    }

    private final class DelaySetting extends SliderSetting {
        DelaySetting(String name, double value) {
            super(name, " tick", value, 0.0, 10.0, 1.0);
        }

        @Override
        public double setValue(double value) {
            double result = super.setValue(value);
            this.synchronizeRange();
            return result;
        }

        @Override
        public void setValueRaw(double value) {
            if (!Double.isFinite(value)) return;
            super.setValueRaw(correctValue(value, this.getMin(), this.getMax()));
            this.synchronizeRange();
        }

        private void synchronizeRange() {
            if (minDelay.getInput() > maxDelay.getInput()) {
                (this == minDelay ? maxDelay : minDelay).setValue(this.getInput());
            }
        }
    }
}
