package pool.party.feral.module.impl.render;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.block.Blocks;
import net.minecraft.block.material.Material;
import net.minecraft.client.render.entity.EntityRenderDispatcher;
import net.minecraft.client.render.world.WorldRenderer;
import net.minecraft.entity.Entity;
import net.minecraft.entity.PrimedTntEntity;
import net.minecraft.entity.living.player.PlayerEntity;
import net.minecraft.entity.projectile.ArrowEntity;
import net.minecraft.entity.projectile.EnderPearlEntity;
import net.minecraft.entity.projectile.FireballEntity;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.item.PotionItem;
import net.minecraft.network.packet.s2c.play.EntityVelocityS2CPacket;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.HitResult;
import net.minecraft.world.World;
import org.lwjgl.opengl.GL11;
import pool.party.feral.event.ReceivePacketEvent;
import pool.party.feral.helper.RotationHelper;
import pool.party.feral.mixin.impl.accessor.IAccessorEntityPlayerSP;
import pool.party.feral.module.Module;
import pool.party.feral.module.ModuleManager;
import pool.party.feral.module.impl.combat.ProjectileAimbot;
import pool.party.feral.module.impl.world.AntiBot;
import pool.party.feral.module.setting.impl.ButtonSetting;
import pool.party.feral.module.setting.impl.ColorSetting;
import pool.party.feral.module.setting.impl.GroupSetting;
import pool.party.feral.module.setting.impl.SliderSetting;
import pool.party.feral.platform.ornithe.ForgeEvents;
import pool.party.feral.utility.BlockUtils;
import pool.party.feral.utility.ExplosionPredictor;
import pool.party.feral.utility.OverlayEntityScans;
import pool.party.feral.utility.ProjectileTrajectoryRenderer;
import pool.party.feral.utility.ProjectileTrajectoryRenderer.Motion;
import pool.party.feral.utility.ProjectileTrajectoryRenderer.Path;
import pool.party.feral.utility.RenderUtils;
import pool.party.feral.utility.Utils;
import pool.party.feral.utility.WorldEntityScan.Kind;

public class Trajectories extends Module {
    private ButtonSetting disableUnchargedBow;
    private ButtonSetting highlightEntities;
    private ButtonSetting shortenLine;
    private SliderSetting lineThickness;
    private SliderSetting target;
    private ButtonSetting autoScale;
    private ButtonSetting addPlayerVelocity;
    private ColorSetting defaultColor;
    private ColorSetting enemyColor;
    private ColorSetting wallColor;
    private ColorSetting groundColor;
    private ButtonSetting riskyPearl;
    private ColorSetting riskyColor;
    private ButtonSetting pearlMissWarning;
    // Predictions live for one tick. Only camera-relative placement changes on most frames.
    private World world;
    private Path heldPath;
    private Motion heldMotion;
    private Entity heldCamera;
    private double lastX, lastY, lastZ, lastVx, lastVy, lastVz, lastRange;
    private int lastSteps;
    private boolean riskChecked, riskResult;
    private final Map<PrimedTntEntity, Vec3d> tntCenters = new IdentityHashMap<>();
    private BlockPos heldPlace;
    private Vec3d heldCenter;
    private boolean tntBedWars;
    private final List<ExplosionPredictor.Result> explosions = new ArrayList<>();
    // The landing the held pearl line showed last, to compare with the real throw.
    private Vec3d heldPearlLanding;
    private long heldPearlLandingTime;
    private final java.util.Set<Integer> checkedPearls = new java.util.HashSet<>();
    /**
     * Vanilla adds a random gaussian (standard deviation 0.0075) to each axis of a throw's direction before multiplying
     * by its speed; Hypixel too (pearl launch speeds vary by exactly that). Risky checks use two standard deviations.
     */
    private static final double THROW_SPREAD = 0.0075 * 2.0;
    /** A spread path landing further than this from the line's landing makes the throw risky. */
    private static final double RISKY_LANDING_DISTANCE = 2.5;

