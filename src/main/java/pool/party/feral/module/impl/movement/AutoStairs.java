package pool.party.feral.module.impl.movement;

import net.minecraft.block.StairsBlock;
import net.minecraft.block.state.BlockState;
import net.minecraft.client.entity.living.player.Input;
import net.minecraft.client.entity.living.player.LocalClientPlayerEntity;
import net.minecraft.entity.living.effect.StatusEffect;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.MathHelper;
import pool.party.feral.event.PrePlayerInputEvent;
import pool.party.feral.helper.RotationHelper;
import pool.party.feral.module.Module;
import pool.party.feral.platform.ornithe.ForgeEvents.SubscribeEvent;
import pool.party.feral.platform.ornithe.ForgeEvents.TickEvent;
import pool.party.feral.utility.SimulatedPlayer;

/** Native adaptation of AutoStairs from Meowtils 2.0.1. */
public final class AutoStairs extends Module {
    private static final double EPSILON = 1.0E-5, TREAD_HEIGHT = .5;
    private LocalClientPlayerEntity sampledPlayer;
    private double lastX, lastY, lastZ;
    private Direction uphill;

    public AutoStairs() {
        super("Auto Stairs", category.movement);
    }

    @Override
    public void onEnable() {
        this.sample(mc.player);
    }

    @Override
    public void onDisable() {
        this.sampledPlayer = null;
        this.uphill = null;
    }

    @SubscribeEvent
    public void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;
        LocalClientPlayerEntity player = mc.world == null ? null : mc.player;
        this.uphill = this.canBoost(player) ? this.findUphill(player) : null;
        this.sample(player);
    }

    @SubscribeEvent
    public void onInput(PrePlayerInputEvent event) {
        Direction direction = this.uphill;
        this.uphill = null;
        LocalClientPlayerEntity player = mc.player;
        float forward = event.getForward(), strafe = event.getStrafe();
        if (direction == null
                || !this.canBoost(player)
                || event.isJump()
                || event.isSneak()
                || forward == 0 && strafe == 0
                || RotationHelper.get().fixMovement()) return;
        double yaw = RotationHelper.getDirection(player.yaw, forward, strafe);
        if (along(direction, -Math.sin(yaw), Math.cos(yaw)) > .5 && boostsStep(direction, forward, strafe))
            event.setJump(true);
    }

    private static boolean boostsStep(Direction direction, float forward, float strafe) {
        Input input = new Input();
        input.movementForward = forward;
        input.movementSideways = strafe;
        input.jumping = true;
        SimulatedPlayer boost = SimulatedPlayer.fromClientPlayer(input);
        double nextTread = boost.box.minY + TREAD_HEIGHT;
        boost.tick();
        // A step hits the next tread immediately; an unchecked jump rises only .42 on tick one.
        if (Math.abs(boost.box.minY - nextTread) > EPSILON) return false;
        boost.movementInput.jumping = false;
        boost.tick();
        if (!boost.onGround || boost.box.minY < nextTread - EPSILON) return false;

        input.jumping = false;
        SimulatedPlayer sprint = SimulatedPlayer.fromClientPlayer(input);
        sprint.tick();
        sprint.tick();
        return boost.box.minY >= sprint.box.minY - EPSILON
                && along(direction, boost.box.minX - sprint.box.minX, boost.box.minZ - sprint.box.minZ) > EPSILON;
    }

    private Direction findUphill(LocalClientPlayerEntity player) {
        double halfSteps = player.y * 2;
        if (player.y < this.lastY - EPSILON || Math.abs(halfSteps - Math.rint(halfSteps)) > EPSILON) return null;
        int y = MathHelper.floor(player.y - EPSILON);
        double dx = player.x - this.lastX, dz = player.z - this.lastZ;
        // The hitbox can reach a tread before the player's center does.
        Box feet = player.getShape();
        for (int x = MathHelper.floor(feet.minX + EPSILON); x <= MathHelper.floor(feet.maxX - EPSILON); x++) {
            for (int z = MathHelper.floor(feet.minZ + EPSILON); z <= MathHelper.floor(feet.maxZ - EPSILON); z++) {
                BlockPos pos = new BlockPos(x, y, z);
                BlockState state = mc.world.getBlockState(pos);
                if (!isBottomStair(state)) continue;
                Direction facing = state.get(StairsBlock.FACING);
                if (along(facing, dx, dz) <= EPSILON) continue;
                if (isBottomStair(mc.world.getBlockState(pos.offset(facing).up()))) return facing;
            }
        }
        return null;
    }

    private void sample(LocalClientPlayerEntity player) {
        this.sampledPlayer = player;
        if (player == null) return;
        this.lastX = player.x;
        this.lastY = player.y;
        this.lastZ = player.z;
    }

    private static boolean isBottomStair(BlockState state) {
        return state.getBlock() instanceof StairsBlock && state.get(StairsBlock.HALF) != StairsBlock.Half.TOP;
    }

    private boolean canBoost(LocalClientPlayerEntity player) {
        return mc.world != null
                && player != null
                && player == this.sampledPlayer
                && player.onGround
                && player.isSprinting()
                && !player.abilities.flying
                && !player.hasStatusEffect(StatusEffect.JUMP_BOOST);
    }

    private static double along(Direction direction, double x, double z) {
        return direction.getOffsetX() * x + direction.getOffsetZ() * z;
    }
}
