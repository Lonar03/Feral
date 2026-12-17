package pool.party.feral.module.impl.render;

import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.io.PrintWriter;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import net.minecraft.block.state.BlockState;
import net.minecraft.client.Minecraft;
import net.minecraft.entity.Entity;
import net.minecraft.entity.PrimedTntEntity;
import net.minecraft.entity.projectile.EggEntity;
import net.minecraft.entity.projectile.EnderPearlEntity;
import net.minecraft.entity.projectile.FireballEntity;
import net.minecraft.network.packet.Packet;
import net.minecraft.network.packet.s2c.play.BlockUpdateS2CPacket;
import net.minecraft.network.packet.s2c.play.BlocksUpdateS2CPacket;
import net.minecraft.network.packet.s2c.play.ExplosionS2CPacket;
import net.minecraft.network.packet.s2c.play.PlayerMoveS2CPacket;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.HitResult;
import pool.party.feral.FeralFiles;
import pool.party.feral.helper.LocrawHelper;
import pool.party.feral.utility.ExplosionPredictor;
import pool.party.feral.utility.HypixelMaps;
import pool.party.feral.utility.ProjectileTrajectoryRenderer;
import pool.party.feral.utility.Utils;

/**
 * TEMPORARY: logs Trajectories' predictions next to what the server really did, to tune the Result option. Writes to
 * feral/debug/trajectories-*.log and prints a short summary in chat. Delete this class and the "Debug log" setting once
 * the numbers are known.
 */
final class TrajectoriesDebug {
    private static final Minecraft mc = Minecraft.getInstance();
    private static final int KEEP_REMOVED_TICKS = 40;
    private static final int EGG_REPORT_DELAY = 15;
    private static final int WATCH_AFTER_EXPLOSION_TICKS = 10;
    private static final double WATCH_RADIUS = 8.0;
    private final Trajectories owner;
    private final Map<Integer, Tracked> tracked = new HashMap<>();
    private final ConcurrentLinkedQueue<BlockChange> blockChanges = new ConcurrentLinkedQueue<>();
    private final ConcurrentLinkedQueue<Vec3d> teleports = new ConcurrentLinkedQueue<>();
    private final List<Watch> watches = new ArrayList<>();
    private PrintWriter writer;
    private int tick;

    TrajectoriesDebug(Trajectories owner) {
        this.owner = owner;
    }

    /** An explosion prediction and how many ticks until it happens. */
    static final class Prediction {
        final ExplosionPredictor.Result result;
        final int ticksLeft;
        final String hit;

        Prediction(ExplosionPredictor.Result result, int ticksLeft, String hit) {
            this.result = result;
            this.ticksLeft = ticksLeft;
            this.hit = hit;
        }
    }

    private static final class Tracked {
        final Entity entity;
        final String kind;
        final int firstTick;
        final Vec3d firstPos;
        final Vec3d firstVelocity;
        final boolean ours;
        int removedTick = -1;
        Vec3d lastPos;
        Vec3d lastVelocity;
        // Explosions: the first and the latest prediction.
        ExplosionPredictor.Result firstResult;
        ExplosionPredictor.Result lastResult;
        int firstExplodeTick = -1;
        int lastExplodeTick = -1;
        int lastPredictedAt = -1;
        Map<BlockPos, String> lastNames = new HashMap<>();
        // Pearls.
        Vec3d firstLanding;
        Vec3d lastLanding;
        String firstPearlInfo;
        String firstHit;
        boolean teleportMatched;
        final Vec3d playerAtThrow = new Vec3d(mc.player.x, mc.player.y, mc.player.z);
        // Eggs.
        final List<Vec3d> path = new ArrayList<>();
        final List<int[]> pathTicks = new ArrayList<>();
        final List<Object[]> placed = new ArrayList<>();
        boolean reported;

        Tracked(Entity entity, String kind, int tick, boolean ours) {
            this.entity = entity;
            this.kind = kind;
            this.firstTick = tick;
            this.firstPos = new Vec3d(entity.x, entity.y, entity.z);
            this.firstVelocity = new Vec3d(entity.velocityX, entity.velocityY, entity.velocityZ);
            this.ours = ours;
            this.lastPos = this.firstPos;
            this.lastVelocity = this.firstVelocity;
        }
    }

