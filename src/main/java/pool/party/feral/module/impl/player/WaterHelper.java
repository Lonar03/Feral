package pool.party.feral.module.impl.player;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import net.minecraft.block.BedBlock;
import net.minecraft.block.Blocks;
import net.minecraft.block.material.Material;
import net.minecraft.block.state.BlockState;
import net.minecraft.client.render.Window;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.entity.living.player.PlayerEntity;
import net.minecraft.item.BlockItem;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.network.packet.c2s.play.PlayerUseC2SPacket;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.world.chunk.WorldChunkSection;
import pool.party.feral.event.PreUpdateEvent;
import pool.party.feral.event.SendPacketEvent;
import pool.party.feral.helper.LocrawHelper;
import pool.party.feral.module.Module;
import pool.party.feral.module.ModuleManager;
import pool.party.feral.module.impl.combat.KillAura;
import pool.party.feral.module.impl.world.AntiBot;
import pool.party.feral.module.setting.impl.ButtonSetting;
import pool.party.feral.module.setting.impl.DescriptionSetting;
import pool.party.feral.module.setting.impl.KeySetting;
import pool.party.feral.module.setting.impl.SliderSetting;
import pool.party.feral.platform.ornithe.ForgeEvents.RenderWorldLastEvent;
import pool.party.feral.platform.ornithe.ForgeEvents.SubscribeEvent;
import pool.party.feral.platform.ornithe.ForgeEvents.TickEvent.Phase;
import pool.party.feral.platform.ornithe.ForgeEvents.TickEvent.RenderTickEvent;
import pool.party.feral.utility.HypixelMaps;
import pool.party.feral.utility.RenderUtils;
import pool.party.feral.utility.SharedBlockHighlightCache;
import pool.party.feral.utility.Utils;

/**
 * Water Drain in reverse: suggests where to put a water source over a bed, how to get up there, which blocks spread the
 * water, and which of those have to go again so a sponge can't be placed near the source. Shows one step at a time and
 * only renders, unless Automatic is on: then {@link WaterBuilder} does it for you.
 */
public final class WaterHelper extends Module {
    private static final int BLUE = 0xFF3C82FF, GREEN = 0xFF4CE05A, ORANGE = 0xFFFF9800, RED = 0xFFFF3030;
    private static final int SCAN_TICKS = 20;
    private static final int BED_RANGE = 20;
    private static final int BED_BELOW = 64;
    private static final int MIN_ARM = 7, MAX_ARM = 14;
    /** Water this far from a source block (1.8) stops spreading, a fall resets it. */
    private static final int MAX_LEVEL = 7;
    /** The source has to be at least this far above the defense. */
    private static final int MIN_RISE = 4;
    /** Points a spot loses for every block it's under the build limit: high water is the hardest to reach. */
    private static final double DEPTH_COST = 1.5;
    /** Points per block the water is away from the bed, up to MIN_ARM. */
    private static final double SIDE_BONUS = .95;
    /** Blocks this close to the bed would catch water that should land on the defense. */
    private static final int CATCH_RANGE = 4;
    /** This far below the platform you still have to climb. */
    private static final int CLIMB_MARGIN = 5;
    /** Water that hasn't moved on for this long needs a block update. */
    private static final long STUCK_MS = 2000L;
    /** A new suggestion has to be this much better, so it doesn't jump around while you walk. */
    private static final double SWITCH_MARGIN = 3;

    private static final int MODE_ABOVE = 1, MODE_LINE = 2;
    private static final Direction[] SIDES = {Direction.NORTH, Direction.EAST, Direction.SOUTH, Direction.WEST};

    private final SliderSetting layout =
            new SliderSetting("Layout", 0, new String[] {"Auto", "Above bed", "Line to bed"});
    private final SliderSetting size =
            new SliderSetting("Platform size", 1, new String[] {"3 wide", "5 wide", "7 wide"});
    private final SliderSetting supports =
            new SliderSetting("Enemy support blocks", WaterDrain.MAX_SUPPORT, 0, WaterDrain.MAX_SUPPORT, 1);
    private final SliderSetting unknownHeight = new SliderSetting("Height above bed (unknown map)", 25, 10, 60, 1);
    private final SliderSetting autoUpdate = new SliderSetting("Auto update", "s", true, 30, 5, 120, 5);
    private final ButtonSetting automatic = new ButtonSetting("Automatic", false);
    private final SliderSetting placeDelay = new SliderSetting("Place delay", " tick", 2, 0, 6, 1);
    private final SliderSetting rushRange =
            new SliderSetting("Small platform when enemy within", "m", true, 12, 4, 30, 1);
    private final KeySetting updateKey = new KeySetting("Update key", 0);
    private final ButtonSetting stepText = new ButtonSetting("Step text", true);
    private final ButtonSetting markAll = new ButtonSetting("Mark all sponge spots", false);
    private final ButtonSetting ownBed = new ButtonSetting("Include own bed", false);

    /** Blocks we placed ourselves: they can be removed again, so they don't push the suggestion away. */
    private final Set<BlockPos> mine = new HashSet<>();
    /** Only what you placed yourself, mine also has the bridge you're standing on. */
    private final Set<BlockPos> clicked = new HashSet<>();
    /** Non-own solid blocks around the bed, from the last scan. */
    private final List<BlockPos> solids = new ArrayList<>();

    private final List<BlockPos> sources = new ArrayList<>();
    /** Lowest block floating over the defense per column (y = 0 key): water can't get past it. */
    private final Map<BlockPos, Integer> roofs = new HashMap<>();

    /** Wet columns per source column and bed half (in y). The height doesn't change them, so this lasts per bed. */
    private final Map<BlockPos, Set<BlockPos>> shapes = new HashMap<>();
    /** Per source column: horizontal distance to the closest block on every y. */
    private final Map<BlockPos, int[]> nearest = new HashMap<>();

    private final Set<BlockPos> placed = new HashSet<>();
    /** Water that already spread, so walking away and back doesn't ask for the platform again. */
    private final Set<BlockPos> finished = new HashSet<>();

    private final List<Mark> marks = new ArrayList<>();
    private ClientWorld world;
    private BlockPos[] bed;
    private int defenseTop;
    private Plan plan;
    private BlockPos activeSource;
    private boolean removing;
    private int scanIn;
    private int lastBuckets;
    private long bucketSeenAt;
    private int lastSettings;
    private int lastBlocks;
    private int blockCount;
    private boolean forced;
    private final WaterBuilder builder = new WaterBuilder();
    private boolean running, waitForKeys;
    private int idleTicks, emptyTicks;
    private boolean keyWasDown;
    private long plannedAt;
    private boolean warned;
    /** Where the water on the line is, and since when. */
    private int flowState;

    private long drySince;
    private long flowSince;
    private String step = "";
    private String stepInfo = "";

    public WaterHelper() {
        super("Water Helper", category.player);
        this.registerSetting(new DescriptionSetting("Shows how to water a bed"));
        this.registerSetting(this.layout);
        this.registerSetting(this.size);
        this.registerSetting(this.supports);
        this.registerSetting(this.automatic);
        this.registerSetting(this.placeDelay);
        this.registerSetting(this.rushRange);
        this.registerSetting(this.unknownHeight);
        this.registerSetting(this.autoUpdate);
        this.registerSetting(this.updateKey);
        this.registerSetting(this.stepText);
        this.registerSetting(this.markAll);
        this.registerSetting(this.ownBed);
        this.closetModule = true;
    }