    private static final long HELD_LANDING_MAX_AGE_MS = 500L;
    private SliderSetting maxTicks;
    private ButtonSetting showLanding;
    private ButtonSetting onlyWhenHolding;
    private final ButtonSetting splashPotions;
    private final ButtonSetting fishingRod;
    private final ButtonSetting snowballs;
    private final ButtonSetting eggs;
    private final ButtonSetting enderPearl;
    private ButtonSetting fireball;
    private ButtonSetting fireballThrown;
    private ButtonSetting fireballEnemy;
    private ButtonSetting pearlThrown;
    private ButtonSetting pearlEnemy;
    private ButtonSetting arrowThrown;
    private ButtonSetting arrowEnemy;
    private ButtonSetting enableBowDepth;
    private final ButtonSetting showResult;
    private final GroupSetting resultGroup;
    private final ButtonSetting resultExplosions;
    private final ButtonSetting resultHeldTnt;
    private final ButtonSetting resultPrimedTnt;
    private final ButtonSetting resultPearl;
    private final SliderSetting resultRules;
    private final ButtonSetting resultPlacedOnly;
    private final SliderSetting fireballPower;
    private final SliderSetting tntPower;
    private final ColorSetting breaksColor;
    private final ColorSetting mightBreakColor;
    private final ColorSetting pearlLandingColor;
    private final ProjectileTrajectoryRenderer projectileRenderer = new ProjectileTrajectoryRenderer();
    private final ExplosionPredictor explosionPredictor = new ExplosionPredictor();
    private static final int RULES_AUTO = 0;
    private static final int RULES_BED_WARS = 1;
    /** Hypixel's TNT explodes 49 ticks after it shows up with a fuse of 79: 30 ticks before the fuse runs out. */
    private static final int BEDWARS_TNT_FUSE_OFFSET = 30;

    private static final int MAX_TNT_FUSE = 81;
    /**
     * Hypixel removes a bridge egg after it has flown about this far (path length from your hand; 28 ticks thrown
     * flat, 32 thrown 45 degrees up). The wool keeps being placed up to where it vanished.
     */
    private static final double BRIDGE_EGG_RANGE = 39.2;

    private static final int TARGET_CROSS = 0;

    public Trajectories() {
        super("Trajectories", Module.category.render);
        this.registerSetting(this.lineThickness = new SliderSetting("Line thickness", 2.0, 1.0, 5.0, 0.1));
        this.registerSetting(this.maxTicks = new SliderSetting("Max ticks", 100.0, 30.0, 200.0, 10.0));
        this.registerSetting(this.target = new SliderSetting("Target", 0, new String[] {"Cross", "Box"}));
        this.registerSetting(this.defaultColor = new ColorSetting("Default", 170, 0, 255));
        this.registerSetting(this.enemyColor = new ColorSetting("Enemy Hit", 255, 50, 50));
        this.registerSetting(this.wallColor = new ColorSetting("Wall Hit", 50, 255, 50));
        this.registerSetting(this.groundColor = new ColorSetting("Ground Hit", 85, 255, 255));
        this.registerSetting(this.riskyPearl = new ButtonSetting("Risky pearl color", true));
        this.registerSetting(this.riskyColor = new ColorSetting("Risky", 255, 170, 0));
        this.registerSetting(this.pearlMissWarning = new ButtonSetting("Pearl miss warning", true));
        this.registerSetting(this.autoScale = new ButtonSetting("Auto-scale", true));
        this.registerSetting(this.disableUnchargedBow = new ButtonSetting("Disable uncharged bow", true));
        this.registerSetting(
                this.enableBowDepth = new ButtonSetting("Enable depth (bow)", false, "Items.Enable depth (bow)"));
        this.registerSetting(this.highlightEntities = new ButtonSetting("Highlight on entity", true));
        this.registerSetting(this.shortenLine = new ButtonSetting("Shorten line", false));
        this.registerSetting(this.showLanding = new ButtonSetting("Show landing", true));
        this.registerSetting(this.onlyWhenHolding = new ButtonSetting("Only when holding", true));
        this.registerSetting(this.addPlayerVelocity = new ButtonSetting("Add player velocity", false));
        GroupSetting items = new GroupSetting("Items");
        this.registerSetting(items);
        this.registerSetting(this.splashPotions = new ButtonSetting(items, "Splash potions", true));
        this.registerSetting(this.fishingRod = new ButtonSetting(items, "Fishing rod", true));
        this.registerSetting(this.snowballs = new ButtonSetting(items, "Snowballs", true));
        this.registerSetting(this.eggs = new ButtonSetting(items, "Eggs", true));
        this.registerSetting(this.enderPearl = new ButtonSetting(items, "Ender pearl", true));
        this.registerSetting(this.fireball = new ButtonSetting(items, "Fireball", true));
        this.registerSetting(this.fireballThrown = new ButtonSetting(items, "Fireball (Thrown)", true));
        this.registerSetting(this.fireballEnemy = new ButtonSetting(items, "Fireball (Enemy)", false));
        this.registerSetting(this.pearlThrown = new ButtonSetting(items, "Pearl (Thrown)", true));
        this.registerSetting(this.pearlEnemy = new ButtonSetting(items, "Pearl (Enemy)", false));
        this.registerSetting(this.arrowThrown = new ButtonSetting(items, "Arrow (Thrown)", true));
        this.registerSetting(this.arrowEnemy = new ButtonSetting(items, "Arrow (Enemy)", false));
        this.registerSetting(this.showResult = new ButtonSetting("Show result", false));
        this.resultGroup = new GroupSetting("Result");
        this.registerSetting(this.resultGroup);
        this.registerSetting(this.resultExplosions = new ButtonSetting(this.resultGroup, "Fireball explosion", true));
        this.registerSetting(this.resultHeldTnt = new ButtonSetting(this.resultGroup, "Held TNT", true));
        this.registerSetting(this.resultPrimedTnt = new ButtonSetting(this.resultGroup, "Lit TNT", true));
        this.registerSetting(this.resultPearl = new ButtonSetting(this.resultGroup, "Pearl landing", true));
        this.registerSetting(
                this.resultRules =
                        new SliderSetting(this.resultGroup, "Rules", 0, new String[] {"Auto", "Bed Wars", "Vanilla"}));
        this.registerSetting(this.resultPlacedOnly = new ButtonSetting(this.resultGroup, "Placed blocks only", true));
        this.registerSetting(
                this.fireballPower = new SliderSetting(this.resultGroup, "Fireball power", 2.0, 1.0, 6.0, 0.5));
        this.registerSetting(this.tntPower = new SliderSetting(this.resultGroup, "TNT power", 4.0, 1.0, 6.0, 0.5));
        this.registerSetting(this.breaksColor = new ColorSetting(this.resultGroup, "Breaks", 255, 40, 40));
        this.registerSetting(this.mightBreakColor = new ColorSetting(this.resultGroup, "Might break", 255, 170, 0));
        this.registerSetting(this.pearlLandingColor = new ColorSetting(this.resultGroup, "Landing", 210, 0, 255));
        this.liteModule = true;
    }