    private static final class BlockChange {
        final BlockPos pos;
        final String state;

        BlockChange(BlockPos pos, String state) {
            this.pos = pos;
            this.state = state;
        }
    }

    /** Block updates near an explosion for a few ticks after it (to see blocks removed or restored separately). */
    private static final class Watch {
        final Vec3d center;
        final int untilTick;
        final List<String> lines = new ArrayList<>();

        Watch(Vec3d center, int untilTick) {
            this.center = center;
            this.untilTick = untilTick;
        }
    }

    void clear() {
        this.tracked.clear();
        this.watches.clear();
        this.blockChanges.clear();
        this.teleports.clear();
        if (this.writer != null) {
            this.writer.close();
            this.writer = null;
        }
    }

    /** Network thread. */
    void onPacket(Packet<?> packet) {
        if (packet instanceof BlockUpdateS2CPacket) {
            BlockUpdateS2CPacket update = (BlockUpdateS2CPacket) packet;
            this.blockChanges.add(new BlockChange(update.getPos(), String.valueOf(update.getBlockState())));
        } else if (packet instanceof BlocksUpdateS2CPacket) {
            for (BlocksUpdateS2CPacket.BlockUpdate update : ((BlocksUpdateS2CPacket) packet).getUpdates()) {
                this.blockChanges.add(new BlockChange(update.getBlockPos(), String.valueOf(update.getBlockState())));
            }
        } else if (packet instanceof PlayerMoveS2CPacket) {
            PlayerMoveS2CPacket move = (PlayerMoveS2CPacket) packet;
            if (move.getRelativeArgs() == null || move.getRelativeArgs().isEmpty()) {
                this.teleports.add(new Vec3d(move.getX(), move.getY(), move.getZ()));
            }
        }
    }

    /** Client tick end. */
    void tick() {
        if (!Utils.nullCheck() || mc.world == null) {
            return;
        }

        this.tick++;
        Set<Integer> seen = new HashSet<>();
        for (Entity entity : mc.world.entities) {
            String kind = entity instanceof FireballEntity
                    ? "FIREBALL"
                    : entity instanceof PrimedTntEntity
                            ? "TNT"
                            : entity instanceof EnderPearlEntity ? "PEARL" : entity instanceof EggEntity ? "EGG" : null;
            if (kind == null || entity.removed) {
                continue;
            }

            seen.add(entity.getNetworkId());
            Tracked t = this.tracked.get(entity.getNetworkId());
            if (t == null || t.entity != entity) {
                double eyeDistance =
                        entity.squaredDistanceTo(mc.player.x, mc.player.y + mc.player.getEyeHeight(), mc.player.z);
                t = new Tracked(entity, kind, this.tick, eyeDistance < 9.0 && entity.ticks <= 3);
                this.tracked.put(entity.getNetworkId(), t);
            }

            t.lastPos = new Vec3d(entity.x, entity.y, entity.z);
            t.lastVelocity = new Vec3d(entity.velocityX, entity.velocityY, entity.velocityZ);
            this.predict(t);
        }

        for (Tracked t : this.tracked.values()) {
            if (t.removedTick < 0 && !seen.contains(t.entity.getNetworkId())) {
                t.removedTick = this.tick;
            }
        }

        this.handleBlockChanges();
        this.handleTeleports();
        Iterator<Tracked> it = this.tracked.values().iterator();
        while (it.hasNext()) {
            Tracked t = it.next();
            int reportDelay = t.entity instanceof EggEntity ? EGG_REPORT_DELAY : 2;
            if (t.removedTick >= 0 && this.tick - t.removedTick >= reportDelay && !t.reported) {
                this.reportGone(t);
                t.reported = true;
            }

            if (t.removedTick >= 0 && this.tick - t.removedTick > KEEP_REMOVED_TICKS) {
                it.remove();
            }
        }

        Iterator<Watch> watchIt = this.watches.iterator();
        while (watchIt.hasNext()) {
            Watch watch = watchIt.next();
            if (this.tick > watch.untilTick) {
                this.log("  block updates within " + (int) WATCH_RADIUS + " of " + fmt(watch.center) + " in the "
                        + WATCH_AFTER_EXPLOSION_TICKS + " ticks after: " + (watch.lines.isEmpty() ? "none" : ""));
                for (String line : watch.lines) {
                    this.log("    " + line);
                }

                watchIt.remove();
            }
        }
    }

