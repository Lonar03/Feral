package pool.party.feral.module.impl.render;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.block.Blocks;
import net.minecraft.block.material.Material;
import net.minecraft.client.render.entity.EntityRenderDispatcher;
import net.minecraft.entity.Entity;
import net.minecraft.entity.PrimedTntEntity;
import net.minecraft.entity.living.ArmorStandEntity;
import net.minecraft.entity.living.LivingEntity;
import net.minecraft.entity.living.player.PlayerEntity;
import net.minecraft.entity.projectile.ArrowEntity;
import net.minecraft.entity.projectile.EnderPearlEntity;
import net.minecraft.entity.projectile.FireballEntity;
import net.minecraft.item.BowItem;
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
import org.lwjgl.opengl.GL11;
import pool.party.feral.event.PreExplosionPacketEvent;
import pool.party.feral.event.ReceivePacketEvent;
import pool.party.feral.helper.RotationHelper;
import pool.party.feral.mixin.impl.accessor.IAccessorEntityPlayerSP;
import pool.party.feral.module.Module;
import pool.party.feral.module.ModuleManager;
import pool.party.feral.module.impl.player.AutoAim;
import pool.party.feral.module.impl.world.AntiBot;
import pool.party.feral.module.setting.impl.ButtonSetting;
import pool.party.feral.module.setting.impl.ColorSetting;
import pool.party.feral.module.setting.impl.GroupSetting;
import pool.party.feral.module.setting.impl.SliderSetting;
import pool.party.feral.platform.ornithe.ForgeEvents;
import pool.party.feral.utility.BlockUtils;
import pool.party.feral.utility.ExplosionPredictor;
import pool.party.feral.utility.FireballSImulator;
import pool.party.feral.utility.OverlayEntityScans;
import pool.party.feral.utility.ProjectileTrajectoryRenderer;
import pool.party.feral.utility.RenderUtils;
import pool.party.feral.utility.Utils;
import pool.party.feral.utility.WorldEntityScan.Kind;

public class Trajectories extends Module {
    private static final int HIT_NONE = 0;
    private static final int HIT_ENTITY = 1;
    private static final int HIT_WALL = 2;
    private static final int HIT_GROUND = 3;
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
    // Risky-throw check of the held pearl: only redone when what the server would throw with changes.
    private String riskKey;
    private boolean riskResult;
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
    // TEMPORARY: remove with TrajectoriesDebug once the Result option is tuned.
    private final ButtonSetting debugLog;
    private final TrajectoriesDebug debug = new TrajectoriesDebug(this);
    private final ProjectileTrajectoryRenderer projectileRenderer = new ProjectileTrajectoryRenderer();
    private final ExplosionPredictor explosionPredictor = new ExplosionPredictor();
    private static final int RULES_AUTO = 0;
    private static final int RULES_BED_WARS = 1;
    /** Hypixel's TNT explodes 49 ticks after it shows up with a fuse of 79: 30 ticks before the fuse runs out. */
    private static final int BEDWARS_TNT_FUSE_OFFSET = 30;

    private static final int MAX_TNT_FUSE = 80;
    /**
     * Hypixel removes a bridge egg after it has flown about this far (path length from your hand; 28 ticks thrown
     * flat, 32 thrown 45 degrees up). The wool keeps being placed up to where it vanished.
     */
    private static final double BRIDGE_EGG_RANGE = 39.2;

