package pool.party.feral.utility;

import java.awt.Color;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.block.Block;
import net.minecraft.block.LiquidBlock;
import net.minecraft.block.material.Material;
import net.minecraft.block.state.BlockState;
import net.minecraft.client.Minecraft;
import net.minecraft.client.render.entity.EntityRenderDispatcher;
import net.minecraft.entity.Entity;
import net.minecraft.entity.living.ArmorStandEntity;
import net.minecraft.entity.living.LivingEntity;
import net.minecraft.entity.living.player.PlayerEntity;
import net.minecraft.entity.projectile.ArrowEntity;
import net.minecraft.entity.projectile.EnderPearlEntity;
import net.minecraft.entity.projectile.FireballEntity;
import net.minecraft.entity.projectile.ProjectileEntity;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.network.packet.Packet;
import net.minecraft.network.packet.s2c.play.AddEntityS2CPacket;
import net.minecraft.network.packet.s2c.play.EntityTeleportS2CPacket;
import net.minecraft.network.packet.s2c.play.EntityVelocityS2CPacket;
import net.minecraft.network.packet.s2c.play.RemoveEntitiesS2CPacket;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.BlockPos.Mutable;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.HitResult;
import net.minecraft.world.World;
import org.lwjgl.opengl.GL11;
import pool.party.feral.mixin.impl.accessor.IAccessorEntityArrow;
import pool.party.feral.module.impl.world.AntiBot;

public final class ProjectileTrajectoryRenderer {
    private static final Minecraft mc = Minecraft.getInstance();
    private static final Color FIREBALL_COLOR = new Color(255, 150, 0);
    private static final Color PEARL_COLOR = new Color(210, 0, 255);
    private static final double THROWABLE_GRAVITY = 0.03;
    private static final double PROJECTILE_DRAG = 0.99;
    private static final FluidState DRY = new FluidState(false, new Vec3d(0, 0, 0));
    private static final BlockCollisionResult MISS = new BlockCollisionResult(null, Double.MAX_VALUE);
    private final Map<Entity, Path> flying = new IdentityHashMap<>();
    private final Map<FireballEntity, FireballSImulator.Result> fireballs = new IdentityHashMap<>();
    private boolean drawing;
    private static final int ENDER_PEARL_SPAWN_TYPE = 65;
    private static final int PEARL_LAUNCH_FIX_TICKS = 12;
    private final Map<FireballEntity, Vec3d> fireballAccelerationOverrides = new ConcurrentHashMap<>();
    /**
     * Thrown pearls by entity id, until the server's first position update. Hypixel sends a new pearl's launch velocity
     * and then its velocity one tick later; the client keeps the second, so its pearl is a tick off the real path until
     * the server corrects it (about 10 ticks in). Checked against 100 pearls in a replay.
     */
    private final Map<Integer, PearlLaunch> pearlLaunches = new ConcurrentHashMap<>();

    private World world;
    private ArrowEntity arrowPreview;
    private EnderPearlEntity pearlPreview;
    private FireballEntity fireballPreview;
    private boolean crossTarget;
    private boolean autoScale;
    private boolean bowDepth;
    private float targetLineWidth = 2.0F;
    /** Filled while rendering: where the drawn fireballs explode and where the drawn pearls teleport their thrower. */
    public final List<Vec3d> fireballExplosions = new ArrayList<>();

    public final List<Vec3d> pearlLandings = new ArrayList<>();

    public void configureTarget(boolean crossTarget, boolean autoScale, float targetLineWidth, boolean bowDepth) {
        if (this.crossTarget != crossTarget) fireballs.clear();
        this.crossTarget = crossTarget;
        this.bowDepth = bowDepth;
        this.autoScale = autoScale;
        this.targetLineWidth = targetLineWidth;
    }

    public void clear() {
        flying.clear();
        fireballs.clear();
        fireballExplosions.clear();
        pearlLandings.clear();
        this.fireballAccelerationOverrides.clear();
        this.pearlLaunches.clear();
        this.arrowPreview = null;
        this.pearlPreview = null;
        this.fireballPreview = null;
        this.world = null;
    }

    public void updateWorld() {
        if (this.world != mc.world) {
            this.clear();
            this.world = mc.world;
        }

        flying.clear();
        fireballs.clear();
        if (fireballAccelerationOverrides.isEmpty()) return;
        this.fireballAccelerationOverrides
                .keySet()
                .removeIf(fireball -> fireball.removed
                        || fireball.world != this.world
                        || this.world == null
                        || this.world.getEntity(fireball.getNetworkId()) != fireball);
    }

    /** Network thread: remembers each new pearl's launch velocity (see {@link #pearlLaunches}). */
    public void onPacket(Packet<?> packet) {
        if (packet instanceof AddEntityS2CPacket) {
            AddEntityS2CPacket spawn = (AddEntityS2CPacket) packet;
            if (spawn.getType() == ENDER_PEARL_SPAWN_TYPE) {
                if (this.pearlLaunches.size() > 64) {
                    this.pearlLaunches.clear();
                }

                this.pearlLaunches.put(spawn.getId(), new PearlLaunch());
            }
        } else if (packet instanceof EntityVelocityS2CPacket) {
            EntityVelocityS2CPacket velocity = (EntityVelocityS2CPacket) packet;
            PearlLaunch launch = this.pearlLaunches.get(velocity.getId());
            if (launch != null) {
                launch.onVelocity(new Vec3d(
                        velocity.getVelocityX() / 8000.0,
                        velocity.getVelocityY() / 8000.0,
                        velocity.getVelocityZ() / 8000.0));
            }
        } else if (packet instanceof EntityTeleportS2CPacket) {
            this.pearlLaunches.remove(((EntityTeleportS2CPacket) packet).getId());
        } else if (packet instanceof RemoveEntitiesS2CPacket) {
            for (int id : ((RemoveEntitiesS2CPacket) packet).getIds()) {
                this.pearlLaunches.remove(id);
            }
        }
    }