    @Override
    public String getInfo() {
        return this.stepInfo;
    }

    @Override
    public void onDisable() {
        this.world = null;
        this.builder.stop();
        this.running = this.waitForKeys = false;
        this.mine.clear();
        this.clicked.clear();
        this.finished.clear();
        this.clearPlan();
    }

    private void clearPlan() {
        this.bed = null;
        this.plan = null;
        this.lastBlocks = 0;
        this.shapes.clear();
        this.nearest.clear();
        this.activeSource = null;
        this.removing = false;
        this.scanIn = 0;
        this.placed.clear();
        this.clearMarks();
        this.solids.clear();
        this.sources.clear();
        this.roofs.clear();
    }

    private void clearMarks() {
        this.marks.clear();
        this.step = this.stepInfo = "";
    }

    @SubscribeEvent
    public void onSendPacket(SendPacketEvent event) {
        if (!(event.getPacket() instanceof PlayerUseC2SPacket) || !Utils.nullCheck()) return;
        PlayerUseC2SPacket packet = (PlayerUseC2SPacket) event.getPacket();
        if (packet.getFace() < 0
                || packet.getFace() > 5
                || packet.getItemInHand() == null
                || !(packet.getItemInHand().getItem() instanceof BlockItem)) return;
        BlockPos pos = packet.getPos().offset(Direction.byId(packet.getFace()));
        this.mine.add(pos);
        this.clicked.add(pos);
    }

    @SubscribeEvent
    public void onPreUpdate(PreUpdateEvent event) {
        if (this.world != mc.world) {
            this.onDisable();
            this.world = mc.world;
        }
        if (!Utils.nullCheck()) return;
        boolean keyDown = mc.screen == null && this.updateKey.isPressed();
        if (keyDown && !this.keyWasDown) {
            this.forced = true;
            this.scanIn = 0;
        }
        this.keyWasDown = keyDown;
        int buckets = 0;
        for (int i = 0; i < 9; i++) {
            if (mc.player.inventory.getItem(i) != null
                    && mc.player.inventory.getItem(i).getItem() == Items.WATER_BUCKET) buckets++;
        }
        if (buckets > 0) this.bucketSeenAt = System.currentTimeMillis();
        // The water shows up a moment after the bucket empties.
        if (buckets != this.lastBuckets) this.scanIn = Math.min(this.scanIn, 4);
        this.lastBuckets = buckets;

        if (buckets == 0 && this.activeSource == null && this.scanIn <= 0 && this.plan == null) {
            this.clearMarks();
            this.forced = false;
            return;
        }
        if (--this.scanIn <= 0) {
            this.scanIn = SCAN_TICKS;
            this.scan(buckets > 0);
        }
        if (this.automatic.isToggled() && this.activeSource == null) this.rush();
        this.updateMarks(buckets > 0);
        this.build();
    }

    // ---------------------------------------------------------------- automatic

    /** Takes over once you're up there and let go of the keys. Your own keys and clicks always go first. */
    private void build() {
        boolean moving = isMovementKeyDown();
        if (moving) this.waitForKeys = false;
        if (!this.automatic.isToggled()
                || this.plan == null
                || mc.screen != null
                || mc.getCamera() != mc.player
                || mc.player.vehicle != null
                || mc.player.abilities.flying
                || !mc.player.isAlive()
                || ModuleManager.killAura != null && ModuleManager.killAura.isEnabled() && KillAura.target != null
                || !this.near(this.running)) {
            this.stopBuilding();
            return;
        }
        boolean clicking = Utils.isBindDown(mc.options.attackKey) || Utils.isBindDown(mc.options.useKey);
        if (!this.running) {
            this.idleTicks = moving || clicking || this.waitForKeys || !mc.player.onGround ? 0 : this.idleTicks + 1;
            if (this.idleTicks < 5 || this.marks.isEmpty()) return;
            this.running = true;
            // From where you are now, unless you're already building.
            if (this.activeSource == null && !this.started()) {
                this.forced = true;
                this.scanIn = 0;
            } else if (this.activeSource == null) {
                this.updateClimb();
            }
            return;
        }
        if (clicking) {
            this.builder.pause();
            return;
        }
        List<BlockPos> red = new ArrayList<>(), blue = new ArrayList<>(), place = new ArrayList<>();
        for (Mark mark : this.marks) {
            if (mark.filled) (mark.color == RED ? red : mark.color == BLUE ? blue : place).add(mark.pos);
        }
        // Everything that has to go, also what can't be broken yet: the rest is the way out.
        Set<BlockPos> leaving = new HashSet<>();
        for (Mark mark : this.marks) leaving.add(mark.pos);
        if (this.removing && this.marks.isEmpty()) {
            Utils.sendMessage("&9Water Helper: &7done");
            this.waitForKeys = true;
            this.stopBuilding();
            return;
        }
        int kind = !red.isEmpty() ? WaterBuilder.BREAK : !blue.isEmpty() ? WaterBuilder.WATER : WaterBuilder.PLACE;
        this.builder.tick(
                kind,
                kind == WaterBuilder.BREAK ? red : kind == WaterBuilder.WATER ? blue : place,
                this.removing ? pos -> !leaving.contains(pos) : this.plan.platform::contains,
                (int) this.placeDelay.getInput(),
                !moving);
        this.emptyTicks = this.marks.isEmpty() ? this.emptyTicks + 1 : 0;
        boolean noBlocks = kind == WaterBuilder.PLACE && !place.isEmpty() && WaterBuilder.blockSlot() < 0;
        if (noBlocks || this.builder.stuck() || this.emptyTicks > 100) {
            int above = standingOn().getY() - this.plan.center.getY();
            boolean tooHigh = above > 0 && kind == WaterBuilder.PLACE && this.placed.isEmpty();
            Utils.sendMessage("&9Water Helper: &7"
                    + (noBlocks
                            ? "no blocks left"
                            : tooHigh
                                    ? "the platform is " + above + " lower than you, go down or use Above bed"
                                    : "can't reach the rest, your turn"));
            this.waitForKeys = true;
            this.stopBuilding();
        }
    }

    private void stopBuilding() {
        this.builder.stop();
        this.running = false;
        this.idleTicks = this.emptyTicks = 0;
    }

    private boolean near(boolean leaving) {
        BlockPos center = this.plan.center;
        double far = Math.hypot(center.getX() + .5 - mc.player.x, center.getZ() + .5 - mc.player.z);
        double up = mc.player.y - center.getY();
        if (leaving) return far < 24 && up > -12 && up < 8;
        return far < 9 && up > -4 && up < 5;
    }

    /** An enemy is close: finish with a small cross right over the bed, that saves the most time. */
    private void rush() {
        Plan old = this.plan;
        if (old == null || old.rushed || this.rushRange.getInput() < 0 || !this.near(true)) return;
        int line = 0, platform = 0;
        for (BlockPos pos : old.line) if (solid(pos)) line++;
        for (BlockPos pos : old.platform) if (solid(pos)) platform++;
        // Nearly done anyway.
        if (line > 2 || old.line.isEmpty() && platform == old.platform.size() || !this.enemyClose()) return;
        Plan quick = new Plan(old.center.add(0, 1, 0), old.half);
        quick.center = old.center;
        for (BlockPos pos : old.platform) {
            int distance = Math.abs(pos.getX() - old.center.getX()) + Math.abs(pos.getZ() - old.center.getZ());
            if (distance <= 1 || solid(pos)) quick.platform.add(pos);
        }
        for (BlockPos pos : quick.platform) quick.floors.put(pos, true);
        quick.steps.add(new Step("Enemy close: build a small platform", quick.platform));
        quick.safe = old.safe;
        quick.rushed = true;
        quick.climb = platform > 0 ? old.climb : this.climb(quick);
        this.plan = quick;
        this.placed.retainAll(quick.platform);
    }

