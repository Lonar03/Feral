package pool.party.feral.module.impl.player;

import java.util.LinkedHashMap;
import java.util.Map;
import net.minecraft.entity.Entity;
import net.minecraft.entity.projectile.ProjectileEntity;
import net.minecraft.item.BlockItem;
import net.minecraft.item.BowItem;
import net.minecraft.item.FireChargeItem;
import net.minecraft.item.ItemStack;
import net.minecraft.network.packet.Packet;
import net.minecraft.network.packet.c2s.play.ArmSwingC2SPacket;
import net.minecraft.network.packet.c2s.play.PlayerHandActionC2SPacket;
import net.minecraft.network.packet.c2s.play.PlayerInteractEntityC2SPacket;
import net.minecraft.network.packet.c2s.play.PlayerMoveC2SPacket;
import net.minecraft.network.packet.c2s.play.PlayerUseC2SPacket;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.World;
import org.lwjgl.input.Mouse;
import pool.party.feral.clickgui.IncomingZoneEditor;
import pool.party.feral.event.GameTickEvent;
import pool.party.feral.event.NoEventPacketEvent;
import pool.party.feral.event.PostPlayerInputEvent;
import pool.party.feral.event.PreUpdateEvent;
import pool.party.feral.event.SendPacketEvent;
import pool.party.feral.helper.RotationHelper;
import pool.party.feral.mixin.impl.accessor.IAccessorEntityPlayerSP;
import pool.party.feral.module.Module;
import pool.party.feral.module.ModuleManager;
import pool.party.feral.module.impl.render.HUD;
import pool.party.feral.module.setting.Setting;
import pool.party.feral.module.setting.impl.ButtonSetting;
import pool.party.feral.module.setting.impl.SliderSetting;
import pool.party.feral.platform.ornithe.ForgeEvents.EventPriority;
import pool.party.feral.platform.ornithe.ForgeEvents.RenderWorldLastEvent;
import pool.party.feral.platform.ornithe.ForgeEvents.SubscribeEvent;
import pool.party.feral.platform.ornithe.ForgeEvents.WorldEvent;
import pool.party.feral.utility.ProjectileTrajectoryRenderer;
import pool.party.feral.utility.RenderUtils;
import pool.party.feral.utility.RotationUtils;
import pool.party.feral.utility.SimulatedPlayer;
import pool.party.feral.utility.Utils;

public final class AntiFireball extends Module {
    private final SliderSetting range = new SliderSetting("Range", 5, 3, 8, .1);
    private final SliderSetting fov = new SliderSetting("FOV", 360, 1, 360, 1);
    private final ButtonSetting rotations = new ButtonSetting("Rotations", true);
    private final ButtonSetting returnToSender = new ButtonSetting("Return to sender", false);
    private final SliderSetting returnFov = new SliderSetting("Return FOV", 360, 1, 360, 1);
    private final ButtonSetting swing = new ButtonSetting("Swing", true);
    private final ButtonSetting debug = new ButtonSetting("Debug log", false);
    private final SliderSetting moveFix = new SliderSetting("Move fix", 1, new String[] {"NONE", "SILENT", "STRICT"});
    private final SliderSetting showTarget =
            new SliderSetting("Show target", 0, new String[] {"NONE", "DEFAULT", "HUD"});
    private final SliderSetting smoothing = new SliderSetting("Smoothing", "%", 0, 0, 100, 1);
    private final ButtonSetting onlyIncoming = new ButtonSetting("Only incoming", false);
    private final ButtonSetting editZone = new ButtonSetting("Customize incoming zone", this::openZone);
    private final ZoneSettings incomingZone;

    // Keep first-seen order for equal distances and never reclassify a close spawn.
    private final Map<ProjectileEntity, Boolean> flights = new LinkedHashMap<>();
    private World world;
    private ProjectileEntity target, aimed;
    private float[] claimed;
    private volatile boolean actionPending;
    private long lastDebug;