    @Override
    public void guiUpdate() {
        this.enableBowDepth.setVisible(this.arrowEnemy.isToggled(), this);
        this.resultGroup.setVisible(this.showResult.isToggled(), this);
    }

    @Override
    public void onDisable() {
        world = null;
        checkedPearls.clear();
        heldPearlLanding = null;
        resetPredictions();
        this.projectileRenderer.clear();
        this.explosionPredictor.clear();
    }

    @ForgeEvents.SubscribeEvent
    public void onWorldUnload(ForgeEvents.WorldEvent.Unload event) {
        onDisable();
    }

    private void resetPredictions() {
        heldPath = null;
        heldCamera = null;
        tntCenters.clear();
        heldPlace = null;
        heldCenter = null;
        explosions.clear();
    }

    private void updateWorld() {
        if (world != mc.world) {
            world = mc.world;
            checkedPearls.clear();
            heldPearlLanding = null;
        }
        resetPredictions();
        projectileRenderer.updateWorld();
        explosionPredictor.tick();
    }

    @ForgeEvents.SubscribeEvent
    public void onReceivePacket(ReceivePacketEvent event) {
        if (event.getPacket() instanceof EntityVelocityS2CPacket) {
            this.projectileRenderer.onVelocityPacket((EntityVelocityS2CPacket) event.getPacket());
        }

        this.projectileRenderer.onPacket(event.getPacket());

        this.explosionPredictor.onPacket(event.getPacket());
    }

    @ForgeEvents.SubscribeEvent
    public void onClientTick(ForgeEvents.TickEvent.ClientTickEvent event) {
        if (event.phase == ForgeEvents.TickEvent.Phase.END) {
            updateWorld();
            if (this.pearlMissWarning.isToggled() && Utils.nullCheck() && mc.world != null) {
                this.checkOwnPearls(event);
            }
        }
    }

    public boolean checksPearls() {
        return pearlMissWarning.isToggled();
    }

    public boolean showsPrimedTnt() {
        return showResult.isToggled() && resultPrimedTnt.isToggled();
    }

    /** Compare the server's launch velocity with the landing shown just before the throw. */
    private void checkOwnPearls(ForgeEvents.TickEvent.ClientTickEvent event) {
        if (this.checkedPearls.size() > 100) {
            this.checkedPearls.clear();
        }

        double eyeX = mc.player.x;
        double eyeY = mc.player.y + mc.player.getEyeHeight();
        double eyeZ = mc.player.z;
        for (Entity entity : OverlayEntityScans.tick(event, mc, Kind.THROWN_PROJECTILES)) {
            if (!(entity instanceof EnderPearlEntity)
                    || entity.removed
                    || this.checkedPearls.contains(entity.getNetworkId())) {
                continue;
            }

            if (entity.ticks > 5 || entity.squaredDistanceTo(eyeX, eyeY, eyeZ) > 9.0) {
                this.checkedPearls.add(entity.getNetworkId());
                continue;
            }

            double speedSq = entity.velocityX * entity.velocityX
                    + entity.velocityY * entity.velocityY
                    + entity.velocityZ * entity.velocityZ;
            if (entity.ticks < 1 || speedSq < 0.25) {
                continue; // its velocity hasn't arrived yet
            }

            this.checkedPearls.add(entity.getNetworkId());
            Vec3d landing = this.projectileRenderer.predictPearlLanding((EnderPearlEntity) entity);
            Vec3d shown = System.currentTimeMillis() - this.heldPearlLandingTime <= HELD_LANDING_MAX_AGE_MS
                    ? this.heldPearlLanding
                    : null;
            if (landing == null) {
                this.warnPearl("&cPearl won't land!");
            } else if (shown != null && landing.distanceTo(shown) > RISKY_LANDING_DISTANCE) {
                this.warnPearl("&6Pearl lands " + Math.round(landing.distanceTo(shown)) + " blocks off");
            }
        }
    }