    private boolean enemyClose() {
        double range = this.rushRange.getInput();
        for (PlayerEntity player : mc.world.players) {
            if (player == mc.player
                    || !player.isAlive()
                    || player.isSpectator()
                    || player.squaredDistanceTo(mc.player) > range * range
                    || Utils.isTeammate(player)
                    || AntiBot.isBot(player, false)) continue;
            return true;
        }
        return false;
    }

    private static boolean isMovementKeyDown() {
        return Utils.isBindDown(mc.options.forwardKey)
                || Utils.isBindDown(mc.options.backKey)
                || Utils.isBindDown(mc.options.leftKey)
                || Utils.isBindDown(mc.options.rightKey)
                || Utils.isBindDown(mc.options.jumpKey)
                || Utils.isBindDown(mc.options.sneakKey);
    }

    public int movementKeys() {
        return this.running
                        && this.isEnabled()
                        && mc.screen == null
                        && !Utils.isLocalPlayerSubUpdate()
                        && !isMovementKeyDown()
                ? this.builder.keys()
                : 0;
    }

    public boolean handleMining() {
        return this.running && this.isEnabled() && mc.screen == null && this.builder.handleMining();
    }

    /** For Water Drain, so it leaves the water you just placed alone. */
    boolean isOwnWater(BlockPos pos) {
        return this.isEnabled()
                && (pos.equals(this.activeSource)
                        || this.finished.contains(pos)
                        || this.plan != null && pos.equals(this.plan.source));
    }

    // ---------------------------------------------------------------- scanning and choosing a plan

    private void scan(boolean hasBucket) {
        int settings = (int) (this.layout.getInput()
                + 10 * this.size.getInput()
                + 100 * this.supports.getInput()
                + 10000 * this.unknownHeight.getInput());
        boolean force = this.forced;
        this.forced = false;
        boolean changed = settings != this.lastSettings;
        this.lastSettings = settings;
        if (changed) this.shapes.clear();

        this.mine.removeIf(pos -> !solid(pos));
        this.clicked.retainAll(this.mine);
        if (!this.bedStands() || !this.started()) {
            BlockPos[] found = this.findBed();
            if (found == null) {
                this.clearPlan();
                return;
            }
            if (this.bed == null || !this.bed[0].equals(found[0])) {
                this.clearPlan();
                this.scanIn = SCAN_TICKS;
                this.bed = found;
            }
        }

        int cap = this.heightLimit();
        if (this.claimBridge() && !this.started()) force = true;
        this.readBlocks(cap);
        BlockPos source = this.pickSource();
        if (source == null && !hasBucket) {
            // With lag the bucket can be empty before the water shows up.
            if (System.currentTimeMillis() - this.bucketSeenAt > 2000L) this.clearPlan();
            return;
        }
        if (source == null || !source.equals(this.activeSource)) this.removing = false;
        this.activeSource = source;

        if (source != null) {
            if (this.plan == null || (changed || force) && !this.removing || !this.plan.source.equals(source)) {
                this.setPlan(this.bestFor(Collections.singletonList(source), cap, true));
                this.removing = this.finished.contains(source);
            } else {
                this.checkDanger();
            }
            return;
        }
        boolean usable = this.plan != null && this.fits(this.plan, true);
        if (this.plan != null && this.started() && !changed && !force) {
            // Never move a build you're working on, only say that it went bad.
            if (!usable) this.warn("something is in the way of your water spot");
            else this.checkDanger();
            // Fell down: a new way up, unless you're already building one.
            int done = 0;
            for (BlockPos pos : this.plan.climb) if (solid(pos)) done++;
            if (mc.player.onGround && (done == 0 || done == this.plan.climb.size())) this.updateClimb();
            return;
        }
        usable &= !changed && !force;
        double wait = this.autoUpdate.getInput();
        if (usable && (wait < 0 || System.currentTimeMillis() - this.plannedAt < wait * 1000)) {
            this.updateClimb();
            return;
        }
        // Choosing a spot is the slow part: only do it again when the blocks around the bed changed.
        this.blockCount = countBlocks();
        int blocks = 31 * (31 * (31 * this.solids.hashCode() + this.defenseTop) + cap) + this.blockCount / 16;
        if (!changed && !force && blocks == this.lastBlocks && (usable || this.plan == null)) {
            if (usable) this.updateClimb();
            return;
        }
        this.lastBlocks = blocks;
        this.plannedAt = System.currentTimeMillis();
        Plan best = this.bestFor(this.sourceSpots(cap), cap, false);
        if (usable) {
            this.plan.score = this.score(this.plan, Double.NEGATIVE_INFINITY, cap);
            if (best == null || best.score < this.plan.score + SWITCH_MARGIN) {
                this.updateClimb();
                return;
            }
        }
        this.setPlan(best);
    }

    /** The way up starts where you are until you've started on it. */
    private void updateClimb() {
        if (this.climbing()) this.plan.climb = this.climb(this.plan);
    }

    /** You're not up there yet, or fell down again. */
    private boolean climbing() {
        return mc.player.y < this.plan.center.getY() - CLIMB_MARGIN || !reachable(this.plan.steps.get(0));
    }

    private void checkDanger() {
        if (!this.plan.safe || this.warned) return;
        for (BlockPos pos : this.solids) {
            // The plan's own blocks can be a teammate's, and are marked red later anyway.
            if (this.plan.floors.containsKey(pos) || this.plan.climb.contains(pos)) continue;
            if (distance(pos, this.plan.source) - 1 > WaterDrain.DRAIN_MARGIN) continue;
            this.warn("there's a block in sponge range of your water now");
            return;
        }
    }

    private static int distance(BlockPos a, BlockPos b) {
        return Math.max(
                Math.abs(a.getY() - b.getY()), Math.max(Math.abs(a.getX() - b.getX()), Math.abs(a.getZ() - b.getZ())));
    }

    private void warn(String text) {
        if (this.warned) return;
        this.warned = true;
        Utils.sendMessage("&cWater Helper: &7" + text
                + (this.activeSource == null && this.updateKey.getKey() != 0
                        ? ". Press your update key for a new spot"
                        : ""));
    }

    private void setPlan(Plan next) {
        this.plan = next;
        this.placed.clear();
        this.removing = false;
        this.warned = false;
        this.flowState = -1;
        if (next == null) return;
        next.safe = this.gap(next.source, WaterDrain.DRAIN_MARGIN + 2) - 1 > WaterDrain.DRAIN_MARGIN;
        next.climb = this.climb(next);
    }

    /** Something is already built or the water is there: the suggestion must not move anymore. */
    private boolean started() {
        if (this.activeSource != null || !this.placed.isEmpty()) return true;
        if (this.plan != null) for (BlockPos pos : this.plan.climb) if (this.clicked.contains(pos)) return true;
        return false;
    }