    private void predict(Tracked t) {
        if (t.entity instanceof EggEntity) {
            t.path.add(t.lastPos);
            t.pathTicks.add(new int[] {this.tick - t.firstTick});
            return;
        }

        if (t.entity instanceof EnderPearlEntity) {
            Object[] pearl = this.owner.debugPearl((EnderPearlEntity) t.entity);
            Vec3d landing = (Vec3d) pearl[0];
            // Before its velocity packets arrive a new pearl has no speed yet: wait for them.
            boolean hasVelocity = t.lastVelocity.length() > 0.1;
            if (t.firstLanding == null && hasVelocity) {
                t.firstLanding = landing;
                t.firstPearlInfo = "pre-impact pos (old guess) " + fmt((Vec3d) pearl[1]) + ", hits "
                        + (pearl[2] == null
                                ? "no block"
                                : blockName((BlockPos) pearl[2]) + " at " + fmt((BlockPos) pearl[2]))
                        + " face " + pearl[3];
            }

            if (landing != null) {
                t.lastLanding = landing;
            }

            return;
        }

        Prediction prediction = t.entity instanceof FireballEntity
                ? this.owner.debugFireball((FireballEntity) t.entity)
                : this.owner.debugTnt((PrimedTntEntity) t.entity);
        if (prediction == null) {
            return;
        }

        ExplosionPredictor.Result result = prediction.result;
        int ticksLeft = prediction.ticksLeft;

        if (t.firstResult == null) {
            t.firstHit = prediction.hit;
            t.firstResult = result;
            t.firstExplodeTick = this.tick + ticksLeft;
        }

        t.lastResult = result;
        t.lastExplodeTick = this.tick + ticksLeft;
        t.lastPredictedAt = this.tick;
        t.lastNames = new HashMap<>();
        for (BlockPos pos : result.sure) {
            t.lastNames.put(pos, blockName(pos));
        }

        for (BlockPos pos : result.maybe) {
            t.lastNames.put(pos, blockName(pos));
        }
    }

