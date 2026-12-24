package pool.party.feral.utility;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.block.Block;
import net.minecraft.block.Blocks;
import net.minecraft.block.material.Material;
import net.minecraft.block.state.BlockState;
import net.minecraft.client.Minecraft;
import net.minecraft.entity.PrimedTntEntity;
import net.minecraft.network.packet.Packet;
import net.minecraft.network.packet.s2c.play.BlockUpdateS2CPacket;
import net.minecraft.network.packet.s2c.play.BlocksUpdateS2CPacket;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.BlockPos.Mutable;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.World;

/**
 * Predicts which blocks an explosion breaks, with vanilla 1.8's ray algorithm: 1352 rays from the centre, each with a
 * strength of power * (0.7..1.3) that loses 0.225 per 0.3-block step and (resistance + 0.3) * 0.3 per solid sample.
 * The random factor is covered by running every ray at the strongest roll and also keeping track of the weakest roll:
 * blocks the weakest roll reaches always break, the rest only on a good roll.
 *
 * <p>Bed Wars rules: glass stops rays outright (a ray that steps past a glass corner without sampling it still gets
 * through, as on Hypixel), end stone doesn't break from fireballs, beds never break, and only blocks placed during the
 * game break (tracked from block update packets).
 */
public final class ExplosionPredictor {
    private static final Minecraft mc = Minecraft.getInstance();
    private static final float STEP = 0.3F;
    private static final float STEP_DECAY = 0.22500001F;
    private static final float GLASS_RESISTANCE = 1.0E6F;
    private static final int CACHE_SIZE = 32;
    private final Set<Long> placedBlocks = ConcurrentHashMap.newKeySet();
    private final List<Result> cache = new ArrayList<>();
    // Rays revisit the same few hundred cells thousands of times. Allocate only when results are requested.
    private float[] costs;
    private byte[] tiers;
    private int[] reached;
    private World world;

    public enum Source {
        FIREBALL,
        TNT
    }

    public static final class Result {
        public final Vec3d center;
        public final List<BlockPos> sure;
        public final List<BlockPos> maybe;

        private final Source source;
        private final float power;
        private final boolean bedWars, placedOnly;

        private Result(Vec3d center, float power, Source source, boolean bedWars, boolean placedOnly) {
            this.center = center;
            this.power = power;
            this.source = source;
            this.bedWars = bedWars;
            this.placedOnly = placedOnly;
            this.sure = new ArrayList<>();
            this.maybe = new ArrayList<>();
        }
    }

    /** Clears the cache (the world may have changed since the last tick) and forgets everything on a world change. */
    public void tick() {
        this.cache.clear();
        if (this.world != mc.world) {
            this.world = mc.world;
            this.placedBlocks.clear();
        }
    }

    public void clear() {
        this.cache.clear();
        this.costs = null;
        this.tiers = null;
        this.reached = null;
        this.placedBlocks.clear();
        this.world = null;
    }

    /** Called from the network thread: remembers blocks that appear after the world has loaded. */
    public void onPacket(Packet<?> packet) {
        if (packet instanceof BlockUpdateS2CPacket) {
            BlockUpdateS2CPacket update = (BlockUpdateS2CPacket) packet;
            this.track(update.getPos(), update.getBlockState());
        } else if (packet instanceof BlocksUpdateS2CPacket) {
            for (BlocksUpdateS2CPacket.BlockUpdate update : ((BlocksUpdateS2CPacket) packet).getUpdates()) {
                this.track(update.getBlockPos(), update.getBlockState());
            }
        }
    }

    private void track(BlockPos pos, BlockState state) {
        if (pos == null || state == null) {
            return;
        }

        if (state.getBlock().getMaterial() == Material.AIR) {
            this.placedBlocks.remove(pos.toLong());
        } else {
            this.placedBlocks.add(pos.toLong());
        }
    }

    /** Vanilla moves before testing fuseTimer--. Bed Wars detonates about 30 ticks before the displayed fuse ends. */
    public static int ticksToBlast(PrimedTntEntity tnt, boolean bedWars) {
        return (tnt == null ? 80 : tnt.fuseTimer) + (bedWars ? -30 : 1);
    }

    public static Vec3d tntCenter(PrimedTntEntity tnt, Box box, boolean bedWars) {
        int fuse = ticksToBlast(tnt, bedWars);
        if (fuse <= 0) return null;
        box = simulateTnt(tnt, box, fuse, false);
        return new Vec3d(
                (box.minX + box.maxX) * .5,
                box.minY + (bedWars ? 0 : (tnt == null ? .98F : tnt.height) / 16F),
                (box.minZ + box.maxZ) * .5);
    }

    public static Box tntLanding(PrimedTntEntity tnt, int fuse) {
        return simulateTnt(tnt, tnt.getShape(), fuse, true);
    }

    private static Box simulateTnt(PrimedTntEntity tnt, Box box, int fuse, boolean stopOnLanding) {
        double motionX = tnt == null ? 0 : tnt.velocityX;
        double motionY = tnt == null ? .2F : tnt.velocityY;
        double motionZ = tnt == null ? 0 : tnt.velocityZ;
        for (int tick = 0; tick < Math.min(fuse, 81); tick++) {
            motionY -= 0.04F;
            Box sweep = box.expanded(motionX, motionY, motionZ);
            List<Box> collisions =
                    tnt == null ? mc.world.getBlockCollisions(sweep) : mc.world.getCollisions(tnt, sweep);
            double moveY = motionY;
            for (Box collision : collisions) moveY = collision.intersectY(box, moveY);
            if (moveY != 0) box = box.moved(0, moveY, 0);
            // Vertical collision is resolved before sideways drift can carry a corner off a ledge.
            boolean onGround = moveY != motionY && motionY < 0;
            if (stopOnLanding && onGround) return box;
            double moveX = motionX;
            for (Box collision : collisions) moveX = collision.intersectX(box, moveX);
            if (moveX != 0) box = box.moved(moveX, 0, 0);
            double moveZ = motionZ;
            for (Box collision : collisions) moveZ = collision.intersectZ(box, moveZ);
            if (moveZ != 0) box = box.moved(0, 0, moveZ);
            motionX = moveX != motionX ? 0 : motionX * 0.98F;
            motionY = moveY != motionY ? 0 : motionY * 0.98F;
            motionZ = moveZ != motionZ ? 0 : motionZ * 0.98F;
            if (onGround) {
                motionX *= 0.7F;
                motionZ *= 0.7F;
                if (motionX == 0 && motionZ == 0) break;
            }
        }
        return stopOnLanding ? null : box;
    }