    private static final double ARROW_WATER_DRAG = 0.6;
    private static final double THROWABLE_WATER_DRAG = 0.8;
    private static final double FISH_HOOK_DRAG = 0.92;
    private static final double WATER_FLOW_ACCELERATION = 0.014;
    private static final double WATER_CHECK_EXPAND_Y = -0.4F;
    private static final double WATER_CHECK_CONTRACT = 0.001;
    private static final double LAVA_CHECK_EXPAND_XZ = -0.1F;
    private static final double LAVA_CHECK_EXPAND_Y = -0.4F;
    private static final int FISH_HOOK_WATER_SLICE_COUNT = 5;
    private static final double FISH_HOOK_BUOYANCY_ACCELERATION = 0.04F;
    private static final double FISH_HOOK_WATER_VERTICAL_DAMPING = 0.8;
    private static final double FISH_HOOK_WATER_DRAG_MULTIPLIER = 0.9;
    private static final double FIRST_PERSON_RENDER_CLIP_DISTANCE = 0.5;
    private static final double COLLISION_EPSILON_SQ = 1.0E-7;
    private static final double ENTITY_HIT_EXPANSION = 0.3;
    private static final float BEDBUG_SNOWBALL_VELOCITY = 1.75F;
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
        this.registerSetting(this.debugLog = new ButtonSetting(this.resultGroup, "Debug log (temporary)", false));
        this.liteModule = true;
    }

    @Override
    public void guiUpdate() {
        this.enableBowDepth.setVisible(this.arrowEnemy.isToggled(), this);
        this.resultGroup.setVisible(this.showResult.isToggled(), this);
    }

    @Override
    public void onDisable() {
        this.projectileRenderer.clear();
        this.explosionPredictor.clear();
        this.debug.clear();
    }

    @ForgeEvents.SubscribeEvent
    public void onReceivePacket(ReceivePacketEvent event) {
        if (event.getPacket() instanceof EntityVelocityS2CPacket) {
            this.projectileRenderer.onVelocityPacket((EntityVelocityS2CPacket) event.getPacket());
        }

        this.projectileRenderer.onPacket(event.getPacket());

        this.explosionPredictor.onPacket(event.getPacket());
        if (this.debugLog.isToggled()) {
            this.debug.onPacket(event.getPacket());
        }
    }

    @ForgeEvents.SubscribeEvent
    public void onExplosion(PreExplosionPacketEvent event) {
        // handleExplosion also runs on the network thread first, before it's queued for the main thread.
        if (this.debugLog.isToggled() && mc.isOnSameThread()) {
            this.debug.onExplosion(event.packet);
        }
    }

    @ForgeEvents.SubscribeEvent
    public void onClientTick(ForgeEvents.TickEvent.ClientTickEvent event) {
        if (event.phase == ForgeEvents.TickEvent.Phase.END) {
            this.projectileRenderer.updateWorld();
            this.explosionPredictor.tick();
            if (this.pearlMissWarning.isToggled() && Utils.nullCheck() && mc.world != null) {
                this.checkOwnPearls();
            }
            if (this.debugLog.isToggled()) {
                this.debug.tick();
            }
        }
    }

    /**
     * Right after you throw a pearl the server has sent its real velocity, so its landing is known exactly: warn when it
     * won't land, or lands far from where the held line showed.
     */
    private void checkOwnPearls() {
        if (this.checkedPearls.size() > 100) {
            this.checkedPearls.clear();
        }

        double eyeX = mc.player.x;
        double eyeY = mc.player.y + mc.player.getEyeHeight();
        double eyeZ = mc.player.z;
        for (Entity entity : mc.world.entities) {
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
            double posX,
            double posY,
            double posZ,
            double dirX,
            double dirY,
            double dirZ,
            double velocity,
            double[] extra,
            Trajectories.TrajectoryProps props,
            int maxSteps,
            Vec3d landing) {
        String key = posX + "," + posY + "," + posZ + "," + dirX + "," + dirY + "," + dirZ + "," + velocity + ","
                + extra[0] + "," + extra[1] + "," + extra[2] + "," + landing + "," + mc.player.ticks;
        if (key.equals(this.riskKey)) {
            return this.riskResult;
        }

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
        double[][] offsets = {
            {upX, upY, upZ},
            {-upX, -upY, -upZ},
            {rightX, 0.0, rightZ},
            {-rightX, 0.0, -rightZ},
            {dirX, dirY, dirZ},
            {-dirX, -dirY, -dirZ}
        };
        boolean risky = false;
        for (double[] offset : offsets) {
            double motX = (dirX + offset[0] * THROW_SPREAD) * velocity + extra[0];
            double motY = (dirY + offset[1] * THROW_SPREAD) * velocity + extra[1];
            double motZ = (dirZ + offset[2] * THROW_SPREAD) * velocity + extra[2];
            Vec3d variant = this.simulatePearlLanding(posX, posY, posZ, motX, motY, motZ, props, maxSteps);
            if (variant == null || variant.distanceTo(landing) > RISKY_LANDING_DISTANCE) {
                risky = true;
                break;
            }
        }

        this.riskKey = key;
        this.riskResult = risky;
        return risky;
    }

    /** Where a pearl thrown like this puts you (same physics as the held line), or null if it doesn't land. */
    private Vec3d simulatePearlLanding(
            double posX,
            double posY,
            double posZ,
            double motX,
            double motY,
            double motZ,
            Trajectories.TrajectoryProps props,
            int maxSteps) {
        double[] mot = new double[3];
        double hw = props.hitboxRadius;
        for (int i = 0; i < maxSteps; i++) {
            Trajectories.FluidState fluidState = this.sampleFluidState(posX, posY, posZ, props);
            mot[0] = motX;
            mot[1] = motY;
            mot[2] = motZ;
            this.applyWaterFlowAcceleration(fluidState, mot);
            motX = mot[0];
            motY = mot[1];
            motZ = mot[2];
            Vec3d start = new Vec3d(posX, posY, posZ);
            Vec3d end = new Vec3d(posX + motX, posY + motY, posZ + motZ);
            ProjectileTrajectoryRenderer.BlockCollisionResult blockCollision =
                    ProjectileTrajectoryRenderer.getNearestBlockCollision(
                            start, end, props.ignoreBlockWithoutBoundingBox);
            if (blockCollision.hit != null) {
                return ProjectileTrajectoryRenderer.pearlTeleport(start);
            }

            Box broadBox = new Box(posX - hw, posY - hw, posZ - hw, posX + hw, posY + hw, posZ + hw)
                    .expanded(motX, motY, motZ)
                    .grown(1.0, 1.0, 1.0);
            for (Entity en : mc.world.getEntities(mc.getCamera(), broadBox)) {
                if (en instanceof LivingEntity
                        && !(en instanceof ArmorStandEntity)
                        && en.hasCollision()
                        && ((LivingEntity) en).deathTicks == 0
                        && (!(en instanceof PlayerEntity) || !AntiBot.isBot(en))
                        && this.expandEntityCollisionBox(en.getShape()).clip(start, end) != null) {
                    return ProjectileTrajectoryRenderer.pearlTeleport(start);
                }
            }

            posX = end.x;
            posY = end.y;
            posZ = end.z;
            mot[0] = motX;
            mot[1] = motY;
            mot[2] = motZ;
            this.tickPostMoveVelocity(posX, posY, posZ, props, fluidState, mot);
            motX = mot[0];
            motY = mot[1];
            motZ = mot[2];
            if (posY < -64.0) {
                break;
            }
        }

        return null;
    }

    public boolean showsThrownProjectiles() {
        return this.fireballThrown.isToggled() || this.pearlThrown.isToggled() || this.arrowThrown.isToggled();
    }

    private void renderItemTrajectories(ForgeEvents.RenderWorldLastEvent event) {
        float partialTicks = event.partialTicks;
        this.projectileRenderer.updateWorld();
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
                if (player != mc.player
                        && !player.removed
                        && player.deathTicks == 0
                        && !player.isSpectator()
                        && !AntiBot.isBot(player)
                        && !Utils.isFriended(player)
                        && !Utils.isTeammate(player)) {
                    ItemStack heldStack = player.getDisplayItemInHand();
                    if (heldStack != null) {
                        Item item = heldStack.getItem();
                        if (item == Items.FIRE_CHARGE && this.fireballEnemy.isToggled()
                                || item == Items.ENDER_PEARL && this.pearlEnemy.isToggled()
                                || item == Items.BOW && this.arrowEnemy.isToggled()) {
                            this.projectileRenderer.renderHeld(player, partialTicks);
                        }
                    }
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

    private Trajectories.TrajectoryProps getProjectileProperties(Item item, PlayerEntity player, float partialTicks) {
        if (item == Items.BOW) {
            float vel = this.getBowVelocity(partialTicks);
            return new Trajectories.TrajectoryProps(
                    Trajectories.PhysicsModel.ARROW, 0.05, 0.99, 0.6, 0.5, 0.5, 0.5, vel, true);
        } else if (item == Items.ENDER_PEARL) {
            return new Trajectories.TrajectoryProps(
                    Trajectories.PhysicsModel.THROWABLE, 0.03, 0.99, 0.8, 0.25, 0.25, 0.25, 1.5, false);
        } else if (item == Items.SNOWBALL || item == Items.EGG) {
            return new Trajectories.TrajectoryProps(
                    Trajectories.PhysicsModel.THROWABLE, 0.03, 0.99, 0.8, 0.25, 0.25, 0.25, 1.5, false);
        } else if (item == Items.EXPERIENCE_BOTTLE) {
            return new Trajectories.TrajectoryProps(
                    Trajectories.PhysicsModel.THROWABLE, 0.07, 0.99, 0.8, 0.25, 0.25, 0.25, 0.7, false);
        } else if (item == Items.POTION) {
            return new Trajectories.TrajectoryProps(
                    Trajectories.PhysicsModel.THROWABLE, 0.05, 0.99, 0.8, 0.25, 0.25, 0.25, 0.5, false);
        } else {
            return item == Items.FISHING_ROD
                    ? new Trajectories.TrajectoryProps(
                            Trajectories.PhysicsModel.FISH_HOOK, 0.04, 0.92, 0.92, 0.25, 0.25, 0.25, 1.5, false)
                    : null;
        }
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

    private Trajectories.FluidState sampleFluidState(
            double posX, double posY, double posZ, Trajectories.TrajectoryProps props) {
        Box entityBox = this.getEntityBox(posX, posY, posZ, props);
        ProjectileTrajectoryRenderer.FluidState water = ProjectileTrajectoryRenderer.sampleWater(entityBox, mc.player);
        boolean inLava = mc.world.containsMaterial(entityBox.grown(-0.1F, -0.4F, -0.1F), Material.LAVA);
        return new Trajectories.FluidState(water.inWater, inLava, water.flowDirection);
    }

    private Box getEntityBox(double posX, double posY, double posZ, Trajectories.TrajectoryProps props) {
        return new Box(
                posX - props.width * 0.5,
                posY,
                posZ - props.width * 0.5,
                posX + props.width * 0.5,
                posY + props.height,
                posZ + props.width * 0.5);
    }

    private double sampleWaterSubmersion(double posX, double posY, double posZ, Trajectories.TrajectoryProps props) {
        Box entityBox = this.getEntityBox(posX, posY, posZ, props);
        double submersion = 0.0;

        for (int slice = 0; slice < 5; slice++) {
            double boxHeight = entityBox.maxY - entityBox.minY;
            double minSliceY = entityBox.minY + boxHeight * slice / 5.0;
            double maxSliceY = entityBox.minY + boxHeight * (slice + 1) / 5.0;
            Box sliceBox =
                    new Box(entityBox.minX, minSliceY, entityBox.minZ, entityBox.maxX, maxSliceY, entityBox.maxZ);
            if (mc.world.containsLiquid(sliceBox, Material.WATER)) {
                submersion += 0.2;
            }
        }

        return submersion;
    }

    private void applyWaterFlowAcceleration(Trajectories.FluidState fluidState, double[] mot) {
        if (fluidState.inWater && !(fluidState.flowDirection.length() <= 0.0)) {
            mot[0] += fluidState.flowDirection.x * 0.014;
            mot[1] += fluidState.flowDirection.y * 0.014;
            mot[2] += fluidState.flowDirection.z * 0.014;
        }
    }

    private void tickVelocity(Trajectories.TrajectoryProps props, Trajectories.FluidState fluidState, double[] mot) {
        double drag = fluidState.inWater ? props.dragInWater : props.drag;
        mot[0] *= drag;
        mot[1] *= drag;
        mot[2] *= drag;
        mot[1] -= props.gravity;
    }

    private void tickFishingHookVelocity(
            double posX, double posY, double posZ, Trajectories.TrajectoryProps props, double[] mot) {
        double drag = props.drag;
        double waterSubmersion = this.sampleWaterSubmersion(posX, posY, posZ, props);
        double buoyancy = waterSubmersion * 2.0 - 1.0;
        mot[1] += 0.04F * buoyancy;
        if (waterSubmersion > 0.0) {
            drag *= 0.9;
            mot[1] *= 0.8;
        }

        mot[0] *= drag;
        mot[1] *= drag;
        mot[2] *= drag;
    }

    private void tickPostMoveVelocity(
            double posX,
            double posY,
            double posZ,
            Trajectories.TrajectoryProps props,
            Trajectories.FluidState fluidState,
            double[] mot) {
        if (props.physicsModel == Trajectories.PhysicsModel.FISH_HOOK) {
            this.tickFishingHookVelocity(posX, posY, posZ, props, mot);
        } else {
            if (fluidState.inLava && !fluidState.inWater) {}

            this.tickVelocity(props, fluidState, mot);
        }
    }

    private Box expandEntityCollisionBox(Box box) {
        return box.grown(0.3, 0.3, 0.3);
    }

    private List<double[]> clipRenderPoints(List<double[]> renderPoints, double hiddenDistance) {
        if (!(hiddenDistance <= 0.0) && renderPoints.size() >= 2) {
            List<double[]> clippedPoints = new ArrayList<>();
            double remainingDistance = hiddenDistance;
            double[] previousPoint = renderPoints.get(0);

            for (int i = 1; i < renderPoints.size(); i++) {
                double[] currentPoint = renderPoints.get(i);
                double deltaX = currentPoint[0] - previousPoint[0];
                double deltaY = currentPoint[1] - previousPoint[1];
                double deltaZ = currentPoint[2] - previousPoint[2];
                double segmentLength = Math.sqrt(deltaX * deltaX + deltaY * deltaY + deltaZ * deltaZ);
                if (remainingDistance > 0.0) {
                    if (segmentLength <= 1.0E-7) {
                        previousPoint = currentPoint;
                        continue;
                    }

                    if (segmentLength <= remainingDistance) {
                        remainingDistance -= segmentLength;
                        previousPoint = currentPoint;
                        continue;
                    }

                    double t = remainingDistance / segmentLength;
                    clippedPoints.add(new double[] {
                        previousPoint[0] + deltaX * t, previousPoint[1] + deltaY * t, previousPoint[2] + deltaZ * t
                    });
                    clippedPoints.add(currentPoint);
                    remainingDistance = 0.0;
                } else {
                    clippedPoints.add(currentPoint);
                }

                previousPoint = currentPoint;
            }

            return clippedPoints;
        } else {
            return renderPoints;
        }
    }

    private ItemStack getHeldProjectile(PlayerEntity player) {
        ItemStack held = player.getDisplayItemInHand();
        if (held == null) {
            return null;
        } else {
            Item item = held.getItem();
            if (item == Items.ENDER_PEARL) {
                return this.enderPearl.isToggled() ? held : null;
            } else if (item == Items.SNOWBALL) {
                return this.snowballs.isToggled() ? held : null;
            } else if (item == Items.EGG) {
                return this.eggs.isToggled() ? held : null;
            } else if (item == Items.EXPERIENCE_BOTTLE || item instanceof BowItem) {
                return held;
            } else if (item == Items.POTION) {
                return this.splashPotions.isToggled() && PotionItem.isSplashPotion(held.getMetadata()) ? held : null;
            } else {
                return item == Items.FISHING_ROD && this.fishingRod.isToggled() ? held : null;
            }
        }
    }

    @ForgeEvents.SubscribeEvent
    public void onRenderWorld(ForgeEvents.RenderWorldLastEvent e) {
        if (Utils.nullCheck() && mc.world != null) {
            this.projectileRenderer.fireballExplosions.clear();
            this.projectileRenderer.pearlLandings.clear();
            this.renderTrajectories(e);
            if (this.showResult.isToggled()) {
                this.renderResults(e);
            }
        }
    }

    private void renderTrajectories(ForgeEvents.RenderWorldLastEvent e) {
        {
            this.renderItemTrajectories(e);
            PlayerEntity player = mc.player;
            float partialTicks = e.partialTicks;
            ItemStack heldStack = this.getHeldProjectile(player);
            AutoAim autoAim = ModuleManager.autoAim;
            if (heldStack != null && heldStack.getItem() == Items.BOW && autoAim != null && autoAim.hasBowPath())
                return;
            if (!this.onlyWhenHolding.isToggled() || heldStack != null) {
                if (heldStack != null) {
                    Item item = heldStack.getItem();
                    Trajectories.TrajectoryProps props = this.getProjectileProperties(item, player, partialTicks);
                    if (props != null) {
                        double velocity = props.initialVelocity;
                        if (item == Items.SNOWBALL && this.isHypixelBedwars() && this.isBedbugSnowball(heldStack)) {
                            velocity = 1.75;
                        }

                        if (item != Items.BOW
                                || !this.disableUnchargedBow.isToggled()
                                || player.hasItemInUse() && !(velocity < 0.1)) {
                            RotationHelper rotations = RotationHelper.get();
                            boolean silent = autoAim != null && autoAim.hasSilentAim() && rotations.isActive();
                            Float silentYaw = silent ? rotations.getServerYaw() : null;
                            Float silentPitch = silent ? rotations.getServerPitch() : null;
                            // The use packet goes out before the next movement packet, so the server throws from
                            // the position and rotation the client sent last, not the ones on screen.
                            IAccessorEntityPlayerSP sent = (IAccessorEntityPlayerSP) player;
                            float yaw =
                                    (float) Math.toRadians(silentYaw == null ? sent.getLastReportedYaw() : silentYaw);
                            float pitch = (float)
                                    Math.toRadians(silentPitch == null ? sent.getLastReportedPitch() : silentPitch);
                            double posX = sent.getLastReportedPosX() - MathHelper.cos(yaw) * 0.16F;
                            double posY = sent.getLastReportedPosY() + player.getEyeHeight() - 0.1;
                            double posZ = sent.getLastReportedPosZ() - MathHelper.sin(yaw) * 0.16F;
                            double hiddenRenderDistance = mc.options.perspective == 0 ? 0.5 : 0.0;
                            double motX = -MathHelper.sin(yaw) * MathHelper.cos(pitch);
                            // Splash potions and XP bottles are thrown 20 degrees higher than you look (vertical only).
                            double motY = -MathHelper.sin(
                                    item == Items.POTION || item == Items.EXPERIENCE_BOTTLE
                                            ? pitch - (float) Math.toRadians(20.0)
                                            : pitch);
                            double motZ = MathHelper.cos(yaw) * MathHelper.cos(pitch);
                            double len = Math.sqrt(motX * motX + motY * motY + motZ * motZ);
                            motX /= len;
                            motY /= len;
                            motZ /= len;
                            double startX = posX;
                            double startY = posY;
                            double startZ = posZ;
                            double dirX = motX;
                            double dirY = motY;
                            double dirZ = motZ;
                            double[] extraVelocity = new double[3];
                            motX *= velocity;
                            motY *= velocity;
                            motZ *= velocity;
                            if (this.addPlayerVelocity.isToggled()) {
                                extraVelocity[0] = player.velocityX;
                                extraVelocity[1] = player.onGround ? 0.0 : player.velocityY;
                                extraVelocity[2] = player.velocityZ;
                                motX += extraVelocity[0];
                                motY += extraVelocity[1];
                                motZ += extraVelocity[2];
                            }

                            double[] mot = new double[] {motX, motY, motZ};
                            List<double[]> renderPoints = new ArrayList<>();
                            HitResult hitBlock = null;
                            Entity hitEntity = null;
                            Box hitEntityBox = null;
                            int hitType = 0;
                            Vec3d hitPos = null;
                            Direction hitFace = Direction.UP;
                            Vec3d terminalPos = null;
                            Vec3d landingOrigin = null;
                            EntityRenderDispatcher rm = mc.getEntityRenderDispatcher();
                            int maxSteps = (int) this.maxTicks.getInput();
                            double eggRange = item == Items.EGG && this.isHypixelBedwars() ? BRIDGE_EGG_RANGE : 0.0;
                            double travelled = 0.0;

                            int SUB = 4;
                            double hw = props.hitboxRadius;

                            for (int i = 0; i < maxSteps; i++) {
                                Trajectories.FluidState fluidState = this.sampleFluidState(posX, posY, posZ, props);
                                mot[0] = motX;
                                mot[1] = motY;
                                mot[2] = motZ;
                                this.applyWaterFlowAcceleration(fluidState, mot);
                                motX = mot[0];
                                motY = mot[1];
                                motZ = mot[2];
                                double nextX = posX + motX;
                                double nextY = posY + motY;
                                double nextZ = posZ + motZ;
                                Vec3d start = new Vec3d(posX, posY, posZ);
                                Vec3d end = new Vec3d(nextX, nextY, nextZ);
                                ProjectileTrajectoryRenderer.BlockCollisionResult blockCollision =
                                        ProjectileTrajectoryRenderer.getNearestBlockCollision(
                                                start, end, props.ignoreBlockWithoutBoundingBox);
                                HitResult blockMop = blockCollision.hit;
                                double blockDistSq = blockCollision.distanceSq;
                                Vec3d clampedEnd = blockMop != null
                                        ? new Vec3d(blockMop.facePos.x, blockMop.facePos.y, blockMop.facePos.z)
                                        : end;
                                Box broadBox = new Box(posX - hw, posY - hw, posZ - hw, posX + hw, posY + hw, posZ + hw)
                                        .expanded(motX, motY, motZ)
                                        .grown(1.0, 1.0, 1.0);
                                List<Entity> candidates = mc.world.getEntities(mc.getCamera(), broadBox);
                                Entity bestEntity = null;
                                Vec3d bestHitVec = null;
                                Direction bestHitFace = null;
                                Box bestBox = null;
                                double bestDistSq = blockDistSq;

                                for (Entity en : candidates) {
                                    if (en instanceof LivingEntity
                                            && !(en instanceof ArmorStandEntity)
                                            && en.hasCollision()
                                            && ((LivingEntity) en).deathTicks == 0
                                            && (!(en instanceof PlayerEntity) || !AntiBot.isBot(en))) {
                                        Box entityBox = en.getShape();
                                        Box expandedEntityBox = this.expandEntityCollisionBox(entityBox);
                                        HitResult mop = expandedEntityBox.clip(start, clampedEnd);
                                        if (mop != null) {
                                            double dSq = start.squaredDistanceTo(mop.facePos);
                                            if (dSq + 1.0E-7 < bestDistSq) {
                                                bestDistSq = dSq;
                                                bestEntity = en;
                                                bestHitVec = mop.facePos;
                                                bestHitFace = mop.face;
                                                bestBox = expandedEntityBox;
                                            }
                                        }
                                    }
                                }

                                if (bestEntity != null) {
                                    double hitT =
                                            Math.sqrt(bestDistSq) / Math.sqrt(motX * motX + motY * motY + motZ * motZ);
                                    hitT = Math.max(0.0, Math.min(1.0, hitT));
                                    int subCount = (int) Math.ceil(hitT * 4.0);

                                    for (int s = 0; s < subCount; s++) {
                                        double t = s / 4.0;
                                        renderPoints.add(new double[] {
                                            posX + motX * t - rm.cameraX,
                                            posY + motY * t - rm.cameraY,
                                            posZ + motZ * t - rm.cameraZ
                                        });
                                    }

                                    renderPoints.add(new double[] {
                                        bestHitVec.x - rm.cameraX, bestHitVec.y - rm.cameraY, bestHitVec.z - rm.cameraZ
                                    });
                                    hitEntity = bestEntity;
                                    hitEntityBox = bestBox;
                                    landingOrigin = ProjectileTrajectoryRenderer.pearlTeleport(start);
                                    hitType = 1;
                                    hitPos = bestHitVec;
                                    hitFace = bestHitFace;
                                    break;
                                }

                                if (blockMop != null) {
                                    Vec3d hitVec = blockMop.facePos;
                                    int side = blockMop.face.getId();
                                    hitType = side != 0 && side != 1 ? 2 : 3;
                                    hitPos = hitVec;
                                    hitFace = blockMop.face;
                                    double segLenSq = motX * motX + motY * motY + motZ * motZ;
                                    double hitDx = hitVec.x - posX;
                                    double hitDy = hitVec.y - posY;
                                    double hitDz = hitVec.z - posZ;
                                    double hitT = segLenSq > 0.0
                                            ? Math.sqrt((hitDx * hitDx + hitDy * hitDy + hitDz * hitDz) / segLenSq)
                                            : 0.0;
                                    hitT = Math.max(0.0, Math.min(1.0, hitT));
                                    int subCount = (int) Math.ceil(hitT * 4.0);

                                    for (int s = 0; s < subCount; s++) {
                                        double t = s / 4.0;
                                        renderPoints.add(new double[] {
                                            posX + motX * t - rm.cameraX,
                                            posY + motY * t - rm.cameraY,
                                            posZ + motZ * t - rm.cameraZ
                                        });
                                    }

                                    renderPoints.add(new double[] {
                                        hitVec.x - rm.cameraX, hitVec.y - rm.cameraY, hitVec.z - rm.cameraZ
                                    });
                                    hitBlock = blockMop;
                                    landingOrigin = ProjectileTrajectoryRenderer.pearlTeleport(start);
                                    break;
                                }

                                if (eggRange > 0.0) {
                                    double segmentLength = Math.sqrt(motX * motX + motY * motY + motZ * motZ);
                                    if (segmentLength > 0.0 && travelled + segmentLength >= eggRange) {
                                        double eggEnd = (eggRange - travelled) / segmentLength;
                                        for (int s = 0; s < 4 && s / 4.0 < eggEnd; s++) {
                                            double t = s / 4.0;
                                            renderPoints.add(new double[] {
                                                posX + motX * t - rm.cameraX,
                                                posY + motY * t - rm.cameraY,
                                                posZ + motZ * t - rm.cameraZ
                                            });
                                        }

                                        hitPos = new Vec3d(
                                                posX + motX * eggEnd, posY + motY * eggEnd, posZ + motZ * eggEnd);
                                        renderPoints.add(new double[] {
                                            hitPos.x - rm.cameraX, hitPos.y - rm.cameraY, hitPos.z - rm.cameraZ
                                        });
                                        break;
                                    }

                                    travelled += segmentLength;
                                }

                                for (int s = 0; s < 4; s++) {
                                    double t = s / 4.0;
                                    renderPoints.add(new double[] {
                                        posX + motX * t - rm.cameraX,
                                        posY + motY * t - rm.cameraY,
                                        posZ + motZ * t - rm.cameraZ
                                    });
                                }

                                posX = nextX;
                                posY = nextY;
                                posZ = nextZ;
                                terminalPos = new Vec3d(posX, posY, posZ);
                                mot[0] = motX;
                                mot[1] = motY;
                                mot[2] = motZ;
                                this.tickPostMoveVelocity(posX, posY, posZ, props, fluidState, mot);
                                motX = mot[0];
                                motY = mot[1];
                                motZ = mot[2];
                                if (posY < -64.0) {
                                    break;
                                }
                            }

                            boolean risky = false;
                            if (item == Items.ENDER_PEARL) {
                                this.heldPearlLanding = landingOrigin;
                                this.heldPearlLandingTime = System.currentTimeMillis();
                                if (landingOrigin != null) {
                                    this.projectileRenderer.pearlLandings.add(landingOrigin);
                                    risky = this.riskyPearl.isToggled()
                                            && this.isRiskyPearl(
                                                    startX,
                                                    startY,
                                                    startZ,
                                                    dirX,
                                                    dirY,
                                                    dirZ,
                                                    velocity,
                                                    extraVelocity,
                                                    props,
                                                    maxSteps,
                                                    landingOrigin);
                                }
                            }

                            if (hitPos == null
                                    && props.physicsModel == Trajectories.PhysicsModel.FISH_HOOK
                                    && terminalPos != null) {
                                hitPos = terminalPos;
                            }

                            int color;
                            switch (hitType) {
                                case 1:
                                    color = this.enemyColor.getColor();
                                    break;
                                case 2:
                                    color = this.wallColor.getColor();
                                    break;
                                case 3:
                                    color = this.groundColor.getColor();
                                    break;
                                default:
                                    color = this.defaultColor.getColor();
                            }

                            if (risky) {
                                color = this.riskyColor.getColor();
                            }

                            float r = (color >> 16 & 0xFF) / 255.0F;
                            float g = (color >> 8 & 0xFF) / 255.0F;
                            float b = (color & 0xFF) / 255.0F;
                            GL11.glPushMatrix();
                            GL11.glEnable(GL11.GL_LINE_SMOOTH);
                            GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
                            GL11.glEnable(GL11.GL_BLEND);
                            GL11.glDisable(GL11.GL_TEXTURE_2D);
                            if (item == Items.BOW && this.enableBowDepth.isToggled()) {
                                GL11.glEnable(GL11.GL_DEPTH_TEST);
                            } else {
                                GL11.glDisable(GL11.GL_DEPTH_TEST);
                            }

                            GL11.glDepthMask(false);
                            float lineW = (float) this.lineThickness.getInput();
                            GL11.glColor4f(r, g, b, 1.0F);
                            GL11.glLineWidth(lineW);
                            GL11.glBegin(GL11.GL_LINE_STRIP);
                            boolean first = true;

                            for (double[] pt : this.clipRenderPoints(renderPoints, hiddenRenderDistance)) {
                                if (first && this.shortenLine.isToggled()) {
                                    first = false;
                                } else {
                                    first = false;
                                    GL11.glVertex3d(pt[0], pt[1], pt[2]);
                                }
                            }

                            GL11.glEnd();
                            if (hitEntity != null && this.highlightEntities.isToggled() && hitEntityBox != null) {
                                double ex = RenderUtils.lerpX(hitEntity, partialTicks);
                                double ey = RenderUtils.lerpY(hitEntity, partialTicks);
                                double ez = RenderUtils.lerpZ(hitEntity, partialTicks);
                                Box renderBox = new Box(
                                        hitEntityBox.minX - hitEntity.x + ex,
                                        hitEntityBox.minY - hitEntity.y + ey,
                                        hitEntityBox.minZ - hitEntity.z + ez,
                                        hitEntityBox.maxX - hitEntity.x + ex,
                                        hitEntityBox.maxY - hitEntity.y + ey,
                                        hitEntityBox.maxZ - hitEntity.z + ez);
                                GL11.glColor4f(r, g, b, 1.0F);
                                RenderUtils.drawOutlinedBox(renderBox, rm.cameraX, rm.cameraY, rm.cameraZ);
                            } else if (hitBlock != null && !this.showLanding.isToggled()) {
                                BlockPos bpos = hitBlock.getPos();
                                Box selBox = BlockUtils.getBlockSelectionBox(bpos);
                                if (selBox != null) {
                                    GL11.glColor4f(r, g, b, 1.0F);
                                    RenderUtils.drawOutlinedBox(selBox, rm.cameraX, rm.cameraY, rm.cameraZ);
                                }
                            }

                            if (this.showLanding.isToggled() && hitPos != null) {
                                this.renderLandingIndicator(
                                        hitPos, hitFace, rm.cameraX, rm.cameraY, rm.cameraZ, r, g, b, hitType);
                            }

                            GL11.glDisable(GL11.GL_BLEND);
                            GL11.glEnable(GL11.GL_TEXTURE_2D);
                            GL11.glEnable(GL11.GL_DEPTH_TEST);
                            GL11.glDepthMask(true);
                            GL11.glDisable(GL11.GL_LINE_SMOOTH);
                            GL11.glPopMatrix();
                        }
                    }
                }
            }
        }
    }

    private boolean bedWarsRules() {
        return this.resultRules.is(RULES_AUTO)
                ? Utils.sidebarTitleContainsBedWars()
                : this.resultRules.is(RULES_BED_WARS);
    }

    // TEMPORARY hooks for TrajectoriesDebug.
    TrajectoriesDebug.Prediction debugFireball(FireballEntity fireball) {
        FireballSImulator.Result result =
                FireballSImulator.simulate(fireball, this.projectileRenderer.fireballAcceleration(fireball));
        if (result.getExplosionPosition() == null) {
            return null;
        }

        String hit = result.hitEntity()
                ? "entity " + result.getHitEntity().getClass().getSimpleName() + " "
                        + result.getHitEntity().getName()
                : result.hitBlock()
                        ? "block " + mc.world.getBlockState(result.getHitBlockPos()) + " at " + result.getHitBlockPos()
                        : "nothing";
        return new TrajectoriesDebug.Prediction(
                this.debugPredictAt(result.getExplosionPosition(), (float) this.fireballPower.getInput(), true),
                result.getSimulatedTicks(),
                hit);
    }

    TrajectoriesDebug.Prediction debugTnt(PrimedTntEntity tnt) {
        boolean bedWars = Utils.sidebarTitleContainsBedWars();
        Vec3d center = this.primedTntCenter(tnt, bedWars);
        if (center == null) {
            return null;
        }

        int fuse = bedWars ? tnt.fuseTimer - BEDWARS_TNT_FUSE_OFFSET : tnt.fuseTimer;
        return new TrajectoriesDebug.Prediction(
                this.debugPredictAt(center, (float) this.tntPower.getInput(), false), fuse, "fuse " + fuse);
    }

    Object[] debugPearl(EnderPearlEntity pearl) {
        return this.projectileRenderer.predictPearlDebug(pearl, pearl.getThrower());
    }

    ExplosionPredictor.Result debugPredictAt(Vec3d center, float power, boolean fireball) {
        boolean bedWarsRules = this.bedWarsRules();
        return this.explosionPredictor.predict(
                center,
                power,
                fireball ? ExplosionPredictor.Source.FIREBALL : ExplosionPredictor.Source.TNT,
                bedWarsRules,
                bedWarsRules && this.resultPlacedOnly.isToggled());
    }

    String debugRules() {
        boolean bedWarsRules = this.bedWarsRules();
        return (bedWarsRules ? "BedWars" : "Vanilla")
                + (bedWarsRules && this.resultPlacedOnly.isToggled() ? "+placedOnly" : "") + " fireballPower="
                + this.fireballPower.getInput() + " tntPower=" + this.tntPower.getInput();
    }

    boolean debugIsPlaced(BlockPos pos) {
        return this.explosionPredictor.isPlaced(pos);
    }

    private void renderResults(ForgeEvents.RenderWorldLastEvent event) {
        boolean bedWarsRules = this.bedWarsRules();
        boolean placedOnly = bedWarsRules && this.resultPlacedOnly.isToggled();
        List<ExplosionPredictor.Result> explosions = new ArrayList<>();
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
            boolean bedWars = Utils.sidebarTitleContainsBedWars();
            for (Entity entity : OverlayEntityScans.render(event, mc, Kind.PRIMED_TNT)) {
                if (entity instanceof PrimedTntEntity && !entity.removed) {
                    Vec3d center = this.primedTntCenter((PrimedTntEntity) entity, bedWars);
                    if (center != null) {
                        explosions.add(this.explosionPredictor.predict(
                                center, tntPower, ExplosionPredictor.Source.TNT, bedWarsRules, placedOnly));
                    }
                }
            }
        }

        List<Vec3d> landings = this.resultPearl.isToggled() ? this.projectileRenderer.pearlLandings : null;
        if (explosions.isEmpty() && (landings == null || landings.isEmpty())) {
            return;
        }

        // A block hit by several explosions is drawn once, as its surest result.
        java.util.Map<BlockPos, Boolean> blocks = new java.util.LinkedHashMap<>();
        for (ExplosionPredictor.Result result : explosions) {
            for (BlockPos pos : result.maybe) {
                blocks.putIfAbsent(pos, false);
            }

            for (BlockPos pos : result.sure) {
                blocks.put(pos, true);
            }
        }

        EntityRenderDispatcher rm = mc.getEntityRenderDispatcher();
        RenderUtils.withWorldOverlay(false, () -> {
            GL11.glEnable(GL11.GL_LINE_SMOOTH);
            GL11.glLineWidth(1.5F);
            for (java.util.Map.Entry<BlockPos, Boolean> entry : blocks.entrySet()) {
                BlockPos pos = entry.getKey();
                int color = entry.getValue() ? this.breaksColor.getColor() : this.mightBreakColor.getColor();
                Box box = new Box(pos.getX(), pos.getY(), pos.getZ(), pos.getX() + 1, pos.getY() + 1, pos.getZ() + 1)
                        .grown(0.002, 0.002, 0.002);
                this.drawResultBox(box, color, entry.getValue() ? 0.3F : 0.15F, rm);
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
                    this.drawResultBox(box, color, 0.15F, rm);
                }
            }
        });
    }

    private void drawResultBox(Box box, int color, float fillAlpha, EntityRenderDispatcher rm) {
        float r = (color >> 16 & 0xFF) / 255.0F;
        float g = (color >> 8 & 0xFF) / 255.0F;
        float b = (color & 0xFF) / 255.0F;
        RenderUtils.drawBoundingBox(box.moved(-rm.cameraX, -rm.cameraY, -rm.cameraZ), r, g, b, fillAlpha);
        GL11.glColor4f(r, g, b, 0.9F);
        RenderUtils.drawOutlinedBox(box, rm.cameraX, rm.cameraY, rm.cameraZ);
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

        return new Vec3d(place.getX() + 0.5, place.getY() + ExplosionPredictor.TNT_HEIGHT_OFFSET, place.getZ() + 0.5);
    }

    /** Lets lit TNT fall (vanilla movement) for the rest of its fuse and returns where it explodes. */
    private Vec3d primedTntCenter(PrimedTntEntity tnt, boolean bedWars) {
        int fuse = bedWars ? tnt.fuseTimer - BEDWARS_TNT_FUSE_OFFSET : tnt.fuseTimer;
        if (fuse < 1) {
            return null;
        }

        Box box = tnt.getShape();
        double motionX = tnt.velocityX;
        double motionY = tnt.velocityY;
        double motionZ = tnt.velocityZ;
        for (int tick = 0; tick < Math.min(fuse, MAX_TNT_FUSE); tick++) {
            if (Math.abs(motionX) < 0.003 && Math.abs(motionZ) < 0.003 && tnt.onGround && tick == 0) {
                break;
            }

            motionY -= 0.04;
            List<Box> collisions = mc.world.getCollisions(tnt, box.expanded(motionX, motionY, motionZ));
            double moveY = motionY;
            for (Box collision : collisions) {
                moveY = collision.intersectY(box, moveY);
            }

            box = box.moved(0.0, moveY, 0.0);
            double moveX = motionX;
            for (Box collision : collisions) {
                moveX = collision.intersectX(box, moveX);
            }

            box = box.moved(moveX, 0.0, 0.0);
            double moveZ = motionZ;
            for (Box collision : collisions) {
                moveZ = collision.intersectZ(box, moveZ);
            }

            box = box.moved(0.0, 0.0, moveZ);
            boolean onGround = moveY != motionY && motionY < 0.0;
            motionX = moveX != motionX ? 0.0 : motionX * 0.98;
            motionY = moveY != motionY ? 0.0 : motionY * 0.98;
            motionZ = moveZ != motionZ ? 0.0 : motionZ * 0.98;
            if (onGround) {
                motionX *= 0.7;
                motionZ *= 0.7;
                motionY *= -0.5;
            }
        }

        return new Vec3d(
                (box.minX + box.maxX) * 0.5,
                box.minY + ExplosionPredictor.TNT_HEIGHT_OFFSET,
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
            int hitType) {
        if (this.target.is(TARGET_CROSS)) {
            ProjectileTrajectoryRenderer.renderCrossIndicator(
                    hitPos, hitFace, camX, camY, camZ, r, g, b, this.autoScale.isToggled(), (float)
                            this.lineThickness.getInput());
        } else {
            double boxSize = hitType == 1 ? 0.4 : 0.2;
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
            double crossSize = hitType == 1 ? 0.5 : 0.3;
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

    private static final class FluidState {
        final boolean inWater;
        final boolean inLava;
        final Vec3d flowDirection;

        FluidState(boolean inWater, boolean inLava, Vec3d flowDirection) {
            this.inWater = inWater;
            this.inLava = inLava;
            this.flowDirection = flowDirection;
        }
    }

    private enum PhysicsModel {
        ARROW,
        THROWABLE,
        FISH_HOOK;
    }

    private static final class TrajectoryProps {
        final Trajectories.PhysicsModel physicsModel;
        final double gravity;
        final double drag;
        final double dragInWater;
        final double hitboxRadius;
        final double width;
        final double height;
        final double initialVelocity;
        final boolean ignoreBlockWithoutBoundingBox;

        TrajectoryProps(
                Trajectories.PhysicsModel physicsModel,
                double gravity,
                double drag,
                double dragInWater,
                double hitboxRadius,
                double width,
                double height,
                double initialVelocity,
                boolean ignoreBlockWithoutBoundingBox) {
            this.physicsModel = physicsModel;
            this.gravity = gravity;
            this.drag = drag;
            this.dragInWater = dragInWater;
            this.hitboxRadius = hitboxRadius;
            this.width = width;
            this.height = height;
            this.initialVelocity = initialVelocity;
            this.ignoreBlockWithoutBoundingBox = ignoreBlockWithoutBoundingBox;
        }
    }
}