    /** Main thread, before the client applies the explosion (the world is still intact). */
    void onExplosion(ExplosionS2CPacket packet) {
        if (!Utils.nullCheck() || mc.world == null) {
            return;
        }

        Vec3d center = new Vec3d(packet.getX(), packet.getY(), packet.getZ());
        Tracked source = null;
        double best = 36.0;
        for (Tracked t : this.tracked.values()) {
            if (t.lastResult != null && (t.removedTick < 0 || this.tick - t.removedTick <= 5)) {
                double d = t.lastResult.center.squaredDistanceTo(center);
                double d2 = t.lastPos.squaredDistanceTo(center);
                if (Math.min(d, d2) < best) {
                    best = Math.min(d, d2);
                    source = t;
                }
            }
        }

        List<BlockPos> actual = packet.getDamagedBlocks();
        this.log("");
        this.log("=== EXPLOSION tick " + this.tick + " " + this.mapInfo() + " rules=" + this.owner.debugRules());
        this.log(
                "actual: center " + fmt(center) + " power " + packet.getPower() + " blocks in packet " + actual.size());
        Set<BlockPos> actualSet = new HashSet<>(actual);
        ExplosionPredictor.Result atActual =
                this.owner.debugPredictAt(center, packet.getPower(), source != null && source.kind.equals("FIREBALL"));
        String chat;
        if (source == null) {
            this.log("source: no tracked fireball/TNT near it");
            chat = "explosion, power " + packet.getPower() + ", " + actual.size() + " blocks, no tracked source";
        } else {
            this.log("source: " + source.kind + " id " + source.entity.getNetworkId() + (source.ours ? " (ours)" : "")
                    + " (first predicted hit: " + source.firstHit + ") seen at tick " + source.firstTick + " from "
                    + fmt(source.firstPos) + " vel "
                    + fmt(source.firstVelocity) + ", last pos " + fmt(source.lastPos));
            this.log("first prediction: center " + fmt(source.firstResult.center) + " (off by "
                    + fmt1(source.firstResult.center.distanceTo(center)) + "), explode tick " + source.firstExplodeTick
                    + " (actual " + this.tick + ")");
            this.log("  " + compare(source.firstResult, actualSet));
            this.log("last prediction (tick " + source.lastPredictedAt + "): center " + fmt(source.lastResult.center)
                    + " (off by " + fmt1(source.lastResult.center.distanceTo(center)) + "), explode tick "
                    + source.lastExplodeTick);
            this.log("  " + compare(source.lastResult, actualSet));
            chat = source.kind.toLowerCase(Locale.ROOT) + " power " + packet.getPower() + ": centre off by "
                    + fmt1(source.lastResult.center.distanceTo(center)) + ", " + compare(source.lastResult, actualSet);
        }

        this.log("prediction at the actual centre and power: " + compare(atActual, actualSet));
        this.log("actual blocks (name, [placed] = tracked as placed, last / at-actual prediction):");
        for (BlockPos pos : actual) {
            this.log("  " + fmt(pos) + " " + blockName(pos) + (this.owner.debugIsPlaced(pos) ? " [placed]" : "")
                    + " last=" + tier(source == null ? null : source.lastResult, pos) + " atActual="
                    + tier(atActual, pos) + this.heightNote(pos));
        }

        if (source != null) {
            this.log("predicted (last) but not in packet:");
            for (Map.Entry<BlockPos, String> entry : source.lastNames.entrySet()) {
                if (!actualSet.contains(entry.getKey())) {
                    this.log("  " + fmt(entry.getKey()) + " " + entry.getValue() + " "
                            + tier(source.lastResult, entry.getKey()) + this.heightNote(entry.getKey()));
                }
            }
        }

        this.watches.add(new Watch(center, this.tick + WATCH_AFTER_EXPLOSION_TICKS));
        Utils.sendMessage("&7[traj] " + chat);
    }

    private void reportGone(Tracked t) {
        if (t.entity instanceof EggEntity) {
            this.reportEgg(t);
        } else if (t.entity instanceof EnderPearlEntity && t.ours) {
            this.log("");
            this.log("=== OUR PEARL gone at tick " + t.removedTick + " " + this.mapInfo());
            this.log(
                    "thrown from " + fmt(t.firstPos) + " vel " + fmt(t.firstVelocity) + ", last pos " + fmt(t.lastPos));
            this.log("first predicted landing " + fmt(t.firstLanding) + ", last " + fmt(t.lastLanding));
            this.log("first prediction: " + t.firstPearlInfo);
            Vec3d now = new Vec3d(mc.player.x, mc.player.y, mc.player.z);
            this.log("our position 2 ticks after it's gone: " + fmt(now) + " (off by "
                    + (t.lastLanding == null ? "?" : fmt1(t.lastLanding.distanceTo(now))) + ")");
        }
    }

