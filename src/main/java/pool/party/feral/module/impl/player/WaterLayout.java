package pool.party.feral.module.impl.player;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Deque;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;

/** A recorded way to water a bed: everything that was placed, poured and broken, in order. */
final class WaterLayout {
    private static final List<String> KINDS = Arrays.asList("place", "break", "water");

    /** x = lateral, y = up, z = along the bed (0 = foot, 1 = head). */
    static final class Cell {
        /** {@link WaterBuilder#PLACE}, BREAK or WATER. */
        final int kind;

        final int x, y, z;
        /** Before the water: water ends up on top of it. After: there was water above it when you did this. */
        final boolean wet;

        Cell(int kind, int x, int y, int z, boolean wet) {
            this.kind = kind;
            this.x = x;
            this.y = y;
            this.z = z;
            this.wet = wet;
        }

        BlockPos pos() {
            return new BlockPos(this.x, this.y, this.z);
        }
    }

    final String name;
    final List<Cell> cells;
    private final int water, end;

    /** @throws IllegalArgumentException when it can't be built, with the reason for the player */
    WaterLayout(String name, List<Cell> cells) {
        this.name = name;
        this.cells = Collections.unmodifiableList(new ArrayList<>(cells));
        int first = -1;
        for (int i = 0; i < cells.size() && first < 0; i++) if (cells.get(i).kind == WaterBuilder.WATER) first = i;
        if (first < 0) throw new IllegalArgumentException("Place the water before saving.");
        if (first == 0) throw new IllegalArgumentException("Place blocks before the water.");
        int last = cells.size();
        while (cells.get(last - 1).kind == WaterBuilder.BREAK) last--;
        this.water = first;
        this.end = last;

        Set<BlockPos> blocks = new LinkedHashSet<>();
        Set<BlockPos> scaffold = new LinkedHashSet<>();
        for (Cell cell : this.before()) (cell.kind == WaterBuilder.BREAK ? scaffold : blocks).add(cell.pos());
        if (!connected(blocks)) throw new IllegalArgumentException("Not all blocks are connected.");
        blocks.removeAll(scaffold);
        boolean held = false;
        for (Direction side : Direction.values())
            held |= blocks.contains(this.water().pos().offset(side));
        if (!held) throw new IllegalArgumentException("The water has to be against one of your blocks.");
    }

    Cell water() {
        return this.cells.get(this.water);
    }

    /** The blocks, and BREAK for the ones that only had to be there to place the others against. */
    List<Cell> before() {
        return this.cells.subList(0, this.water);
    }

    /** What you did between the water and breaking things at the end. */
    List<Cell> after() {
        return this.cells.subList(this.water + 1, this.end);
    }

    List<Cell> removed() {
        return this.cells.subList(this.end, this.cells.size());
    }

    int lowest() {
        return this.cells.stream().mapToInt(cell -> cell.y).min().getAsInt();
    }

    int highest() {
        return this.cells.stream().mapToInt(cell -> cell.y).max().getAsInt();
    }

    /** Flat parts from low to high that can each be placed against the ones before. Leaves out what isn't connected. */
    static List<Set<BlockPos>> buildOrder(Collection<BlockPos> blocks) {
        List<Set<BlockPos>> parts = new ArrayList<>();
        Set<BlockPos> left = new LinkedHashSet<>(blocks);
        int bottom = blocks.stream().mapToInt(BlockPos::getY).min().orElse(0);
        Set<BlockPos> biggest = Collections.emptySet();
        for (BlockPos pos : blocks) {
            if (pos.getY() != bottom || biggest.contains(pos)) continue;
            Set<BlockPos> part = flat(Collections.singleton(pos), left);
            if (part.size() > biggest.size()) biggest = part;
        }
        Set<BlockPos> built = new LinkedHashSet<>();
        for (Set<BlockPos> part = biggest; !part.isEmpty(); ) {
            parts.add(part);
            built.addAll(part);
            left.removeAll(part);
            Set<BlockPos> next = new LinkedHashSet<>();
            int lowest = Integer.MAX_VALUE;
            for (BlockPos pos : left) {
                if (pos.getY() > lowest) continue;
                for (Direction side : Direction.values()) {
                    if (!built.contains(pos.offset(side))) continue;
                    if (pos.getY() < lowest) next.clear();
                    lowest = pos.getY();
                    next.add(pos);
                    break;
                }
            }
            part = flat(next, left);
        }
        return parts;
    }

    static boolean connected(Set<BlockPos> blocks) {
        int count = 0;
        for (Set<BlockPos> part : buildOrder(blocks)) count += part.size();
        return count == blocks.size();
    }

    private static Set<BlockPos> flat(Set<BlockPos> start, Set<BlockPos> blocks) {
        Set<BlockPos> found = new LinkedHashSet<>(start);
        Deque<BlockPos> queue = new ArrayDeque<>(start);
        while (!queue.isEmpty()) {
            BlockPos pos = queue.remove();
            for (Direction side : Direction.values()) {
                BlockPos next = pos.offset(side);
                if (next.getY() == pos.getY() && blocks.contains(next) && found.add(next)) queue.add(next);
            }
        }
        return found;
    }

    /** {"name": "My water", "steps": [["place", x, y, z, wet], ["water", x, y, z], ["break", x, y, z, wet]]} */
    JsonObject toJson() {
        JsonObject object = new JsonObject();
        object.addProperty("name", this.name);
        JsonArray steps = new JsonArray();
        for (Cell cell : this.cells) {
            JsonArray row = new JsonArray();
            row.add(new JsonPrimitive(KINDS.get(cell.kind)));
            row.add(new JsonPrimitive(cell.x));
            row.add(new JsonPrimitive(cell.y));
            row.add(new JsonPrimitive(cell.z));
            if (cell.wet) row.add(new JsonPrimitive(true));
            steps.add(row);
        }
        object.add("steps", steps);
        return object;
    }

    static WaterLayout fromJson(JsonElement element) {
        JsonObject object = element.getAsJsonObject();
        List<Cell> cells = new ArrayList<>();
        for (JsonElement entry : object.getAsJsonArray("steps")) {
            JsonArray row = entry.getAsJsonArray();
            int kind = KINDS.indexOf(row.get(0).getAsString());
            if (kind < 0) throw new IllegalArgumentException("Unknown step " + row);
            cells.add(new Cell(
                    kind,
                    row.get(1).getAsInt(),
                    row.get(2).getAsInt(),
                    row.get(3).getAsInt(),
                    row.size() > 4 && row.get(4).getAsBoolean()));
        }
        return new WaterLayout(object.get("name").getAsString(), cells);
    }
}
