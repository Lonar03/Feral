package pool.party.feral.module.impl.player;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.MathHelper;
import pool.party.feral.utility.SimulatedPlayer;

/** Finds the blocks that can support the predicted crossing of a raised landing plane. */
final class TellyPlacement {
    private static final double EPSILON = 1.0E-6;

    private TellyPlacement() {}

    static Landing predict(SimulatedPlayer sim, int feetY, int maxTicks) {
        return predict(sim, feetY, maxTicks, false);
    }

    static Landing predict(SimulatedPlayer sim, int feetY, int maxTicks, boolean clearPath) {
        Box before = sim.getEntityBoundingBox();
        for (int tick = 1; tick <= maxTicks; tick++) {
            sim.tick();
            if (clearPath && sim.isCollidedHorizontally) {
                return null;
            }
            Box after = sim.getEntityBoundingBox();
            if (before.minY >= feetY && after.minY <= feetY + EPSILON && (after.minY < before.minY || sim.onGround)) {
                return new Landing(
                        landingCells(before, after, feetY - 1),
                        after,
                        tick,
                        sim.onGround && after.minY >= feetY - EPSILON);
            }
            if (sim.onGround || (after.minY < feetY && sim.motionY <= 0.0)) {
                return null;
            }
            before = after;
        }
        return null;
    }

    static List<BlockPos> landingCells(Box before, Box after, int y) {
        // Vertical collision uses the footprint before horizontal movement.
        double minX = before.minX + EPSILON;
        double minZ = before.minZ + EPSILON;
        double maxX = before.maxX - EPSILON;
        double maxZ = before.maxZ - EPSILON;
        List<BlockPos> cells = new ArrayList<>(4);
        for (int x = MathHelper.floor(minX); x <= MathHelper.floor(maxX); x++) {
            for (int z = MathHelper.floor(minZ); z <= MathHelper.floor(maxZ); z++) {
                cells.add(new BlockPos(x, y, z));
            }
        }
        double centerX = (after.minX + after.maxX) * 0.5;
        double centerZ = (after.minZ + after.maxZ) * 0.5;
        cells.sort(Comparator.<BlockPos>comparingInt(pos -> overlaps(after, pos) ? 0 : 1)
                .thenComparingDouble(pos -> Math.hypot(pos.getX() + 0.5 - centerX, pos.getZ() + 0.5 - centerZ)));
        return cells;
    }

    private static boolean overlaps(Box box, BlockPos pos) {
        return box.minX < pos.getX() + 1.0 - EPSILON
                && box.maxX > pos.getX() + EPSILON
                && box.minZ < pos.getZ() + 1.0 - EPSILON
                && box.maxZ > pos.getZ() + EPSILON;
    }

    static final class Landing {
        final List<BlockPos> cells;
        final int ticks;
        final boolean supported;
        private final Box footprint;

        Landing(List<BlockPos> cells, Box footprint, int ticks, boolean supported) {
            this.cells = cells;
            this.footprint = footprint;
            this.ticks = ticks;
            this.supported = supported;
        }

        boolean landsOver(BlockPos pos) {
            return this.supported && this.cells.contains(pos);
        }

        boolean catches(BlockPos pos) {
            return this.landsOver(pos) && this.canCatch(pos);
        }

        boolean canCatch(BlockPos pos) {
            // Give the flat bridge time to reach the landing. On the final tick, an
            // edge contact still counts when the collision actually grounds the player.
            return this.ticks == 1 || this.overlapsAfter(pos);
        }

        boolean overlapsAfter(BlockPos pos) {
            return overlaps(this.footprint, pos);
        }

        int stepsFrom(BlockPos pos) {
            int steps = Integer.MAX_VALUE;
            for (BlockPos cell : this.cells) {
                steps = Math.min(steps, Math.abs(cell.getX() - pos.getX()) + Math.abs(cell.getZ() - pos.getZ()));
            }
            return steps;
        }
    }
}