    private void warnPearl(String text) {
        String message = text.replace('&', '\u00a7');
        mc.gui.setTitles(null, null, 0, 25, 5);
        mc.gui.setTitles(null, message, -1, -1, -1);
        mc.gui.setTitles("", null, -1, -1, -1);
        mc.player.playSound("note.bass", 1.0F, 0.5F);
    }

    /**
     * Whether the random spread of a throw could change the outcome: a held pearl that lands, but one of its spread
     * paths (two standard deviations up, down, left, right, faster or slower) doesn't, or lands far from it.
     */
    private boolean isRiskyPearl(
            Vec3d start,
            double dirX,
            double dirY,
            double dirZ,
            double velocity,
            double extraX,
            double extraY,
            double extraZ,
            int maxSteps,
            Vec3d landing) {
        // Two directions at right angles to the throw: sideways and "up" relative to it.
        double rightX = -dirZ;
        double rightZ = dirX;
        double rightLen = Math.sqrt(rightX * rightX + rightZ * rightZ);
        if (rightLen < 1.0E-4) {
            rightX = 1.0;
            rightZ = 0.0;
        } else {
            rightX /= rightLen;
            rightZ /= rightLen;
        }

        double upX = -rightZ * dirY;
        double upY = rightZ * dirX - rightX * dirZ;
        double upZ = rightX * dirY;
        for (int i = 0; i < 6; i++) {
            double sign = (i & 1) == 0 ? THROW_SPREAD : -THROW_SPREAD;
            double dx = i < 2 ? upX : i < 4 ? rightX : dirX;
            double dy = i < 2 ? upY : i < 4 ? 0 : dirY;
            double dz = i < 2 ? upZ : i < 4 ? rightZ : dirZ;
            Vec3d variant = ProjectileTrajectoryRenderer.predictHeld(
                            Motion.PEARL,
                            start,
                            (dirX + dx * sign) * velocity + extraX,
                            (dirY + dy * sign) * velocity + extraY,
                            (dirZ + dz * sign) * velocity + extraZ,
                            maxSteps,
                            0,
                            false)
                    .landingOrigin;
            if (variant == null || variant.distanceTo(landing) > RISKY_LANDING_DISTANCE) return true;
        }
        return false;
    }

    public boolean showsThrownProjectiles() {
        return this.fireballThrown.isToggled() || this.pearlThrown.isToggled() || this.arrowThrown.isToggled();
    }

    private void renderItemTrajectories(ForgeEvents.RenderWorldLastEvent event) {
        float partialTicks = event.partialTicks;
        this.projectileRenderer.configureTarget(
                this.target.is(TARGET_CROSS),
                this.autoScale.isToggled(),
                (float) this.lineThickness.getInput(),
                this.enableBowDepth.isToggled());
        ItemStack localHeldStack = mc.player.getDisplayItemInHand();
        if (this.fireball.isToggled() && localHeldStack != null && localHeldStack.getItem() == Items.FIRE_CHARGE) {
            this.projectileRenderer.renderHeld(mc.player, partialTicks);
        }

        if (this.showsThrownProjectiles()) {
            for (Entity entity : OverlayEntityScans.render(event, mc, Kind.THROWN_PROJECTILES)) {
                if (entity instanceof FireballEntity && this.fireballThrown.isToggled()
                        || entity instanceof EnderPearlEntity && this.pearlThrown.isToggled()
                        || entity instanceof ArrowEntity && this.arrowThrown.isToggled()) {
                    this.projectileRenderer.renderThrown(entity, partialTicks);
                }
            }
        }

        if (this.fireballEnemy.isToggled() || this.pearlEnemy.isToggled() || this.arrowEnemy.isToggled()) {
            for (PlayerEntity player : mc.world.players) {
                if (player == mc.player || player.removed || player.deathTicks != 0 || player.isSpectator()) continue;
                ItemStack held = player.getDisplayItemInHand();
                if (held == null) continue;
                Item item = held.getItem();
                if ((item == Items.FIRE_CHARGE && fireballEnemy.isToggled()
                                || item == Items.ENDER_PEARL && pearlEnemy.isToggled()
                                || item == Items.BOW && arrowEnemy.isToggled())
                        && !AntiBot.isBot(player)
                        && !Utils.isFriended(player)
                        && !Utils.isTeammate(player)) {
                    projectileRenderer.renderHeld(player, partialTicks);
                }
            }
        }
    }