    private boolean bedStands() {
        return this.bed != null
                && mc.world.getBlockState(this.bed[0]).getBlock() == Blocks.BED
                && Math.abs(this.bed[0].getX() - mc.player.x) <= BED_RANGE * 1.5
                && Math.abs(this.bed[0].getZ() - mc.player.z) <= BED_RANGE * 1.5;
    }

    private BlockPos[] findBed() {
        BlockPos origin = new BlockPos(mc.player);
        List<BlockPos> found = new ArrayList<>();
        SharedBlockHighlightCache.get()
                .collectBedBlocks(
                        mc.world,
                        origin.add(-BED_RANGE, -BED_BELOW, -BED_RANGE),
                        origin.add(BED_RANGE, 8, BED_RANGE),
                        found);
        BlockPos[] best = null;
        double bestDistance = Double.MAX_VALUE;
        for (BlockPos foot : found) {
            BlockState state = mc.world.getBlockState(foot);
            if (state.getBlock() != Blocks.BED || state.get(BedBlock.PART) != BedBlock.Part.FOOT) continue;
            BlockPos[] pair = {foot, foot.offset(state.get(BedBlock.FACING))};
            if (!this.ownBed.isToggled() && ModuleManager.bedwars != null && ModuleManager.bedwars.isOwnBed(pair))
                continue;
            double distance = foot.squaredDistanceToCenter(mc.player.x, foot.getY(), mc.player.z);
            if (distance < bestDistance) {
                bestDistance = distance;
                best = pair;
            }
        }
        return best;
    }

    /** Highest y blocks can be placed at, or a height over the bed when the map isn't known. */
    private int heightLimit() {
        String type = LocrawHelper.getGameType();
        String map = type == null || type.equalsIgnoreCase("BEDWARS") ? LocrawHelper.getMap() : null;
        int limit = map == null ? -1 : HypixelMaps.maxBuild(map, "BEDWARS");
        return Math.min(250, limit > 0 ? limit : this.bed[0].getY() + (int) this.unknownHeight.getInput());
    }

    private void readBlocks(int cap) {
        this.solids.clear();
        this.sources.clear();
        this.roofs.clear();
        this.nearest.clear();
        int bedY = this.bed[0].getY();

        // The defense ends at the first empty layer; anything above that is floating (bridges, a bed roof).
        this.defenseTop = bedY;
        while (this.defenseTop < bedY + 8 && this.layerFilled(this.defenseTop + 1)) this.defenseTop++;

        int reach = WaterDrain.DRAIN_MARGIN + WaterDrain.MAX_SUPPORT + 2;
        int radius = MAX_ARM + reach;
        int top = Math.min(255, cap + reach);
        int bottom = Math.max(0, this.defenseTop + MIN_RISE - reach);
        int minX = this.bed[0].getX() - radius, maxX = this.bed[0].getX() + radius;
        int minZ = this.bed[0].getZ() - radius, maxZ = this.bed[0].getZ() + radius;
        for (int cx = minX >> 4; cx <= maxX >> 4; cx++) {
            for (int cz = minZ >> 4; cz <= maxZ >> 4; cz++) {
                WorldChunkSection[] sections = mc.world.getChunkAt(cx, cz).getSections();
                for (int cy = bottom >> 4; cy <= top >> 4; cy++) {
                    WorldChunkSection section = sections[cy];
                    if (section == null || section.isEmpty()) continue;
                    for (int y = Math.max(bottom, cy << 4); y <= Math.min(top, (cy << 4) + 15); y++) {
                        for (int x = Math.max(minX, cx << 4); x <= Math.min(maxX, (cx << 4) + 15); x++) {
                            for (int z = Math.max(minZ, cz << 4); z <= Math.min(maxZ, (cz << 4) + 15); z++) {
                                this.readBlock(section.getBlockState(x & 15, y & 15, z & 15), x, y, z);
                            }
                        }
                    }
                }
            }
        }
    }

    private void readBlock(BlockState state, int x, int y, int z) {
        Material material = state.getBlock().getMaterial();
        if (material == Material.AIR) return;
        if (material == Material.WATER) {
            if (y >= this.defenseTop + MIN_RISE && SharedBlockHighlightCache.isWaterSource(state))
                this.sources.add(new BlockPos(x, y, z));
            return;
        }
        if (!material.blocksMovement() || material.isReplaceable()) return;
        BlockPos block = new BlockPos(x, y, z);
        if (this.mine.contains(block)) return;
        this.solids.add(block);
        if (y > this.defenseTop) this.roofs.merge(new BlockPos(x, 0, z), y, Math::min);
    }

    /** A lone tower next to the bed isn't a defense layer. */
    private boolean layerFilled(int y) {
        Set<BlockPos> found = new HashSet<>();
        for (int dx = -3; dx <= 3; dx++) {
            for (int dz = -3; dz <= 3; dz++) {
                for (BlockPos half : this.bed) {
                    BlockPos pos = new BlockPos(half.getX() + dx, y, half.getZ() + dz);
                    if (!this.ground(pos)) continue;
                    found.add(pos);
                    if (found.size() >= 3 || this.bedDistance(pos) <= 1) return true;
                }
            }
        }
        return false;
    }

    private BlockPos pickSource() {
        if (this.activeSource != null && this.sources.contains(this.activeSource)) return this.activeSource;
        if (this.plan != null && this.sources.contains(this.plan.source)) return this.plan.source;
        BlockPos best = null;
        double bestDistance = Double.MAX_VALUE;
        for (BlockPos pos : this.sources) {
            double distance = pos.squaredDistanceToCenter(mc.player.x, mc.player.y, mc.player.z);
            if (this.bedDistance(pos) <= MAX_ARM && distance < bestDistance) {
                bestDistance = distance;
                best = pos;
            }
        }
        return best;
    }

    private List<BlockPos> sourceSpots(int cap) {
        List<BlockPos> spots = new ArrayList<>();
        for (int y = cap; y >= this.defenseTop + MIN_RISE; y--) {
            for (BlockPos half : this.bed) {
                BlockPos center = new BlockPos(half.getX(), y, half.getZ());
                spots.add(center);
                for (Direction side : SIDES) {
                    for (int n = MIN_ARM; n <= MAX_ARM; n++) {
                        spots.add(center.add(side.getOffsetX() * n, 0, side.getOffsetZ() * n));
                    }
                }
            }
        }
        return spots;
    }

    private Plan bestFor(List<BlockPos> spots, int cap, boolean real) {
        int mode = (int) this.layout.getInput();
        int radius = (int) this.size.getInput() + 1;
        Plan best = null;
        for (BlockPos source : spots) {
            // They're sorted from high to low, so nothing after this can win anymore.
            if (!real && best != null && 100 + SIDE_BONUS * MIN_ARM - DEPTH_COST * (cap - source.getY()) <= best.score)
                break;
            for (int i = 0; i < this.bed.length; i++) {
                BlockPos half = this.bed[i];
                int length = Math.abs(half.getX() - source.getX()) + Math.abs(half.getZ() - source.getZ());
                boolean above = length <= 2;
                if (length > MAX_ARM || !real && (above ? mode == MODE_LINE || length != 0 : mode == MODE_ABOVE))
                    continue;
                Plan next = this.build(source, i, above ? 0 : length, radius);
                next.score = real ? 0 : this.score(next, best == null ? Double.NEGATIVE_INFINITY : best.score, cap);
                if (real) next.score = this.coverage(next);
                if ((best == null || next.score > best.score) && this.fits(next, real)) best = next;
            }
        }
        return best;
    }