    private static final class PearlLaunch {
        private volatile Vec3d launch;
        private volatile boolean secondReceived;

        void onVelocity(Vec3d velocity) {
            if (this.launch == null) {
                this.launch = velocity;
            } else if (!this.secondReceived) {
                Vec3d launch = this.launch;
                this.secondReceived = Math.abs(launch.x * PROJECTILE_DRAG - velocity.x) < 0.003
                        && Math.abs(launch.y * PROJECTILE_DRAG - THROWABLE_GRAVITY - velocity.y) < 0.003
                        && Math.abs(launch.z * PROJECTILE_DRAG - velocity.z) < 0.003;
            }
        }
    }

    public void onVelocityPacket(EntityVelocityS2CPacket packet) {
        if (mc.world != null) {
            Entity entity = mc.world.getEntity(packet.getId());
            if (entity instanceof FireballEntity) {
                Vec3d motion = new Vec3d(
                        packet.getVelocityX() / 8000.0, packet.getVelocityY() / 8000.0, packet.getVelocityZ() / 8000.0);
                double length = motion.length();
                if (length > 0.0) {
                    double scale = 0.1 / length;
                    this.fireballAccelerationOverrides.put(
                            (FireballEntity) entity, new Vec3d(motion.x * scale, motion.y * scale, motion.z * scale));
                }
            }
        }
    }

    /**
     * Where a pearl puts you on Hypixel, from where it was at the start of the tick it hit something (checked against
     * 90 teleports in a replay): the centre of that block, feet one block above its bottom, or on top of a slab or snow
     * in it. Nothing in the way moves you, not even a ceiling.
     */
    public static Vec3d pearlTeleport(Vec3d preImpact) {
        if (preImpact == null) {
            return null;
        }

        int x = MathHelper.floor(preImpact.x);
        int z = MathHelper.floor(preImpact.z);
        BlockPos pos = new BlockPos(x, MathHelper.floor(preImpact.y), z);
        double feet = pos.getY() + 1.0;
        Box own = collisionBox(pos);
        if (own != null && own.maxY > pos.getY() && own.maxY < feet) {
            feet = own.maxY;
        }

        return new Vec3d(x + 0.5, feet, z + 0.5);
    }

    private static Box collisionBox(BlockPos pos) {
        BlockState state = mc.world.getBlockState(pos);
        return state.getBlock().getCollisionShape(mc.world, pos, state);
    }

    /** Where this thrown pearl puts you, or null if it doesn't land within the predicted ticks. */
    public Vec3d predictPearlLanding(EnderPearlEntity pearl) {
        return predictFlying(pearl, mc.player).landingOrigin;
    }

    // Nothing to set up on frames without a visible path. Restore the caller's state after the last line.
    public void beginLine(boolean depth, float width, float red, float green, float blue) {
        if (!drawing) {
            GL11.glPushAttrib(GL11.GL_ENABLE_BIT
                    | GL11.GL_COLOR_BUFFER_BIT
                    | GL11.GL_DEPTH_BUFFER_BIT
                    | GL11.GL_LINE_BIT
                    | GL11.GL_CURRENT_BIT);
            drawing = true;
            GL11.glEnable(GL11.GL_BLEND);
            GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
            GL11.glEnable(GL11.GL_LINE_SMOOTH);
            GL11.glDisable(GL11.GL_TEXTURE_2D);
            GL11.glDepthMask(false);
        }
        if (depth) GL11.glEnable(GL11.GL_DEPTH_TEST);
        else GL11.glDisable(GL11.GL_DEPTH_TEST);
        GL11.glLineWidth(width);
        GL11.glColor4f(red, green, blue, 1);
    }

    public void finishLines() {
        if (drawing) {
            drawing = false;
            GL11.glPopAttrib();
        }
    }

    public void renderThrown(Entity entity, float partialTicks) {
        if (!entity.removed) {
            if (entity instanceof FireballEntity) {
                this.renderFireballTrajectory((FireballEntity) entity, partialTicks);
            } else if (entity instanceof ArrowEntity && !((IAccessorEntityArrow) entity).getInGround()) {
                renderPredictedTrajectory(
                        entity, partialTicks, predictFlying(entity, ((ArrowEntity) entity).shooter), Color.WHITE);
            } else if (entity instanceof EnderPearlEntity) {
                EnderPearlEntity pearl = (EnderPearlEntity) entity;
                this.renderPearlTrajectory(pearl, pearl.getThrower(), partialTicks);
            }
        }
    }