    public Result predict(Vec3d center, float power, Source source, boolean bedWarsRules, boolean placedOnly) {
        // Bound the scratch grid even if a malformed profile bypasses the slider.
        if (!(power > 0)) return new Result(center, power, source, bedWarsRules, placedOnly);
        power = Math.min(power, 6F);
        for (int i = cache.size() - 1; i >= 0; i--) {
            Result result = cache.get(i);
            if (source == result.source
                    && power == result.power
                    && bedWarsRules == result.bedWars
                    && placedOnly == result.placedOnly
                    && center.x == result.center.x
                    && center.y == result.center.y
                    && center.z == result.center.z) return result;
        }
        Result result = compute(center, power, source, bedWarsRules, placedOnly);
        if (cache.size() == CACHE_SIZE) cache.remove(0);
        cache.add(result);
        return result;
    }

    private Result compute(Vec3d center, float power, Source source, boolean bedWarsRules, boolean placedOnly) {
        // Even a maximum-strength ray through air loses STEP_DECAY each step.
        int radius = (int) Math.ceil(power * 1.3 * STEP / STEP_DECAY) + 1;
        int side = 2 * radius + 1, cells = side * side * side;
        int x0 = MathHelper.floor(center.x) - radius;
        int y0 = MathHelper.floor(center.y) - radius;
        int z0 = MathHelper.floor(center.z) - radius;
        if (costs == null || costs.length < cells) {
            costs = new float[cells];
            tiers = new byte[cells];
            reached = new int[cells];
        } else {
            Arrays.fill(tiers, 0, cells, (byte) 0);
        }
        int count = 0;
        Mutable pos = new Mutable();
        float spread = power * 0.6F;

        for (int i = 0; i < 16; i++) {
            for (int j = 0; j < 16; j++) {
                for (int k = 0; k < 16; k++) {
                    if (i != 0 && i != 15 && j != 0 && j != 15 && k != 0 && k != 15) {
                        continue;
                    }

                    double dirX = i / 15.0F * 2.0F - 1.0F;
                    double dirY = j / 15.0F * 2.0F - 1.0F;
                    double dirZ = k / 15.0F * 2.0F - 1.0F;
                    double length = Math.sqrt(dirX * dirX + dirY * dirY + dirZ * dirZ);
                    dirX /= length;
                    dirY /= length;
                    dirZ /= length;
                    float strength = power * 1.3F;
                    double x = center.x;
                    double y = center.y;
                    double z = center.z;

                    for (; strength > 0.0F; strength -= STEP_DECAY) {
                        int bx = MathHelper.floor(x), by = MathHelper.floor(y), bz = MathHelper.floor(z);
                        int cell = ((bx - x0) * side + by - y0) * side + bz - z0;
                        // 0 unseen, -1 air/protected, 1 breakable, 2 maybe, 3 sure.
                        if (tiers[cell] == 0) {
                            pos.set(bx, by, bz);
                            Block block = mc.world.getBlockState(pos).getBlock();
                            tiers[cell] = -1;
                            costs[cell] = 0;
                            if (block.getMaterial() != Material.AIR) {
                                float resistance = bedWarsRules && isGlass(block)
                                        ? GLASS_RESISTANCE
                                        : block.getBlastResistance(null);
                                costs[cell] = (resistance + 0.3F) * 0.3F;
                                if (canBreak(pos, block, source, bedWarsRules, placedOnly)) tiers[cell] = 1;
                            }
                        }
                        strength -= costs[cell];
                        if (strength > 0 && tiers[cell] > 0) {
                            if (tiers[cell] == 1) reached[count++] = cell;
                            if (strength > spread) tiers[cell] = 3;
                            else if (tiers[cell] == 1) tiers[cell] = 2;
                        }

                        x += dirX * STEP;
                        y += dirY * STEP;
                        z += dirZ * STEP;
                    }
                }
            }
        }

        Result result = new Result(center, power, source, bedWarsRules, placedOnly);
        for (int i = 0; i < count; i++) {
            int cell = reached[i];
            (tiers[cell] == 3 ? result.sure : result.maybe)
                    .add(new BlockPos(x0 + cell / (side * side), y0 + cell / side % side, z0 + cell % side));
        }
        return result;
    }

    private boolean canBreak(BlockPos pos, Block block, Source source, boolean bedWarsRules, boolean placedOnly) {
        if (!bedWarsRules) {
            return true;
        }

        if (block == Blocks.BED || isGlass(block) || source == Source.FIREBALL && block == Blocks.END_STONE) {
            return false;
        }

        return !placedOnly || this.placedBlocks.contains(pos.toLong());
    }

    private static boolean isGlass(Block block) {
        return block == Blocks.GLASS
                || block == Blocks.STAINED_GLASS
                || block == Blocks.GLASS_PANE
                || block == Blocks.STAINED_GLASS_PANE;
    }
}