    private void reportEgg(Tracked t) {
        Vec3d last = t.lastPos;
        Vec3d next = last.add(t.lastVelocity.x, t.lastVelocity.y, t.lastVelocity.z);
        ProjectileTrajectoryRenderer.BlockCollisionResult hit =
                ProjectileTrajectoryRenderer.getNearestBlockCollision(last, next, true);
        HitResult blockHit = hit.hit;
        String why = blockHit != null && blockHit.getPos() != null
                ? "would hit " + blockName(blockHit.getPos()) + " at " + fmt(blockHit.getPos()) + " next tick"
                : "nothing in the way next tick (removed in the air)";
        this.log("");
        this.log("=== EGG id " + t.entity.getNetworkId() + (t.ours ? " (ours)" : "") + " " + this.mapInfo());
        this.log("thrown from " + fmt(t.firstPos) + " vel " + fmt(t.firstVelocity) + " (speed "
                + fmt1(Math.sqrt(t.firstVelocity.x * t.firstVelocity.x
                        + t.firstVelocity.y * t.firstVelocity.y
                        + t.firstVelocity.z * t.firstVelocity.z))
                + ")");
        this.log("lived " + (t.removedTick - t.firstTick) + " ticks, flew " + fmt1(t.firstPos.distanceTo(last))
                + " blocks (horizontal " + fmt1(Math.hypot(last.x - t.firstPos.x, last.z - t.firstPos.z)) + "), "
                + "y " + fmt1(t.firstPos.y) + " -> " + fmt1(last.y) + ", last vel " + fmt(t.lastVelocity) + ", " + why);
        Vec3d player = new Vec3d(mc.player.x, mc.player.y, mc.player.z);
        this.log("player at throw " + fmt(t.playerAtThrow) + ", now " + fmt(player) + "; egg's last position is "
                + fmt1(last.distanceTo(t.playerAtThrow)) + " from where you threw, " + fmt1(last.distanceTo(player))
                + " from you now");
        this.log("path (tick since seen: position):");
        StringBuilder path = new StringBuilder();
        for (int i = 0; i < t.path.size(); i++) {
            path.append(' ').append(t.pathTicks.get(i)[0]).append(':').append(fmt(t.path.get(i)));
            if (i % 6 == 5 || i == t.path.size() - 1) {
                this.log("  " + path.toString().trim());
                path.setLength(0);
            }
        }

        this.log(
                "blocks placed along it (" + t.placed.size() + "): tick placed, block, closest egg position on the path"
                        + " (which tick, lag = ticks behind), offset from that position's block, state:");
        for (Object[] placed : t.placed) {
            int placedTick = (Integer) placed[0];
            BlockPos pos = (BlockPos) placed[1];
            Vec3d center = new Vec3d(pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5);
            int bestIndex = 0;
            for (int i = 1; i < t.path.size(); i++) {
                if (t.path.get(i).squaredDistanceTo(center)
                        < t.path.get(bestIndex).squaredDistanceTo(center)) {
                    bestIndex = i;
                }
            }

            Vec3d egg = t.path.get(bestIndex);
            int eggTick = t.pathTicks.get(bestIndex)[0];
            this.log(
                    "  t" + placedTick + " " + fmt(pos) + " closest egg t" + eggTick + " (lag " + (placedTick - eggTick)
                            + ") d=(" + (pos.getX() - (int) Math.floor(egg.x)) + ","
                            + (pos.getY() - (int) Math.floor(egg.y)) + ","
                            + (pos.getZ() - (int) Math.floor(egg.z)) + ") " + placed[2] + this.heightNote(pos));
        }

        if (t.ours) {
            Utils.sendMessage("&7[traj] egg lived " + (t.removedTick - t.firstTick) + " ticks, flew "
                    + fmt1(Math.hypot(last.x - t.firstPos.x, last.z - t.firstPos.z)) + " blocks, " + t.placed.size()
                    + " blocks placed, y " + fmt1(last.y));
        }
    }

    private void handleBlockChanges() {
        BlockChange change;
        while ((change = this.blockChanges.poll()) != null) {
            Vec3d pos = new Vec3d(change.pos.getX() + 0.5, change.pos.getY() + 0.5, change.pos.getZ() + 0.5);
            for (Watch watch : this.watches) {
                if (watch.center.squaredDistanceTo(pos) <= WATCH_RADIUS * WATCH_RADIUS) {
                    watch.lines.add("tick +" + (this.tick - (watch.untilTick - WATCH_AFTER_EXPLOSION_TICKS)) + " "
                            + fmt(change.pos) + " -> " + change.state);
                }
            }

            if (change.state.contains("air")) {
                continue;
            }

            for (Tracked t : this.tracked.values()) {
                boolean recent = t.removedTick < 0 || this.tick - t.removedTick <= EGG_REPORT_DELAY - 1;
                if (t.entity instanceof EggEntity && recent && !t.path.isEmpty() && nearPath(t, pos) <= 36.0) {
                    t.placed.add(new Object[] {this.tick - t.firstTick, change.pos, change.state});
                    break;
                }
            }
        }
    }

    /** Squared distance from a point to the closest recorded position of the egg. */
    private static double nearPath(Tracked t, Vec3d pos) {
        double best = Double.MAX_VALUE;
        for (Vec3d p : t.path) {
            best = Math.min(best, p.squaredDistanceTo(pos));
        }

        return best;
    }

