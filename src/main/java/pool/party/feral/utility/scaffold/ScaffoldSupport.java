package pool.party.feral.utility.scaffold;

import net.minecraft.block.Block;
import net.minecraft.block.BlockWithBlockEntity;
import net.minecraft.block.Blocks;
import net.minecraft.block.DoorBlock;
import net.minecraft.block.FenceBlock;
import net.minecraft.block.FenceGateBlock;
import net.minecraft.block.LiquidBlock;
import net.minecraft.block.SlabBlock;
import net.minecraft.block.SlabBlock.Half;
import net.minecraft.block.TrapdoorBlock;
import net.minecraft.block.state.BlockState;
import net.minecraft.client.entity.living.player.LocalClientPlayerEntity;
import net.minecraft.client.options.GameOptions;
import net.minecraft.entity.living.effect.StatusEffect;
import net.minecraft.entity.living.effect.StatusEffectInstance;
import net.minecraft.item.BlockItem;
import net.minecraft.item.ItemStack;
import net.minecraft.network.packet.c2s.play.ArmSwingC2SPacket;
import net.minecraft.network.packet.c2s.play.PlayerUseC2SPacket;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.HitResult;
import net.minecraft.world.HitResult.Type;
import pool.party.feral.helper.RotationHelper;
import pool.party.feral.mixin.impl.accessor.IAccessorPlayerControllerMP;
import pool.party.feral.platform.ClientPlatform;
import pool.party.feral.utility.IMinecraftInstance;
import pool.party.feral.utility.Utils;

public final class ScaffoldSupport implements IMinecraftInstance {
    private static volatile long lastSetback;
    private static LocalClientPlayerEntity tickPlayer;

    private ScaffoldSupport() {}

    public static void recordSetback() {
        lastSetback = System.currentTimeMillis();
    }

    public static boolean sinceSetback(long duration) {
        return lastSetback != 0L && System.currentTimeMillis() - lastSetback < duration;
    }

    public static void resetTicks() {
        tickPlayer = null;
        ScaffoldSupport.PlayerUtils.groundTicks = 0L;
        ScaffoldSupport.PlayerUtils.airTicks = 0L;
    }

    public static void updateTicks() {
        if (mc.player == null) {
            resetTicks();
        } else {
            if (tickPlayer != mc.player) {
                resetTicks();
                tickPlayer = mc.player;
            }

            if (mc.player.onGround) {
                ScaffoldSupport.PlayerUtils.groundTicks++;
                ScaffoldSupport.PlayerUtils.airTicks = 0L;
            } else {
                ScaffoldSupport.PlayerUtils.groundTicks = 0L;
                ScaffoldSupport.PlayerUtils.airTicks++;
            }
        }
    }

    public static double randomBetween(double min, double max) {
        return min + Math.random() * (max - min);
    }

    public static final class BlockUtils {
        public static BlockPos below(double d) {
            return new BlockPos(
                    IMinecraftInstance.mc.player.x, IMinecraftInstance.mc.player.y - d, IMinecraftInstance.mc.player.z);
        }

        public static boolean isReplaceable(BlockPos pos) {
            Block block = pool.party.feral.utility.BlockUtils.getBlock(pos);
            return block == Blocks.SNOW_LAYER
                    ? block.canBeReplaced(IMinecraftInstance.mc.world, pos)
                    : block == Blocks.AIR
                            || block == Blocks.FIRE
                            || block instanceof LiquidBlock
                            || block.getMaterial().isReplaceable();
        }

        public static boolean isReplaceableSnow(BlockPos pos) {
            return pool.party.feral.utility.BlockUtils.getBlock(pos) == Blocks.SNOW_LAYER
                    && Blocks.SNOW_LAYER.canBeReplaced(IMinecraftInstance.mc.world, pos);
        }

        private static boolean isContainer(Block block) {
            return block instanceof BlockWithBlockEntity || block == Blocks.CRAFTING_TABLE || block == Blocks.ANVIL;
        }

        public static boolean isInteractable(Block block) {
            if (isContainer(block) || block == Blocks.BED || block == Blocks.LEVER) {
                return true;
            } else if (block instanceof TrapdoorBlock
                    || block instanceof FenceBlock
                    || block instanceof FenceGateBlock) {
                return true;
            } else {
                return !(block instanceof DoorBlock) ? false : block != Blocks.IRON_DOOR;
            }
        }