    private float getBowVelocity(float partialTicks) {
        int timeLeft = mc.player.getItemUseTimer();
        float drawTicks = 72000 - timeLeft + partialTicks;
        float f = drawTicks / 20.0F;
        f = (f * f + f * 2.0F) / 3.0F;
        if (f > 1.0F) {
            f = 1.0F;
        }

        return f * 2.0F * 1.5F;
    }

    private Motion heldMotion(ItemStack stack) {
        if (stack == null) return null;
        Item item = stack.getItem();
        if (item == Items.BOW) return Motion.ARROW;
        if (item == Items.ENDER_PEARL && enderPearl.isToggled()) return Motion.PEARL;
        if (item == Items.SNOWBALL && snowballs.isToggled() || item == Items.EGG && eggs.isToggled())
            return Motion.THROWABLE;
        if (item == Items.EXPERIENCE_BOTTLE) return Motion.EXPERIENCE;
        if (item == Items.POTION && splashPotions.isToggled() && PotionItem.isSplashPotion(stack.getMetadata()))
            return Motion.POTION;
        return item == Items.FISHING_ROD && fishingRod.isToggled() ? Motion.HOOK : null;
    }

    private boolean isHypixelBedwars() {
        return Utils.isHypixel() && Utils.sidebarTitleContainsBedWars();
    }

    private boolean isBedbugSnowball(ItemStack stack) {
        if (stack != null && stack.getItem() == Items.SNOWBALL) {
            String name = stack.getHoverName();
            return name == null ? false : Utils.stripString(name).toLowerCase().contains("bedbug");
        } else {
            return false;
        }
    }

    @ForgeEvents.SubscribeEvent
    public void onRenderWorld(ForgeEvents.RenderWorldLastEvent event) {
        if (!Utils.nullCheck() || mc.world == null) return;
        if (world != mc.world) updateWorld();
        projectileRenderer.fireballExplosions.clear();
        projectileRenderer.pearlLandings.clear();
        try {
            renderItemTrajectories(event);
            renderLocal(event.partialTicks);
        } finally {
            projectileRenderer.finishLines();
        }
        if (showResult.isToggled()) renderResults(event);
    }

    private void renderLocal(float partialTicks) {
        PlayerEntity player = mc.player;
        ItemStack stack = player.getDisplayItemInHand();
        Motion model = heldMotion(stack);
        if (model == null) return;
        ProjectileAimbot aim = ModuleManager.projectileAimbot;
        double speed = 1.5;
        if (model == Motion.ARROW) {
            if (aim != null && aim.hasBowPath()) return;
            speed = getBowVelocity(partialTicks);
            if (disableUnchargedBow.isToggled() && (!player.hasItemInUse() || speed < 0.1)) return;
        } else if (model == Motion.EXPERIENCE) speed = 0.7;
        else if (model == Motion.POTION) speed = 0.5;
        else if (stack.getItem() == Items.SNOWBALL && isHypixelBedwars() && isBedbugSnowball(stack)) speed = 1.75;

        // Use the last movement packet for physics: use-item is sent before the next movement packet.
        IAccessorEntityPlayerSP sent = (IAccessorEntityPlayerSP) player;
        RotationHelper rotations = RotationHelper.get();
        boolean silent = aim != null && aim.hasSilentAim() && rotations.isActive();
        Float silentYaw = silent ? rotations.getServerYaw() : null;
        Float silentPitch = silent ? rotations.getServerPitch() : null;
        float yaw = (float) Math.toRadians(silentYaw == null ? sent.getLastReportedYaw() : silentYaw);
        float pitch = (float) Math.toRadians(silentPitch == null ? sent.getLastReportedPitch() : silentPitch);
        double x = sent.getLastReportedPosX() - MathHelper.cos(yaw) * 0.16F;
        double y = sent.getLastReportedPosY() + player.getEyeHeight() - 0.1;
        double z = sent.getLastReportedPosZ() - MathHelper.sin(yaw) * 0.16F;
        double dirX = -MathHelper.sin(yaw) * MathHelper.cos(pitch);
        double dirY = -MathHelper.sin(
                model == Motion.POTION || model == Motion.EXPERIENCE ? pitch - (float) Math.toRadians(20) : pitch);
        double dirZ = MathHelper.cos(yaw) * MathHelper.cos(pitch);
        double length = Math.sqrt(dirX * dirX + dirY * dirY + dirZ * dirZ);
        dirX /= length;
        dirY /= length;
        dirZ /= length;
        boolean moving = addPlayerVelocity.isToggled();
        double extraX = moving ? player.velocityX : 0;
        double extraY = moving && !player.onGround ? player.velocityY : 0;
        double extraZ = moving ? player.velocityZ : 0;
        double vx = dirX * speed + extraX, vy = dirY * speed + extraY, vz = dirZ * speed + extraZ;
        double range = stack.getItem() == Items.EGG && isHypixelBedwars() ? BRIDGE_EGG_RANGE : 0;
        int steps = (int) maxTicks.getInput();
        if (heldPath == null
                || model != heldMotion
                || heldCamera != mc.getCamera()
                || lastSteps != steps
                || lastRange != range
                || x != lastX
                || y != lastY
                || z != lastZ
                || vx != lastVx
                || vy != lastVy
                || vz != lastVz) {
            heldPath =
                    ProjectileTrajectoryRenderer.predictHeld(model, new Vec3d(x, y, z), vx, vy, vz, steps, range, true);
            heldMotion = model;
            heldCamera = mc.getCamera();
            lastSteps = steps;
            lastRange = range;
            lastX = x;
            lastY = y;
            lastZ = z;
            lastVx = vx;
            lastVy = vy;
            lastVz = vz;
            riskChecked = false;
        }
        boolean risky = false;
        if (model == Motion.PEARL) {
            heldPearlLanding = heldPath.landingOrigin;
            heldPearlLandingTime = System.currentTimeMillis();
            if (heldPearlLanding != null) {
                projectileRenderer.pearlLandings.add(heldPearlLanding);
                if (riskyPearl.isToggled()) {
                    if (!riskChecked) {
                        riskResult = isRiskyPearl(
                                new Vec3d(x, y, z),
                                dirX,
                                dirY,
                                dirZ,
                                speed,
                                extraX,
                                extraY,
                                extraZ,
                                steps,
                                heldPearlLanding);
                        riskChecked = true;
                    }
                    risky = riskResult;
                }
            }
        }
        drawLocal(heldPath, partialTicks, risky);
    }