    /**
     * Above the bed (length 0) it's one diamond with the water in the middle. Otherwise a 1-wide line runs from the
     * source and drops onto a diamond over the bed, one lower so the water starts over with its full spread.
     */
    private Plan build(BlockPos source, int half, int length, int radius) {
        Plan result = new Plan(source, half);
        BlockPos target = this.bed[half];
        BlockPos center = source.add(0, -1, 0);
        Set<BlockPos> supports = new LinkedHashSet<>();
        if (length > 0) {
            int x = source.getX(), z = source.getZ(), y = source.getY() - 1;
            result.line.add(center);
            int level = 0;
            for (int i = 1; i < length; i++) {
                int dx = target.getX() - x, dz = target.getZ() - z;
                int px = x, pz = z;
                if (Math.abs(dx) >= Math.abs(dz)) x += Integer.signum(dx);
                else z += Integer.signum(dz);
                if (level == MAX_LEVEL - 1) {
                    // Step down before the water runs out. The next block needs something to be placed against.
                    y--;
                    level = 0;
                    supports.add(new BlockPos(px, y, pz));
                } else {
                    level++;
                }
                result.line.add(new BlockPos(x, y, z));
            }
            center = new BlockPos(target.getX(), y - 1, target.getZ());
        }
        result.center = center;
        for (int dx = -radius; dx <= radius; dx++) {
            for (int dz = -radius; dz <= radius; dz++) {
                if (Math.abs(dx) + Math.abs(dz) <= radius) result.platform.add(center.add(dx, 0, dz));
            }
        }

        Step platform = new Step("Build the platform", result.platform);
        if (length == 0) {
            result.steps.add(platform);
        } else {
            result.dry.addAll(supports);
            result.steps.add(platform);
            for (int y = center.getY() + 1; y < source.getY(); y++) {
                Set<BlockPos> row = new LinkedHashSet<>();
                for (BlockPos pos : result.line) if (pos.getY() == y) row.add(pos);
                for (BlockPos pos : supports) if (pos.getY() == y) row.add(pos);
                result.steps.add(new Step("Build the line away from the bed, going up", row));
            }
        }
        for (BlockPos pos : result.line) result.floors.put(pos, this.temporary(pos, source));
        for (BlockPos pos : result.dry) result.floors.put(pos, this.temporary(pos, source));
        for (BlockPos pos : result.platform) result.floors.put(pos, this.temporary(pos, source));
        return result;
    }

    /** In sponge reach of the source, or so close to the bed that it would catch the water. */
    private boolean temporary(BlockPos pos, BlockPos source) {
        return this.bedDistance(pos) <= CATCH_RANGE || this.spongeReach(pos, source, false);
    }

    /** Whether a sponge placed against this block (after a few support blocks) can soak up the source. */
    private boolean spongeReach(BlockPos block, BlockPos source, boolean checkFree) {
        for (Direction face : Direction.values()) {
            BlockPos cell = block.offset(face);
            if (WaterDrain.stepsToZone(cell, source) <= this.supports.getInput() && (!checkFree || !solid(cell)))
                return true;
        }
        return false;
    }

    /** {@code built}: blocks already on the suggested spots count as placed, no matter who put them there. */
    private boolean fits(Plan candidate, boolean built) {
        if (!this.open(candidate.source)) return false;
        for (BlockPos floor : candidate.floors.keySet()) {
            if (floor.getY() <= this.defenseTop + 1 || !built && !this.open(floor)) return false;
            BlockPos above = floor.add(0, 1, 0);
            if (!this.open(above) && !(built && candidate.floors.containsKey(above))) return false;
        }
        return true;
    }

    private boolean open(BlockPos pos) {
        return this.mine.contains(pos) || this.placed.contains(pos) || !solid(pos);
    }

    /** Higher is better; stops early once the plan can't beat {@code toBeat}. */
    private double score(Plan candidate, double toBeat, int cap) {
        BlockPos source = candidate.source;
        double score = 60 - candidate.floors.size() * .3 - (cap - source.getY()) * DEPTH_COST;
        // A line has to be filled one block at a time, waiting for the water.
        score -= candidate.line.size();
        // Defenders build up from the bed, so water off to the side takes them longer to get to.
        score += SIDE_BONUS * Math.min(MIN_ARM, this.bedDistance(source));
        score -= Math.min(30, Math.max(0, candidate.floors.size() - this.blockCount));
        // Coming from the side the line is on your way, standing at the bed it isn't.
        score -= .5 * Math.hypot(source.getX() + .5 - mc.player.x, source.getZ() + .5 - mc.player.z);
        // Your own bridge right under the line ends up in the falling water, and it's your way back.
        for (BlockPos pos : candidate.line) {
            if (!solid(pos.add(0, -1, 0)) || candidate.platform.contains(pos.add(0, -1, 0))) continue;
            score -= 25;
            break;
        }
        // You can't build downwards from a bridge that's already higher.
        if (mc.player.onGround)
            score -= 20 * Math.min(2, Math.max(0, standingOn().getY() - candidate.center.getY()));
        if (score + 40 <= toBeat) return score;

        // Sponges need a block to be placed against, so the gap to the nearest one decides how hard it is to drain.
        int safe = WaterDrain.DRAIN_MARGIN + (int) this.supports.getInput() + 2;
        int gap = this.gap(source, safe);
        score += 40.0 * (gap - 1) / (safe - 1);
        // One sponge and no support blocks: only worth it when there's nothing better.
        if (gap - 1 <= WaterDrain.DRAIN_MARGIN) score -= 25;
        if (score <= toBeat) return score;
        score -= 60 * (1 - this.coverage(candidate));
        // On top of a roof or bridge the water is useless, no matter how safe it is.
        Set<BlockPos> columns = this.columns(candidate);
        for (BlockPos half : this.bed) if (!columns.contains(new BlockPos(half.getX(), 0, half.getZ()))) score -= 25;
        return score;
    }

    /** Distance to the closest block (diagonals count as 1), at most {@code limit}. */
    private int gap(BlockPos source, int limit) {
        int[] distances = this.nearest.computeIfAbsent(new BlockPos(source.getX(), 0, source.getZ()), column -> {
            int[] result = new int[256];
            Arrays.fill(result, Integer.MAX_VALUE);
            for (BlockPos block : this.solids) {
                int distance = Math.max(Math.abs(block.getX() - column.getX()), Math.abs(block.getZ() - column.getZ()));
                if (distance < result[block.getY()]) result[block.getY()] = distance;
            }
            return result;
        });
        int best = limit;
        for (int y = Math.max(0, source.getY() - limit); y <= Math.min(255, source.getY() + limit); y++) {
            best = Math.min(best, Math.max(distances[y], Math.abs(y - source.getY())));
        }
        return best;
    }