        public static Vec3d hitVec(BlockPos pos, Direction facing) {
            double lo = 0.1;
            double hi = 0.9;
            double ylo = 0.05;
            double yhi = 0.95;
            double top = 1.0;
            double x = pos.getX() + ScaffoldSupport.randomBetween(lo, hi);
            double y = pos.getY() + ScaffoldSupport.randomBetween(ylo, yhi);
            double z = pos.getZ() + ScaffoldSupport.randomBetween(lo, hi);
            BlockState state = pool.party.feral.utility.BlockUtils.getBlockState(pos);
            Block block = state.getBlock();
            if (!block.isOpaque() && block instanceof SlabBlock) {
                if (state.get(SlabBlock.HALF) == Half.TOP) {
                    ylo = 0.505;
                } else if (facing == Direction.UP) {
                    top = 0.5;
                } else {
                    yhi = 0.495;
                }

                y = pos.getY() + ScaffoldSupport.randomBetween(ylo, yhi);
            }

            switch (facing) {
                case EAST:
                    x = pos.getX() + 1;
                    break;
                case WEST:
                    x = pos.getX();
                    break;
                case NORTH:
                    z = pos.getZ();
                    break;
                case SOUTH:
                    z = pos.getZ() + 1;
                    break;
                case UP:
                    y = pos.getY() + top;
                    break;
                case DOWN:
                    y = pos.getY();
            }

            return new Vec3d(x, y, z);
        }
    }

    public enum FakeRotation {
        None,
        Smooth,
        Forward,
        Spin;
    }

    public static final class ItemUtils {
        public static boolean isScaffoldBlock(ItemStack itemStack) {
            if (itemStack == null || itemStack.size <= 0 || !(itemStack.getItem() instanceof BlockItem)) {
                return false;
            }
            Block block = ((BlockItem) itemStack.getItem()).getBlock();
            return block != Blocks.PUMPKIN && pool.party.feral.utility.BlockUtils.isNormalBlock(block);
        }
    }

    public static final class MoveUtils {
        public static void setSpeed(double speed, float yaw) {
            if (speed == 0.0) {
                IMinecraftInstance.mc.player.velocityZ = 0.0;
                IMinecraftInstance.mc.player.velocityX = 0.0;
            } else {
                float var3;
                IMinecraftInstance.mc.player.velocityX = -Math.sin(var3 = yaw * (float) (Math.PI / 180.0)) * speed;
                IMinecraftInstance.mc.player.velocityZ = Math.cos(var3) * speed;
            }
        }

        public static void setSpeed(double speed) {
            float yaw = IMinecraftInstance.mc.player.yaw;
            if (IMinecraftInstance.mc.player.input.movementForward < 0.0F) {
                yaw += 180.0F;
            }

            setSpeed(speed, yaw);
        }

        public static void strafe(double speed) {
            LocalClientPlayerEntity player = mc.player;
            RotationHelper rotation = RotationHelper.get();
            Float serverYaw = rotation.getServerYaw();
            float yaw = rotation.fixMovement() && serverYaw != null ? serverYaw : player.yaw;
            setSpeed(speed, RotationHelper.moveYaw(yaw, player.input.movementForward, player.input.movementSideways));
        }
    }

    public static final class PlayerUtils {
        public static long groundTicks;
        public static long airTicks;

        public static boolean isAirBelow(double x, double y, double z) {
            BlockPos pos = new BlockPos(x, y - (y % 1.0 == 0.0 ? 1 : 0), z);
            return IMinecraftInstance.mc.world.isAir(pos);
        }

        public static boolean isAirBelow() {
            return isAirBelow(
                    IMinecraftInstance.mc.player.x, IMinecraftInstance.mc.player.y, IMinecraftInstance.mc.player.z);
        }

        public static boolean nearEdge(double margin) {
            int x = MathHelper.floor(IMinecraftInstance.mc.player.x);
            int y = MathHelper.floor(IMinecraftInstance.mc.player.y - 0.01);
            int z = MathHelper.floor(IMinecraftInstance.mc.player.z);
            BlockPos pos = new BlockPos(x, y, z);
            if (IMinecraftInstance.mc.world.isAir(pos)) {
                return true;
            }

            double fx = IMinecraftInstance.mc.player.x - x;
            double fz = IMinecraftInstance.mc.player.z - z;
            return fx < margin && IMinecraftInstance.mc.world.isAir(new BlockPos(x - 1, y, z))
                    || fx > 1.0 - margin && IMinecraftInstance.mc.world.isAir(new BlockPos(x + 1, y, z))
                    || fz < margin && IMinecraftInstance.mc.world.isAir(new BlockPos(x, y, z - 1))
                    || fz > 1.0 - margin && IMinecraftInstance.mc.world.isAir(new BlockPos(x, y, z + 1));
        }

