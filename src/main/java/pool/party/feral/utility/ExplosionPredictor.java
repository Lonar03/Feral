package pool.party.feral.utility;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.block.Block;
import net.minecraft.block.Blocks;
import net.minecraft.block.material.Material;
import net.minecraft.block.state.BlockState;
import net.minecraft.client.Minecraft;
import net.minecraft.network.packet.Packet;
import net.minecraft.network.packet.s2c.play.BlockUpdateS2CPacket;
import net.minecraft.network.packet.s2c.play.BlocksUpdateS2CPacket;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.BlockPos.Mutable;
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
    /** Vanilla explodes TNT 1/16 of its height above its feet; Hypixel's explosion packets show it at its feet. */
    public static final float TNT_HEIGHT_OFFSET = 0.0F;

    private static final Minecraft mc = Minecraft.getInstance();
    private static final float STEP = 0.3F;
    private static final float STEP_DECAY = 0.22500001F;
    private static final float GLASS_RESISTANCE = 1.0E6F;
    private static final int CACHE_SIZE = 32;
    private final Set<Long> placedBlocks = ConcurrentHashMap.newKeySet();
    private final Map<String, Result> cache = new LinkedHashMap<String, Result>(16, 0.75F, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Result> eldest) {
            return this.size() > CACHE_SIZE;
        }
    };
    private World world;

    public enum Source {
        FIREBALL,
        TNT
    }

    public static final class Result {
        public final Vec3d center;
        public final List<BlockPos> sure;
        public final List<BlockPos> maybe;

        private Result(Vec3d center, List<BlockPos> sure, List<BlockPos> maybe) {
            this.center = center;
            this.sure = sure;
            this.maybe = maybe;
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

    /** Whether a block update put a block here after the world loaded. */
    public boolean isPlaced(BlockPos pos) {
        return this.placedBlocks.contains(pos.toLong());
    }

    public Result predict(Vec3d center, float power, Source source, boolean bedWarsRules, boolean placedOnly) {
        String key = source.ordinal() + ":" + power + ":" + bedWarsRules + ":" + placedOnly + ":"
                + Math.round(center.x * 32.0) + ":" + Math.round(center.y * 32.0) + ":" + Math.round(center.z * 32.0);
        Result cached = this.cache.get(key);
        if (cached == null) {
            cached = this.compute(center, power, source, bedWarsRules, placedOnly);
            this.cache.put(key, cached);
        }

        return cached;
    }

    private Result compute(Vec3d center, float power, Source source, boolean bedWarsRules, boolean placedOnly) {
        // 2 = breaks on any roll, 1 = only on a good roll.
        Map<Long, Integer> reached = new LinkedHashMap<>();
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
                        pos.set(MathHelper.floor(x), MathHelper.floor(y), MathHelper.floor(z));
                        BlockState state = mc.world.getBlockState(pos);
                        Block block = state.getBlock();
                        if (block.getMaterial() != Material.AIR) {
                            float resistance =
                                    bedWarsRules && isGlass(block) ? GLASS_RESISTANCE : block.getBlastResistance(null);
                            strength -= (resistance + 0.3F) * 0.3F;
                            if (strength > 0.0F && this.canBreak(pos, block, source, bedWarsRules, placedOnly)) {
                                long packed = pos.toLong();
                                int tier = strength - spread > 0.0F ? 2 : 1;
                                Integer previous = reached.get(packed);
                                if (previous == null || previous < tier) {
                                    reached.put(packed, tier);
                                }
                            }
                        }

                        x += dirX * STEP;
                        y += dirY * STEP;
                        z += dirZ * STEP;
                    }
                }
            }
        }

        List<BlockPos> sure = new ArrayList<>();
        List<BlockPos> maybe = new ArrayList<>();
        for (Map.Entry<Long, Integer> entry : reached.entrySet()) {
            (entry.getValue() == 2 ? sure : maybe).add(BlockPos.fromLong(entry.getKey()));
        }

        return new Result(center, sure, maybe);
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