    public AntiFireball() {
        super("Anti Fireball", category.player);
        for (Setting setting : new Setting[] {
            range,
            fov,
            rotations,
            returnToSender,
            returnFov,
            swing,
            debug,
            moveFix,
            showTarget,
            smoothing,
            onlyIncoming,
            editZone
        }) this.registerSetting(setting);
        editZone.visible = false;
        incomingZone = new ZoneSettings(this);
    }

    @Override
    public void guiUpdate() {
        editZone.setVisible(onlyIncoming.isToggled(), this);
    }

    @Override
    public void guiButtonToggled(ButtonSetting setting) {
        if (setting == onlyIncoming) guiUpdate();
    }

    private void openZone() {
        if (onlyIncoming.isToggled() && Utils.nullCheck())
            mc.openScreen(new IncomingZoneEditor(incomingZone, range, moduleCategory()));
    }

    @Override
    public void onEnable() {
        clear();
        world = mc.world;
    }

    @Override
    public void onDisable() {
        clear();
    }

    @SubscribeEvent
    public void onUnload(WorldEvent.Unload event) {
        clear();
    }

    private void clear() {
        flights.clear();
        world = null;
        target = aimed = null;
        claimed = null;
        actionPending = false;
    }

    @SubscribeEvent
    public void onGameTick(GameTickEvent event) {
        aimed = null;
        claimed = null;
        updateTargets();
    }

    private void updateTargets() {
        if (!Utils.nullCheck()) {
            clear();
            return;
        }
        if (world != mc.world) {
            clear();
            world = mc.world;
        }
        target = null;
        if (!flights.isEmpty()) flights.keySet().removeIf(shot -> !world.entities.contains(shot));
        for (Entity entity : world.entities) {
            if (!(entity instanceof ProjectileEntity)) continue;
            ProjectileEntity shot = (ProjectileEntity) entity;
            if (!flights.containsKey(shot)) {
                flights.put(shot, Math.sqrt(RotationUtils.distanceSqFromEyeToClosestOnAABB(shot)) > 3);
            }
        }
        if (flights.isEmpty() || mc.player.abilities.canFly) return;
        double best = (float) range.getInput() + 3.0;
        boolean filterIncoming = onlyIncoming.isToggled() && !Mouse.isButtonDown(0);
        Vec3d eye = mc.player.getEyePosition(1);
        IncomingPath path = null;
        for (Map.Entry<ProjectileEntity, Boolean> flight : flights.entrySet()) {
            ProjectileEntity shot = flight.getKey();
            if (!flight.getValue() || shot.getShape().isInvalid()) continue;
            Box bounds = pickBox(shot);
            Vec3d nearest = RotationUtils.closestPointOnAabb(bounds, eye);
            double distance = Math.sqrt(eye.squaredDistanceTo(nearest));
            if (distance > best || target != null && distance == best || !inFov(bounds, eye, nearest)) continue;
            if (filterIncoming) {
                ProjectileTrajectoryRenderer.validMotion(shot);
                if (path == null) path = new IncomingPath();
                if (!path.crosses(shot)) continue;
            }
            target = shot;
            best = distance;
        }
    }

    private boolean inFov(Box bounds, Vec3d eye, Vec3d nearest) {
        double half = (int) (returnToSender.isToggled() ? returnFov : fov).getInput() * .5;
        double reach = 30 + bounds.maxX - bounds.minX + bounds.maxZ - bounds.minZ + bounds.maxY - bounds.minY;
        if (intersects(bounds, eye, mc.player.yaw, mc.player.pitch, reach)) return true;
        float[] angles = aimAtBounds(bounds, eye, nearest);
        return Math.abs(MathHelper.wrapDegrees(angles[0] - mc.player.yaw)) <= half
                && Math.abs(angles[1] - mc.player.pitch) <= half;
    }