        public static boolean inLiquid() {
            return IMinecraftInstance.mc.player.isInWater() || IMinecraftInstance.mc.player.isInLava();
        }

        public static int idOffset() {
            int id = Math.abs(IMinecraftInstance.mc.player.getNetworkId());
            return id > 999 ? id + 213 : id * 99;
        }

        public static int decimals(double d) {
            return (int) Math.round(d % 1.0 * 10000.0);
        }

        public static int posYDecimals() {
            return decimals(IMinecraftInstance.mc.player.y);
        }

        public static int motionYDecimals() {
            return (int) Math.round(IMinecraftInstance.mc.player.velocityY % 10.0 * 10000.0);
        }

        public static boolean isMoving() {
            return IMinecraftInstance.mc.player.input.movementForward != 0.0F
                    || IMinecraftInstance.mc.player.input.movementSideways != 0.0F;
        }

        public static boolean jumpKeyDown() {
            return GameOptions.isPressed(IMinecraftInstance.mc.options.jumpKey);
        }

        public static void setJump(boolean jump) {
            IMinecraftInstance.mc.player.input.jumping = jump;
        }

        public static void setSneak(boolean sneak) {
            boolean was = IMinecraftInstance.mc.player.input.sneaking;
            IMinecraftInstance.mc.player.input.sneaking = sneak;
            if (!was && sneak) {
                setForward((float) (IMinecraftInstance.mc.player.input.movementForward * 0.3));
                setStrafe((float) (IMinecraftInstance.mc.player.input.movementSideways * 0.3));
            }
        }

        public static void setForward(float f) {
            IMinecraftInstance.mc.player.input.movementForward = f;
        }

        public static void setStrafe(float f) {
            IMinecraftInstance.mc.player.input.movementSideways = f;
        }

        public static boolean hasForwardInput() {
            return Utils.forwardInput() > 0.0F;
        }

        public static boolean hasDiagonalInput() {
            return Utils.forwardInput() != 0.0F && Utils.strafeInput() != 0.0F;
        }

        public static boolean isDiagonal() {
            float f = Math.abs(IMinecraftInstance.mc.player.yaw % 90.0F);
            return f > 10.0F && f < 80.0F || hasDiagonalInput();
        }

        public static float movementAngle() {
            return IMinecraftInstance.mc.player.yaw + (float) ScaffoldSupport.RotationUtils.inputAngle();
        }

        public static void jump() {
            IMinecraftInstance.mc.player.jump();
        }

        public static void jump(double speed) {
            ScaffoldSupport.MoveUtils.strafe(speed);
            jump();
        }

        public static void multiplyMotion(double d) {
            IMinecraftInstance.mc.player.velocityX *= d;
            IMinecraftInstance.mc.player.velocityZ *= d;
        }

        public static int potionLevel(StatusEffect potion) {
            StatusEffectInstance effect = IMinecraftInstance.mc.player.getEffectInstance(potion);
            return effect == null ? 0 : effect.getAmplifier() + 1;
        }

        public static int speedLevel() {
            return potionLevel(StatusEffect.SPEED);
        }

        /** Extra horizontal speed per Speed level; {@code speedTwoBoost} is the "Speed boost" slider (Speed II). */
        public static double speedBonus(double speedTwoBoost) {
            int n = speedLevel();
            switch (n) {
                case 0:
                    return 0.0;
                case 1:
                    return 0.05;
                case 2:
                    return speedTwoBoost / 10.0;
                default:
                    return 0.06 * n;
            }
        }

        public static double perSpeedLevel(double d) {
            return speedLevel() * d;
        }

        public static void syncCurrentPlayItem() {
            ((IAccessorPlayerControllerMP) IMinecraftInstance.mc.interactionManager).callSyncCurrentPlayItem();
        }

        public static void swing(boolean packetOnly, boolean resetEquip) {
            if (packetOnly) {
                IMinecraftInstance.mc.player.networkHandler.sendPacket(new ArmSwingC2SPacket());
            } else {
                IMinecraftInstance.mc.player.swingArm();
                if (resetEquip) {
                    IMinecraftInstance.mc.getItemInHandRenderer().onBlockUsed();
                }
            }
        }

