package pool.party.feral.utility;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.PriorityQueue;
import net.minecraft.block.Block;
import net.minecraft.block.state.BlockState;
import net.minecraft.client.Minecraft;
import net.minecraft.entity.living.player.PlayerInventory;
import net.minecraft.item.ItemStack;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.BlockPos.Mutable;
import net.minecraft.util.math.Direction;
import pool.party.feral.module.ModuleManager;
import pool.party.feral.module.impl.player.BedAura;
import pool.party.feral.module.impl.player.FastMine;

/**
 * Estimates mining times with the current hotbar, effects and BedAura / Fast Mine settings (BedAura wins when both are
 * on, like it does while mining). Assumes you stand on the ground. Make a new one per estimate: results are cached.
 */
public class BreakTimeEstimator {
    private static final Minecraft mc = Minecraft.getInstance();
    private static final int VANILLA_BREAK_DELAY_TICKS = 5;
    /** Same depth as BedESP's defense layers. */
    private static final int MAX_LAYERS = 5;

    private final BedAura bedAura =
            ModuleManager.bedAura != null && ModuleManager.bedAura.isEnabled() ? ModuleManager.bedAura : null;
    private final FastMine fastMine = ModuleManager.fastMine;
    private final Map<BlockState, double[]> costs = new HashMap<>();

    /** Ticks to mine one block of this type, infinite when it can't be broken. */
    public double getBlockTicks(BlockState state) {
        return this.getCost(state)[0];
    }

    /** Ticks of the fastest way from outside the defense to either bed half, including breaking the bed. */
    public double getBedTicks(BlockPos foot, BlockPos head) {
        int reach = MAX_LAYERS + 1;
        int minX = Math.min(foot.getX(), head.getX()) - reach;
        int minZ = Math.min(foot.getZ(), head.getZ()) - reach;
        int sizeX = Math.abs(foot.getX() - head.getX()) + 1 + reach * 2;
        int sizeZ = Math.abs(foot.getZ() - head.getZ()) + 1 + reach * 2;
        int sizeY = reach + 1;
        double[] best = new double[sizeX * sizeY * sizeZ];
        Arrays.fill(best, Double.POSITIVE_INFINITY);
        // Dijkstra from the bed outwards; entries are {ticks, cell index}.
        PriorityQueue<double[]> queue = new PriorityQueue<>((a, b) -> Double.compare(a[0], b[0]));
        for (BlockPos part : new BlockPos[] {foot, head}) {
            int index = (part.getX() - minX) + sizeX * (part.getZ() - minZ);
            best[index] = this.getBlockTicks(mc.world.getBlockState(part));
            queue.add(new double[] {best[index], index});
        }

        Mutable pos = new Mutable();
        while (!queue.isEmpty()) {
            double[] current = queue.poll();
            int index = (int) current[1];
            if (current[0] > best[index]) {
                continue;
            }

            int x = index % sizeX;
            int z = index / sizeX % sizeZ;
            int y = index / (sizeX * sizeZ);
            if (Math.min(distance(foot, minX + x, y, minZ + z), distance(head, minX + x, y, minZ + z)) > MAX_LAYERS) {
                return current[0];
            }

            for (Direction side : Direction.values()) {
                int nx = x + side.getOffsetX();
                int ny = y + side.getOffsetY();
                int nz = z + side.getOffsetZ();
                if (nx < 0 || ny < 0 || nz < 0 || nx >= sizeX || ny >= sizeY || nz >= sizeZ) {
                    continue;
                }

                BlockState state = mc.world.getBlockState(pos.set(minX + nx, foot.getY() + ny, minZ + nz));
                double ticks = current[0];
                if (state.getBlock().canRayTrace(state, false)) {
                    double[] cost = this.getCost(state);
                    ticks += cost[0] + cost[1];
                }

                int next = nx + sizeX * (nz + sizeZ * ny);
                if (ticks < best[next]) {
                    best[next] = ticks;
                    queue.add(new double[] {ticks, next});
                }
            }
        }

        return Double.POSITIVE_INFINITY;
    }

    private static int distance(BlockPos bedPart, int x, int yOffset, int z) {
        return Math.abs(bedPart.getX() - x) + yOffset + Math.abs(bedPart.getZ() - z);
    }

    /** {ticks to mine the block, pause before the next block can be started}. */
    private double[] getCost(BlockState state) {
        return this.costs.computeIfAbsent(state, this::computeCost);
    }

    private double[] computeCost(BlockState state) {
        Block block = state.getBlock();
        PlayerInventory inventory = mc.player.inventory;
        ItemStack tool = inventory.getItem(inventory.selectedSlot);
        float rate = BlockUtils.getBlockHardness(block, tool, false, true);
        // Without BedAura you (or Auto Tool) pick the tool, so the best one in the hotbar counts.
        if (this.bedAura == null || this.bedAura.swapsToTools()) {
            for (int slot = 0; slot < PlayerInventory.getHotbarSize(); slot++) {
                ItemStack stack = inventory.getItem(slot);
                float slotRate = BlockUtils.getBlockHardness(block, stack, false, true);
                if (slotRate > rate) {
                    rate = slotRate;
                    tool = stack;
                }
            }
        }

        if (rate <= 0.0F) {
            return new double[] {Double.POSITIVE_INFINITY, 0.0};
        }

        // Instantly broken blocks take one click and don't start the break delay.
        if (rate >= 1.0F) {
            return new double[] {1.0, 0.0};
        }

        float multiplier = 1.0F;
        int delay = VANILLA_BREAK_DELAY_TICKS;
        if (this.bedAura != null) {
            multiplier = this.bedAura.getBreakSpeedMultiplier();
            delay = this.bedAura.getBreakDelayTicks();
        } else if (this.fastMine != null) {
            multiplier = this.fastMine.getBreakSpeedMultiplier(state, tool);
            delay = this.fastMine.getBreakDelayTicks(state);
        }

        // One tick to start the block, then progress is added every tick until it reaches 1.
        return new double[] {1.0 + Math.ceil(1.0 / (rate * multiplier) - 1.0E-4), delay};
    }
}
