package pool.party.feral.module.impl.player;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;
import net.minecraft.block.Block;
import net.minecraft.block.Blocks;
import net.minecraft.block.material.Material;
import net.minecraft.block.state.BlockState;
import net.minecraft.client.entity.living.player.LocalClientPlayerEntity;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.item.BlockItem;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.resource.Identifier;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.HitResult;
import net.minecraft.world.chunk.WorldChunk;
import pool.party.feral.event.PreUpdateEvent;
import pool.party.feral.helper.RotationHelper;
import pool.party.feral.mixin.impl.accessor.IAccessorMinecraft;
import pool.party.feral.module.Module;
import pool.party.feral.module.ModuleManager;
import pool.party.feral.module.setting.Setting;
import pool.party.feral.module.setting.impl.ButtonSetting;
import pool.party.feral.module.setting.impl.GroupSetting;
import pool.party.feral.module.setting.impl.ItemListSetting;
import pool.party.feral.module.setting.impl.SliderSetting;
import pool.party.feral.platform.ornithe.ForgeEvents.EventPriority;
import pool.party.feral.platform.ornithe.ForgeEvents.RenderWorldLastEvent;
import pool.party.feral.platform.ornithe.ForgeEvents.SubscribeEvent;
import pool.party.feral.utility.BlockUtils;
import pool.party.feral.utility.BuilderPlacer;
import pool.party.feral.utility.RenderUtils;
import pool.party.feral.utility.RotationUtils;
import pool.party.feral.utility.SharedBlockHighlightCache;
import pool.party.feral.utility.Utils;

/** Hard-style source-water detection using Feral's regular view and block interaction helpers. */
public final class WaterDrain extends Module {
    // Water Helper plans around the same limits.
    static final int DRAIN_MARGIN = 4;
    static final int MAX_SUPPORT = 3;
    private static final int VISUAL_RANGE = 32;
    private static final Direction[] FACES = Direction.values();
    private final SliderSetting fov = new SliderSetting("FOV", "", 180, 30, 360, 1);
    private final SliderSetting smoothing = new SliderSetting("Smoothing", "%", 86, 0, 100, 1) {
        @Override
        public void loadProfile(JsonObject data) {
            JsonElement old = data.has("Speed") ? data.get("Speed") : data.get("Snapback speed");
            if (!data.has(this.getProfileKey())
                    && old != null
                    && old.isJsonPrimitive()
                    && old.getAsJsonPrimitive().isNumber()) {
                this.setValue(100 * (180 - old.getAsDouble()) / 179);
            } else {
                super.loadProfile(data);
            }
        }
    };
    private final ButtonSetting visualize = new ButtonSetting("Visualize", true);
    private final SliderSetting maxRenders = new SliderSetting("Max renders", 5, 5, 255, 1);
    private final ButtonSetting extend = new ButtonSetting("Extend", true);
    private final ButtonSetting pauseOnException = new ButtonSetting("Pause on exception items", false);
    private final ItemListSetting exceptions = new ItemListSetting("Exception items");
    private final GroupSetting swap = new GroupSetting("Swap");
    private final ButtonSetting autoSwap = new ButtonSetting(swap, "Auto swap", true);
    private final ButtonSetting switchBack = new ButtonSetting(swap, "Switch back when done", true);
    private final List<BlockPos> observed = new ArrayList<>();
    private LocalClientPlayerEntity player;
    private ClientWorld world;
    private BlockPos source, destination, recent;
    private final List<BlockPos> visibleSources = new ArrayList<>();
    private final List<DeclinedFace> declined = new ArrayList<>();
    private BlockPos extendingSource;
    private int supportsUsed;
    private int previewTicks;
    private int supportSlot = -1;
    private float[] aim;
    private boolean returning;