    /** How much of the bed and the blocks around it ends up under falling water, 0 to 1. */
    private double coverage(Plan candidate) {
        Set<BlockPos> columns = this.columns(candidate);
        double wet = 0, total = 0;
        int x = this.bed[0].getX(), z = this.bed[0].getZ();
        for (int dx = -4; dx <= 4; dx++) {
            for (int dz = -4; dz <= 4; dz++) {
                BlockPos column = new BlockPos(x + dx, 0, z + dz);
                int weight = Math.max(0, 4 - this.bedDistance(column));
                total += weight;
                if (columns.contains(column)) wet += weight;
            }
        }
        return wet / total;
    }

    /** Columns (y = 0) that get wet, without the ones where something floating is in the way. */
    private Set<BlockPos> columns(Plan candidate) {
        BlockPos source = candidate.source;
        Set<BlockPos> columns = new HashSet<>(this.shapes.computeIfAbsent(
                new BlockPos(source.getX(), candidate.half, source.getZ()), key -> this.simulate(candidate)));
        columns.removeIf(column -> {
            Integer roof = this.roofs.get(column);
            return roof != null && roof <= source.getY();
        });
        return columns;
    }

    /**
     * Columns (y = 0) the water falls down in once the temporary blocks are gone. Flowing water keeps its level from
     * its neighbours, so it stays and falls when the block under it is removed.
     */
    private Set<BlockPos> simulate(Plan candidate) {
        Set<BlockPos> columns = new HashSet<>();
        Map<BlockPos, Boolean> floors = new HashMap<>(candidate.floors);
        // The rows you walk on are gone or out of the way by then.
        floors.keySet().removeAll(candidate.dry);
        int lowest = candidate.source.getY();
        for (BlockPos floor : floors.keySet()) lowest = Math.min(lowest, floor.getY() + 1);
        TreeMap<Integer, Set<BlockPos>> planes = new TreeMap<>();
        planes.put(candidate.source.getY(), new LinkedHashSet<>(Collections.singleton(candidate.source)));
        while (!planes.isEmpty()) {
            Map.Entry<Integer, Set<BlockPos>> plane = planes.pollLastEntry();
            Map<BlockPos, Integer> levels = new HashMap<>();
            for (BlockPos entry : plane.getValue()) levels.put(entry, 0);
            ArrayDeque<BlockPos> queue = new ArrayDeque<>(plane.getValue());
            while (!queue.isEmpty()) {
                BlockPos cell = queue.remove();
                int level = levels.get(cell);
                Boolean temporary = floors.get(cell.add(0, -1, 0));
                if (temporary != null && level < MAX_LEVEL) {
                    for (Direction side : SIDES) {
                        BlockPos next = cell.offset(side);
                        if (levels.containsKey(next) || Boolean.FALSE.equals(floors.get(next))) continue;
                        levels.put(next, level + 1);
                        queue.add(next);
                    }
                }
                if (Boolean.FALSE.equals(temporary)) continue;
                int y = plane.getKey() - 1;
                while (y >= lowest && !floors.containsKey(new BlockPos(cell.getX(), y - 1, cell.getZ()))) y--;
                if (y >= lowest) {
                    planes.computeIfAbsent(y, key -> new LinkedHashSet<>())
                            .add(new BlockPos(cell.getX(), y, cell.getZ()));
                } else {
                    columns.add(new BlockPos(cell.getX(), 0, cell.getZ()));
                }
            }
        }
        return columns;
    }

    // ---------------------------------------------------------------- the way up (green)

    /**
     * From where you stand: straight up as far as needed, then a staircase or bridge that ends next to the platform. You
     * usually come from a bridge, never from right under it.
     */
    private List<BlockPos> climb(Plan target) {
        if (!mc.player.onGround) return target.climb;
        BlockPos center = target.center;
        BlockPos stand = standingOn();
        List<BlockPos> best = new ArrayList<>();
        int bestWalk = Integer.MAX_VALUE, rise = center.getY() - stand.getY();
        if (rise < 0) return best;
        int out = target.rushed ? 2 : (int) this.size.getInput() + 2;
        for (Direction side : SIDES) {
            BlockPos end = center.add(side.getOffsetX() * out, 0, side.getOffsetZ() * out);
            int walk = Math.abs(end.getX() - stand.getX()) + Math.abs(end.getZ() - stand.getZ());
            if (walk >= bestWalk || target.line.contains(end.add(0, 1, 0))) continue;
            bestWalk = walk;
            best = staircase(stand, end, walk, rise, side.getOffsetZ() != 0);
        }
        best.removeIf(WaterHelper::solid);
        return best;
    }