    public void renderHeld(PlayerEntity player, float partialTicks) {
        ItemStack heldStack = player.getDisplayItemInHand();
        if (heldStack != null) {
            Item item = heldStack.getItem();
            double velocity = 1.5;
            if (item == Items.BOW) {
                if (!player.hasItemInUse() || player.getItemInUse().getItem() != Items.BOW) {
                    return;
                }

                float charge = (player.getRemainingItemUseDuration() + partialTicks) / 20.0F;
                charge = Math.min(1.0F, (charge * charge + charge * 2.0F) / 3.0F);
                if (charge < 0.1F) {
                    return;
                }

                velocity = charge * 3.0;
            } else if (item != Items.ENDER_PEARL && item != Items.FIRE_CHARGE) {
                return;
            }

            float previousYaw = player == mc.player ? player.lastYaw : player.lastHeadYaw;
            float currentYaw = player == mc.player ? player.yaw : player.headYaw;
            float yaw = (float)
                    Math.toRadians(previousYaw + MathHelper.wrapDegrees(currentYaw - previousYaw) * partialTicks);
            float pitch = (float) Math.toRadians(player.lastPitch + (player.pitch - player.lastPitch) * partialTicks);
            Vec3d direction = new Vec3d(
                            -MathHelper.sin(yaw) * MathHelper.cos(pitch),
                            -MathHelper.sin(pitch),
                            MathHelper.cos(yaw) * MathHelper.cos(pitch))
                    .normalize();
            double posX = RenderUtils.lerpX(player, partialTicks);
            double posY = RenderUtils.lerpY(player, partialTicks) + player.getEyeHeight();
            double posZ = RenderUtils.lerpZ(player, partialTicks);
            posX -= MathHelper.cos(yaw) * 0.16F;
            posY -= 0.1F;
            posZ -= MathHelper.sin(yaw) * 0.16F;
            if (item == Items.FIRE_CHARGE) {
                if (this.fireballPreview == null) {
                    this.fireballPreview = new FireballEntity(mc.world);
                }

                this.fireballPreview.shooter = player;
                this.fireballPreview.accelerationX = direction.x * 0.1;
                this.fireballPreview.accelerationY = direction.y * 0.1;
                this.fireballPreview.accelerationZ = direction.z * 0.1;
                this.positionPreview(
                        this.fireballPreview, posX, posY - this.fireballPreview.height * 0.5, posZ, direction, 0.0);
                this.renderFireballTrajectory(this.fireballPreview, partialTicks);
            } else {
                if (item == Items.BOW) {
                    if (this.arrowPreview == null) {
                        this.arrowPreview = new ArrowEntity(mc.world);
                    }

                    this.arrowPreview.shooter = player;
                    this.positionPreview(this.arrowPreview, posX, posY, posZ, direction, velocity);
                    renderPredictedTrajectory(
                            arrowPreview, partialTicks, predictFlying(arrowPreview, player), Color.WHITE);
                } else {
                    if (this.pearlPreview == null) {
                        this.pearlPreview = new EnderPearlEntity(mc.world);
                    }

                    this.positionPreview(this.pearlPreview, posX, posY, posZ, direction, velocity);
                    this.renderPearlTrajectory(this.pearlPreview, player, partialTicks);
                }
            }
        }
    }

    private void positionPreview(
            Entity projectile, double posX, double posY, double posZ, Vec3d direction, double velocity) {
        projectile.setPosition(posX, posY, posZ);
        projectile.prevX = posX;
        projectile.prevY = posY;
        projectile.prevZ = posZ;
        projectile.velocityX = direction.x * velocity;
        projectile.velocityY = direction.y * velocity;
        projectile.velocityZ = direction.z * velocity;
        projectile.ticks = 0;
    }

    private void renderFireballTrajectory(FireballEntity fireball, float partialTicks) {
        Vec3d accelerationOverride = this.fireballAccelerationOverrides.get(fireball);
        FireballSImulator.Result result = fireballs.get(fireball);
        if (result == null) {
            result = this.crossTarget
                    ? FireballSImulator.simulateCenterLine(fireball, accelerationOverride)
                    : FireballSImulator.simulate(fireball, accelerationOverride);
            if (fireball != fireballPreview) fireballs.put(fireball, result);
        }
        Vec3d impactPosition = result.getImpactPosition();
        if (result.getExplosionPosition() != null) {
            this.fireballExplosions.add(result.getExplosionPosition());
        }

        if (impactPosition != null) {
            double viewerX = mc.getEntityRenderDispatcher().cameraX;
            double viewerY = mc.getEntityRenderDispatcher().cameraY;
            double viewerZ = mc.getEntityRenderDispatcher().cameraZ;
            double startX = RenderUtils.lerpX(fireball, partialTicks);
            double startY = RenderUtils.lerpY(fireball, partialTicks) + fireball.height * 0.5;
            double startZ = RenderUtils.lerpZ(fireball, partialTicks);
            Vec3d targetPosition = this.crossTarget && result.hitBlock()
                    ? result.getHitPosition()
                    : impactPosition.add(0.0, fireball.height * 0.5, 0.0);
            if (fireball == this.fireballPreview && fireball.shooter == mc.player && mc.options.perspective == 0) {
                Vec3d segment =
                        new Vec3d(targetPosition.x - startX, targetPosition.y - startY, targetPosition.z - startZ);
                double length = segment.length();
                if (length > 0.0) {
                    double clipScale = Math.min(0.5, length) / length;
                    startX += segment.x * clipScale;
                    startY += segment.y * clipScale;
                    startZ += segment.z * clipScale;
                }
            }

            Color fireballColor = FIREBALL_COLOR;
            float red = fireballColor.getRed() / 255.0F;
            float green = fireballColor.getGreen() / 255.0F;
            float blue = fireballColor.getBlue() / 255.0F;
            beginLine(false, 2, red, green, blue);
            GL11.glBegin(GL11.GL_LINES);
            GL11.glVertex3d(startX - viewerX, startY - viewerY, startZ - viewerZ);
            GL11.glVertex3d(targetPosition.x - viewerX, targetPosition.y - viewerY, targetPosition.z - viewerZ);
            GL11.glEnd();
            if (this.crossTarget) {
                HitResult collision = result.getCollision();
                renderCrossIndicator(
                        targetPosition,
                        collision != null ? collision.face : null,
                        viewerX,
                        viewerY,
                        viewerZ,
                        red,
                        green,
                        blue,
                        this.autoScale,
                        this.targetLineWidth);
            } else {
                Box impactBox = bounds(impactPosition, fireball.width, fireball.height);
                RenderUtils.drawOutlinedBox(impactBox, viewerX, viewerY, viewerZ);
                RenderUtils.drawBoundingBox(impactBox.moved(-viewerX, -viewerY, -viewerZ), red, green, blue, 0.18F);
            }
        }
    }

    private void renderPearlTrajectory(EnderPearlEntity pearl, Entity owner, float partialTicks) {
        Path prediction = predictFlying(pearl, owner);
        if (prediction.landingOrigin != null) pearlLandings.add(prediction.landingOrigin);
        renderPredictedTrajectory(pearl, partialTicks, prediction, PEARL_COLOR);
    }

