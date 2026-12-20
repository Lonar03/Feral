package pool.party.feral.utility;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.block.Blocks;
import net.minecraft.client.Minecraft;
import net.minecraft.entity.Entity;
import net.minecraft.entity.ItemEntity;
import net.minecraft.entity.living.ArmorStandEntity;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;

/**
 * Counts the diamonds lying on the Bed Wars diamond generators and remembers them while they are out of entity range.
 *
 * <p>The server's item range isn't known, so it is learned from how far away items are seen. Diamonds that vanish with
 * a pickup packet were taken; ones that vanish without it near the edge of that range are only out of sight.
 */
public final class DiamondGenTracker {
    private static final double MIN_ITEM_RANGE = 24.0;
    private static final double MAX_OWN_DISTANCE = 90.0;
    /** A second generator counts as ours when it's at most this much further from the base than the closest one. */
    private static final double SECOND_GEN_RATIO = 1.35;

    private static final int JUMP_TICKS = 40;
    private static final int VANISH_TICKS = 10;
    private static final long PICKUP_MEMORY_MS = 3000L;
    private static final long TAKEN_SHOWN_MS = 5000L;
    private static final long RETURN_SHOWN_MS = 12000L;

    private final Minecraft mc = Minecraft.getInstance();
    private final List<Gen> gens = new ArrayList<>();
    /** Filled on the network thread: item entity id -> its pickup packet. */
    private final Map<Integer, Pickup> pickups = new ConcurrentHashMap<>();

    private Set<Integer> knownItems = new HashSet<>();
    private double itemRange = MIN_ITEM_RANGE;
    private double lastX;
    private double lastZ;
    private int ticksSinceJump;
    private List<String> lines = Collections.emptyList();
    private final List<Theft> thefts = new ArrayList<>();

    public void reset() {
        this.gens.clear();
        this.pickups.clear();
        this.knownItems.clear();
        this.itemRange = MIN_ITEM_RANGE;
        this.ticksSinceJump = 0;
        this.lines = Collections.emptyList();
        this.thefts.clear();
    }

    /** Safe to call from the network thread. */
    public void onPickup(int entityId, int collectorId) {
        this.pickups.put(entityId, new Pickup(collectorId, System.currentTimeMillis()));
    }

    /** Expire records even when generator tracking is not currently running. */
    public void expirePickups() {
        long now = System.currentTimeMillis();
        this.pickups.values().removeIf(pickup -> now - pickup.time > PICKUP_MEMORY_MS);
    }

    /** One HUD line per own generator; empty until one has been seen. */
    public List<String> getLines() {
        return this.lines;
    }

    /** Pickups from the own generators during the last tick, by anyone (also yourself and teammates). */
    public List<Theft> getThefts() {
        return this.thefts;
    }

    /** @param base own bed or spawn, null when unknown */
    public void tick(Vec3d base, boolean eightTeams, int elapsed) {
        long now = System.currentTimeMillis();
        this.expirePickups();

        double moved = Math.max(Math.abs(mc.player.x - this.lastX), Math.abs(mc.player.z - this.lastZ));
        this.lastX = mc.player.x;
        this.lastZ = mc.player.z;
        this.ticksSinceJump = moved > 8.0 ? 0 : this.ticksSinceJump + 1;

        List<ItemEntity> diamonds = new ArrayList<>();
        Set<Integer> items = new HashSet<>();
        for (Entity entity : mc.world.entities) {
            if (entity instanceof ItemEntity) {
                this.learnItemRange(entity);
                items.add(entity.getNetworkId());
                ItemStack stack = ((ItemEntity) entity).getItem();
                if (stack != null && stack.getItem() == Items.DIAMOND) {
                    diamonds.add((ItemEntity) entity);
                    this.addGen(this.diamondBlockBelow(entity, 3));
                }
            } else if (entity instanceof ArmorStandEntity) {
                this.findGenBelowHologram((ArmorStandEntity) entity);
            }
        }
        this.knownItems = items;

        this.thefts.clear();
        for (Gen gen : this.gens) {
            this.updateGen(gen, diamonds, elapsed, eightTeams ? 4 : 8, now);
        }
        List<Gen> own = this.ownGens(base, eightTeams);
        this.thefts.removeIf(theft -> !own.contains(theft.gen));
        this.lines = this.buildLines(own, base, elapsed, now);
    }

    // ---- finding generators -----------------------------------------------

    private void findGenBelowHologram(ArmorStandEntity stand) {
        ItemStack head = stand.getEquipment(4);
        boolean named = stand.hasCustomName()
                && Utils.stripString(stand.getCustomName()).trim().equalsIgnoreCase("Diamond");
        if (!named && (head == null || head.getItem() != Item.byBlock(Blocks.DIAMOND_BLOCK))) {
            return;
        }
        BlockPos block = this.diamondBlockBelow(stand, 8);
        if (block == null && named) {
            // No diamond block on this map: take the ground under the hologram.
            BlockPos pos = new BlockPos(stand);
            for (int i = 0; i < 8 && block == null; i++, pos = pos.down()) {
                if (!mc.world.isAir(pos)) block = pos;
            }
        }
        this.addGen(block);
    }