    private void handleTeleports() {
        Vec3d teleport;
        while ((teleport = this.teleports.poll()) != null) {
            // With several pearls in the air, the teleport belongs to the one whose predicted landing is closest.
            Tracked best = null;
            for (Tracked t : this.tracked.values()) {
                if (t.entity instanceof EnderPearlEntity
                        && t.ours
                        && !t.teleportMatched
                        && (t.removedTick < 0 || this.tick - t.removedTick <= 10)
                        && (best == null
                                || best.firstLanding == null
                                || t.firstLanding != null
                                        && t.firstLanding.distanceTo(teleport)
                                                < best.firstLanding.distanceTo(teleport))) {
                    best = t;
                }
            }

            for (Tracked t : this.tracked.values()) {
                if (t == best) {
                    t.teleportMatched = true;
                    this.log("");
                    this.log("=== OUR PEARL teleport packet at tick " + this.tick + ": " + fmt(teleport)
                            + ", first predicted landing " + fmt(t.firstLanding) + " (off by "
                            + (t.firstLanding == null ? "?" : fmt1(t.firstLanding.distanceTo(teleport))) + "), "
                            + t.firstPearlInfo);
                    Utils.sendMessage("&7[traj] pearl landing off by "
                            + (t.firstLanding == null
                                    ? "? (no prediction)"
                                    : fmt1(t.firstLanding.distanceTo(teleport))));
                }
            }
        }
    }

    private static String compare(ExplosionPredictor.Result result, Set<BlockPos> actual) {
        if (result == null) {
            return "no prediction";
        }

        int sureHit = 0;
        int maybeHit = 0;
        for (BlockPos pos : result.sure) {
            if (actual.contains(pos)) {
                sureHit++;
            }
        }

        for (BlockPos pos : result.maybe) {
            if (actual.contains(pos)) {
                maybeHit++;
            }
        }

        int missed = actual.size() - sureHit - maybeHit;
        return "red " + sureHit + "/" + result.sure.size() + " broke, orange " + maybeHit + "/" + result.maybe.size()
                + " broke, " + missed + " broke unpredicted";
    }

    private static String tier(ExplosionPredictor.Result result, BlockPos pos) {
        if (result == null) {
            return "-";
        }

        return result.sure.contains(pos) ? "red" : result.maybe.contains(pos) ? "orange" : "none";
    }

    private String heightNote(BlockPos pos) {
        String map = LocrawHelper.getMap();
        if (map == null) {
            return "";
        }

        int max = HypixelMaps.getLimit(map, true);
        int min = HypixelMaps.getLimit(map, false);
        if (max > 0 && pos.getY() >= max) {
            return " [>= max build]";
        }

        return min > 0 && pos.getY() < min ? " [< min build]" : "";
    }

    private String mapInfo() {
        String map = LocrawHelper.getMap();
        return "map=" + map
                + (map == null
                        ? ""
                        : " minBuild=" + HypixelMaps.getLimit(map, false) + " maxBuild="
                                + HypixelMaps.getLimit(map, true));
    }

    private static String blockName(BlockPos pos) {
        BlockState state = mc.world.getBlockState(pos);
        return String.valueOf(state);
    }

    private void log(String line) {
        try {
            if (this.writer == null) {
                File dir = new File(FeralFiles.DIR, "debug");
                dir.mkdirs();
                String name = "trajectories-" + new SimpleDateFormat("yyyyMMdd-HHmmss").format(new Date()) + ".log";
                this.writer = new PrintWriter(new FileWriter(new File(dir, name), true), true);
            }

            this.writer.println(line);
        } catch (IOException ignored) {
        }
    }

    private static String fmt(Vec3d v) {
        return v == null ? "none" : "(" + fmt1(v.x) + ", " + fmt1(v.y) + ", " + fmt1(v.z) + ")";
    }

    private static String fmt(BlockPos p) {
        return "(" + p.getX() + ", " + p.getY() + ", " + p.getZ() + ")";
    }

    private static String fmt1(double d) {
        return String.format(Locale.ROOT, "%.2f", d);
    }
}