    private void drawLocal(Path path, float partialTicks, boolean risky) {
        EntityRenderDispatcher camera = mc.getEntityRenderDispatcher();
        Entity hit = path.hitEntity;
        boolean vertical = path.hitFace == Direction.DOWN || path.hitFace == Direction.UP;
        int color = (risky
                        ? riskyColor
                        : hit != null
                                ? enemyColor
                                : path.hitBlockPos == null ? defaultColor : vertical ? groundColor : wallColor)
                .getColor();
        float r = (color >> 16 & 255) / 255F, g = (color >> 8 & 255) / 255F, b = (color & 255) / 255F;
        projectileRenderer.beginLine(
                heldMotion == Motion.ARROW && enableBowDepth.isToggled(), (float) lineThickness.getInput(), r, g, b);

        // Anchor the line to the interpolated hand. The offset fades to zero at the actual hit.
        IAccessorEntityPlayerSP sent = (IAccessorEntityPlayerSP) mc.player;
        double dx = RenderUtils.lerpX(mc.player, partialTicks) - sent.getLastReportedPosX();
        double dy = RenderUtils.lerpY(mc.player, partialTicks) - sent.getLastReportedPosY();
        double dz = RenderUtils.lerpZ(mc.player, partialTicks) - sent.getLastReportedPosZ();
        if (dx * dx + dy * dy + dz * dz > 16) dx = dy = dz = 0;
        path.drawHeld(dx, dy, dz, mc.options.perspective == 0 ? 0.5 : 0, shortenLine.isToggled());
        if (hit != null && highlightEntities.isToggled()) {
            Box box = path.hitEntityBox.moved(
                    RenderUtils.lerpX(hit, partialTicks) - hit.x,
                    RenderUtils.lerpY(hit, partialTicks) - hit.y,
                    RenderUtils.lerpZ(hit, partialTicks) - hit.z);
            RenderUtils.drawOutlinedBox(box, camera.cameraX, camera.cameraY, camera.cameraZ);
        } else if (path.hitBlockPos != null && !showLanding.isToggled()) {
            Box box = BlockUtils.getBlockSelectionBox(path.hitBlockPos);
            if (box != null) RenderUtils.drawOutlinedBox(box, camera.cameraX, camera.cameraY, camera.cameraZ);
        }
        if (showLanding.isToggled() && path.impactPosition != null) {
            renderLandingIndicator(
                    path.impactPosition,
                    path.hitFace,
                    camera.cameraX,
                    camera.cameraY,
                    camera.cameraZ,
                    r,
                    g,
                    b,
                    hit != null);
        }
    }

    private boolean bedWarsRules() {
        return this.resultRules.is(RULES_AUTO)
                ? Utils.sidebarTitleContainsBedWars()
                : this.resultRules.is(RULES_BED_WARS);
    }