    private BlockPos diamondBlockBelow(Entity entity, int depth) {
        BlockPos origin = new BlockPos(entity);
        for (int radius = 0; radius <= 2; radius++) {
            for (int x = -radius; x <= radius; x++) {
                for (int z = -radius; z <= radius; z++) {
                    if (Math.max(Math.abs(x), Math.abs(z)) != radius) continue;
                    for (int y = 0; y <= depth; y++) {
                        BlockPos pos = origin.add(x, -y, z);
                        if (mc.world.getBlockState(pos).getBlock() == Blocks.DIAMOND_BLOCK) return pos;
                    }
                }
            }
        }
        return null;
    }

    private void addGen(BlockPos pos) {
        if (pos == null) return;
        for (Gen gen : this.gens) {
            if (gen.chebyshev(pos.getX() + 0.5, pos.getZ() + 0.5) <= 6.0) return;
        }
        this.gens.add(new Gen(pos));
    }

    private List<Gen> ownGens(Vec3d base, boolean eightTeams) {
        List<Gen> own = new ArrayList<>(this.gens);
        own.removeIf(gen -> base == null || gen.distance(base) > MAX_OWN_DISTANCE);
        own.sort(Comparator.comparingDouble(gen -> gen.distance(base)));
        int count = !eightTeams
                        && own.size() > 1
                        && own.get(1).distance(base) <= own.get(0).distance(base) * SECOND_GEN_RATIO
                ? 2
                : 1;
        return own.subList(0, Math.min(count, own.size()));
    }

    // ---- counting ---------------------------------------------------------

    private void learnItemRange(Entity item) {
        // Right after a teleport the items around the old position are still there for a moment.
        if (this.ticksSinceJump < JUMP_TICKS) return;
        double distance = Math.max(Math.abs(item.x - mc.player.x), Math.abs(item.z - mc.player.z));
        // The server may only recheck when you enter another chunk, so known items can stay visible up to 16 blocks
        // past the range. A new one is always inside it.
        double margin = this.knownItems.contains(item.getNetworkId()) ? 16.0 : 0.0;
        this.itemRange = Math.max(this.itemRange, distance - margin);
    }

    private void updateGen(Gen gen, List<ItemEntity> diamonds, int elapsed, int cap, long now) {
        Set<Integer> ids = new HashSet<>();
        int seen = 0;
        for (ItemEntity diamond : diamonds) {
            double height = diamond.y - gen.pos.getY();
            if (height > -1.0 && height < 5.0 && gen.chebyshev(diamond.x, diamond.z) <= 3.5) {
                ids.add(diamond.getNetworkId());
                seen += diamond.getItem().size;
            }
        }
        gen.cap = Math.max(Math.max(gen.cap, cap), Math.min(seen, 8));

        double distance = gen.chebyshev(mc.player.x, mc.player.z);
        boolean inRange = distance <= this.itemRange + 1.0 && mc.world.isChunkLoaded(gen.pos, false);
        Pickup pickup = null;
        boolean pickedUp = false;
        for (int id : gen.ids) {
            Pickup candidate = this.pickups.get(id);
            if (candidate == null) continue;
            // A stack that was only partly picked up is still there.
            boolean gone = !ids.contains(id);
            if (pickup == null || gone) pickup = candidate;
            pickedUp |= gone;
        }

        if (!gen.live) {
            gen.ids = ids;
            gen.settleTicks = seen == gen.settling && (seen > 0 || inRange) ? gen.settleTicks + 1 : 0;
            gen.settling = seen;
            // Seeing none could also mean they weren't sent yet.
            if (gen.settleTicks >= (seen > 0 ? 20 : 60)) {
                this.returnToGen(gen, seen, elapsed, now);
            }
            return;
        }

        if (seen >= gen.count) {
            if (seen == 0 && !inRange) {
                gen.loseSight();
                return;
            }
            gen.see(seen, ids, elapsed, now);
        } else if (pickedUp || ids.containsAll(gen.ids)) {
            // Picked up, or a stack got smaller because the player could only carry a part of it.
            if (pickup != null) this.thefts.add(new Theft(gen, pickup.collectorId, gen.count - seen));
            this.takeLive(gen, seen, ids, elapsed, now);
        } else if (++gen.vanishTicks >= VANISH_TICKS) {
            // Gone without a pickup packet. Merged stacks have corrected themselves by now.
            if (inRange) {
                this.takeLive(gen, seen, ids, elapsed, now);
            } else {
                gen.loseSight();
            }
        }
    }

    private void takeLive(Gen gen, int seen, Set<Integer> ids, int elapsed, long now) {
        int taken = gen.count - seen;
        gen.taken = now < gen.changeUntil ? gen.taken + taken : taken;
        gen.spawned = now < gen.changeUntil ? gen.spawned : 0;
        gen.changeUntil = Math.max(gen.changeUntil, now + TAKEN_SHOWN_MS);
        gen.see(seen, ids, elapsed, now);
    }