    private static float[] aimAtBounds(Box bounds, Vec3d eye, Vec3d nearest) {
        Vec3d middle = RenderUtils.boxCenter(bounds);
        Vec3d point = along(middle, nearest.subtract(middle), .875);
        float[] angles = RotationUtils.getRotationsFromEye(eye, point.x, nearest.y, point.z);
        angles[1] += 10 * MathHelper.clamp((float) ((eye.y - middle.y) / (middle.y - bounds.minY)), -.5F, .5F);
        return angles;
    }

    private boolean inRange() {
        return canDeflect() && withinReach();
    }

    private boolean withinReach() {
        return Math.sqrt(RotationUtils.distanceSqFromEyeToClosestOnAABB(target)) <= (float) range.getInput();
    }

    private boolean canDeflect() {
        return target != null && mc.world != null && mc.world.entities.contains(target);
    }

    private boolean canRotate() {
        if (!rotations.isToggled()) return false;
        ItemStack stack = mc.player.getItemInHand();
        return stack == null
                || !(stack.getItem() instanceof BowItem)
                        && !(stack.size > 0
                                && (stack.getItem() instanceof BlockItem || stack.getItem() instanceof FireChargeItem));
    }

    private void aim() {
        float[] angles = returnToSender.isToggled() ? reverseTrajectory(target) : null;
        if (angles == null || !lookHits(target, snap(angles, 0))) {
            Vec3d eye = mc.player.getEyePosition(1);
            Box box = target.getShape();
            angles = aimAtBounds(box, eye, RotationUtils.closestPointOnAabb(box, eye));
        }
        claimed = snap(angles, smoothing.getInput());
        aimed = target;
        RotationHelper.get().setRotations(claimed[0], claimed[1], !moveFix.is(0));
    }

    private static float[] snap(float[] angles, double smooth) {
        float f = mc.options.mouseSensitivity * .6F + .2F;
        float step = f * f * f * 8F;
        IAccessorEntityPlayerSP player = (IAccessorEntityPlayerSP) mc.player;
        float[] result = new float[2];
        for (int i = 0; i < 2; i++) {
            float base = i == 0 ? player.getLastReportedYaw() : player.getLastReportedPitch();
            float angle = i == 0 ? base + MathHelper.wrapDegrees(angles[i] - base) : angles[i];
            float delta = MathHelper.wrapDegrees(angle - base);
            if (smooth > 0) delta = (float) Math.copySign(Math.min(Math.abs(delta), 180 - 1.74 * smooth), delta);
            result[i] = (float) (base + (float) Math.round(delta / (step * .15)) * step * .15);
        }
        result[1] = MathHelper.clamp(result[1], -90F, 90F);
        return result;
    }

    private static float[] reverseTrajectory(ProjectileEntity shot) {
        Vec3d v = new Vec3d(shot.prevX - shot.x, shot.prevY - shot.y, shot.prevZ - shot.z);
        if (shot.ticks <= 1 || v.dot(v) > 16 || v.dot(v) < 1e-6)
            v = new Vec3d(-shot.velocityX, -shot.velocityY, -shot.velocityZ);
        if (!Double.isFinite(v.dot(v)) || v.dot(v) < 1e-6) return null;
        return new float[] {
            (float) Math.toDegrees(Math.atan2(-v.x, v.z)),
            (float) -Math.toDegrees(Math.atan2(v.y, Math.hypot(v.x, v.z)))
        };
    }

    private boolean lookHits(ProjectileEntity shot, float[] angles) {
        double yaw = Math.toRadians(angles[0]), pitch = Math.toRadians(angles[1]);
        Vec3d eye = mc.player.getEyePosition(1);
        Vec3d look = new Vec3d(-Math.sin(yaw) * Math.cos(pitch), -Math.sin(pitch), Math.cos(yaw) * Math.cos(pitch));
        Box box = pickBox(shot);
        return box.contains(eye) || box.clip(eye, along(eye, look, range.getInput())) != null;
    }

    private boolean ownsAim() {
        RotationHelper helper = RotationHelper.get();
        return claimed != null
                && Float.valueOf(claimed[0]).equals(helper.getServerYaw())
                && Float.valueOf(claimed[1]).equals(helper.getServerPitch());
    }