    private void renderResults(ForgeEvents.RenderWorldLastEvent event) {
        boolean bedWarsRules = this.bedWarsRules();
        boolean placedOnly = bedWarsRules && this.resultPlacedOnly.isToggled();
        explosions.clear();
        if (tntBedWars != bedWarsRules) {
            tntBedWars = bedWarsRules;
            heldPlace = null;
            tntCenters.clear();
        }
        if (this.resultExplosions.isToggled()) {
            float power = (float) this.fireballPower.getInput();
            for (Vec3d center : this.projectileRenderer.fireballExplosions) {
                explosions.add(this.explosionPredictor.predict(
                        center, power, ExplosionPredictor.Source.FIREBALL, bedWarsRules, placedOnly));
            }
        }

        float tntPower = (float) this.tntPower.getInput();
        if (this.resultHeldTnt.isToggled()) {
            Vec3d center = this.heldTntCenter();
            if (center != null) {
                explosions.add(this.explosionPredictor.predict(
                        center, tntPower, ExplosionPredictor.Source.TNT, bedWarsRules, placedOnly));
            }
        }

        if (this.resultPrimedTnt.isToggled()) {
            for (Entity entity : OverlayEntityScans.render(event, mc, Kind.PRIMED_TNT)) {
                if (entity instanceof PrimedTntEntity && !entity.removed) {
                    PrimedTntEntity tnt = (PrimedTntEntity) entity;
                    Vec3d center = tntCenters.get(tnt);
                    if (center == null) {
                        int fuse = bedWarsRules ? tnt.fuseTimer - BEDWARS_TNT_FUSE_OFFSET : tnt.fuseTimer + 1;
                        if (fuse <= 0) continue;
                        center = tntCenter(tnt, tnt.getShape(), tnt.velocityX, tnt.velocityY, tnt.velocityZ, fuse);
                        tntCenters.put(tnt, center);
                    }
                    explosions.add(this.explosionPredictor.predict(
                            center, tntPower, ExplosionPredictor.Source.TNT, bedWarsRules, placedOnly));
                }
            }
        }

        List<Vec3d> landings = this.resultPearl.isToggled() ? this.projectileRenderer.pearlLandings : null;
        if (explosions.isEmpty() && (landings == null || landings.isEmpty())) {
            return;
        }

        EntityRenderDispatcher rm = mc.getEntityRenderDispatcher();
        RenderUtils.withWorldOverlay(false, () -> {
            GL11.glEnable(GL11.GL_LINE_SMOOTH);
            GL11.glLineWidth(1.5F);
            int sure = breaksColor.getColor(), maybe = mightBreakColor.getColor();
            if (explosions.size() == 1) {
                ExplosionPredictor.Result result = explosions.get(0);
                for (BlockPos pos : result.maybe) drawBlock(pos, maybe, 0.15F, rm);
                for (BlockPos pos : result.sure) drawBlock(pos, sure, 0.3F, rm);
            } else if (!explosions.isEmpty()) {
                // Overlapping explosions share a single fill, using the surest outcome.
                Map<BlockPos, Boolean> blocks = new LinkedHashMap<>();
                for (ExplosionPredictor.Result result : explosions) {
                    for (BlockPos pos : result.maybe) blocks.putIfAbsent(pos, false);
                    for (BlockPos pos : result.sure) blocks.put(pos, true);
                }
                for (Map.Entry<BlockPos, Boolean> entry : blocks.entrySet()) {
                    drawBlock(entry.getKey(), entry.getValue() ? sure : maybe, entry.getValue() ? 0.3F : 0.15F, rm);
                }
            }
            if (landings != null) {
                int color = this.pearlLandingColor.getColor();
                for (Vec3d landing : landings) {
                    Box box = new Box(
                            landing.x - 0.3,
                            landing.y,
                            landing.z - 0.3,
                            landing.x + 0.3,
                            landing.y + 1.8,
                            landing.z + 0.3);
                    this.drawResultBox(box.moved(-rm.cameraX, -rm.cameraY, -rm.cameraZ), color, 0.15F);
                }
            }
        });
    }

    private void drawBlock(BlockPos pos, int color, float alpha, EntityRenderDispatcher rm) {
        double x = pos.getX() - rm.cameraX, y = pos.getY() - rm.cameraY, z = pos.getZ() - rm.cameraZ;
        drawResultBox(new Box(x - 0.002, y - 0.002, z - 0.002, x + 1.002, y + 1.002, z + 1.002), color, alpha);
    }

    private void drawResultBox(Box box, int color, float alpha) {
        RenderUtils.drawSolidBox(box, Utils.mergeAlpha(color, (int) (alpha * 255)));
        RenderUtils.glColor(color, 0.9F);
        WorldRenderer.renderOutlineShape(box);
    }