    /** The block that carries you, also while you hang over its edge. */
    private static BlockPos standingOn() {
        BlockPos best = new BlockPos(mc.player.x, mc.player.y - .5, mc.player.z);
        if (solid(best)) return best;
        double bestDistance = Double.MAX_VALUE;
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                BlockPos pos = new BlockPos(mc.player.x + dx * .3, mc.player.y - .5, mc.player.z + dz * .3);
                double distance = pos.squaredDistanceToCenter(mc.player.x, pos.getY() + .5, mc.player.z);
                if (distance >= bestDistance || !solid(pos)) continue;
                bestDistance = distance;
                best = pos;
            }
        }
        return best;
    }

    private static List<BlockPos> staircase(BlockPos stand, BlockPos end, int walk, int rise, boolean zFirst) {
        List<BlockPos> blocks = new ArrayList<>();
        int x = stand.getX(), y = stand.getY(), z = stand.getZ();
        for (; rise > walk; rise--) blocks.add(new BlockPos(x, ++y, z));
        // Going up, stay out from under the platform: first to the side it ends at.
        boolean around = rise > 0;
        for (; walk > 0; walk--) {
            int dx = end.getX() - x, dz = end.getZ() - z;
            boolean alongX = around ? dx != 0 && (!zFirst || dz == 0) : Math.abs(dx) >= Math.abs(dz);
            if (alongX) x += Integer.signum(dx);
            else z += Integer.signum(dz);
            blocks.add(new BlockPos(x, y, z));
            if (rise > 0) {
                blocks.add(new BlockPos(x, ++y, z));
                rise--;
            }
        }
        return blocks;
    }

    /**
     * The bridge or tower you stand on counts as yours, also when a teammate built it or you enabled this later. Anything
     * bigger is terrain. True when that's news: the plan avoided those blocks until now.
     */
    private boolean claimBridge() {
        if (!mc.player.onGround) return false;
        BlockPos start = standingOn();
        int lowest = Math.max(this.defenseTop + 3, start.getY() - 10);
        if (!solid(start) || start.getY() < lowest) return false;
        Set<BlockPos> found = new LinkedHashSet<>();
        Deque<BlockPos> queue = new ArrayDeque<>();
        found.add(start);
        queue.add(start);
        while (!queue.isEmpty()) {
            BlockPos pos = queue.remove();
            for (Direction side : Direction.values()) {
                BlockPos next = pos.offset(side);
                if (next.getY() < lowest
                        || Math.abs(next.getX() - start.getX()) > 16
                        || Math.abs(next.getZ() - start.getZ()) > 16
                        || !solid(next)
                        || !found.add(next)) continue;
                if (found.size() > 120) return false;
                queue.add(next);
            }
        }
        return this.mine.addAll(found);
    }

    private boolean ground(BlockPos pos) {
        return solid(pos) && !this.mine.contains(pos);
    }

    // ---------------------------------------------------------------- what to show right now

    private void updateMarks(boolean hasBucket) {
        this.clearMarks();
        if (this.bed == null) return;
        if (this.activeSource != null && !isSource(this.activeSource)) {
            this.waterGone();
            if (this.plan == null) return;
        }
        if (this.activeSource == null && this.plan != null && isSource(this.plan.source))
            this.activeSource = this.plan.source;
        boolean flowing = this.activeSource != null;
        if (!flowing && !hasBucket) return;

        if (this.plan != null) {
            for (BlockPos pos : this.plan.floors.keySet()) {
                if (solid(pos)) this.placed.add(pos);
                // You started breaking the platform: don't ask for it back.
                else if (this.placed.remove(pos) && flowing && this.plan.platform.contains(pos) && this.filled())
                    this.removing = true;
            }
            if (!flowing) this.markBuild();
            else if (!this.removing && this.markFlow()) this.removing = true;
            if (flowing && this.removing) this.finished.add(this.activeSource);
        }
        if (flowing && (this.removing || this.plan == null)) this.markRemovals();
    }

    /**
     * Someone removed the water (or the server didn't accept it). Only if everything still stands it can go right back,
     * otherwise start over from where you are now.
     */
    private void waterGone() {
        BlockPos gone = this.activeSource;
        // Further away it may only be unloaded.
        if (Math.abs(gone.getX() - mc.player.x) < 40 && Math.abs(gone.getZ() - mc.player.z) < 40)
            this.finished.remove(gone);
        if (this.plan == null || !this.standing()) {
            this.clearPlan();
            return;
        }
        this.activeSource = null;
        this.removing = false;
        this.warned = false;
        this.scanIn = 0;
        this.plan.climb = this.climb(this.plan);
    }

    private boolean standing() {
        if (!this.plan.line.isEmpty() && !solid(this.plan.line.get(0))) return false;
        for (BlockPos pos : this.plan.platform) if (!solid(pos)) return false;
        return true;
    }

    /**
     * Blocks that touch the platform from the side or stand on it: the water would flow onto those instead of falling
     * off, or be stopped by them.
     */
    private Set<BlockPos> touching(Plan target) {
        Set<BlockPos> found = new LinkedHashSet<>();
        for (BlockPos pos : target.platform) {
            BlockPos above = pos.add(0, 1, 0);
            this.addOther(target, above, found);
            for (Direction side : SIDES) {
                this.addOther(target, pos.offset(side), found);
                this.addOther(target, above.offset(side), found);
            }
        }
        return found;
    }

    private void addOther(Plan target, BlockPos pos, Set<BlockPos> found) {
        if (!target.floors.containsKey(pos) && solid(pos)) found.add(pos);
    }

    private boolean markTouching() {
        Set<BlockPos> touching = this.touching(this.plan);
        for (BlockPos pos : touching) this.mark(pos, RED, true);
        return !touching.isEmpty();
    }

    /** Everything before the water: one step at a time, so there's only one thing to do on screen. */
    private void markBuild() {
        Plan plan = this.plan;
        int offset = plan.climb.isEmpty() ? 1 : 2;
        this.mark(plan.source, BLUE, false);
        if (!plan.climb.isEmpty() && this.climbing()) {
            int next = plan.climb.size();
            while (next > 0 && !solid(plan.climb.get(next - 1))) next--;
            if (next < plan.climb.size()) {
                this.step(1, "Climb", "Build up to the water spot");
                for (int i = next; i < plan.climb.size(); i++) this.mark(plan.climb.get(i), GREEN, i == next);
                return;
            }
        }
        if (!plan.built) {
            for (int i = 0; i < plan.steps.size(); i++) {
                Step step = plan.steps.get(i);
                boolean missing = false, reachable = reachable(step);
                for (BlockPos pos : step.blocks) {
                    if (solid(pos)) continue;
                    missing = true;
                    this.mark(pos, ORANGE, !reachable || attached(pos));
                }
                if (missing) {
                    this.step(i + offset, "Build", step.text);
                    return;
                }
                // Right after the platform, you're still standing on it then.
                if (step.blocks == plan.platform && this.markTouching()) {
                    this.step(i + offset, "Clear", "Break the red blocks touching the platform");
                    return;
                }
            }
            plan.built = true;
        }
        if (this.markTouching()) {
            this.step(plan.steps.size() + offset, "Clear", "Break the red blocks touching the platform");
            return;
        }
        BlockPos blocker = this.blocker(0);
        if (blocker != null) {
            this.step(plan.steps.size() + offset, "Water", "Break the red block, then place the water");
            this.mark(blocker, RED, true);
            return;
        }
        this.step(plan.steps.size() + offset, "Water", "Place the water");
        this.mark(plan.source, BLUE, true);
    }

    /** True once the water is everywhere it should be. */
    private boolean markFlow() {
        int number = this.plan.steps.size() + (this.plan.climb.isEmpty() ? 1 : 2);
        if (!this.filled()) {
            this.step(number + 1, "Line", this.markLine());
            return false;
        }
        if (this.markTouching()) {
            this.step(number, "Clear", "Break the red blocks touching the platform");
            return false;
        }
        boolean missing = false, dry = false;
        for (BlockPos pos : this.plan.platform) {
            BlockPos above = pos.add(0, 1, 0);
            if (!solid(pos)) {
                missing = true;
                this.mark(pos, ORANGE, attached(pos));
            } else if (!isWater(above) && !this.plan.floors.containsKey(above)) {
                dry = true;
            }
        }
        // Water takes the shortest way off, a tile that's left over from a bigger platform can stay dry.
        if (!dry || missing) this.drySince = 0;
        else if (this.drySince == 0) this.drySince = System.currentTimeMillis();
        else if (System.currentTimeMillis() - this.drySince > STUCK_MS) return true;
        if (missing || dry)
            this.step(
                    number + (this.plan.line.isEmpty() ? 0 : 1),
                    "Wait",
                    missing ? "Finish the platform" : "Wait for the water");
        return !missing && !dry;
    }

    /** The water is at the end of the line. */
    private boolean filled() {
        List<BlockPos> line = this.plan.line;
        for (BlockPos pos : line) if (!solid(pos) || !isWater(pos.add(0, 1, 0))) return false;
        return true;
    }

    /**
     * Water always runs to the nearest drop, so on a finished 1-wide line it only falls off the sides. It does move on
     * when the next block is missing at the moment the block under the water gets placed (that's what updates it).
     */
    private String markLine() {
        List<BlockPos> line = this.plan.line;
        int i = 0;
        while (solid(line.get(i)) && isWater(line.get(i).add(0, 1, 0))) i++;
        BlockPos pos = line.get(i);
        boolean wet = isWater(pos.add(0, 1, 0)), there = solid(pos);
        int state = i * 4 + (wet ? 2 : 0) + (there ? 1 : 0);
        if (state != this.flowState) {
            this.flowState = state;
            this.flowSince = System.currentTimeMillis();
        }
        if (wet) {
            BlockPos blocker = this.blocker(i);
            if (blocker != null) {
                this.mark(blocker, RED, true);
                this.mark(pos, ORANGE, false);
                return "Break the red block";
            }
            if (!attached(pos)) {
                for (Direction side : SIDES) {
                    BlockPos support = pos.offset(side);
                    if (!this.plan.dry.contains(support)) continue;
                    this.mark(support, ORANGE, true);
                    this.mark(pos, ORANGE, false);
                    return "Place the orange block";
                }
            }
            this.mark(pos, ORANGE, true);
            return "Place the orange block";
        }
        if (i == 0) return "Wait for the water";
        BlockPos previous = line.get(i - 1);
        if (there && previous.getY() == pos.getY()) {
            this.mark(pos, RED, true);
            return "Break the red block";
        }
        if (System.currentTimeMillis() - this.flowSince > STUCK_MS) {
            this.mark(previous, RED, true);
            return "Water is stuck: break the red block and put it back";
        }
        if (!there) this.mark(pos, ORANGE, false);
        return "Wait for the water";
    }

    /** The block that has to be gone before block {@code i} of the line is placed under the water. */
    private BlockPos blocker(int i) {
        List<BlockPos> line = this.plan.line;
        if (i + 1 >= line.size()) return null;
        BlockPos next = line.get(i + 1);
        // After a step down the water lands on the next block, so it's the one after that.
        if (next.getY() < line.get(i).getY()) return this.blocker(i + 1);
        return solid(next) ? next : null;
    }

    private void step(int number, String info, String text) {
        int total = this.plan == null
                ? 0
                : this.plan.steps.size() + (this.plan.climb.isEmpty() ? 2 : 3) + (this.plan.line.isEmpty() ? 0 : 1);
        this.stepInfo = info;
        this.step = (total == 0 ? "" : "§7" + Math.min(number, total) + "/" + total + " ") + "§f" + text;
    }

    /** There's something to place the blocks of this step against. */
    private static boolean reachable(Step step) {
        for (BlockPos pos : step.blocks) if (solid(pos) || attached(pos)) return true;
        return false;
    }

    private static boolean attached(BlockPos pos) {
        for (Direction side : Direction.values()) if (solid(pos.offset(side))) return true;
        return false;
    }

    private void markRemovals() {
        Set<BlockPos> remove = new LinkedHashSet<>();
        if (this.plan != null) {
            for (Map.Entry<BlockPos, Boolean> floor : this.plan.floors.entrySet()) {
                if (floor.getValue() && !this.plan.platform.contains(floor.getKey()) && solid(floor.getKey()))
                    remove.add(floor.getKey());
            }
            // The platform catches what falls off the line, so the line goes first.
            boolean lineGone = remove.isEmpty();
            for (BlockPos pos : this.plan.platform) {
                if (!this.plan.floors.get(pos) || !solid(pos)) continue;
                if (lineGone) remove.add(pos);
                else this.mark(pos, ORANGE, false);
            }
        }
        // Automatic still needs its bridge until everything else is gone.
        boolean bridgeLater = this.running && !remove.isEmpty();
        Set<BlockPos> first = new HashSet<>(remove);
        for (BlockPos pos : this.mine) {
            if ((this.plan == null || !this.plan.floors.containsKey(pos))
                    && solid(pos)
                    && this.spongeReach(pos, this.activeSource, true)) remove.add(pos);
        }
        // Automatic only cleans up its own work.
        if (this.markAll.isToggled() && !this.running) {
            for (BlockPos pos : this.solids) {
                if ((this.plan == null || !this.plan.floors.containsKey(pos))
                        && solid(pos)
                        && this.spongeReach(pos, this.activeSource, true)) remove.add(pos);
            }
        }
        if (!remove.isEmpty()) this.step(Integer.MAX_VALUE, "Remove", "Break the red blocks");
        BlockPos standing = new BlockPos(mc.player.x, mc.player.y - .5, mc.player.z);
        for (BlockPos pos : remove) {
            // Automatic knows by itself when that one can go.
            boolean last = !this.running && remove.size() > 1 && pos.equals(standing);
            boolean now = !last && (!bridgeLater || first.contains(pos));
            this.mark(pos, last ? ORANGE : RED, now);
        }
    }

    private void mark(BlockPos pos, int color, boolean filled) {
        this.marks.add(new Mark(pos, color, filled));
    }

    @SubscribeEvent
    public void onRender(RenderWorldLastEvent event) {
        if (!Utils.nullCheck() || this.world != mc.world) return;
        for (Mark mark : this.marks) RenderUtils.renderBlock(mark.pos, mark.color, true, mark.filled);
    }

    @SubscribeEvent
    public void onRenderTick(RenderTickEvent event) {
        if (event.phase != Phase.END
                || !Utils.nullCheck()
                || mc.screen != null
                || this.world != mc.world
                || !this.stepText.isToggled()
                || this.step.isEmpty()) return;
        Window window = new Window(mc);
        mc.textRenderer.drawWithShadow(
                this.step,
                window.getWidth() / 2F - mc.textRenderer.getWidth(this.step) / 2F,
                window.getHeight() / 2F + 30,
                -1);
    }

    // ---------------------------------------------------------------- helpers

    /** Horizontal distance to the bed, diagonals count as 1. */
    private int bedDistance(BlockPos pos) {
        int best = Integer.MAX_VALUE;
        for (BlockPos half : this.bed) {
            best = Math.min(best, Math.max(Math.abs(pos.getX() - half.getX()), Math.abs(pos.getZ() - half.getZ())));
        }
        return best;
    }

    private static int countBlocks() {
        if (mc.player.abilities.creativeMode) return Integer.MAX_VALUE;
        int count = 0;
        for (ItemStack stack : mc.player.inventory.items) {
            if (stack != null && stack.getItem() instanceof BlockItem && Utils.canBePlaced((BlockItem) stack.getItem()))
                count += stack.size;
        }
        return count;
    }

    static boolean solid(BlockPos pos) {
        Material material = mc.world.getBlockState(pos).getBlock().getMaterial();
        return material.blocksMovement() && !material.isReplaceable();
    }

    private static boolean isWater(BlockPos pos) {
        return mc.world.getBlockState(pos).getBlock().getMaterial() == Material.WATER;
    }

    private static boolean isSource(BlockPos pos) {
        return SharedBlockHighlightCache.isWaterSource(mc.world.getBlockState(pos));
    }

    private static final class Plan {
        final BlockPos source;
        /** Which half of the bed it's centered on. */
        final int half;

        /** What the water flows over from the source to the bed. Empty when the water sits above the bed. */
        final List<BlockPos> line = new ArrayList<>();

        final Set<BlockPos> platform = new LinkedHashSet<>();
        /** Blocks that only hold up or lead to the others, no water on them. */
        final Set<BlockPos> dry = new LinkedHashSet<>();
        /** Every block of the plan; true = has to be removed again. */
        final Map<BlockPos, Boolean> floors = new LinkedHashMap<>();
        /** What to build before the water, in order. */
        final List<Step> steps = new ArrayList<>();

        List<BlockPos> climb = Collections.emptyList();
        BlockPos center;
        boolean built;
        /** Cut down to the small platform because an enemy came close. */
        boolean rushed;

        /** A plain sponge couldn't reach the source when this was planned. */
        boolean safe;

        double score;

        Plan(BlockPos source, int half) {
            this.source = source;
            this.half = half;
        }
    }

    private static final class Step {
        final String text;
        final Set<BlockPos> blocks;

        Step(String text, Set<BlockPos> blocks) {
            this.text = text;
            this.blocks = blocks;
        }
    }

    private static final class Mark {
        final BlockPos pos;
        final int color;
        final boolean filled;

        Mark(BlockPos pos, int color, boolean filled) {
            this.pos = pos;
            this.color = color;
            this.filled = filled;
        }
    }
}