    private Path predictFlying(Entity projectile, Entity owner) {
        boolean preview = projectile == arrowPreview || projectile == pearlPreview;
        Path cached = flying.get(projectile);
        if (cached != null && cached.owner == owner) return cached;
        double posX = projectile.x;
        double posY = projectile.y;
        double posZ = projectile.z;
        double motionX = projectile.velocityX;
        double motionY = projectile.velocityY;
        double motionZ = projectile.velocityZ;
        int ticksInAir = Math.max(0, projectile.ticks);
        PearlLaunch launch = this.pearlLaunches.get(projectile.getNetworkId());
        if (launch != null
                && launch.secondReceived
                && projectile instanceof EnderPearlEntity
                && projectile.ticks < PEARL_LAUNCH_FIX_TICKS) {
            // The client moved the pearl with each velocity one tick early: step the velocity back one tick, and shift
            // the position by what that skipped (the launch velocity minus the current one).
            double realX = motionX / PROJECTILE_DRAG;
            double realY = (motionY + THROWABLE_GRAVITY) / PROJECTILE_DRAG;
            double realZ = motionZ / PROJECTILE_DRAG;
            posX += launch.launch.x - realX;
            posY += launch.launch.y - realY;
            posZ += launch.launch.z - realZ;
            motionX = realX;
            motionY = realY;
            motionZ = realZ;
        }

        Motion model = projectile instanceof ArrowEntity ? Motion.ARROW : Motion.PEARL;
        Path path = simulate(
                model,
                new Vec3d(posX, posY, posZ),
                motionX,
                motionY,
                motionZ,
                120,
                0,
                projectile,
                owner,
                ticksInAir,
                true,
                null);
        if (!preview) flying.put(projectile, path);
        return path;
    }

    public enum Motion {
        ARROW(0.05, 0.6),
        FIREBALL(0, 0.8),
        PEARL(0.03, 0.8),
        THROWABLE(0.03, 0.8),
        EXPERIENCE(0.07, 0.8),
        POTION(0.05, 0.8),
        HOOK(0.04, 0.92);
        final double gravity, waterDrag;

        Motion(double gravity, double waterDrag) {
            this.gravity = gravity;
            this.waterDrag = waterDrag;
        }
    }

    /** One world-space vertex per physics step. Camera interpolation belongs only to drawing. */
    public static final class Path {
        final List<Vec3d> points;
        final Entity owner;
        public Vec3d impactPosition, landingOrigin;
        public BlockPos hitBlockPos;
        public Entity hitEntity;
        public Box hitEntityBox;
        public Direction hitFace = Direction.UP;
        private double lastFraction = 1;

        private Path(Entity owner, boolean collect) {
            this.owner = owner;
            this.points = collect ? new ArrayList<>() : null;
        }

        // Keep the first segment steady through tick boundaries, then taper to the server hit.
        private double handWeight(double step, int last) {
            if (impactPosition == null) return 1;
            if (last == 1) return 1 - step;
            return step <= 1 ? 1 : (last - step) / (last - 1);
        }

        public void drawHeld(double dx, double dy, double dz, double clip, boolean shorten) {
            EntityRenderDispatcher camera = mc.getEntityRenderDispatcher();
            int last = points.size() - 1;
            if (last < 1) return;
            GL11.glBegin(GL11.GL_LINE_STRIP);
            Vec3d prev = points.get(0);
            boolean started = false;
            for (int i = 1; i <= last; i++) {
                Vec3d point = points.get(i);
                if (!started) {
                    double length = prev.distanceTo(point);
                    if (clip > 0 && length <= clip) {
                        clip -= length;
                        prev = point;
                        continue;
                    }
                    double fraction = length > 0 ? clip / length : 0;
                    // Shorten skipped the first visible quarter-tick vertex in the old subdivided line.
                    if (shorten) {
                        double ticks = i == last ? lastFraction : 1;
                        fraction = ticks > 0 ? (Math.floor(fraction * ticks * 4) + 1) / (4 * ticks) : 1;
                    }
                    if (fraction < 1) {
                        double weight = handWeight(i - 1 + fraction, last);
                        GL11.glVertex3d(
                                prev.x + (point.x - prev.x) * fraction + dx * weight - camera.cameraX,
                                prev.y + (point.y - prev.y) * fraction + dy * weight - camera.cameraY,
                                prev.z + (point.z - prev.z) * fraction + dz * weight - camera.cameraZ);
                    }
                    started = true;
                }
                double weight = handWeight(i, last);
                GL11.glVertex3d(
                        point.x + dx * weight - camera.cameraX,
                        point.y + dy * weight - camera.cameraY,
                        point.z + dz * weight - camera.cameraZ);
            }
            GL11.glEnd();
        }
    }

    public static Path predictHeld(
            Motion model, Vec3d start, double vx, double vy, double vz, int steps, double eggRange, boolean collect) {
        return simulate(model, start, vx, vy, vz, steps, eggRange, null, null, 0, collect, null);
    }

    // 1.8 normalizes a missing launch vector to NaN. Recover before it corrupts the next position.
    public static boolean validMotion(ProjectileEntity shot) {
        if (!Double.isFinite(shot.velocityX + shot.velocityY + shot.velocityZ)) return false;
        if (!Double.isFinite(shot.accelerationX + shot.accelerationY + shot.accelerationZ)) {
            Vec3d direction = new Vec3d(shot.velocityX, shot.velocityY, shot.velocityZ).normalize();
            if (direction.dot(direction) == 0) return false;
            shot.accelerationX = direction.x * .1;
            shot.accelerationY = direction.y * .1;
            shot.accelerationZ = direction.z * .1;
        }
        return true;
    }

    /** One short walking preview shared by all nearby incoming shots this tick. */
    public static final class Incoming {
        private final Box[] boxes;
        private final SimulatedPlayer player = SimulatedPlayer.forWalkingPreview();

        public Incoming(int ticks) {
            boxes = new Box[ticks + 1];
            boxes[0] = mc.player.getShape().grown(.3, .3, .3);
        }