    /** Works out what happened since the generator was last in sight. */
    private void returnToGen(Gen gen, int seen, int elapsed, long now) {
        if (gen.known) {
            int spawned = Math.max(0, seen - gen.count);
            if (elapsed >= 0 && gen.seenElapsed >= 0 && elapsed >= gen.seenElapsed) {
                // The sidebar clock can be a second or two off, so first try if "nobody took any" fits.
                int least = spawnedBetween(gen.seenElapsed + 2, elapsed - 2);
                int most = spawnedBetween(gen.seenElapsed - 2, elapsed + 2);
                boolean untouched =
                        seen >= Math.min(gen.cap, gen.count + least) && seen <= Math.min(gen.cap, gen.count + most);
                if (!untouched) {
                    spawned = Math.max(spawned, spawnedBetween(gen.seenElapsed, elapsed));
                }
            }
            gen.spawned = spawned;
            gen.taken = gen.count + spawned - seen;
            gen.changeUntil = now + RETURN_SHOWN_MS;
        }
        gen.known = true;
        gen.live = true;
        gen.see(seen, gen.ids, elapsed, now);
    }

    private static int spawnedBetween(int from, int to) {
        return Math.max(0, BedWarsGenTimer.diamondsSpawned(to) - BedWarsGenTimer.diamondsSpawned(from));
    }

    // ---- text -------------------------------------------------------------

    private List<String> buildLines(List<Gen> own, Vec3d base, int elapsed, long now) {
        List<String> text = new ArrayList<>();
        if (own.size() == 2 && own.get(0).isRightOf(own.get(1), base)) {
            Collections.reverse(own);
        }
        for (int i = 0; i < own.size(); i++) {
            String side = own.size() < 2 ? "" : i == 0 ? "§7L: " : "§7R: ";
            text.add(side + this.describe(own.get(i), elapsed, now));
        }
        return text;
    }

    private String describe(Gen gen, int elapsed, long now) {
        if (!gen.known) return "§b? Diamonds";
        StringBuilder text = new StringBuilder("§b" + gen.count + (gen.count == 1 ? " Diamond" : " Diamonds"));
        if (!gen.live) {
            int expected = elapsed >= 0 && gen.seenElapsed >= 0
                    ? Math.min(Math.max(0, gen.cap - gen.count), spawnedBetween(gen.seenElapsed, elapsed))
                    : 0;
            text.append(" §7(").append(expected > 0 ? "+" + expected + "?, " : "");
            text.append((now - gen.seenAt) / 1000L).append("s ago)");
        } else if (now < gen.changeUntil) {
            if (gen.taken > 0) text.append(" §c-").append(gen.taken);
            if (gen.spawned > 0) text.append(" §a+").append(gen.spawned);
        }
        return text.toString();
    }

    private static final class Pickup {
        private final int collectorId;
        private final long time;

        private Pickup(int collectorId, long time) {
            this.collectorId = collectorId;
            this.time = time;
        }
    }

    public static final class Theft {
        private final Gen gen;
        public final int collectorId;
        public final int amount;

        private Theft(Gen gen, int collectorId, int amount) {
            this.gen = gen;
            this.collectorId = collectorId;
            this.amount = amount;
        }
    }

    private static final class Gen {
        private final BlockPos pos;
        private boolean known;
        private boolean live;
        private int count;
        private int cap;
        private Set<Integer> ids = new HashSet<>();
        private int seenElapsed = -1;
        private long seenAt;
        private int vanishTicks;
        private int settling = -1;
        private int settleTicks;
        private int taken;
        private int spawned;
        private long changeUntil;

        private Gen(BlockPos pos) {
            this.pos = pos;
        }

        private void see(int count, Set<Integer> ids, int elapsed, long now) {
            this.count = count;
            this.ids = ids;
            this.seenElapsed = elapsed;
            this.seenAt = now;
            this.vanishTicks = 0;
        }

        private void loseSight() {
            this.live = false;
            this.vanishTicks = 0;
            this.settling = -1;
            this.settleTicks = 0;
            this.changeUntil = 0L;
        }

        private double chebyshev(double x, double z) {
            return Math.max(Math.abs(this.pos.getX() + 0.5 - x), Math.abs(this.pos.getZ() + 0.5 - z));
        }

        private double distance(Vec3d base) {
            return Math.hypot(this.pos.getX() + 0.5 - base.x, this.pos.getZ() + 0.5 - base.z);
        }

        /** Standing at the base and looking between both generators. */
        private boolean isRightOf(Gen other, Vec3d base) {
            double x = this.pos.getX() + 0.5 - base.x;
            double z = this.pos.getZ() + 0.5 - base.z;
            double otherX = other.pos.getX() + 0.5 - base.x;
            double otherZ = other.pos.getZ() + 0.5 - base.z;
            return otherX * z - otherZ * x > 0.0;
        }
    }
}