    @SubscribeEvent
    public void onPostInput(PostPlayerInputEvent event) {
        if (!moveFix.is(1) || !ownsAim()) return;
        float forward = Utils.forwardInput(), strafe = Utils.strafeInput();
        if (forward == 0 && strafe == 0) return;
        float yaw = mc.player.yaw + (forward < 0 ? 180 : 0);
        yaw -= 90 * (forward == 0 ? 1 : .5F * forward) * strafe;
        float relative = MathHelper.wrapDegrees(MathHelper.wrapDegrees(yaw) - claimed[0] + 22.5F);
        int direction = (int) (relative + 180) / 45 % 8;
        float scale = mc.player.input.sneaking ? .3F : 1;
        mc.player.input.movementForward = Integer.signum(2 - Math.abs(direction - 4)) * scale;
        mc.player.input.movementSideways = direction == 0 || direction == 4 ? 0 : direction < 4 ? scale : -scale;
    }

    ProjectileEntity aimedFireball() {
        return aimed == target && reservingHit() ? target : null;
    }

    boolean reservingHit() {
        return isEnabled() && inRange();
    }

    public boolean needsSwordReleased() {
        return reservingHit();
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public void onPreUpdate(PreUpdateEvent event) {
        if (!canDeflect()) return;
        if (canRotate() && !RotationHelper.get().isActive()) aim();
        if (actionPending) return;
        if (swing.isToggled()) mc.player.swingArm();
        else mc.player.networkHandler.sendPacket(new ArmSwingC2SPacket());
        if (!withinReach()) return;
        trace("attack");
        mc.player.networkHandler.sendPacket(
                new PlayerInteractEntityC2SPacket(target, PlayerInteractEntityC2SPacket.Action.ATTACK));
        mc.player.attack(target);
        if (ModuleManager.antiVoid != null) ModuleManager.antiVoid.onFireballHit(target);
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public void onSendPacket(SendPacketEvent event) {
        if (!event.isCanceled()) noteAction(event.getPacket());
    }

    @SubscribeEvent
    public void onNoEventPacket(NoEventPacketEvent event) {
        noteAction(event.getPacket());
    }

    private void noteAction(Packet<?> packet) {
        if (packet instanceof PlayerMoveC2SPacket) actionPending = false;
        else if (packet instanceof PlayerInteractEntityC2SPacket
                || packet instanceof PlayerHandActionC2SPacket
                || packet instanceof PlayerUseC2SPacket) actionPending = true;
    }

    private void trace(String reason) {
        long now = System.nanoTime();
        if (!debug.isToggled() || now - lastDebug < 250_000_000L) return;
        lastDebug = now;
        System.out.println("[Feral AntiFireball] " + reason + " target=" + target.getNetworkId() + " distance="
                + Math.sqrt(RotationUtils.distanceSqFromEyeToClosestOnAABB(target)) + " tracked=" + flights.size());
    }

    @SubscribeEvent
    public void onRenderWorld(RenderWorldLastEvent event) {
        int mode = (int) showTarget.getInput();
        if (mode == 0 || !canDeflect()) return;
        Vec3d motion = new Vec3d(target.x - target.lastX, target.y - target.lastY, target.z - target.lastZ);
        int color = mode == 2
                ? HUD.getHudColor(0)
                : mc.player.getEyePosition(1).subtract(position(target, .5)).dot(motion) < 0 ? 0xFF5555 : 0x55FF55;
        Box box = RenderUtils.interpolatedRenderBox(target, event.partialTicks).grown(.1, .1, .1);
        RenderUtils.withWorldOverlay(
                false,
                () -> RenderUtils.drawBoundingBox(
                        box, (color >> 16 & 255) / 255F, (color >> 8 & 255) / 255F, (color & 255) / 255F, 63 / 255F));
    }

    private static Vec3d position(Entity entity, double fraction) {
        return new Vec3d(entity.x, entity.y + entity.height * fraction, entity.z);
    }

    private final class IncomingPath {
        private final Box zone =
                ZoneSettings.bounds(RenderUtils.boxCenter(mc.player.getShape()), incomingZone.values());
        private final Box[] steps = new Box[60];
        private SimulatedPlayer player;

        boolean crosses(ProjectileEntity shot) {
            Vec3d point = position(shot, 0);
            Box start = mc.player.getShape();
            double x = shot.x, y = shot.y, z = shot.z;
            double vx = shot.velocityX, vy = shot.velocityY, vz = shot.velocityZ;
            if (!Double.isFinite(
                    x + y + z + vx + vy + vz + shot.accelerationX + shot.accelerationY + shot.accelerationZ))
                return false;
            if (zone.contains(point)) return true;
            for (int i = 0; i < steps.length; i++) {
                if (steps[i] == null) {
                    if (player == null) {
                        player = SimulatedPlayer.forWalkingPreview();
                        if (moveFix.is(2) && ownsAim()) player.rotationYaw = claimed[0];
                    }
                    player.tick();
                    steps[i] = player.box;
                }
                Box end = steps[i];
                x += vx;
                y += vy;
                z += vz;
                Vec3d next = new Vec3d(
                        x - (end.minX - start.minX), y - (end.minY - start.minY), z - (end.minZ - start.minZ));
                if (zone.contains(next) || zone.clip(point, next) != null)
                    return mc.world.rayTrace(position(shot, 0), new Vec3d(x, y, z), false, true, false) == null;
                point = next;
                vx = (vx + shot.accelerationX) * .95F;
                vy = (vy + shot.accelerationY) * .95F;
                vz = (vz + shot.accelerationZ) * .95F;
            }
            return false;
        }
    }

    private static boolean intersects(Box box, Vec3d eye, float yaw, float pitch, double reach) {
        return box.contains(eye) || box.clip(eye, along(eye, Utils.getLookVec(yaw, pitch), reach)) != null;
    }

    private static Box pickBox(ProjectileEntity shot) {
        float border = shot.getPickRadius();
        return shot.getShape().grown(border, border, border);
    }

    private static Vec3d along(Vec3d origin, Vec3d direction, double distance) {
        return origin.add(direction.x * distance, direction.y * distance, direction.z * distance);
    }

    public static final class ZoneSettings {
        private static final String[] KEYS = {"width", "height", "depth", "X offset", "Y offset", "Z offset"};
        private static final double[] DEFAULT = {3, 4, 3, 0, 0, 0};
        private final SliderSetting[] sliders = new SliderSetting[DEFAULT.length];

        private ZoneSettings(AntiFireball owner) {
            for (int i = 0; i < this.sliders.length; i++) {
                SliderSetting slider = new SliderSetting("Incoming " + KEYS[i], DEFAULT[i], min(i), max(i), 0.1);
                slider.visible = false;
                owner.registerSetting(this.sliders[i] = slider);
            }
        }

        public double[] values() {
            double[] zone = defaults();
            for (int i = 0; i < zone.length; i++) {
                double value = this.sliders[i].getInput();
                if (Double.isFinite(value)) zone[i] = MathHelper.clamp(value, min(i), max(i));
            }
            return zone;
        }

        public void save(double[] zone) {
            for (int i = 0; i < zone.length; i++) this.sliders[i].setValue(zone[i]);
        }

        public static double[] defaults() {
            return DEFAULT.clone();
        }

        public static double min(int axis) {
            return axis < 3 ? 0.5 : -6;
        }

        public static double max(int axis) {
            return axis < 3 ? 12 : 6;
        }

        public static Box bounds(Vec3d origin, double[] zone) {
            Vec3d center = origin.add(zone[3], zone[4], zone[5]);
            return new Box(center.x, center.y, center.z, center.x, center.y, center.z)
                    .grown(zone[0] / 2, zone[1] / 2, zone[2] / 2);
        }
    }
}