        public boolean hits(Entity shot, Entity shooter) {
            return simulate(
                                    shot instanceof ArrowEntity ? Motion.ARROW : Motion.FIREBALL,
                                    shot.getCommandSourcePos(),
                                    shot.velocityX,
                                    shot.velocityY,
                                    shot.velocityZ,
                                    boxes.length - 1,
                                    0,
                                    shot,
                                    shooter,
                                    shot.ticks,
                                    false,
                                    this)
                            .hitEntity
                    == mc.player;
        }

        private HitResult contact(int i, Vec3d from, Vec3d to) {
            if (boxes[i + 1] == null) {
                player.tick();
                boxes[i + 1] = player.box.grown(.3, .3, .3);
            }
            Box a = boxes[i], b = boxes[i + 1];
            if (a.contains(from)) return new HitResult(mc.player, from);
            Vec3d relative = to.add(a.minX - b.minX, a.minY - b.minY, a.minZ - b.minZ);
            HitResult hit = a.clip(from, relative);
            if (hit == null) return null;
            double fraction = from.distanceTo(hit.facePos) / from.distanceTo(relative);
            return new HitResult(
                    mc.player,
                    from.add((to.x - from.x) * fraction, (to.y - from.y) * fraction, (to.z - from.z) * fraction));
        }
    }

    // Held, spread-test and flying paths share the same world queries and collision ordering.
    private static Path simulate(
            Motion model,
            Vec3d start,
            double vx,
            double vy,
            double vz,
            int steps,
            double eggRange,
            Entity projectile,
            Entity owner,
            int age,
            boolean collect,
            Incoming incoming) {
        Path path = new Path(owner, collect);
        boolean held = projectile == null, arrow = model == Motion.ARROW;
        double width = held ? (arrow ? 0.5 : 0.25) : projectile.width;
        double height = held ? width : projectile.height;
        double radius = held ? width : Math.max(width * 0.5, arrow ? 0.25 : 0.125);
        Entity excluded = held ? mc.getCamera() : projectile;
        double travelled = 0;
        if (collect) path.points.add(start);
        for (int i = 0; i < steps; i++) {
            double x = start.x, y = start.y, z = start.z;
            FluidState water = sampleWater(mc.world, bounds(start, width, height), held ? mc.player : projectile);
            if (water.inWater) {
                vx += water.flowDirection.x * 0.014;
                vy += water.flowDirection.y * 0.014;
                vz += water.flowDirection.z * 0.014;
            }
            Vec3d end = new Vec3d(x + vx, y + vy, z + vz);
            BlockCollisionResult block = getNearestBlockCollision(start, end, arrow);
            HitResult hit = block.hit;
            Vec3d clamped = hit == null ? end : hit.facePos;
            double best = block.distanceSq;
            if (incoming != null) {
                HitResult contact = incoming.contact(i, start, end);
                if (contact != null && start.squaredDistanceTo(contact.facePos) < best) {
                    best = start.squaredDistanceTo(contact.facePos);
                    hit = contact;
                    path.hitEntity = mc.player;
                }
            }
            Box broad = new Box(x - radius, y - radius, z - radius, x + radius, y + radius, z + radius)
                    .expanded(vx, vy, vz)
                    .grown(1, 1, 1);
            for (Entity entity : mc.world.getEntities(excluded, broad)) {
                if (!(entity instanceof LivingEntity)
                        || incoming != null && entity == mc.player
                        || entity instanceof ArmorStandEntity
                        || !entity.hasCollision()
                        || ((LivingEntity) entity).deathTicks != 0
                        || entity instanceof PlayerEntity && AntiBot.isBot(entity)
                        || owner != null && age + i < 5 && entity.is(owner)) continue;
                Box box = entity.getShape().grown(0.3, 0.3, 0.3);
                HitResult candidate = box.clip(start, clamped);
                if (candidate == null) continue;
                double distance = start.squaredDistanceTo(candidate.facePos);
                if (distance + 1.0E-7 < best) {
                    best = distance;
                    path.hitEntity = entity;
                    path.hitEntityBox = box;
                    hit = candidate;
                }
            }
            if (hit != null) {
                path.impactPosition = hit.facePos;
                path.hitFace = hit.face;
                if (path.hitEntity == null) path.hitBlockPos = hit.getPos();
                if (model == Motion.PEARL) path.landingOrigin = pearlTeleport(start);
                if (collect) {
                    path.points.add(hit.facePos);
                    double speedSq = vx * vx + vy * vy + vz * vz;
                    path.lastFraction = speedSq > 0 ? Math.min(1, Math.sqrt(best / speedSq)) : 0;
                }
                return path;
            }
            if (eggRange > 0) {
                double length = Math.sqrt(vx * vx + vy * vy + vz * vz);
                if (length > 0 && travelled + length >= eggRange) {
                    double t = (eggRange - travelled) / length;
                    path.lastFraction = t;
                    path.impactPosition = new Vec3d(x + vx * t, y + vy * t, z + vz * t);
                    if (collect) path.points.add(path.impactPosition);
                    return path;
                }
                travelled += length;
            }
            if (i + 1 == steps || end.y < -64) {
                if (model == Motion.HOOK) path.impactPosition = end;
                if (collect) {
                    path.lastFraction = held ? 0.75 : 1;
                    path.points.add(held ? new Vec3d(x + vx * 0.75, y + vy * 0.75, z + vz * 0.75) : end);
                }
                break;
            }
            if (collect) path.points.add(end);
            start = end;
            double drag = water.inWater ? model.waterDrag : PROJECTILE_DRAG;
            if (model == Motion.FIREBALL) {
                FireballEntity fireball = (FireballEntity) projectile;
                vx += fireball.accelerationX;
                vy += fireball.accelerationY;
                vz += fireball.accelerationZ;
                if (!water.inWater) drag = .95F;
            }
            if (model == Motion.HOOK) {
                double submerged = submersion(bounds(end, width, height));
                vy += 0.04F * (submerged * 2 - 1);
                drag = 0.92;
                if (submerged > 0) {
                    drag *= 0.9;
                    vy *= 0.8;
                }
            }
            vx *= drag;
            vy *= drag;
            vz *= drag;
            if (model != Motion.HOOK) vy -= model.gravity;
        }
        return path;
    }