        public static void place(HitResult hit, ItemStack itemStack) {
            float fx = (float) (hit.facePos.x - hit.getPos().getX());
            float fy = (float) (hit.facePos.y - hit.getPos().getY());
            float fz = (float) (hit.facePos.z - hit.getPos().getZ());
            IMinecraftInstance.mc.player.networkHandler.sendPacket(
                    new PlayerUseC2SPacket(hit.getPos(), hit.face.getId(), itemStack, fx, fy, fz));
            if (!mc.player.abilities.creativeMode) {
                itemStack.useOn(
                        IMinecraftInstance.mc.player, IMinecraftInstance.mc.world, hit.getPos(), hit.face, fx, fy, fz);
                if (itemStack.size <= 0) {
                    ClientPlatform.onPlayerDestroyItem(IMinecraftInstance.mc.player, itemStack);
                }
            }
        }

        private static HitResult rayTraceBlocks(double range, float yaw, float pitch) {
            LocalClientPlayerEntity player = mc.player;
            Vec3d eyes = new Vec3d(player.x, player.y + player.getEyeHeight(), player.z);
            return pool.party.feral.utility.RotationUtils.rayTraceBlocks(eyes, range, yaw, pitch, false);
        }

        public static HitResult rayTraceBlock(BlockPos pos, float yaw, float pitch) {
            HitResult hit = rayTraceBlocks(mc.interactionManager.getReach(), yaw, pitch);
            return hit != null && hit.type == Type.BLOCK && hit.getPos().equals(pos) ? hit : null;
        }
    }

    public static final class RotationUtils {
        public static float randomOffset() {
            return (float) (Math.random() - 0.5);
        }

        public static double inputAngle() {
            double d = Math.toDegrees(Math.atan2(Utils.strafeInput(), -Utils.forwardInput()));
            return (d + 360.0) % 360.0;
        }

        public static double inputAngleSigned() {
            double d = Math.toDegrees(Math.atan2(-Utils.strafeInput(), Utils.forwardInput()));
            return d == 0.0 ? 0.0 : d;
        }

        public static float[] searchBlockRotation(
                BlockPos pos, Direction facing, ScaffoldSupport.RotationUtils.Precision precision, float airYaw) {
            float bestYaw = 0.0F;
            float bestPitch = 0.0F;
            float base = IMinecraftInstance.mc.player.onGround ? ScaffoldSupport.PlayerUtils.movementAngle() : airYaw;
            float from = base + -170.0F;
            float to = base + 170.0F;
            float reach = IMinecraftInstance.mc.interactionManager.getReach();
            float best = 360.0F;
            for (float yaw = from; yaw <= to; yaw += precision.yawStep) {
                float y = (float) (yaw + (Math.random() - 0.5));
                for (float pitch = 90.0F; pitch > 30.0F; pitch -= pitchStep(pitch)) {
                    float p = MathHelper.clamp((float) (pitch + (Math.random() - 0.5)), -90.0F, 90.0F);
                    HitResult hit = PlayerUtils.rayTraceBlocks(reach, y, p);
                    float diff;
                    BlockPos hitPos;
                    if (hit != null
                            && hit.type == Type.BLOCK
                            && hit.face == facing
                            && (hitPos = hit.getPos()).equals(pos)
                            && awayFromEdge((float) (hit.facePos.y - hitPos.getY()))
                            && awayFromEdge((float) (hit.facePos.x - hitPos.getX()))
                            && awayFromEdge((float) (hit.facePos.z - hitPos.getZ()))
                            && (diff = Math.abs(base - y)) < best) {
                        best = diff;
                        bestYaw = y;
                        bestPitch = p;
                    }
                }
            }
            return best == 360.0F ? null : new float[] {bestYaw, bestPitch};
        }

        private static float pitchStep(float pitch) {
            return pitch > 75.0F ? 1.0F : pitch > 60.0F ? 2.0F : 5.0F;
        }

        private static boolean awayFromEdge(float f) {
            return f == 0.0F || f == 1.0F || f > 0.06 && f < 0.94;
        }

        public enum Precision {
            Low(40.0F),
            Medium(20.0F),
            High(5.0F),
            Very_high(1.5F);

            private final float yawStep;

            Precision(float yawStep) {
                this.yawStep = yawStep;
            }
        }
    }
}