    /** Where held TNT would be placed (the face you look at) and explode, if you right-clicked now. */
    private Vec3d heldTntCenter() {
        ItemStack held = mc.player.getDisplayItemInHand();
        if (held == null
                || held.getItem() != Item.byBlock(Blocks.TNT)
                || mc.crosshairTarget == null
                || mc.crosshairTarget.type != HitResult.Type.BLOCK
                || mc.crosshairTarget.getPos() == null) {
            return null;
        }

        BlockPos place = mc.crosshairTarget.getPos().offset(mc.crosshairTarget.face);
        if (mc.world.getBlockState(place).getBlock().getMaterial() != Material.AIR) {
            return null;
        }

        if (!place.equals(heldPlace)) {
            // The random horizontal kick isn't known before priming. Trace the centre of the placement.
            double x = place.getX() + 0.5, y = place.getY(), z = place.getZ() + 0.5;
            double half = 0.98F * 0.5;
            Box box = new Box(x - half, y, z - half, x + half, y + 0.98F, z + half);
            heldCenter = tntCenter(null, box, 0, 0.2F, 0, tntBedWars ? 80 - BEDWARS_TNT_FUSE_OFFSET : MAX_TNT_FUSE);
            heldPlace = place;
        }
        return heldCenter;
    }

    /** Vanilla moves before testing fuseTimer--. The Bed Wars offset uses observed server timing. */
    private Vec3d tntCenter(PrimedTntEntity tnt, Box box, double motionX, double motionY, double motionZ, int fuse) {
        for (int tick = 0; tick < Math.min(fuse, MAX_TNT_FUSE); tick++) {
            motionY -= 0.04F;
            Box sweep = box.expanded(motionX, motionY, motionZ);
            List<Box> collisions =
                    tnt == null ? mc.world.getBlockCollisions(sweep) : mc.world.getCollisions(tnt, sweep);
            double moveY = motionY;
            for (Box collision : collisions) {
                moveY = collision.intersectY(box, moveY);
            }

            if (moveY != 0) box = box.moved(0.0, moveY, 0.0);
            double moveX = motionX;
            for (Box collision : collisions) {
                moveX = collision.intersectX(box, moveX);
            }

            if (moveX != 0) box = box.moved(moveX, 0.0, 0.0);
            double moveZ = motionZ;
            for (Box collision : collisions) {
                moveZ = collision.intersectZ(box, moveZ);
            }

            if (moveZ != 0) box = box.moved(0.0, 0.0, moveZ);
            boolean onGround = moveY != motionY && motionY < 0.0;
            motionX = moveX != motionX ? 0.0 : motionX * 0.98F;
            motionY = moveY != motionY ? 0.0 : motionY * 0.98F;
            motionZ = moveZ != motionZ ? 0.0 : motionZ * 0.98F;
            if (onGround) {
                motionX *= 0.7F;
                motionZ *= 0.7F;
                if (motionX == 0 && motionZ == 0) break;
            }
        }

        return new Vec3d(
                (box.minX + box.maxX) * 0.5,
                box.minY + (tntBedWars ? 0 : (tnt == null ? 0.98F : tnt.height) / 16F),
                (box.minZ + box.maxZ) * 0.5);
    }

    private void renderLandingIndicator(
            Vec3d hitPos,
            Direction hitFace,
            double camX,
            double camY,
            double camZ,
            float r,
            float g,
            float b,
            boolean entityHit) {
        if (this.target.is(TARGET_CROSS)) {
            ProjectileTrajectoryRenderer.renderCrossIndicator(
                    hitPos, hitFace, camX, camY, camZ, r, g, b, this.autoScale.isToggled(), (float)
                            this.lineThickness.getInput());
        } else {
            double boxSize = entityHit ? 0.4 : 0.2;
            Box worldBox = new Box(
                    hitPos.x - boxSize,
                    hitPos.y - boxSize,
                    hitPos.z - boxSize,
                    hitPos.x + boxSize,
                    hitPos.y + boxSize,
                    hitPos.z + boxSize);
            GL11.glLineWidth(2.0F);
            GL11.glColor4f(r, g, b, 1.0F);
            RenderUtils.drawOutlinedBox(worldBox, camX, camY, camZ);
            Box renderBox = worldBox.moved(-camX, -camY, -camZ);
            GL11.glColor4f(r, g, b, 0.3F);
            RenderUtils.drawBoundingBox(renderBox, r, g, b, 0.3F);
            double x = hitPos.x - camX;
            double y = hitPos.y - camY;
            double z = hitPos.z - camZ;
            double crossSize = entityHit ? 0.5 : 0.3;
            GL11.glLineWidth(1.5F);
            GL11.glColor4f(r, g, b, 1.0F);
            GL11.glBegin(GL11.GL_LINES);
            GL11.glVertex3d(x - crossSize, y, z);
            GL11.glVertex3d(x + crossSize, y, z);
            GL11.glVertex3d(x, y - crossSize, z);
            GL11.glVertex3d(x, y + crossSize, z);
            GL11.glVertex3d(x, y, z - crossSize);
            GL11.glVertex3d(x, y, z + crossSize);
            GL11.glEnd();
        }
    }
}