    private static Box bounds(Vec3d pos, double width, double height) {
        double hw = width * 0.5;
        return new Box(pos.x - hw, pos.y, pos.z - hw, pos.x + hw, pos.y + height, pos.z + hw);
    }

    private static double submersion(Box box) {
        double amount = 0, h = box.maxY - box.minY;
        for (int i = 0; i < 5; i++) {
            Box slice =
                    new Box(box.minX, box.minY + h * i / 5, box.minZ, box.maxX, box.minY + h * (i + 1) / 5, box.maxZ);
            if (mc.world.containsLiquid(slice, Material.WATER)) amount += 0.2;
        }
        return amount;
    }

    private void renderPredictedTrajectory(Entity projectile, float partialTicks, Path prediction, Color color) {
        if (prediction.points.size() >= 2) {
            double viewerX = mc.getEntityRenderDispatcher().cameraX;
            double viewerY = mc.getEntityRenderDispatcher().cameraY;
            double viewerZ = mc.getEntityRenderDispatcher().cameraZ;
            double startX = RenderUtils.lerpX(projectile, partialTicks);
            double startY = RenderUtils.lerpY(projectile, partialTicks);
            double startZ = RenderUtils.lerpZ(projectile, partialTicks);
            float red = color.getRed() / 255.0F;
            float green = color.getGreen() / 255.0F;
            float blue = color.getBlue() / 255.0F;
            beginLine(bowDepth && projectile == arrowPreview, 2, red, green, blue);
            GL11.glBegin(GL11.GL_LINE_STRIP);
            GL11.glVertex3d(startX - viewerX, startY - viewerY, startZ - viewerZ);

            for (int i = 1; i < prediction.points.size(); i++) {
                Vec3d point = prediction.points.get(i);
                GL11.glVertex3d(point.x - viewerX, point.y - viewerY, point.z - viewerZ);
            }

            GL11.glEnd();
            if (prediction.impactPosition != null) {
                if (this.crossTarget) {
                    renderCrossIndicator(
                            prediction.impactPosition,
                            prediction.hitFace,
                            viewerX,
                            viewerY,
                            viewerZ,
                            red,
                            green,
                            blue,
                            this.autoScale,
                            this.targetLineWidth);
                } else {
                    Box impactBox = this.getPredictedImpactBox(projectile, prediction);
                    RenderUtils.drawOutlinedBox(impactBox, viewerX, viewerY, viewerZ);
                    RenderUtils.drawBoundingBox(impactBox.moved(-viewerX, -viewerY, -viewerZ), red, green, blue, 0.18F);
                }
            }

            if (projectile instanceof ArrowEntity && projectile != this.arrowPreview) {
                this.renderArrowTrajectoryStartMarker(
                        prediction,
                        projectile,
                        partialTicks,
                        startX,
                        startY,
                        startZ,
                        viewerX,
                        viewerY,
                        viewerZ,
                        red,
                        green,
                        blue);
            }
        }
    }

    public static void renderCrossIndicator(
            Vec3d hitPos,
            Direction hitFace,
            double camX,
            double camY,
            double camZ,
            float r,
            float g,
            float b,
            boolean autoScale,
            float lineWidth) {
        double distanceSq = mc.player.squaredDistanceTo(hitPos.x, hitPos.y, hitPos.z);
        double size = autoScale ? Math.min(0.1 * (1.0 + distanceSq / 500.0), 0.5) : 0.1;
        double x = hitPos.x - camX;
        double y = hitPos.y - camY;
        double z = hitPos.z - camZ;
        GL11.glLineWidth(lineWidth);
        GL11.glColor4f(r, g, b, 1.0F);
        GL11.glBegin(GL11.GL_LINES);
        switch (hitFace != null ? hitFace : Direction.UP) {
            case WEST:
            case EAST:
                GL11.glVertex3d(x, y - size, z - size);
                GL11.glVertex3d(x, y + size, z + size);
                GL11.glVertex3d(x, y - size, z + size);
                GL11.glVertex3d(x, y + size, z - size);
                break;
            case NORTH:
            case SOUTH:
                GL11.glVertex3d(x - size, y - size, z);
                GL11.glVertex3d(x + size, y + size, z);
                GL11.glVertex3d(x + size, y - size, z);
                GL11.glVertex3d(x - size, y + size, z);
                break;
            case DOWN:
            case UP:
                GL11.glVertex3d(x - size, y, z - size);
                GL11.glVertex3d(x + size, y, z + size);
                GL11.glVertex3d(x + size, y, z - size);
                GL11.glVertex3d(x - size, y, z + size);
        }

        GL11.glEnd();
    }

    private void renderArrowTrajectoryStartMarker(
            Path prediction,
            Entity projectile,
            float partialTicks,
            double startX,
            double startY,
            double startZ,
            double viewerX,
            double viewerY,
            double viewerZ,
            float red,
            float green,
            float blue) {
        Vec3d direction = this.getArrowTrajectoryMarkerDirection(prediction, projectile, startX, startY, startZ);
        if (direction != null) {
            Vec3d armAxisA = this.getPerpendicularUnitVector(direction);
            if (armAxisA != null) {
                Vec3d armAxisB = this.normalizeVec3(this.cross(direction, armAxisA));
                if (armAxisB != null) {
                    double centerX = startX - direction.x * 0.12;
                    double centerY = startY - direction.y * 0.12;
                    double centerZ = startZ - direction.z * 0.12;
                    double spinAngle = (projectile.ticks + partialTicks) * 0.35;
                    double cosine = Math.cos(spinAngle);
                    double sine = Math.sin(spinAngle);
                    Vec3d rotatedArmAxisA = this.rotateMarkerAxis(armAxisA, armAxisB, cosine, sine);
                    Vec3d rotatedArmAxisB = this.rotateMarkerAxis(armAxisB, armAxisA, cosine, -sine);
                    GL11.glLineWidth(2.0F);
                    GL11.glColor4f(red, green, blue, 1.0F);
                    GL11.glBegin(GL11.GL_LINES);
                    this.addMarkerSegment(
                            centerX, centerY, centerZ, rotatedArmAxisA, direction, viewerX, viewerY, viewerZ);
                    this.addMarkerSegment(
                            centerX,
                            centerY,
                            centerZ,
                            new Vec3d(-rotatedArmAxisA.x, -rotatedArmAxisA.y, -rotatedArmAxisA.z),
                            direction,
                            viewerX,
                            viewerY,
                            viewerZ);
                    this.addMarkerSegment(
                            centerX, centerY, centerZ, rotatedArmAxisB, direction, viewerX, viewerY, viewerZ);
                    this.addMarkerSegment(
                            centerX,
                            centerY,
                            centerZ,
                            new Vec3d(-rotatedArmAxisB.x, -rotatedArmAxisB.y, -rotatedArmAxisB.z),
                            direction,
                            viewerX,
                            viewerY,
                            viewerZ);
                    GL11.glEnd();
                }
            }
        }
    }