    public WaterDrain() {
        super("Water Drain", category.player);
        for (Setting setting : new Setting[] {
            this.fov,
            this.smoothing,
            this.visualize,
            this.maxRenders,
            this.extend,
            this.pauseOnException,
            this.exceptions,
            this.swap,
            this.autoSwap,
            this.switchBack
        }) this.registerSetting(setting);
        this.exceptions.visible = false;
    }

    @Override
    public void guiUpdate() {
        this.maxRenders.setVisible(this.visualize.isToggled(), this);
        this.exceptions.setVisible(this.pauseOnException.isToggled(), this);
        this.switchBack.setVisible(this.autoSwap.isToggled(), this);
    }

    @Override
    public void onDisable() {
        SharedBlockHighlightCache.get().trackWater(null);
        this.player = null;
        this.world = null;
        this.source = this.destination = this.recent = null;
        this.visibleSources.clear();
        this.extendingSource = null;
        this.supportsUsed = 0;
        this.declined.clear();
        this.aim = null;
        this.observed.clear();
        this.previewTicks = 0;
        this.supportSlot = -1;
        this.returning = false;
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public void onPreUpdate(PreUpdateEvent event) {
        if (this.world != mc.world || this.player != mc.player) {
            this.onDisable();
            this.world = mc.world;
            this.player = mc.player;
        }
        if (this.previewTicks > 0) this.previewTicks--;
        if (!this.declined.isEmpty()) this.declined.removeIf(face -> --face.ticks == 0);
        this.visibleSources.clear();
        if (this.world == null || this.player == null || mc.interactionManager == null) return;
        int selected = this.player.inventory.selectedSlot;
        ItemStack held = this.player.getDisplayItemInHand();
        int drySlot = drySponge(held) ? selected : Utils.findHotbarSlot(WaterDrain::drySponge);
        Vec3d eyes = this.player.getEyePosition(1.0F);
        double reach = mc.interactionManager.getReach();
        RotationHelper rotations = RotationHelper.get();
        boolean canAct = this.ready() && !rotations.isActive();
        boolean ready = drySlot >= 0
                && canAct
                && (drySlot == selected || this.autoSwap.isToggled())
                && (!this.pauseOnException.isToggled() || !this.exceptions.matches(held));
        List<BlockPos> sources = drySlot >= 0 && (ready || this.visualize.isToggled())
                ? this.readSources(eyes, reach, ready)
                : java.util.Collections.emptyList();
        if (!ready) {
            this.aim = null;
            if (canAct) this.returnAim(RotationUtils.serverRotations);
            else this.returning = false;
            return;
        }
        int slot = drySlot;
        float[] from = RotationUtils.serverRotations;
        ItemStack sponge = this.player.inventory.getItem(slot);
        IAccessorMinecraft input = (IAccessorMinecraft) mc;
        if (this.supportSlot >= 0 && this.extend.isToggled() && input.getRightClickDelayTimer() != 0) return;
        HitResult planned = this.supportSlot < 0 && this.aim != null && sources.contains(this.source)
                ? BuilderPlacer.rayTrace(eyes, this.aim[0], this.aim[1])
                : null;
        if (!this.permits(planned, this.destination, sponge)) {
            this.aim = null;
            this.findPlan(eyes, reach, from, sponge, sources);
            if (this.aim != null) planned = BuilderPlacer.rayTrace(eyes, this.aim[0], this.aim[1]);
        }
        if (this.aim == null) {
            this.returnAim(from);
            return;
        }
        boolean extending = this.supportSlot >= 0;
        if (extending) slot = this.supportSlot;
        ItemStack material = this.player.inventory.getItem(slot);

        // The click must hit the chosen face at the angles submitted to the rotation helper.
        if (!this.permits(planned, this.destination, material)) {
            this.aim = null;
            return;
        }
        HitResult hit = BuilderPlacer.rayTrace(eyes, from[0], from[1]);
        boolean aligned = BuilderPlacer.hitsFace(hit, planned.getPos(), planned.face)
                && this.permits(hit, this.destination, material);
        float[] next = aligned ? from : BuilderPlacer.stepTowards(from, this.aim[0], this.aim[1], this.turnSpeed());
        BuilderPlacer.aimPlacement(next);
        this.returning = true;
        if (input.getRightClickDelayTimer() != 0 || (extending ? !supportBlock(material) : !drySponge(material)))
            return;
        if (!aligned) {
            hit = BuilderPlacer.rayTrace(eyes, rotations.getServerYaw(), rotations.getServerPitch());
            if (!BuilderPlacer.hitsFace(hit, planned.getPos(), planned.face)
                    || !this.permits(hit, this.destination, material)) return;
        }
        this.aim = null;
        input.setRightClickDelayTimer(1);
        LocalClientPlayerEntity player = this.player;
        player.inventory.selectedSlot = slot;
        try {
            boolean used = BuilderPlacer.usePlacement(player, material, hit, true);
            if (this.player != player) return;
            if (used) {
                if (extending) {
                    this.supportsUsed++;
                    this.extendingSource = this.source;
                } else {
                    this.extendingSource = null;
                    this.supportsUsed = 0;
                    Set<BlockPos> covered = SharedBlockHighlightCache.get().coveredWater(this.world);
                    for (BlockPos water : this.observed) {
                        if (distance(water, this.destination) <= DRAIN_MARGIN && this.isSource(water))
                            covered.add(water);
                    }
                }
                this.recent = this.destination;
                this.previewTicks = 5;
            } else {
                this.declined.add(new DeclinedFace(hit.getPos(), hit.face));
            }
        } finally {
            if (this.switchBack.isToggled() && player.inventory.selectedSlot == slot) {
                player.inventory.selectedSlot = selected;
            }
        }
    }

    private boolean ready() {
        Clutch clutch = (Clutch) ModuleManager.getModule(Clutch.class);
        return Utils.nullCheck()
                && Utils.tabbedIn()
                && mc.interactionManager != null
                && this.player == mc.getCamera()
                && this.player.isAlive()
                && this.player.abilities.canModifyWorld
                && !this.player.isSpectator()
                && !this.player.isRiding()
                && !this.player.hasItemInUse()
                && !mc.interactionManager.isMiningBlock()
                && (clutch == null || !clutch.isActiveWindow())
                && !mc.options.useKey.isPressed()
                && !Utils.isBindDown(mc.options.useKey)
                && !mc.options.attackKey.isPressed()
                && !Utils.isBindDown(mc.options.attackKey);
    }

    private double turnSpeed() {
        return 180 - 1.79 * this.smoothing.getInput();
    }

    private void returnAim(float[] from) {
        if (!this.returning) return;
        double speed = this.turnSpeed();
        this.returning =
                Math.hypot(MathHelper.wrapDegrees(this.player.yaw - from[0]), this.player.pitch - from[1]) > speed;
        if (this.returning)
            BuilderPlacer.aimPlacement(BuilderPlacer.stepTowards(from, this.player.yaw, this.player.pitch, speed));
    }

    private List<BlockPos> readSources(Vec3d eyes, double reach, boolean eligible) {
        SharedBlockHighlightCache cache = SharedBlockHighlightCache.get();
        cache.trackWater(this.world);
        BlockPos center = new BlockPos(eyes.x, eyes.y, eyes.z);
        int range = (int) Math.ceil(reach), radius = range + DRAIN_MARGIN + 1;
        List<BlockPos> sources = new ArrayList<>();
        this.observed.clear();
        Vec3d look = eligible ? RotationUtils.getVectorForRotation(this.player.pitch, this.player.yaw) : null;
        Set<BlockPos> covered = cache.coveredWater(this.world);
        double cosine = this.fov.getInput() >= 360 ? -1 : Math.cos(Math.toRadians(this.fov.getInput() * .5));
        boolean show = this.visualize.isToggled();
        int limit = (int) this.maxRenders.getInput();
        Comparator<BlockPos> nearest =
                show ? Comparator.comparingDouble(pos -> pos.squaredDistanceToCenter(eyes.x, eyes.y, eyes.z)) : null;
        PriorityQueue<BlockPos> markers = show ? new PriorityQueue<>(nearest.reversed()) : null;
        double cutoff = VISUAL_RANGE * VISUAL_RANGE;
        BlockPos.Mutable pos = new BlockPos.Mutable();
        int scan = show ? Math.max(radius, VISUAL_RANGE) : radius;
        int visualScans = 2;
        for (int cx = (center.getX() - scan) >> 4; cx <= (center.getX() + scan) >> 4; cx++) {
            for (int cz = (center.getZ() - scan) >> 4; cz <= (center.getZ() + scan) >> 4; cz++) {
                if (!this.world.isChunkLoaded(pos.set(cx << 4, 0, cz << 4), false)) continue;
                WorldChunk chunk = this.world.getChunkAt(cx, cz);
                boolean actionChunk = eligible
                        && cx >= ((center.getX() - radius) >> 4)
                        && cx <= ((center.getX() + radius) >> 4)
                        && cz >= ((center.getZ() - radius) >> 4)
                        && cz <= ((center.getZ() + radius) >> 4);
                Set<BlockPos> indexed = cache.cachedWaterSources(chunk);
                if (indexed == null) {
                    if (!actionChunk && visualScans-- <= 0) continue;
                    indexed = cache.waterSources(chunk);
                }
                for (BlockPos water : indexed) {
                    double d = show ? water.squaredDistanceToCenter(eyes.x, eyes.y, eyes.z) : cutoff;
                    boolean mark = show && d < cutoff;
                    boolean nearby = actionChunk
                            && distance(center, water) <= radius
                            && !covered.contains(water)
                            && (ModuleManager.waterHelper == null || !ModuleManager.waterHelper.isOwnWater(water));
                    if ((!nearby && !mark) || !this.isSource(water)) continue;
                    if (mark) {
                        if (markers.size() == limit) markers.remove();
                        markers.add(water);
                        if (markers.size() == limit)
                            cutoff = markers.element().squaredDistanceToCenter(eyes.x, eyes.y, eyes.z);
                    }
                    if (nearby) {
                        this.observed.add(water);
                        if (inView(water, eyes, look, cosine)) sources.add(water);
                    }
                }
            }
        }
        if (markers != null) {
            this.visibleSources.addAll(markers);
            this.visibleSources.sort(nearest);
        }
        return sources;
    }

    private void findPlan(Vec3d eyes, double reach, float[] from, ItemStack sponge, List<BlockPos> sources) {
        this.supportSlot = -1;
        if (sources.isEmpty()) return;
        BlockPos center = new BlockPos(eyes.x, eyes.y, eyes.z);
        int range = (int) Math.ceil(reach);
        if (this.extendingSource != null
                && (distance(center, this.extendingSource) > range + DRAIN_MARGIN + 1
                        || !this.isSource(this.extendingSource))) {
            this.extendingSource = null;
            this.supportsUsed = 0;
        }
        int budget = this.extend.isToggled() && this.autoSwap.isToggled() ? MAX_SUPPORT - this.supportsUsed : 0;
        HitResult current = BuilderPlacer.rayTrace(eyes, from[0], from[1]);
        List<SupportFace> starts = new ArrayList<>();
        double best = Double.POSITIVE_INFINITY;
        if (this.consider(current, from, sources, sponge)) {
            best = manhattan(this.destination, this.source);
            if (best == 0) return;
        }
        for (BlockPos support :
                BlockPos.iterateRegionMutable(center.add(-range, -range, -range), center.add(range, range, range))) {
            if (BlockUtils.dist2PointAABB(eyes, support) > reach * reach || !this.loaded(support)) continue;
            BlockState state = this.world.getBlockState(support);
            if (!this.usableSupport(state.getBlock())) continue;
            Box box = state.getBlock().getCollisionShape(this.world, support, state);
            if (box == null) continue;
            for (Direction face : FACES) {
                BlockPos target = support.offset(face);
                if (!this.loaded(target) || !this.replaceable(target)) continue;
                Vec3d point = facePoint(box, face, eyes);
                if (eyes.squaredDistanceTo(point) > reach * reach) continue;
                BlockPos water = closestSource(target, sources);
                int gap = distance(target, water);
                if (this.aim == null
                        && budget > 0
                        && gap > DRAIN_MARGIN
                        && gap <= DRAIN_MARGIN + budget
                        && stepsToZone(target, sources) <= budget
                        && !this.isSource(target)) {
                    starts.add(new SupportFace(target, face, null, eyes.squaredDistanceTo(point)));
                }
                int separation = manhattan(target, water);
                if (gap > DRAIN_MARGIN || separation >= best || !this.canPlace(target, face, sponge)) continue;
                float[] angles = this.faceAim(eyes, reach, support, face, null);
                if (angles == null) continue;
                double cost = separation
                        + Math.hypot(MathHelper.wrapDegrees(angles[0] - from[0]), angles[1] - from[1]) / 360.0;
                if (cost >= best) continue;
                this.source = water;
                this.destination = target;
                this.aim = angles;
                best = cost;
            }
        }
        if (this.aim == null && !starts.isEmpty()) {
            this.planExtension(starts, sources, eyes, reach, sponge, budget);
        }
    }

    private boolean consider(HitResult hit, float[] angles, List<BlockPos> sources, ItemStack sponge) {
        if (hit == null || hit.type != HitResult.Type.BLOCK) return false;
        BlockPos target = hit.getPos().offset(hit.face);
        if (!this.permits(hit, target, sponge)) return false;
        BlockPos water = closestSource(target, sources);
        if (water == null || distance(water, target) > DRAIN_MARGIN) return false;
        this.source = water;
        this.destination = target;
        this.aim = angles;
        return true;
    }

    private boolean permits(HitResult hit, BlockPos target, ItemStack stack) {
        if (!BuilderPlacer.isPlacementHit(hit, target)
                || this.wasDeclined(hit.getPos(), hit.face)
                || !this.loaded(hit.getPos())
                || !this.loaded(target)) return false;
        return this.usableSupport(this.world.getBlockState(hit.getPos()).getBlock())
                && this.canPlace(target, hit.face, stack)
                && !RotationUtils.isPathBlockedByEntity(this.player.getEyePosition(1.0F), hit.facePos, this.player);
    }

    private boolean canPlace(BlockPos target, Direction face, ItemStack stack) {
        return stack != null
                && stack.getItem() instanceof BlockItem
                && this.replaceable(target)
                && !this.player.getShape().intersects(BuilderPlacer.blockBox(target))
                && this.world.canPlace(((BlockItem) stack.getItem()).getBlock(), target, false, face, null, stack);
    }

    private void planExtension(
            List<SupportFace> starts, List<BlockPos> sources, Vec3d eyes, double reach, ItemStack sponge, int budget) {
        Clutch clutch = (Clutch) ModuleManager.getModule(Clutch.class);
        if (clutch == null) return;
        boolean bedwars = Utils.getBedwarsStatus() == 2;
        ItemListSetting blacklist = null;
        for (Setting setting : clutch.getSettings()) {
            if (setting instanceof ItemListSetting && "Item blacklist".equals(setting.getName())) {
                blacklist = (ItemListSetting) setting;
                break;
            }
        }
        int slot = -1, bestRank = -1, available = 0;
        for (int i = 8; i >= 0; i--) {
            ItemStack stack = this.player.inventory.getItem(i);
            if (!supportBlock(stack) || stack.size <= 0 || blacklist != null && blacklist.matches(stack)) continue;
            Identifier id = (Identifier) Block.REGISTRY.getKey(((BlockItem) stack.getItem()).getBlock());
            int rank = bedwars
                    ? (id == null ? -1 : bedwarsScore(id.getPath()))
                    : (i == this.player.inventory.selectedSlot ? 1 : 0);
            if (rank < 0) continue;
            available += stack.size;
            if (rank > bestRank) {
                slot = i;
                bestRank = rank;
            }
        }
        if (slot < 0) return;
        budget = Math.min(budget, available);
        ItemStack block = this.player.inventory.getItem(slot);
        PriorityQueue<SupportRoute> routes =
                new PriorityQueue<>(Comparator.<SupportRoute>comparingInt(route -> route.score)
                        .thenComparingDouble(route -> route.start.distance));
        Map<BlockPos, SupportFace> seeds = new LinkedHashMap<>();
        for (SupportFace start : starts) {
            SupportFace previous = seeds.get(start.target);
            if (previous != null && previous.distance <= start.distance) continue;
            BlockPos anchor = start.target.offset(start.face.getOpposite());
            float[] angles = this.faceAim(eyes, reach, anchor, start.face, null);
            if (angles != null && this.canPlace(start.target, start.face, block)) {
                seeds.put(start.target, new SupportFace(start.target, start.face, angles, start.distance));
            }
        }
        for (SupportFace seed : seeds.values())
            routes.add(new SupportRoute(seed, java.util.Collections.singletonList(seed.target), sources));
        int best = Integer.MAX_VALUE;
        int bestGap = Integer.MAX_VALUE;
        while (!routes.isEmpty()) {
            SupportRoute route = routes.remove();
            if (route.score > Math.min(best, budget)) break;
            BlockPos end = route.path.get(route.path.size() - 1);
            for (Direction face : FACES) {
                BlockPos next = end.offset(face);
                if (!this.loaded(next) || route.path.contains(next) || !this.replaceable(next)) continue;
                BlockPos water = closestSource(next, sources);
                int gap = distance(water, next);
                int needed = route.path.size();
                if (gap > DRAIN_MARGIN + budget - needed) continue;
                int separation = manhattan(next, water);
                boolean finish = gap <= DRAIN_MARGIN
                        && (needed < best || separation < bestGap)
                        && this.canPlace(next, face, sponge);
                boolean extend = gap > DRAIN_MARGIN
                        && needed + stepsToZone(next, sources) <= Math.min(best, budget)
                        && !this.isSource(next)
                        && this.canPlace(next, face, block);
                if ((!finish && !extend) || this.faceAim(eyes, reach, end, face, route.path) == null) continue;
                if (finish) {
                    best = needed;
                    bestGap = separation;
                    this.supportSlot = slot;
                    this.source = water;
                    this.destination = route.start.target;
                    this.aim = route.start.aim;
                }
                if (!finish && extend) {
                    List<BlockPos> path = new ArrayList<>(route.path);
                    path.add(next);
                    routes.add(new SupportRoute(route.start, path, sources));
                }
            }
        }
    }

    private float[] faceAim(Vec3d eye, double reach, BlockPos support, Direction face, List<BlockPos> path) {
        if (path == null && this.wasDeclined(support, face)) return null;
        Box box = path == null ? BlockUtils.getBlockSelectionBox(support) : BuilderPlacer.blockBox(support);
        if (box == null) return null;
        Vec3d nearest = facePoint(box, face, eye);
        if ((eye.x - nearest.x) * face.getOffsetX()
                        + (eye.y - nearest.y) * face.getOffsetY()
                        + (eye.z - nearest.z) * face.getOffsetZ()
                <= 0) return null;
        float[] angle = this.traceFace(eye, reach, nearest, support, face, path);
        if (angle != null) return angle;
        for (int i = 0; i < 4; i++) {
            double u = (i & 1) == 0 ? .2 : .8, v = i < 2 ? .2 : .8;
            Vec3d sample = new Vec3d(
                    box.minX + (box.maxX - box.minX) * u,
                    box.minY + (box.maxY - box.minY) * (face.getOffsetZ() == 0 ? u : v),
                    box.minZ + (box.maxZ - box.minZ) * v);
            angle = this.traceFace(eye, reach, facePoint(box, face, sample), support, face, path);
            if (angle != null) return angle;
        }
        return null;
    }

    private boolean wasDeclined(BlockPos support, Direction face) {
        for (DeclinedFace rejected : this.declined) {
            if (face == rejected.face && support.equals(rejected.support)) return true;
        }
        return false;
    }

    private static final class DeclinedFace {
        final BlockPos support;
        final Direction face;
        int ticks = 24;

        DeclinedFace(BlockPos support, Direction face) {
            this.support = support;
            this.face = face;
        }
    }

    private float[] traceFace(
            Vec3d eye, double reach, Vec3d point, BlockPos support, Direction face, List<BlockPos> path) {
        if (eye.squaredDistanceTo(point) > reach * reach) return null;
        float[] angle = RotationUtils.getRotationsFromEye(eye, point.x, point.y, point.z);
        HitResult live = BuilderPlacer.rayTrace(eye, angle[0], angle[1]);
        if (path == null)
            return BuilderPlacer.hitsFace(live, support, face)
                            && !RotationUtils.isPathBlockedByEntity(eye, live.facePos, this.player)
                    ? angle
                    : null;
        Vec3d look = RotationUtils.getVectorForRotation(angle[1], angle[0]);
        Vec3d end = eye.add(look.x * reach, look.y * reach, look.z * reach);
        double best = live != null && live.type == HitResult.Type.BLOCK
                ? eye.squaredDistanceTo(live.facePos)
                : Double.POSITIVE_INFINITY;
        BlockPos visible = null;
        HitResult picked = null;
        for (BlockPos placed : path) {
            HitResult hit = BuilderPlacer.blockBox(placed).clip(eye, end);
            if (hit != null && eye.squaredDistanceTo(hit.facePos) < best) {
                best = eye.squaredDistanceTo(hit.facePos);
                visible = placed;
                picked = hit;
            }
        }
        return support.equals(visible)
                        && picked.face == face
                        && !RotationUtils.isPathBlockedByEntity(eye, picked.facePos, this.player)
                ? angle
                : null;
    }

    private static final class SupportFace {
        final BlockPos target;
        final Direction face;
        final float[] aim;
        final double distance;

        SupportFace(BlockPos target, Direction face, float[] aim, double distance) {
            this.target = target;
            this.face = face;
            this.aim = aim;
            this.distance = distance;
        }
    }

    private static final class SupportRoute {
        final SupportFace start;
        final List<BlockPos> path;
        final int score;

        SupportRoute(SupportFace start, List<BlockPos> path, List<BlockPos> sources) {
            this.start = start;
            this.path = path;
            BlockPos end = path.get(path.size() - 1);
            this.score = path.size() + stepsToZone(end, sources) - 1;
        }
    }

    private static int manhattan(BlockPos a, BlockPos b) {
        return Math.abs(a.getX() - b.getX()) + Math.abs(a.getY() - b.getY()) + Math.abs(a.getZ() - b.getZ());
    }

    // Each step attaches to one face. At a corner, both axes must reach the cube.
    private static int stepsToZone(BlockPos pos, List<BlockPos> sources) {
        int best = Integer.MAX_VALUE;
        for (BlockPos source : sources) best = Math.min(best, stepsToZone(pos, source));
        return best;
    }

    static int stepsToZone(BlockPos pos, BlockPos source) {
        return Math.max(0, Math.abs(pos.getX() - source.getX()) - DRAIN_MARGIN)
                + Math.max(0, Math.abs(pos.getY() - source.getY()) - DRAIN_MARGIN)
                + Math.max(0, Math.abs(pos.getZ() - source.getZ()) - DRAIN_MARGIN);
    }

    private static BlockPos closestSource(BlockPos point, List<BlockPos> sources) {
        BlockPos best = null;
        int distance = Integer.MAX_VALUE;
        for (BlockPos source : sources) {
            int gap = distance(source, point);
            if (gap < distance) {
                best = source;
                distance = gap;
            }
        }
        return best;
    }

    private static int distance(BlockPos a, BlockPos b) {
        return Math.max(
                Math.abs(a.getX() - b.getX()), Math.max(Math.abs(a.getY() - b.getY()), Math.abs(a.getZ() - b.getZ())));
    }

    private static boolean supportBlock(ItemStack stack) {
        return BuilderPlacer.isFullBlock(stack) && stack.getItem() != Item.byBlock(Blocks.SPONGE);
    }

    // Clutch's Bed Wars material order; do not consume sponges or use blocks that cannot be reliable supports.
    private static int bedwarsScore(String id) {
        switch (id) {
            case "obsidian":
                return 0;
            case "end_stone":
                return 1;
            case "planks":
            case "log":
            case "log2":
                return 2;
            case "glass":
            case "stained_glass":
                return 3;
            case "hardened_clay":
            case "stained_hardened_clay":
                return 4;
            case "stone":
            case "wool":
                return 5;
            default:
                return -1;
        }
    }

    private static Vec3d facePoint(Box box, Direction face, Vec3d eye) {
        return new Vec3d(
                onFace(box.minX, box.maxX, face.getOffsetX(), eye.x),
                onFace(box.minY, box.maxY, face.getOffsetY(), eye.y),
                onFace(box.minZ, box.maxZ, face.getOffsetZ(), eye.z));
    }

    private boolean usableSupport(Block block) {
        return block.getMaterial().blocksMovement()
                && !block.getMaterial().isReplaceable()
                && (this.player.isSneaking() || !BlockUtils.isInteractable(block));
    }

    private boolean replaceable(BlockPos target) {
        Material material = this.world.getBlockState(target).getBlock().getMaterial();
        return material != Material.LAVA && material.isReplaceable();
    }

    private boolean loaded(BlockPos pos) {
        return pos.getY() >= 0
                && pos.getY() < 256
                && this.world.isChunkLoaded(pos, false)
                && this.world.getWorldBorder().contains(pos);
    }

    private boolean isSource(BlockPos pos) {
        return this.loaded(pos) && SharedBlockHighlightCache.isWaterSource(this.world.getBlockState(pos));
    }

    private static boolean drySponge(ItemStack stack) {
        return stack != null
                && stack.size > 0
                && stack.getMetadata() == 0
                && stack.getItem() == Item.byBlock(Blocks.SPONGE);
    }

    private static double onFace(double min, double max, int normal, double eye) {
        return normal > 0
                ? max
                : normal < 0 ? min : MathHelper.clamp(eye, min + (max - min) * .001, max - (max - min) * .001);
    }

    private static boolean inView(BlockPos pos, Vec3d eyes, Vec3d look, double cosine) {
        if (cosine == -1) return true;
        double dx = pos.getX() + .5 - eyes.x, dy = pos.getY() + .5 - eyes.y, dz = pos.getZ() + .5 - eyes.z;
        return dx * look.x + dy * look.y + dz * look.z >= cosine * Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    @SubscribeEvent
    public void onRender(RenderWorldLastEvent event) {
        if (!this.visualize.isToggled() || this.world != mc.world || this.player != mc.player) return;
        BlockPos shown = this.aim != null ? this.destination : this.previewTicks > 0 ? this.recent : null;
        int count = Math.min(this.visibleSources.size(), (int) this.maxRenders.getInput());
        for (int i = count - 1; i >= 0; i--) {
            BlockPos water = this.visibleSources.get(i);
            if (this.isSource(water)) {
                RenderUtils.renderBlock(water, 0x3CB33636, true, true);
                if (water.equals(shown)) shown = null;
            }
        }
        if (shown != null) RenderUtils.renderBlock(shown, 0xFFFFC107, true, false);
    }
}