    private void addMarkerSegment(
            double centerX,
            double centerY,
            double centerZ,
            Vec3d axis,
            Vec3d direction,
            double viewerX,
            double viewerY,
            double viewerZ) {
        GL11.glVertex3d(
                centerX + axis.x * 0.02 - direction.x * 0.01 - viewerX,
                centerY + axis.y * 0.02 - direction.y * 0.01 - viewerY,
                centerZ + axis.z * 0.02 - direction.z * 0.01 - viewerZ);
        GL11.glVertex3d(
                centerX + axis.x * 0.15 - direction.x * 0.05 - viewerX,
                centerY + axis.y * 0.15 - direction.y * 0.05 - viewerY,
                centerZ + axis.z * 0.15 - direction.z * 0.05 - viewerZ);
    }

    private Vec3d getArrowTrajectoryMarkerDirection(
            Path prediction, Entity projectile, double startX, double startY, double startZ) {
        Vec3d direction =
                this.normalizeVec3(new Vec3d(projectile.velocityX, projectile.velocityY, projectile.velocityZ));
        if (direction != null) {
            return direction;
        }

        if (prediction.points.size() < 2) {
            return null;
        }

        Vec3d nextPoint = prediction.points.get(1);
        return this.normalizeVec3(new Vec3d(nextPoint.x - startX, nextPoint.y - startY, nextPoint.z - startZ));
    }

    private Vec3d getPerpendicularUnitVector(Vec3d direction) {
        Vec3d reference = Math.abs(direction.y) < 0.9 ? new Vec3d(0.0, 1.0, 0.0) : new Vec3d(1.0, 0.0, 0.0);
        return this.normalizeVec3(this.cross(direction, reference));
    }

    private Vec3d rotateMarkerAxis(
            Vec3d primaryAxis, Vec3d secondaryAxis, double primaryWeight, double secondaryWeight) {
        return new Vec3d(
                primaryAxis.x * primaryWeight + secondaryAxis.x * secondaryWeight,
                primaryAxis.y * primaryWeight + secondaryAxis.y * secondaryWeight,
                primaryAxis.z * primaryWeight + secondaryAxis.z * secondaryWeight);
    }

    private Vec3d cross(Vec3d a, Vec3d b) {
        return new Vec3d(a.y * b.z - a.z * b.y, a.z * b.x - a.x * b.z, a.x * b.y - a.y * b.x);
    }

    private Vec3d normalizeVec3(Vec3d vector) {
        double lengthSq = vector.x * vector.x + vector.y * vector.y + vector.z * vector.z;
        if (lengthSq <= 1.0E-6) {
            return null;
        }

        double invLength = 1.0 / Math.sqrt(lengthSq);
        return new Vec3d(vector.x * invLength, vector.y * invLength, vector.z * invLength);
    }

    private Box getPredictedImpactBox(Entity projectile, Path prediction) {
        BlockPos pos = prediction.hitBlockPos;
        if (projectile instanceof ArrowEntity || pos == null)
            return bounds(prediction.impactPosition, projectile.width, projectile.height);
        Box box = BlockUtils.getBlockSelectionBox(pos);
        return box != null
                ? box
                : new Box(pos.getX(), pos.getY(), pos.getZ(), pos.getX() + 1, pos.getY() + 1, pos.getZ() + 1);
    }

    /**
     * Vanilla's water check for an entity with this box: whether it's in water and the normalized flow direction
     * pushing it ({@code entity} is passed to the water blocks, which only use it as the one being pushed).
     */
    static FluidState sampleWater(World world, Box entityBox, Entity entity) {
        Box waterCheckBox = entityBox.grown(0.0, -0.4F, 0.0).contract(0.001, 0.001, 0.001);
        int minX = MathHelper.floor(waterCheckBox.minX);
        int maxX = MathHelper.floor(waterCheckBox.maxX + 1.0);
        int minY = MathHelper.floor(waterCheckBox.minY);
        int maxY = MathHelper.floor(waterCheckBox.maxY + 1.0);
        int minZ = MathHelper.floor(waterCheckBox.minZ);
        int maxZ = MathHelper.floor(waterCheckBox.maxZ + 1.0);
        if (!world.isAreaLoaded(new BlockPos(minX, minY, minZ), new BlockPos(maxX, maxY, maxZ), true)) {
            return DRY;
        }

        boolean inWater = false;
        Vec3d flowDirection = DRY.flowDirection;
        Mutable mutablePos = new Mutable();

        for (int x = minX; x < maxX; x++) {
            for (int y = minY; y < maxY; y++) {
                for (int z = minZ; z < maxZ; z++) {
                    mutablePos.set(x, y, z);
                    BlockState blockState = world.getBlockState(mutablePos);
                    if (blockState.getBlock().getMaterial() == Material.WATER) {
                        double liquidSurfaceY =
                                y + 1 - LiquidBlock.getHeightLoss((Integer) blockState.get(LiquidBlock.LEVEL));
                        if (maxY >= liquidSurfaceY) {
                            inWater = true;
                            flowDirection =
                                    blockState.getBlock().applyMaterialDrag(world, mutablePos, entity, flowDirection);
                        }
                    }
                }
            }
        }

        if (!inWater) return DRY;
        if (flowDirection.length() > 0.0) {
            flowDirection = flowDirection.normalize();
        }

        return new ProjectileTrajectoryRenderer.FluidState(inWater, flowDirection);
    }

    private static Box getBlockSweepBounds(Vec3d start, Vec3d end) {
        return new Box(
                Math.min(start.x, end.x),
                Math.min(start.y, end.y),
                Math.min(start.z, end.z),
                Math.max(start.x, end.x),
                Math.max(start.y, end.y),
                Math.max(start.z, end.z));
    }

    private static Box getVanillaProjectileBounds(Block block, BlockPos pos) {
        block.updateShape(mc.world, pos);
        return block.getOutlineShape(mc.world, pos);
    }

    private static Box intersectBoxes(Box first, Box second) {
        double minX = Math.max(first.minX, second.minX);
        double minY = Math.max(first.minY, second.minY);
        double minZ = Math.max(first.minZ, second.minZ);
        double maxX = Math.min(first.maxX, second.maxX);
        double maxY = Math.min(first.maxY, second.maxY);
        double maxZ = Math.min(first.maxZ, second.maxZ);
        return !(maxX - minX <= 1.0E-7) && !(maxY - minY <= 1.0E-7) && !(maxZ - minZ <= 1.0E-7)
                ? new Box(minX, minY, minZ, maxX, maxY, maxZ)
                : null;
    }

    private static ProjectileTrajectoryRenderer.BlockCollisionResult rayTraceBlockCollisionBoxes(
            Vec3d start, Vec3d end, boolean ignoreBlockWithoutBoundingBox) {
        Box sweepBounds = getBlockSweepBounds(start, end);
        int minX = MathHelper.floor(sweepBounds.minX);
        int maxX = MathHelper.floor(sweepBounds.maxX + 1.0);
        int minY = MathHelper.floor(sweepBounds.minY);
        int maxY = MathHelper.floor(sweepBounds.maxY + 1.0);
        int minZ = MathHelper.floor(sweepBounds.minZ);
        int maxZ = MathHelper.floor(sweepBounds.maxZ + 1.0);
        if (!mc.world.isAreaLoaded(new BlockPos(minX, minY, minZ), new BlockPos(maxX, maxY, maxZ), true)) {
            return MISS;
        }

        List<Box> collisionBoxes = null;
        Mutable mutablePos = new Mutable();
        HitResult bestHit = null;
        double bestDistanceSq = Double.MAX_VALUE;

        for (int x = minX; x < maxX; x++) {
            for (int y = minY; y < maxY; y++) {
                for (int z = minZ; z < maxZ; z++) {
                    mutablePos.set(x, y, z);
                    BlockState blockState = mc.world.getBlockState(mutablePos);
                    Block block = blockState.getBlock();
                    if ((!ignoreBlockWithoutBoundingBox
                                    || block.getCollisionShape(mc.world, mutablePos, blockState) != null)
                            && block.canRayTrace(blockState, false)) {
                        if (collisionBoxes == null) collisionBoxes = new ArrayList<>();
                        else collisionBoxes.clear();
                        Box vanillaProjectileBounds = getVanillaProjectileBounds(block, mutablePos);
                        block.addCollisions(mc.world, mutablePos, blockState, sweepBounds, collisionBoxes, null);

                        for (Box collisionBox : collisionBoxes) {
                            Box projectileCollisionBox = intersectBoxes(collisionBox, vanillaProjectileBounds);
                            if (projectileCollisionBox != null) {
                                HitResult hit = projectileCollisionBox.clip(start, end);
                                if (hit != null) {
                                    double distanceSq = start.squaredDistanceTo(hit.facePos);
                                    if (distanceSq + 1.0E-7 < bestDistanceSq) {
                                        bestDistanceSq = distanceSq;
                                        bestHit = new HitResult(hit.facePos, hit.face, new BlockPos(mutablePos));
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        return bestHit == null ? MISS : new BlockCollisionResult(bestHit, bestDistanceSq);
    }

    /**
     * The first block a projectile moving from {@code start} to {@code end} hits: vanilla's ray trace, or a block's
     * collision box (cut to its outline) when that is hit first.
     */
    public static ProjectileTrajectoryRenderer.BlockCollisionResult getNearestBlockCollision(
            Vec3d start, Vec3d end, boolean ignoreBlockWithoutBoundingBox) {
        HitResult vanillaHit = mc.world.rayTrace(start, end, false, ignoreBlockWithoutBoundingBox, false);
        double vanillaDistanceSq = vanillaHit != null ? start.squaredDistanceTo(vanillaHit.facePos) : Double.MAX_VALUE;
        ProjectileTrajectoryRenderer.BlockCollisionResult collisionBoxHit =
                rayTraceBlockCollisionBoxes(start, end, ignoreBlockWithoutBoundingBox);
        return collisionBoxHit.hit != null && collisionBoxHit.distanceSq + 1.0E-7 < vanillaDistanceSq
                ? collisionBoxHit
                : vanillaHit == null ? MISS : new BlockCollisionResult(vanillaHit, vanillaDistanceSq);
    }

    public static final class BlockCollisionResult {
        public final HitResult hit;
        public final double distanceSq;

        private BlockCollisionResult(HitResult hit, double distanceSq) {
            this.hit = hit;
            this.distanceSq = distanceSq;
        }
    }

    public static final class FluidState {
        public final boolean inWater;
        public final Vec3d flowDirection;

        private FluidState(boolean inWater, Vec3d flowDirection) {
            this.inWater = inWater;
            this.flowDirection = flowDirection;
        }
    }
}
