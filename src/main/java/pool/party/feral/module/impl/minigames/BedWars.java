package pool.party.feral.module.impl.minigames;

import java.awt.Color;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.minecraft.block.BedBlock;
import net.minecraft.block.Blocks;
import net.minecraft.block.ObsidianBlock;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.screen.game.inventory.ChestScreen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.client.network.PlayerInfo;
import net.minecraft.client.render.Window;
import net.minecraft.client.render.entity.EntityRenderDispatcher;
import net.minecraft.client.render.entity.ItemRenderer;
import net.minecraft.client.render.model.block.BakedModel;
import net.minecraft.client.render.platform.GlStateManager;
import net.minecraft.client.render.platform.Lighting;
import net.minecraft.client.render.texture.TextureAtlas;
import net.minecraft.client.render.world.WorldRenderer;
import net.minecraft.enchantment.Enchantment;
import net.minecraft.enchantment.EnchantmentHelper;
import net.minecraft.entity.Entities;
import net.minecraft.entity.Entity;
import net.minecraft.entity.living.effect.StatusEffect;
import net.minecraft.entity.living.effect.StatusEffectInstance;
import net.minecraft.entity.living.mob.IronGolemEntity;
import net.minecraft.entity.living.mob.monster.boss.EnderDragonEntity;
import net.minecraft.entity.living.player.PlayerEntity;
import net.minecraft.inventory.Inventory;
import net.minecraft.inventory.menu.ChestMenu;
import net.minecraft.inventory.slot.InventorySlot;
import net.minecraft.item.BowItem;
import net.minecraft.item.DyeColor;
import net.minecraft.item.EnderPearlItem;
import net.minecraft.item.FireChargeItem;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.item.PotionItem;
import net.minecraft.item.SpawnEggItem;
import net.minecraft.network.packet.c2s.play.PlayerUseC2SPacket;
import net.minecraft.network.packet.s2c.play.BlockUpdateS2CPacket;
import net.minecraft.network.packet.s2c.play.EntityPickupS2CPacket;
import net.minecraft.network.packet.s2c.play.TeamS2CPacket;
import net.minecraft.scoreboard.team.Team;
import net.minecraft.text.StringUtils;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.World;
import org.lwjgl.input.Keyboard;
import org.lwjgl.input.Mouse;
import org.lwjgl.opengl.GL11;
import pool.party.feral.Feral;
import pool.party.feral.event.PlayerTeleportEvent;
import pool.party.feral.event.ReceivePacketEvent;
import pool.party.feral.event.SendPacketEvent;
import pool.party.feral.event.UseItemEvent;
import pool.party.feral.helper.LocrawHelper;
import pool.party.feral.module.Module;
import pool.party.feral.module.ModuleManager;
import pool.party.feral.module.impl.world.AntiBot;
import pool.party.feral.module.setting.impl.ButtonSetting;
import pool.party.feral.module.setting.impl.DescriptionSetting;
import pool.party.feral.module.setting.impl.GroupSetting;
import pool.party.feral.module.setting.impl.SliderSetting;
import pool.party.feral.platform.ClientPlatform;
import pool.party.feral.platform.ornithe.ForgeEvents;
import pool.party.feral.utility.BedWarsGenTimer;
import pool.party.feral.utility.BlockUtils;
import pool.party.feral.utility.CombatTargeting;
import pool.party.feral.utility.DiamondGenTracker;
import pool.party.feral.utility.DragonDivePrediction;
import pool.party.feral.utility.HudPosition;
import pool.party.feral.utility.OverlayEntityScans;
import pool.party.feral.utility.RenderUtils;
import pool.party.feral.utility.SharedBlockHighlightCache;
import pool.party.feral.utility.Utils;
import pool.party.feral.utility.WorldEntityScan.Kind;
import pool.party.feral.utility.font.FeralFontRenderer;
import pool.party.feral.utility.font.FontManager;

public class BedWars extends Module {
    private static final long MAGIC_MILK_DURATION_MS = 30000L;
    private static final long TIME_WARP_DURATION_MS = 5000L;
    private static final long TIME_WARP_TIMEOUT_MS = 30000L;
    private static final int TIME_WARP_COLOR = new Color(210, 0, 255, 64).getRGB();
    private static final long CLOSEST_ENEMY_ANIMATION_DURATION_MS = 100L;
    private static final int DRAGON_COLOR = new Color(214, 91, 191).getRGB();
    private static final int[] DRAGON_BLOCK_FACES =
            new int[] {0, 1, 3, 2, 4, 6, 7, 5, 0, 4, 5, 1, 2, 3, 7, 6, 0, 2, 6, 4, 1, 5, 7, 3};
    private static final int[] DRAGON_BLOCK_EDGES =
            new int[] {0, 1, 0, 2, 0, 4, 1, 3, 1, 5, 2, 3, 2, 6, 3, 7, 4, 5, 4, 6, 5, 7, 6, 7};
    private static final Set<String> SHOPS = new HashSet<>(Arrays.asList(
            "Quick Buy",
            "Blocks",
            "Melee",
            "Armor",
            "Tools",
            "Ranged",
            "Potions",
            "Utility",
            "Rotating Items",
            "Purchase Enemy Tracker"));
    private static final Pattern SCOREBOARD_DATE = Pattern.compile("\\d{1,2}/\\d{1,2}/\\d{2,4}");
    private static final long STEAL_WARNING_MS = 5000L;
    private static final float STEAL_WARNING_SCALE = 2.0F;
    private static final Map<String, String> TEAM_NAMES = new HashMap<>();

    static {
        TEAM_NAMES.put("§c", "RED");
        TEAM_NAMES.put("§9", "BLUE");
        TEAM_NAMES.put("§a", "GREEN");
        TEAM_NAMES.put("§e", "YELLOW");
        TEAM_NAMES.put("§b", "AQUA");
        TEAM_NAMES.put("§f", "WHITE");
        TEAM_NAMES.put("§d", "PINK");
        TEAM_NAMES.put("§8", "GRAY");
    }

    private static final double OWN_BED_PROTECTION_RADIUS_SQ = 800.0;
    private static final int OWN_BED_SEARCH_HORIZONTAL_RADIUS = 24;
    private static final int OWN_BED_SEARCH_VERTICAL_RADIUS = 6;
    private final SliderSetting closestEnemy;
    private final SliderSetting alertInterval;
    private final ButtonSetting instantShop;
    private final ButtonSetting whitelistOwnBed;
    private final ButtonSetting magicMilkTimer;
    private final ButtonSetting dragon;
    private final ButtonSetting removeGameId;
    private final ButtonSetting targetUnicorn;
    private final ButtonSetting renderTimeWarp;
    private final ButtonSetting armorReminder;
    private final BedTracker bedTracker;
    private ButtonSetting bow;
    private ButtonSetting diamondArmor;
    private ButtonSetting dreamDefender;
    private ButtonSetting fireball;
    private ButtonSetting enderPearl;
    private ButtonSetting knockbackStick;
    private ButtonSetting magicMilk;
    private ButtonSetting obsidian;
    private ButtonSetting potions;
    private ButtonSetting rotationItems;
    private ButtonSetting waterBucket;
    private ButtonSetting ignoreTeammate;
    private ButtonSetting shouldPing;
    private List<String> armoredPlayer = new ArrayList<>();
    private Map<String, String> lastHeldMap = new ConcurrentHashMap<>();
    private Map<String, Long> lastAlertMap = new ConcurrentHashMap<>();
    private Map<BlockPos, Long> obsidianPos = new HashMap<>();
    public List<SkyWars.SpawnEggInfo> entitySpawnQueue = new ArrayList<>();
    public List<Integer> spawnedMobs = new ArrayList<>();
    private WeakReference<World> joinedWorld = new WeakReference<>(null);
    private BlockPos spawnAnchor;
    private Vec3d ownBedCenter;
    private boolean ownBedDestroyed;
    private boolean pendingSpawnAnchorCapture;
    private boolean waitingForRespawn;
    private int armorCheckTicks = -1;
    private long respawnMessageTime;
    private long magicMilkExpiresAt;
    private final Map<Vec3d, Long> timeWarpPositions = new LinkedHashMap<>();
    private Vec3d pendingTimeWarpPosition;
    private long pendingTimeWarpThrownAt;
    private boolean pendingTimeWarpTeleported;
    private double dragonDistance = -1.0;
    private final Map<EnderDragonEntity, DragonDivePrediction> dragonDivePredictions = new HashMap<>();
    private final Map<EnderDragonEntity, BedWars.DragonConeVisual> dragonConeVisuals = new HashMap<>();
    private float closestEnemyPosX = Float.NaN;
    private float closestEnemyPosY = Float.NaN;
    private float closestEnemyRelativePosX = Float.NaN;
    private float closestEnemyRelativePosY = Float.NaN;
    private final BedWars.EnemyHudLayout closestEnemyLayout = new BedWars.EnemyHudLayout();
    private final BedWars.EnemyHudLayout dragonHudLayout = new BedWars.EnemyHudLayout();
    private float dragonPosX = Float.NaN;
    private float dragonPosY = Float.NaN;
    private float dragonRelativePosX = Float.NaN;
    private float dragonRelativePosY = Float.NaN;
    private float magicMilkPosX = Float.NaN;
    private float magicMilkPosY = Float.NaN;
    private float magicMilkRelativePosX = Float.NaN;
    private float magicMilkRelativePosY = Float.NaN;
    private int OBSIDIAN_COLOR = new Color(106, 13, 173).getRGB();
    // Height overlay ported from Meowtils (wtf.tatp.meowtils) via Meower, modified for Feral: the map comes from
    // LocrawHelper and the limit from HypixelMaps, with Meowtils' table (map heights by Marmottons) as fallback.
    private static final String[] WOOL_COLORS = {"Light gray", "Black", "Orange"};
    private static final DyeColor[] WOOL_DYES = {DyeColor.SILVER, DyeColor.BLACK, DyeColor.ORANGE};

    // Read by MixinBlock on the chunk builder threads, so kept as plain statics (-1 = off).
    public static volatile int woolOverlayHeight = -1;
    public static volatile DyeColor woolOverlayColor = DyeColor.SILVER;
    private final ButtonSetting heightHud;
    private final ButtonSetting woolOverlay;
    private final SliderSetting woolColor, hudFont;
    private int mapHeight = -1;
    private float heightPosX = Float.NaN;
    private float heightPosY = Float.NaN;
    private float heightRelativePosX = Float.NaN;
    private float heightRelativePosY = Float.NaN;
    private final ButtonSetting ownDiamondGen;
    private final DiamondGenTracker diamondGens = new DiamondGenTracker();
    private final ButtonSetting diamondStealWarning;
    /** Team (colored) -> what it took, for as long as the warning is shown. */
    private final Map<String, BedWars.StealWarning> stealWarnings = new LinkedHashMap<>();
    /** Top center of the text. */
    public final HudPosition stealWarningPosition = HudPosition.relative(0.5F, 0.3F);

    private float ownGenPosX = Float.NaN;
    private float ownGenPosY = Float.NaN;
    private float ownGenRelativePosX = Float.NaN;
    private float ownGenRelativePosY = Float.NaN;

    public BedWars() {
        super("Bed Wars", Module.category.minigames);
        this.registerSetting(this.instantShop = new ButtonSetting("Instant shop", true));
        this.registerSetting(this.removeGameId = new ButtonSetting("Remove game id", false));
        this.registerSetting(this.targetUnicorn = new ButtonSetting("Target unicorn", false));
        this.registerSetting(this.whitelistOwnBed = new ButtonSetting("Whitelist own bed", true));
        this.registerSetting(new DescriptionSetting("Reminders"));
        this.registerSetting(this.armorReminder = new ButtonSetting("Armor reminder", true));
        this.registerSetting(new DescriptionSetting("Game alerts"));
        this.registerSetting(this.alertInterval = new SliderSetting("Alert interval", " second", 5.0, 0.0, 30.0, 1.0));
        this.registerSetting(this.bow = new ButtonSetting("Bow", true));
        this.registerSetting(this.diamondArmor = new ButtonSetting("Diamond armor", true));
        this.registerSetting(this.dreamDefender = new ButtonSetting("Dream defender", true));
        this.registerSetting(this.fireball = new ButtonSetting("Fireball", false));
        this.registerSetting(this.knockbackStick = new ButtonSetting("Knockback stick", true));
        this.registerSetting(this.magicMilk = new ButtonSetting("Magic milk", true));
        this.registerSetting(this.obsidian = new ButtonSetting("Obsidian", true));
        this.registerSetting(this.enderPearl = new ButtonSetting("Ender pearl", true));
        this.registerSetting(this.potions = new ButtonSetting("Potions", true));
        this.registerSetting(this.rotationItems = new ButtonSetting("Rotation items", true));
        this.registerSetting(this.waterBucket = new ButtonSetting("Water bucket", true));
        this.registerSetting(this.ignoreTeammate = new ButtonSetting("Ignore teammates", false, "Ignore teammate"));
        this.registerSetting(this.shouldPing = new ButtonSetting("Should ping", true));
        this.registerSetting(new DescriptionSetting("HUD"));
        this.registerSetting(this.hudFont = FontManager.createFontSetting("Font"));
        this.registerSetting(this.closestEnemy = new SliderSetting("Closest enemy", true, 1.0, 1.0, 10.0, 1.0));
        this.registerSetting(this.dragon = new ButtonSetting("Dragon", true));
        this.registerSetting(this.magicMilkTimer = new ButtonSetting("Magic milk timer", true));
        this.registerSetting(this.renderTimeWarp = new ButtonSetting("Render time warp", true));
        this.registerSetting(this.ownDiamondGen = new ButtonSetting("Own diamond gen", true));
        this.registerSetting(this.diamondStealWarning = new ButtonSetting("Diamond steal warning", true));
        this.registerSetting(this.heightHud = new ButtonSetting("Height HUD", true));
        this.registerSetting(this.woolOverlay = new ButtonSetting("Height wool overlay", true));
        this.registerSetting(this.woolColor = new SliderSetting("Wool color", 0, WOOL_COLORS));
        this.registerSetting(
                new ButtonSetting("Edit positions", () -> mc.openScreen(new BedWars.EditPositionsScreen())));
        this.bedTracker = new BedTracker(this);
        this.closetModule = true;
        this.liteModule = true;
    }

    @Override
    public void guiUpdate() {
        this.diamondStealWarning.setVisible(this.ownDiamondGen.isToggled(), this);
        this.woolColor.setVisible(this.woolOverlay.isToggled(), this);
        this.bedTracker.updateSettings(this);
    }

    public BedTracker activeBedTracker() {
        return this.isEnabled() && this.bedTracker.isActive() ? this.bedTracker : null;
    }

    public void onTeamUpdate(TeamS2CPacket packet) {
        // Action 2 also updates sidebar timers. Only player team prefixes affect classification.
        if (this.bedTracker.teamsDirty) return;
        if (packet.getAction() != 2 || this.bedTracker.playerTeams.contains(packet.getName())) {
            this.bedTracker.teamsDirty = true;
        }
    }

    private void updateWoolOverlay(boolean active) {
        int target = active && this.woolOverlay.isToggled() && this.mapHeight > 0 ? this.mapHeight : -1;
        DyeColor color = WOOL_DYES[Math.max(0, Math.min(WOOL_DYES.length - 1, (int) this.woolColor.getInput()))];
        int oldTarget = woolOverlayHeight;
        if (target != oldTarget || color != woolOverlayColor) {
            woolOverlayHeight = target;
            woolOverlayColor = color;
            // Chunks already built keep their old wool colors until they're rebuilt, so rebuild the sections at and
            // above the lowest affected layer around the player.
            int lowest = oldTarget > 0 && target > 0 ? Math.min(oldTarget, target) : Math.max(oldTarget, target);
            if (lowest > 0 && mc.worldRenderer != null && Utils.nullCheck()) {
                int radius = (mc.options.viewDistance + 1) * 16;
                int x = (int) Math.floor(mc.player.x);
                int z = (int) Math.floor(mc.player.z);
                mc.worldRenderer.notifyRegionChanged(
                        x - radius, Math.max(0, lowest - 1), z - radius, x + radius, 255, z + radius);
            }
        }
    }

    public static boolean shouldTargetUnicorn() {
        return ModuleManager.bedwars != null
                && ModuleManager.bedwars.isEnabled()
                && ModuleManager.bedwars.targetUnicorn.isToggled()
                && Utils.getBedwarsStatus() == 2;
    }

    public String filterScoreboardLine(String line) {
        if (!this.removeGameId.isToggled()) {
            return line;
        }

        String visibleLine = StringUtils.stripFormatting(line);
        Matcher date = SCOREBOARD_DATE.matcher(visibleLine);
        if (date.find() && !visibleLine.substring(date.end()).trim().isEmpty()) {
            int bedWarsStatus = Utils.getBedwarsStatus();
            if (bedWarsStatus != 1 && bedWarsStatus != 2) {
                return line;
            }

            int rawIndex = 0;
            int visibleIndex = 0;

            while (rawIndex < line.length() && visibleIndex < date.end()) {
                if (line.charAt(rawIndex) == 167 && rawIndex + 1 < line.length()) {
                    rawIndex += 2;
                } else {
                    rawIndex++;
                    visibleIndex++;
                }
            }

            return line.substring(0, rawIndex);
        } else {
            return line;
        }
    }

    @Override
    public void onEnable() {
        this.joinedWorld = new WeakReference<>(mc.world);
    }

    @Override
    public void onDisable() {
        this.entitySpawnQueue.clear();
        this.spawnedMobs.clear();
        this.lastAlertMap.clear();
        this.resetSpawnTracking();
        this.bedTracker.reset();
        this.magicMilkExpiresAt = 0L;
        this.resetTimeWarpTracking();
        this.resetDragonHud();
        this.resetClosestEnemyHud();
        this.armorCheckTicks = -1;
        this.mapHeight = -1;
        this.resetDiamondGens();
        this.updateWoolOverlay(false);
    }

    @Override
    public void guiButtonToggled(ButtonSetting setting) {
        if (setting == this.bedTracker.enabled && !setting.isToggled()) {
            this.bedTracker.reset();
        }
        if (setting == this.dragon && !this.dragon.isToggled()) {
            this.resetDragonHud();
        }

        if (setting == this.ownDiamondGen) {
            this.resetDiamondGens();
        }

        if (setting == this.renderTimeWarp && !this.renderTimeWarp.isToggled()) {
            this.resetTimeWarpTracking();
        }
    }

    public boolean dragonFeaturesEnabled() {
        return this.dragon.isToggled() && (Feral.DEBUG || Utils.getBedwarsStatus() == 2);
    }

    @ForgeEvents.SubscribeEvent(priority = ForgeEvents.EventPriority.HIGHEST)
    public void onRenderWorld(ForgeEvents.RenderWorldLastEvent e) {
        this.renderTimeWarpMarkers();
        this.dragonDistance = -1.0;
        if (Utils.nullCheck() && this.dragonFeaturesEnabled()) {
            boolean bedWarsRules = Utils.getBedwarsStatus() == 2;
            Set<EnderDragonEntity> activeDragons = new HashSet<>();

            for (Entity entity : OverlayEntityScans.render(e, mc, Kind.LIVING)) {
                if (entity instanceof EnderDragonEntity) {
                    EnderDragonEntity dragonEntity = (EnderDragonEntity) entity;
                    activeDragons.add(dragonEntity);
                    this.renderDragon(dragonEntity, e.partialTicks);
                    DragonDivePrediction prediction =
                            this.dragonDivePredictions.computeIfAbsent(dragonEntity, DragonDivePrediction::new);
                    this.renderDragonDive(dragonEntity, prediction.update(bedWarsRules), e.partialTicks);
                    double distance = Math.sqrt(mc.player.squaredDistanceTo(entity));
                    if (this.dragonDistance < 0.0 || distance < this.dragonDistance) {
                        this.dragonDistance = distance;
                    }
                }
            }

            this.dragonDivePredictions.keySet().retainAll(activeDragons);
            this.dragonConeVisuals.keySet().retainAll(activeDragons);
        } else {
            this.dragonDivePredictions.clear();
            this.dragonConeVisuals.clear();
        }

        if (Utils.nullCheck() && this.obsidian.isToggled()) {
            if (this.obsidianPos.isEmpty()) {
                return;
            }

            try {
                List<BlockPos> blocksToRender = new ArrayList<>();
                Iterator<Entry<BlockPos, Long>> iterator =
                        this.obsidianPos.entrySet().iterator();

                while (iterator.hasNext()) {
                    Entry<BlockPos, Long> entry = iterator.next();
                    BlockPos blockPos = entry.getKey();
                    Long receivedMs = entry.getValue();
                    if (!(mc.world.getBlockState(blockPos).getBlock() instanceof ObsidianBlock)
                            && Utils.timeBetween(System.currentTimeMillis(), receivedMs) >= 500L) {
                        iterator.remove();
                    } else {
                        blocksToRender.add(blockPos);
                    }
                }

                this.renderObsidianOverlays(BlockUtils.mergeBlockBounds(blocksToRender));
            } catch (Exception var10) {
            }
        }
    }

    private void renderTimeWarpMarkers() {
        if (Utils.nullCheck() && this.renderTimeWarp.isToggled() && Utils.getBedwarsStatus() == 2) {
            long now = System.currentTimeMillis();
            Iterator<Entry<Vec3d, Long>> iterator =
                    this.timeWarpPositions.entrySet().iterator();

            while (iterator.hasNext()) {
                Entry<Vec3d, Long> entry = iterator.next();
                if (now >= entry.getValue()) {
                    iterator.remove();
                } else {
                    RenderUtils.drawPlayerBoundingBox(entry.getKey(), TIME_WARP_COLOR);
                }
            }

            if (this.pendingTimeWarpPosition != null
                    && !this.timeWarpPositions.containsKey(this.pendingTimeWarpPosition)) {
                this.pendingTimeWarpPosition = null;
                this.pendingTimeWarpThrownAt = 0L;
                this.pendingTimeWarpTeleported = false;
            }
        } else {
            this.resetTimeWarpTracking();
        }
    }

    private void startTimeWarpCountdown(boolean confirmedByChat) {
        if (Utils.nullCheck()
                && this.renderTimeWarp.isToggled()
                && Utils.getBedwarsStatus() == 2
                && this.pendingTimeWarpPosition != null) {
            long now = System.currentTimeMillis();
            Long expiresAt = this.timeWarpPositions.get(this.pendingTimeWarpPosition);
            if (expiresAt != null && now < expiresAt) {
                this.timeWarpPositions.put(
                        this.pendingTimeWarpPosition, Math.min(this.pendingTimeWarpThrownAt + 30000L, now + 5000L));
                if (confirmedByChat) {
                    this.pendingTimeWarpPosition = null;
                    this.pendingTimeWarpThrownAt = 0L;
                    this.pendingTimeWarpTeleported = false;
                } else {
                    this.pendingTimeWarpTeleported = true;
                }
            }
        }
    }

    private void resetTimeWarpTracking() {
        this.timeWarpPositions.clear();
        this.pendingTimeWarpPosition = null;
        this.pendingTimeWarpThrownAt = 0L;
        this.pendingTimeWarpTeleported = false;
    }

    private void renderDragon(EnderDragonEntity entity, float partialTicks) {
        EntityRenderDispatcher renderManager = mc.getEntityRenderDispatcher();
        double x = RenderUtils.lerpX(entity, partialTicks) - renderManager.cameraX;
        double y = RenderUtils.lerpY(entity, partialTicks) - renderManager.cameraY;
        double z = RenderUtils.lerpZ(entity, partialTicks) - renderManager.cameraZ;
        Box bounds = entity.getShape().grown(2.0, 0.0, 2.0);
        Box box = new Box(
                bounds.minX - entity.x + x,
                bounds.minY - entity.y + y,
                bounds.minZ - entity.z + z,
                bounds.maxX - entity.x + x,
                bounds.maxY - entity.y + y - 3.0,
                bounds.maxZ - entity.z + z);
        GL11.glPushAttrib(GL11.GL_ALL_ATTRIB_BITS);

        try {
            GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
            GL11.glEnable(GL11.GL_BLEND);
            GL11.glDisable(GL11.GL_TEXTURE_2D);
            GL11.glDisable(GL11.GL_DEPTH_TEST);
            GL11.glDepthMask(false);
            RenderUtils.glColor(DRAGON_COLOR, 1.0F);
            GL11.glEnable(GL11.GL_LINE_SMOOTH);
            GL11.glLineWidth(2.0F);
            WorldRenderer.renderOutlineShape(box);
        } finally {
            GL11.glPopAttrib();
        }
    }

    private void renderDragonDive(
            EnderDragonEntity entity, DragonDivePrediction.Result prediction, float partialTicks) {
        BedWars.DragonConeVisual visual =
                this.dragonConeVisuals.computeIfAbsent(entity, ignored -> new BedWars.DragonConeVisual());
        Vec3d markerImpact = visual.update(prediction);
        if (markerImpact != null || !prediction.blocks.isEmpty()) {
            EntityRenderDispatcher renderManager = mc.getEntityRenderDispatcher();
            GL11.glPushAttrib(GL11.GL_ALL_ATTRIB_BITS);

            try {
                GL11.glEnable(GL11.GL_BLEND);
                GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
                GL11.glDisable(GL11.GL_TEXTURE_2D);
                GL11.glDisable(GL11.GL_LIGHTING);
                GL11.glDisable(GL11.GL_FOG);
                GL11.glDisable(GL11.GL_CULL_FACE);
                GL11.glDisable(GL11.GL_DEPTH_TEST);
                GL11.glDepthMask(false);
                GL11.glEnable(GL11.GL_LINE_SMOOTH);
                GL11.glLineWidth(1.5F);
                GL11.glColor4f(0.62F, 0.25F, 1.0F, 0.14F);
                GL11.glBegin(GL11.GL_QUADS);

                for (BlockPos pos : prediction.blocks) {
                    if (!mc.world.isAir(pos)) {
                        this.emitDragonBlockVertices(pos, DRAGON_BLOCK_FACES, renderManager);
                    }
                }

                GL11.glEnd();
                GL11.glColor4f(0.72F, 0.36F, 1.0F, 0.65F);
                GL11.glBegin(GL11.GL_LINES);

                for (BlockPos pos : prediction.blocks) {
                    if (!mc.world.isAir(pos)) {
                        this.emitDragonBlockVertices(pos, DRAGON_BLOCK_EDGES, renderManager);
                    }
                }

                GL11.glEnd();
                if (markerImpact != null) {
                    Box head = entity.head.getShape();
                    Vec3d headOrigin = new Vec3d(
                            (head.minX + head.maxX) * 0.5 + (entity.prevX - entity.x) * (1.0 - partialTicks),
                            (head.minY + head.maxY) * 0.5 + (entity.prevY - entity.y) * (1.0 - partialTicks),
                            (head.minZ + head.maxZ) * 0.5 + (entity.prevZ - entity.z) * (1.0 - partialTicks));
                    GL11.glColor4f(0.68F, 0.3F, 1.0F, 0.65F);
                    GL11.glBegin(GL11.GL_LINE_STRIP);

                    for (int i = 0; i < prediction.path.size(); i++) {
                        Vec3d point = i == prediction.path.size() - 1
                                ? markerImpact
                                : (i == 0 ? headOrigin : prediction.path.get(i));
                        GL11.glVertex3d(
                                point.x - renderManager.cameraX,
                                point.y - renderManager.cameraY,
                                point.z - renderManager.cameraZ);
                    }

                    GL11.glEnd();
                    double x = markerImpact.x - renderManager.cameraX;
                    double y = markerImpact.y - renderManager.cameraY;
                    double z = markerImpact.z - renderManager.cameraZ;
                    double rotation = (entity.ticks + partialTicks) * 0.1;
                    double directionX = markerImpact.x - headOrigin.x;
                    double directionY = markerImpact.y - headOrigin.y;
                    double directionZ = markerImpact.z - headOrigin.z;
                    double yaw = Math.toDegrees(Math.atan2(directionX, -directionZ));
                    double pitch = Math.toDegrees(
                            Math.atan2(directionY, Math.sqrt(directionX * directionX + directionZ * directionZ)));
                    double radius = 0.85;
                    double length = 1.8;
                    int sides = 16;
                    GL11.glPushMatrix();

                    try {
                        GL11.glTranslated(x, y, z);
                        GL11.glRotated(-yaw, 0.0, 1.0, 0.0);
                        GL11.glRotated(pitch, 1.0, 0.0, 0.0);
                        GL11.glRotated(Math.toDegrees(rotation), 0.0, 0.0, 1.0);
                        GL11.glBegin(GL11.GL_TRIANGLES);

                        for (int i = 0; i < sides; i++) {
                            double angle = i * Math.PI * 2.0 / sides;
                            double nextAngle = (i + 1) * Math.PI * 2.0 / sides;
                            float shade = i % 2 == 0 ? 1.0F : 0.72F;
                            GL11.glColor4f(0.62F * shade, 0.25F * shade, shade, 0.42F);
                            GL11.glVertex3d(0.0, 0.0, 0.0);
                            GL11.glVertex3d(Math.cos(angle) * radius, Math.sin(angle) * radius, length);
                            GL11.glVertex3d(Math.cos(nextAngle) * radius, Math.sin(nextAngle) * radius, length);
                        }

                        GL11.glEnd();
                        GL11.glColor4f(0.82F, 0.5F, 1.0F, 0.95F);
                        GL11.glLineWidth(2.0F);
                        GL11.glBegin(GL11.GL_LINE_LOOP);

                        for (int i = 0; i < sides; i++) {
                            double angle = i * Math.PI * 2.0 / sides;
                            GL11.glVertex3d(Math.cos(angle) * radius, Math.sin(angle) * radius, length);
                        }

                        GL11.glEnd();
                        GL11.glBegin(GL11.GL_LINES);

                        for (int i = 0; i < sides; i += 4) {
                            double angle = i * Math.PI * 2.0 / sides;
                            GL11.glVertex3d(0.0, 0.0, 0.0);
                            GL11.glVertex3d(Math.cos(angle) * radius, Math.sin(angle) * radius, length);
                        }

                        GL11.glEnd();
                        return;
                    } finally {
                        GL11.glPopMatrix();
                    }
                }
            } finally {
                GL11.glPopAttrib();
            }
        }
    }

    private void emitDragonBlockVertices(BlockPos pos, int[] vertices, EntityRenderDispatcher renderManager) {
        double x = pos.getX() - renderManager.cameraX;
        double y = pos.getY() - renderManager.cameraY;
        double z = pos.getZ() - renderManager.cameraZ;

        for (int vertex : vertices) {
            GL11.glVertex3d(
                    x + ((vertex & 1) == 0 ? -0.002 : 1.002),
                    y + ((vertex & 2) == 0 ? -0.002 : 1.002),
                    z + ((vertex & 4) == 0 ? -0.002 : 1.002));
        }
    }

    private void renderObsidianOverlays(List<Box> obsidianBounds) {
        if (!obsidianBounds.isEmpty()) {
            float red = (this.OBSIDIAN_COLOR >> 16 & 0xFF) / 255.0F;
            float green = (this.OBSIDIAN_COLOR >> 8 & 0xFF) / 255.0F;
            float blue = (this.OBSIDIAN_COLOR & 0xFF) / 255.0F;
            EntityRenderDispatcher renderManager = mc.getEntityRenderDispatcher();
            GL11.glPushMatrix();
            GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
            GL11.glEnable(GL11.GL_BLEND);
            GL11.glDisable(GL11.GL_TEXTURE_2D);
            GL11.glDisable(GL11.GL_DEPTH_TEST);
            GL11.glDepthMask(false);

            try {
                for (Box bounds : obsidianBounds) {
                    Box renderedBounds =
                            bounds.moved(-renderManager.cameraX, -renderManager.cameraY, -renderManager.cameraZ);
                    RenderUtils.drawBoundingBox(renderedBounds, red, green, blue, 0.25F);
                }
            } finally {
                GL11.glColor4f(1.0F, 1.0F, 1.0F, 1.0F);
                GL11.glEnable(GL11.GL_TEXTURE_2D);
                GL11.glEnable(GL11.GL_DEPTH_TEST);
                GL11.glDepthMask(true);
                GL11.glDisable(GL11.GL_BLEND);
                GL11.glPopMatrix();
            }
        }
    }

    @ForgeEvents.SubscribeEvent
    public void onRenderTick(ForgeEvents.TickEvent.RenderTickEvent event) {
        if (event.phase == ForgeEvents.TickEvent.Phase.END
                && Utils.nullCheck()
                && mc.screen == null
                && (!mc.options.debugEnabled || Feral.DEBUG)) {
            boolean playingBedWars = Utils.getBedwarsStatus() == 2;
            long remainingMilkTime = this.magicMilkExpiresAt - System.currentTimeMillis();
            boolean showMagicMilkTimer = !mc.options.debugEnabled
                    && playingBedWars
                    && this.magicMilkTimer.isToggled()
                    && this.magicMilkExpiresAt > 0L
                    && remainingMilkTime > -2000L;
            boolean showEnemyPanel = !mc.options.debugEnabled && (playingBedWars || this.bedTracker.isActive());
            boolean showDragon = this.dragonFeaturesEnabled() && this.dragonDistance >= 0.0;
            boolean showHeight =
                    !mc.options.debugEnabled && playingBedWars && this.heightHud.isToggled() && this.mapHeight > 0;
            List<String> genLines = !mc.options.debugEnabled && playingBedWars && this.ownDiamondGen.isToggled()
                    ? this.diamondGens.getLines()
                    : Collections.emptyList();
            if (!mc.options.debugEnabled && playingBedWars && this.diamondStealWarning.isToggled()) {
                this.renderStealWarnings();
            }

            if (showEnemyPanel || showMagicMilkTimer || showDragon || showHeight || !genLines.isEmpty()) {
                Window resolution = new Window(mc);
                this.syncHudPositions(resolution);
                if (showDragon) {
                    this.drawDragonHudBox(this.dragonDistance, this.dragonPosX, this.dragonPosY);
                }

                if (showEnemyPanel) this.renderEnemyPanel(playingBedWars);

                if (showMagicMilkTimer) {
                    String text = remainingMilkTime > 0L
                            ? String.format(Locale.ROOT, "§7Magic Milk: §a%.1fs", remainingMilkTime / 1000.0)
                            : "§7Magic milk: §cFinished";
                    this.drawHudBox(text, this.magicMilkPosX, this.magicMilkPosY);
                }

                if (showHeight) {
                    this.drawHudBox(
                            this.heightText((int) Math.floor(mc.player.y), this.mapHeight),
                            this.heightPosX,
                            this.heightPosY);
                }

                if (!genLines.isEmpty()) {
                    this.drawOwnGenHud(genLines, this.ownGenPosX, this.ownGenPosY);
                }
            }
        }
    }

    private void renderEnemyPanel(boolean playingBedWars) {
        BedTracker tracker = this.activeBedTracker();
        if (tracker != null && tracker.showHud.isToggled()) {
            long now = System.currentTimeMillis();
            if (!tracker.match.destroyed() || now < tracker.match.destroyedUntil) {
                boolean rendered = tracker.bedRendered();
                this.drawEnemyHudBox(
                        this.closestEnemyLayout,
                        Collections.singletonList(tracker.hudEntry(rendered)),
                        this.closestEnemyPosX,
                        this.closestEnemyPosY,
                        tracker.backgroundColor(),
                        rendered ? tracker.incoming : Collections.emptyList(),
                        now);
                return;
            }
            if (!tracker.afterBedGone.isToggled()) return;
        }

        int count = (int) this.closestEnemy.getInput();
        if (count < 1 || !playingBedWars && tracker == null) return;
        this.drawEnemyHudBox(this.closestEnemyEntries(tracker, count), this.closestEnemyPosX, this.closestEnemyPosY);
    }

    private List<EnemyHudEntry> closestEnemyEntries(BedTracker tracker, int count) {
        Entity viewer = mc.getCamera() == null ? mc.player : mc.getCamera();
        Vec3d reference = this.getOwnBedReference(tracker);
        List<PlayerEntity> enemies;
        if (tracker == null) {
            enemies = CombatTargeting.closestEnemies(
                    count + (viewer == mc.player ? 0 : 1), player -> distanceToReference(player, reference, viewer));
        } else {
            enemies = new ArrayList<>(tracker.threats.size());
            for (BedTracker.Threat threat : tracker.threats) enemies.add(threat.player);
            enemies.sort(Comparator.comparingDouble(player -> distanceToReference(player, reference, viewer)));
        }
        List<EnemyHudEntry> entries = new ArrayList<>(count);
        for (PlayerEntity enemy : enemies) {
            if (enemy == viewer) continue;
            entries.add(new EnemyHudEntry(
                    enemy.getDisplayName().getFormattedString(),
                    this.formatDistance(distanceToReference(enemy, reference, viewer)),
                    enemy.getDisplayItemInHand()));
            if (entries.size() == count) break;
        }
        return entries;
    }

    private String heightText(int y, int limit) {
        return "§7Height: " + (y < limit ? "§a" : "§c") + y + "§7/§6" + limit;
    }

    private FeralFontRenderer getHudFont() {
        return FontManager.getHudRenderer(FontManager.getSelectedFont(this.hudFont), 1.0F);
    }

    private BedWars.HudBoxBounds drawHudBox(String text, float x, float textY) {
        FeralFontRenderer font = this.getHudFont();
        float horizontalPadding = 3.0F;
        float verticalPadding = 4.0F;
        float textX = x + horizontalPadding;
        float left = x - 10.0F;
        float top = textY - verticalPadding;
        float right = textX + font.getStringWidth(text) + horizontalPadding + 1.0F;
        float bottom = textY + font.getFontHeight() + verticalPadding - 1.0F;
        RenderUtils.drawRoundedRectangle(left, top, right, bottom, 7.0F, 2013265920);
        this.enableClosestEnemyAlphaBlending();

        try {
            font.drawString(text, textX, textY, -1, true);
        } finally {
            GlStateManager.disableBlend();
        }

        return new BedWars.HudBoxBounds(left, top, right, bottom);
    }

    /** One box per generator, stacked. */
    private BedWars.HudBoxBounds drawOwnGenHud(List<String> lines, float x, float textY) {
        BedWars.HudBoxBounds first = null;
        BedWars.HudBoxBounds last = null;
        float right = 0.0F;
        for (String line : lines) {
            last = this.drawHudBox(line, x, textY);
            first = first == null ? last : first;
            right = Math.max(right, last.right);
            textY += this.getHudFont().getFontHeight() + 9.0F;
        }
        return new BedWars.HudBoxBounds(first.left, first.top, right, last.bottom);
    }

    private void renderStealWarnings() {
        long now = System.currentTimeMillis();
        this.stealWarnings.values().removeIf(warning -> now >= warning.expiresAt);
        if (!this.stealWarnings.isEmpty()) {
            List<String> lines = new ArrayList<>();
            this.stealWarnings.forEach((team, warning) -> lines.add(this.stealText(team, warning.amount)));
            this.drawStealWarnings(lines);
        }
    }

    private String stealText(String team, int amount) {
        return team + " §fSTOLE §b" + amount + (amount == 1 ? " DIAMOND" : " DIAMONDS");
    }

    private BedWars.HudBoxBounds drawStealWarnings(List<String> lines) {
        float x = this.stealWarningPosition.getX();
        float y = this.stealWarningPosition.getY();
        float lineHeight = mc.textRenderer.fontHeight + 2.0F;
        float halfWidth = 0.0F;
        GlStateManager.pushMatrix();
        GlStateManager.translatef(x, y, 0.0F);
        GlStateManager.scalef(STEAL_WARNING_SCALE, STEAL_WARNING_SCALE, 1.0F);
        this.enableClosestEnemyAlphaBlending();

        try {
            for (int i = 0; i < lines.size(); i++) {
                float half = mc.textRenderer.getWidth(lines.get(i)) / 2.0F;
                halfWidth = Math.max(halfWidth, half);
                mc.textRenderer.draw(lines.get(i), -half, i * lineHeight, -1, true);
            }
        } finally {
            GlStateManager.disableBlend();
            GlStateManager.popMatrix();
        }

        return new BedWars.HudBoxBounds(
                x - halfWidth * STEAL_WARNING_SCALE,
                y,
                x + halfWidth * STEAL_WARNING_SCALE,
                y + lines.size() * lineHeight * STEAL_WARNING_SCALE);
    }

    private BedWars.HudBoxBounds drawDragonHudBox(double distance, float x, float textY) {
        char color = distance <= 25 ? 'c' : distance <= 50 ? '6' : distance <= 75 ? 'e' : distance <= 125 ? 'a' : '2';
        String text = "§7Dragon: §" + color + (int) distance + "m";
        return this.drawEnemyHudBox(
                this.dragonHudLayout,
                Collections.singletonList(new EnemyHudEntry(text)),
                x,
                textY,
                0x7D000000,
                Collections.emptyList(),
                0);
    }

    private void resetDragonHud() {
        this.dragonDistance = -1.0;
        this.dragonHudLayout.initialized = false;
        this.dragonDivePredictions.clear();
        this.dragonConeVisuals.clear();
    }

    private void renderHeldItem(ItemStack heldItem, float x, float y) {
        if (heldItem.getItem() != null) {
            ItemRenderer renderItem = mc.getItemRenderer();
            float previousZLevel = renderItem.zOffset;
            boolean previousDepthEnabled = GL11.glIsEnabled(GL11.GL_DEPTH_TEST);
            boolean previousDepthMask = GL11.glGetBoolean(GL11.GL_DEPTH_WRITEMASK);
            int previousDepthFunc = GL11.glGetInteger(2932);
            double previousClearDepth = GL11.glGetDouble(2931);
            boolean previousAlphaEnabled = GL11.glIsEnabled(GL11.GL_ALPHA_TEST);
            int previousAlphaFunc = GL11.glGetInteger(3009);
            float previousAlphaRef = GL11.glGetFloat(3010);
            Lighting.turnOnGui();
            renderItem.zOffset = -100.0F;
            BakedModel model = renderItem.getModelShaper().getModel(heldItem);
            GlStateManager.pushMatrix();
            mc.getTextureManager().bind(TextureAtlas.BLOCKS_LOCATION);
            mc.getTextureManager().get(TextureAtlas.BLOCKS_LOCATION).pushFilter(false, false);

            try {
                GlStateManager.enableAlphaTest();
                GlStateManager.alphaFunc(516, 0.1F);
                GlStateManager.enableDepthTest();
                GlStateManager.depthMask(true);
                GlStateManager.depthFunc(515);
                GlStateManager.clearDepth(1.0);
                GlStateManager.clear(256);
                GlStateManager.enableRescaleNormal();
                GlStateManager.enableBlend();
                GlStateManager.blendFunc(770, 771);
                GlStateManager.color4f(1.0F, 1.0F, 1.0F, 1.0F);
                RenderUtils.drawGuiItemModel(renderItem, heldItem, model, x, y);
            } finally {
                GlStateManager.disableBlend();
                GlStateManager.disableRescaleNormal();
                GlStateManager.disableLighting();
                GlStateManager.popMatrix();
                mc.getTextureManager().bind(TextureAtlas.BLOCKS_LOCATION);
                mc.getTextureManager().get(TextureAtlas.BLOCKS_LOCATION).popFilter();
                renderItem.zOffset = previousZLevel;
                Lighting.turnOff();
                GlStateManager.depthFunc(previousDepthFunc);
                GlStateManager.depthMask(previousDepthMask);
                GlStateManager.clearDepth(previousClearDepth);
                if (previousDepthEnabled) {
                    GlStateManager.enableDepthTest();
                } else {
                    GlStateManager.disableDepthTest();
                }

                GlStateManager.alphaFunc(previousAlphaFunc, previousAlphaRef);
                if (previousAlphaEnabled) {
                    GlStateManager.enableAlphaTest();
                } else {
                    GlStateManager.disableAlphaTest();
                }
            }
        }
    }

    @ForgeEvents.SubscribeEvent
    public void onShopMouseInput(ForgeEvents.GuiScreenEvent.MouseInputEvent.Pre event) {
        if (this.instantShop.isToggled()
                && Utils.nullCheck()
                && Utils.getBedwarsStatus() == 2
                && event.gui instanceof ChestScreen
                && mc.player.menu instanceof ChestMenu
                && Mouse.getEventButton() == 0
                && Mouse.getEventButtonState()
                && !Screen.isShiftDown()) {
            ChestMenu container = (ChestMenu) mc.player.menu;
            Inventory chest = container.getChest();
            if (SHOPS.contains(chest.getName())) {
                ChestScreen gui = (ChestScreen) event.gui;
                int guiLeft = (gui.width - 176) / 2;
                int guiTop = (gui.height - (114 + chest.getSize() / 9 * 18)) / 2;
                int mouseX = Mouse.getEventX() * gui.width / mc.width - guiLeft;
                int mouseY = gui.height - Mouse.getEventY() * gui.height / mc.height - 1 - guiTop;

                for (InventorySlot slot : container.slots) {
                    if (mouseX >= slot.x - 1 && mouseX < slot.x + 17 && mouseY >= slot.y - 1 && mouseY < slot.y + 17) {
                        mc.interactionManager.clickSlot(container.networkId, slot.index, 2, 3, mc.player);
                        event.setCanceled(true);
                        return;
                    }
                }
            }
        }
    }

    @ForgeEvents.SubscribeEvent
    public void onItemUseFinish(ForgeEvents.PlayerUseItemEvent.Finish event) {
        if (this.magicMilkTimer.isToggled()
                && Utils.nullCheck()
                && Utils.getBedwarsStatus() == 2
                && event.entityPlayer == mc.player
                && event.item != null
                && event.item.getItem() == Items.MILK_BUCKET) {
            this.magicMilkExpiresAt = System.currentTimeMillis() + 30000L;
        }
    }

    @ForgeEvents.SubscribeEvent(priority = ForgeEvents.EventPriority.LOWEST)
    public void onUseItem(UseItemEvent event) {
        if (this.renderTimeWarp.isToggled()
                && Utils.nullCheck()
                && Utils.getBedwarsStatus() == 2
                && event.usedItemStack != null
                && event.usedItemStack.getItem() instanceof EnderPearlItem
                && Utils.stripString(event.usedItemStack.getHoverName()).equals("Time Warp Pearl")) {
            this.pendingTimeWarpPosition = new Vec3d(mc.player.x, mc.player.y, mc.player.z);
            this.pendingTimeWarpThrownAt = System.currentTimeMillis();
            this.pendingTimeWarpTeleported = false;
            this.timeWarpPositions.put(this.pendingTimeWarpPosition, this.pendingTimeWarpThrownAt + 30000L);
        }
    }

    @ForgeEvents.SubscribeEvent(priority = ForgeEvents.EventPriority.LOWEST)
    public void onPlayerTeleport(PlayerTeleportEvent event) {
        if (mc.isOnSameThread() && !this.pendingTimeWarpTeleported) {
            this.startTimeWarpCountdown(false);
        }
    }

    @ForgeEvents.SubscribeEvent
    public void onWorldJoin(ForgeEvents.EntityJoinWorldEvent e) {
        if (e.entity == mc.player) {
            // Also fires in the same game when you get teleported to unloaded chunks (respawning, spectating).
            if (this.joinedWorld.get() == e.world) {
                return;
            }

            this.joinedWorld = new WeakReference<>(e.world);
            this.armoredPlayer.clear();
            this.lastHeldMap.clear();
            this.lastAlertMap.clear();
            this.obsidianPos.clear();
            this.entitySpawnQueue.clear();
            this.spawnedMobs.clear();
            this.resetSpawnTracking();
            this.magicMilkExpiresAt = 0L;
            this.resetTimeWarpTracking();
            this.resetDragonHud();
            this.resetClosestEnemyHud();
            this.resetDiamondGens();
            this.armorCheckTicks = -1;
        } else if (e.entity instanceof IronGolemEntity) {
            if (Utils.getBedwarsStatus() != 2) {
                return;
            }

            Vec3d spawnPosition = new Vec3d(e.entity.x, e.entity.y, e.entity.z);

            Iterator<SkyWars.SpawnEggInfo> eggs = this.entitySpawnQueue.iterator();
            while (eggs.hasNext()) {
                SkyWars.SpawnEggInfo eggInfo = eggs.next();
                if (Utils.timeBetween(mc.player.ticks, eggInfo.tickSpawned) > 60L) {
                    eggs.remove();
                } else if (eggInfo.spawnPos.distanceTo(spawnPosition) <= 3.0) {
                    eggs.remove();
                    this.spawnedMobs.add(e.entity.getNetworkId());
                    break;
                }
            }
        }
    }

    @Override
    public void onUpdate() {
        if (Utils.nullCheck()) {
            this.entitySpawnQueue.removeIf(egg -> Utils.timeBetween(mc.player.ticks, egg.tickSpawned) > 60L);
            this.mapHeight = LocrawHelper.getMaxBuild();
            this.updateWoolOverlay(true);
            boolean tracking = this.bedTracker.enabled.isToggled();
            int bedWarsStatus = tracking ? this.bedTracker.readSidebar() : Utils.getBedwarsStatus();
            if (this.pendingSpawnAnchorCapture && bedWarsStatus == 2 && !BedTracker.spectating()) {
                this.spawnAnchor = mc.player.getCommandSourceBlockPos();
                this.ownBedCenter = findOwnBedCenter(this.spawnAnchor);
                this.pendingSpawnAnchorCapture = false;
            }
            if (tracking) this.bedTracker.update(this, bedWarsStatus);

            if (this.ownDiamondGen.isToggled() && bedWarsStatus == 2) {
                // readSidebar() already cached this tick's lines while Bed Tracker is on.
                List<String> lines = tracking ? this.bedTracker.sidebar : Utils.getSidebarLines();
                this.diamondGens.tick(
                        this.getOwnBase(), this.isEightTeams(lines), BedWarsGenTimer.elapsedSeconds(lines));
                if (this.diamondStealWarning.isToggled()) {
                    this.diamondGens.getThefts().forEach(this::warnAboutSteal);
                }
            } else {
                this.diamondGens.expirePickups();
            }

            this.updateArmorReminder(bedWarsStatus);
            if (bedWarsStatus == 2
                    && (this.bow.isToggled()
                            || this.diamondArmor.isToggled()
                            || this.dreamDefender.isToggled()
                            || this.enderPearl.isToggled()
                            || this.fireball.isToggled()
                            || this.knockbackStick.isToggled()
                            || this.magicMilk.isToggled()
                            || this.obsidian.isToggled()
                            || this.potions.isToggled()
                            || this.rotationItems.isToggled()
                            || this.waterBucket.isToggled())) {
                for (PlayerEntity p : mc.world.players) {
                    if (p != null
                            && p != mc.player
                            && !AntiBot.isBot(p)
                            && (!this.ignoreTeammate.isToggled() || !Utils.isTeammate(p))) {
                        String name = p.getName();
                        ItemStack item = p.getDisplayItemInHand();
                        if (this.diamondArmor.isToggled()) {
                            ItemStack leggings = p.inventory.armor[1];
                            if (!this.armoredPlayer.contains(name)
                                    && leggings != null
                                    && leggings.getItem() != null
                                    && leggings.getItem() == Items.DIAMOND_LEGGINGS) {
                                this.armoredPlayer.add(name);
                                double distance = mc.player.distanceTo(p);
                                Utils.sendMessage(p.getDisplayName().getString() + " &7has purchased &bDiamond Armor "
                                        + this.formatDistance(distance));
                                this.ping();
                            }
                        }

                        if (item != null && !this.lastHeldMap.containsKey(name)) {
                            String itemType = this.getItemType(item);
                            if (itemType != null) {
                                this.lastHeldMap.put(name, itemType);
                                double distance = mc.player.distanceTo(p);
                                this.handleAlert(p, itemType, distance);
                            }
                        } else if (this.lastHeldMap.containsKey(name)) {
                            String itemType = this.lastHeldMap.get(name);
                            if (!itemType.equals(this.getItemType(item))) {
                                this.lastHeldMap.remove(name);
                            }
                        }
                    }
                }
            }
        }
    }

    private void resetDiamondGens() {
        this.diamondGens.reset();
        this.stealWarnings.clear();
    }

    private void warnAboutSteal(DiamondGenTracker.Theft theft) {
        Entity collector = mc.world.getEntity(theft.collectorId);
        if (!(collector instanceof PlayerEntity) || collector == mc.player || Utils.isTeammate(collector)) {
            return;
        }

        String team = this.teamLabel((PlayerEntity) collector);
        long now = System.currentTimeMillis();
        BedWars.StealWarning warning = this.stealWarnings.get(team);
        if (warning == null || now >= warning.expiresAt) {
            this.stealWarnings.put(team, warning = new BedWars.StealWarning());
            this.ping();
        }

        // Diamonds are often picked up over a few ticks: count them together.
        warning.amount += theft.amount;
        warning.expiresAt = now + STEAL_WARNING_MS;
    }

    /** "TEAM RED" in the team's color, or the player's name when the color isn't a Bed Wars team. */
    private String teamLabel(PlayerEntity player) {
        String displayName = Team.getMemberDisplayName(player.getScoreboardTeam(), player.getName());
        String color = Utils.getFirstColorCode(displayName).toLowerCase(Locale.ROOT);
        String team = TEAM_NAMES.get(color);
        return team != null ? color + "TEAM " + team : color + player.getName();
    }

    /** Solos and Doubles. The sidebar is the fallback for when /locraw didn't answer. */
    private boolean isEightTeams(List<String> sidebar) {
        String mode = LocrawHelper.getMode();
        if (mode != null && mode.toUpperCase(Locale.ROOT).startsWith("BEDWARS_")) {
            return mode.toUpperCase(Locale.ROOT).startsWith("BEDWARS_EIGHT_");
        }

        return sidebar.stream().anyMatch(line -> Utils.stripString(line).contains("Pink:"));
    }

    private void updateArmorReminder(int bedWarsStatus) {
        if (this.armorCheckTicks < 0 || this.armorCheckTicks-- > 0) {
            return;
        }

        if (this.armorReminder.isToggled() && bedWarsStatus == 2 && !this.hasIronArmorOrBetter()) {
            Utils.sendMessage("&bbuy armor?");
            ping();
        }
    }

    // Bed Wars armor upgrades swap the leggings and boots; the helmet and chestplate stay leather.
    private boolean hasIronArmorOrBetter() {
        ItemStack leggings = mc.player.inventory.armor[1];
        return leggings != null
                && (leggings.getItem() == Items.IRON_LEGGINGS || leggings.getItem() == Items.DIAMOND_LEGGINGS);
    }

    @ForgeEvents.SubscribeEvent
    public void onChat(ForgeEvents.ClientChatReceivedEvent event) {
        if (Utils.nullCheck()) {
            String strippedMessage = Utils.stripColor(event.message.getString());
            if (event.type != 2 && strippedMessage.trim().equals("You will be warped back in 5 seconds!")) {
                this.startTimeWarpCountdown(true);
            }

            // Sent when dying with milk active. Within the last second it's a normal expiry: let the HUD show
            // "Finished".
            if (event.type != 2
                    && strippedMessage.trim().startsWith("Your Magic Milk wore off!")
                    && this.magicMilkExpiresAt - System.currentTimeMillis() > 1000L) {
                this.magicMilkExpiresAt = 0L;
            }

            if (event.type != 2 && BedTracker.isRoundStart(strippedMessage, this.bedTracker.ranked.isToggled())) {
                if (this.bedTracker.enabled.isToggled()) this.bedTracker.startRound();
                this.entitySpawnQueue.clear();
                this.spawnedMobs.clear();
                this.resetSpawnTracking();
                this.resetDiamondGens();
                this.pendingSpawnAnchorCapture = true;
                this.magicMilkExpiresAt = 0L;
                this.resetTimeWarpTracking();
            } else if (strippedMessage.equals("You will respawn because you still have a bed!")) {
                this.waitingForRespawn = true;
                this.respawnMessageTime = System.currentTimeMillis();
            } else if (strippedMessage.equals("You have respawned!")
                    && Utils.getBedwarsStatus() == 2
                    && this.armorReminder.isToggled()) {
                // Give the server a moment to put the permanent armor back on before checking.
                this.armorCheckTicks = 10;
            }

            if (strippedMessage.equals("You have respawned!")
                    && this.waitingForRespawn
                    && Utils.timeBetween(System.currentTimeMillis(), this.respawnMessageTime) <= 12000L) {
                this.pendingSpawnAnchorCapture = true;
                this.waitingForRespawn = false;
            }

            if (strippedMessage.trim().startsWith("BED DESTRUCTION > Your Bed")) {
                this.ownBedDestroyed = true;
                this.waitingForRespawn = false;
            }
        }
    }

    public Vec3d getOwnBedCenter() {
        if (this.ownBedDestroyed || this.bedTracker.match.destroyed()) return null;
        return this.bedTracker.bedLoaded ? this.bedTracker.match.bed : this.ownBedCenter;
    }

    public boolean isOwnBed(BlockPos[] pair) {
        return this.ownBedCenter != null
                && Utils.getBedwarsStatus() == 2
                && pair != null
                && pair.length >= 2
                && this.bedCenter(pair).squaredDistanceTo(this.ownBedCenter) <= 0.25;
    }

    public void removeOwnBedPair(List<BlockPos[]> bedPairs) {
        if (this.shouldWhitelistOwnBed() && !bedPairs.isEmpty()) {
            BlockPos[] ownBedPair = null;
            double closestDistance = Double.POSITIVE_INFINITY;
            Vec3d spawnCenter = this.spawnAnchorCenter();

            for (BlockPos[] pair : bedPairs) {
                double distance = spawnCenter.squaredDistanceTo(this.bedCenter(pair));
                if (distance < closestDistance) {
                    closestDistance = distance;
                    ownBedPair = pair;
                }
            }

            if (ownBedPair != null) {
                this.ownBedCenter = this.bedCenter(ownBedPair);
                bedPairs.remove(ownBedPair);
            }
        }
    }

    @ForgeEvents.SubscribeEvent
    public void onSendPacket(SendPacketEvent e) {
        if (e.getPacket() instanceof PlayerUseC2SPacket) {
            PlayerUseC2SPacket p = (PlayerUseC2SPacket) e.getPacket();
            if (p.getFace() != 255
                    && p.getItemInHand() != null
                    && p.getItemInHand().getItem() != null
                    && p.getItemInHand().getItem() instanceof SpawnEggItem) {
                Class<? extends Entity> oclass = (Class<? extends Entity>)
                        Entities.KEY_TO_TYPE.get(ClientPlatform.spawnEggEntityName(p.getItemInHand()));
                if (oclass == null) {
                    return;
                }

                if (oclass == IronGolemEntity.class) {
                    this.entitySpawnQueue.add(new SkyWars.SpawnEggInfo(p.getPos(), mc.player.ticks));
                }
            }
        }
    }

    @ForgeEvents.SubscribeEvent
    public void onReceivePacket(ReceivePacketEvent e) {
        if (e.getPacket() instanceof BlockUpdateS2CPacket) {
            BlockUpdateS2CPacket p = (BlockUpdateS2CPacket) e.getPacket();
            if (p.getBlockState() != null
                    && p.getBlockState().getBlock() instanceof ObsidianBlock
                    && this.isNextToBed(p.getPos())) {
                this.obsidianPos.put(p.getPos(), System.currentTimeMillis());
            }
        } else if (e.getPacket() instanceof EntityPickupS2CPacket && this.ownDiamondGen.isToggled()) {
            EntityPickupS2CPacket p = (EntityPickupS2CPacket) e.getPacket();
            this.diamondGens.onPickup(p.getId(), p.getCollectorId());
        }
    }

    private boolean isNextToBed(BlockPos blockPos) {
        for (Direction enumFacing : Direction.values()) {
            BlockPos offset = blockPos.offset(enumFacing);
            if (BlockUtils.getBlock(offset) instanceof BedBlock) {
                return true;
            }
        }

        return false;
    }

    private boolean shouldWhitelistOwnBed() {
        return this.whitelistOwnBed.isToggled()
                && this.spawnAnchor != null
                && Utils.getBedwarsStatus() == 2
                && mc.player.getSquaredDistanceTo(this.spawnAnchor) <= 800.0;
    }

    private Vec3d spawnAnchorCenter() {
        return new Vec3d(this.spawnAnchor.getX() + 0.5, this.spawnAnchor.getY() + 0.5, this.spawnAnchor.getZ() + 0.5);
    }

    private Vec3d getOwnBedReference(BedTracker tracker) {
        return this.ownBedDestroyed || tracker != null && tracker.match.destroyed() ? null : this.getOwnBase();
    }

    /** Also known after the bed is gone, the generators stay yours. */
    private Vec3d getOwnBase() {
        return this.ownBedCenter != null
                ? this.ownBedCenter
                : (this.spawnAnchor == null ? null : this.spawnAnchorCenter());
    }

    public static Vec3d findOwnBedCenter(BlockPos spawn) {
        if (spawn == null || mc.world == null) {
            return null;
        }

        Vec3d spawnCenter = new Vec3d(spawn.getX() + 0.5, spawn.getY() + 0.5, spawn.getZ() + 0.5);
        Vec3d closestBedCenter = null;
        double closestDistance = Double.POSITIVE_INFINITY;

        List<BlockPos> beds = new ArrayList<>();
        SharedBlockHighlightCache.get()
                .collectBedBlocks(
                        mc.world,
                        spawn.add(
                                -OWN_BED_SEARCH_HORIZONTAL_RADIUS,
                                -OWN_BED_SEARCH_VERTICAL_RADIUS,
                                -OWN_BED_SEARCH_HORIZONTAL_RADIUS),
                        spawn.add(
                                OWN_BED_SEARCH_HORIZONTAL_RADIUS,
                                OWN_BED_SEARCH_VERTICAL_RADIUS,
                                OWN_BED_SEARCH_HORIZONTAL_RADIUS),
                        beds);
        for (BlockPos position : beds) {
            Vec3d center = new Vec3d(position.getX() + 0.5, position.getY() + 0.5, position.getZ() + 0.5);
            double distance = spawnCenter.squaredDistanceTo(center);
            if (distance < closestDistance) {
                closestDistance = distance;
                closestBedCenter = center;
            }
        }

        return closestBedCenter;
    }

    private static double distanceToReference(PlayerEntity player, Vec3d bedReference, Entity viewer) {
        return bedReference == null
                ? viewer.distanceTo(player)
                : player.distanceTo(bedReference.x, bedReference.y, bedReference.z);
    }

    private Vec3d bedCenter(BlockPos[] pair) {
        return new Vec3d(
                (pair[0].getX() + pair[1].getX() + 1.0) * 0.5,
                (pair[0].getY() + pair[1].getY() + 1.0) * 0.5,
                (pair[0].getZ() + pair[1].getZ() + 1.0) * 0.5);
    }

    private void resetSpawnTracking() {
        this.spawnAnchor = null;
        this.ownBedCenter = null;
        this.ownBedDestroyed = false;
        this.pendingSpawnAnchorCapture = false;
        this.waitingForRespawn = false;
        this.respawnMessageTime = 0L;
    }

    private void resetClosestEnemyHud() {
        this.closestEnemyLayout.initialized = false;
    }

    private String getItemType(ItemStack item) {
        if (item == null || item.getItem() == null) {
            return null;
        }

        if (item.getItem() instanceof EnderPearlItem && this.enderPearl.isToggled()) {
            return "&3Ender Pearl";
        }

        if (!(item.getItem() instanceof BowItem) || !this.bow.isToggled()) {
            if (item.getItem() == Items.MILK_BUCKET && this.magicMilk.isToggled()) {
                return "&fMagic Milk";
            }

            if (item.getItem() == Items.STICK && item.hasEnchantments() && this.knockbackStick.isToggled()) {
                return "&6Knockback Stick";
            }

            if (item.getItem() instanceof SpawnEggItem
                    && item.getHoverName().contains("Dream Defender")
                    && this.dreamDefender.isToggled()) {
                return "&fDream Defender";
            }

            if (item.getItem() instanceof PotionItem && this.potions.isToggled()) {
                String potionType = this.getPotionType(item);
                if (potionType != null) {
                    String color = potionType.equals("Invis") ? "&d" : (potionType.equals("Jump") ? "&a" : "&b");
                    return color + potionType + " &7Potion";
                }
            } else {
                if (item.getItem() == Items.WATER_BUCKET && this.waterBucket.isToggled()) {
                    return "&bWater Bucket";
                }

                if (item.getItem() == Item.byBlock(Blocks.OBSIDIAN) && this.obsidian.isToggled()) {
                    return "&dObsidian";
                }

                if (item.getItem() instanceof FireChargeItem && this.fireball.isToggled()) {
                    return "&6Fireball";
                }

                if (this.rotationItems.isToggled()) {
                    if (item.getItem() == Items.PRISMARINE_SHARD) {
                        return "&3Block Zapper";
                    }

                    if (item.getItem() == Items.GOLDEN_HORSE_ARMOR) {
                        return "&eCharlie Unicorn";
                    }

                    if (item.getItem() == Item.byBlock(Blocks.ICE)) {
                        return "&bIce Bridge";
                    }

                    if (item.getItem() == Items.SNOWBALL && item.getHoverName().contains("Sleeping Dust")) {
                        return "&fSleeping Dust";
                    }
                }
            }

            return null;
        } else if (EnchantmentHelper.getLevel(Enchantment.PUNCH.id, item) > 0) {
            return "&6Punch Bow";
        } else {
            return EnchantmentHelper.getLevel(Enchantment.POWER.id, item) > 0 ? "&6Power Bow" : "&6Bow";
        }
    }

    private String getPotionType(ItemStack item) {
        List<StatusEffectInstance> effects = ((PotionItem) item.getItem()).getPotionEffects(item);
        if (effects == null) {
            return null;
        }

        for (StatusEffectInstance effect : effects) {
            if (effect.getId() == StatusEffect.SPEED.id) {
                return "Speed";
            }

            if (effect.getId() == StatusEffect.INVISIBILITY.id) {
                return "Invis";
            }

            if (effect.getId() == StatusEffect.JUMP_BOOST.id) {
                return "Jump";
            }
        }

        return null;
    }

    private void handleAlert(PlayerEntity player, String itemType, double distance) {
        long currentTime = System.currentTimeMillis();
        long interval = Math.round(this.alertInterval.getInput() * 1000.0);
        String alertKey = player.getUuid() + ":" + itemType;
        Long lastAlert = this.lastAlertMap.get(alertKey);
        if (lastAlert == null || currentTime - lastAlert >= interval) {
            this.lastAlertMap.put(alertKey, currentTime);
            String alert = player.getDisplayName().getString() + " &7is holding " + itemType + " "
                    + this.formatDistance(distance);
            Utils.sendMessage(alert);
            this.ping();
        }
    }

    private String formatDistance(double distance) {
        char color = (char)
                (distance <= 10.0
                        ? 99
                        : (distance <= 25.0 ? 54 : (distance <= 50.0 ? 101 : (distance <= 100.0 ? 97 : 50))));
        return "§" + color + (int) distance + "m";
    }

    public float getClosestEnemyPosX() {
        this.syncHudPositions();
        return this.closestEnemyPosX;
    }

    public float getClosestEnemyPosY() {
        this.syncHudPositions();
        return this.closestEnemyPosY;
    }

    public float getClosestEnemyRelativePosX() {
        this.syncHudPositions();
        return this.closestEnemyRelativePosX;
    }

    public float getClosestEnemyRelativePosY() {
        this.syncHudPositions();
        return this.closestEnemyRelativePosY;
    }

    public void setClosestEnemyRelativePosition(float normalizedX, float normalizedY) {
        this.closestEnemyRelativePosX = normalizedX;
        this.closestEnemyRelativePosY = normalizedY;
        this.syncHudPositions();
    }

    public void setClosestEnemyAbsolutePosition(float absoluteX, float absoluteY) {
        this.setClosestEnemyAbsolutePosition(absoluteX, absoluteY, new Window(mc));
    }

    public float getDragonPosX() {
        this.syncHudPositions();
        return this.dragonPosX;
    }

    public float getDragonPosY() {
        this.syncHudPositions();
        return this.dragonPosY;
    }

    public float getDragonRelativePosX() {
        this.syncHudPositions();
        return this.dragonRelativePosX;
    }

    public float getDragonRelativePosY() {
        this.syncHudPositions();
        return this.dragonRelativePosY;
    }

    public void setDragonRelativePosition(float normalizedX, float normalizedY) {
        this.dragonRelativePosX = normalizedX;
        this.dragonRelativePosY = normalizedY;
        this.syncHudPositions();
    }

    public void setDragonAbsolutePosition(float absoluteX, float absoluteY) {
        this.setDragonAbsolutePosition(absoluteX, absoluteY, new Window(mc));
    }

    public float getMagicMilkPosX() {
        this.syncHudPositions();
        return this.magicMilkPosX;
    }

    public float getMagicMilkPosY() {
        this.syncHudPositions();
        return this.magicMilkPosY;
    }

    public float getMagicMilkRelativePosX() {
        this.syncHudPositions();
        return this.magicMilkRelativePosX;
    }

    public float getMagicMilkRelativePosY() {
        this.syncHudPositions();
        return this.magicMilkRelativePosY;
    }

    public void setMagicMilkRelativePosition(float normalizedX, float normalizedY) {
        this.magicMilkRelativePosX = normalizedX;
        this.magicMilkRelativePosY = normalizedY;
        this.syncHudPositions();
    }

    public void setMagicMilkAbsolutePosition(float absoluteX, float absoluteY) {
        this.setMagicMilkAbsolutePosition(absoluteX, absoluteY, new Window(mc));
    }

    public float getHeightPosX() {
        this.syncHudPositions();
        return this.heightPosX;
    }

    public float getHeightPosY() {
        this.syncHudPositions();
        return this.heightPosY;
    }

    public float getHeightRelativePosX() {
        this.syncHudPositions();
        return this.heightRelativePosX;
    }

    public float getHeightRelativePosY() {
        this.syncHudPositions();
        return this.heightRelativePosY;
    }

    public void setHeightRelativePosition(float normalizedX, float normalizedY) {
        this.heightRelativePosX = normalizedX;
        this.heightRelativePosY = normalizedY;
        this.syncHudPositions();
    }

    public void setHeightAbsolutePosition(float absoluteX, float absoluteY) {
        this.setHeightAbsolutePosition(absoluteX, absoluteY, new Window(mc));
    }

    public float getOwnGenRelativePosX() {
        this.syncHudPositions();
        return this.ownGenRelativePosX;
    }

    public float getOwnGenRelativePosY() {
        this.syncHudPositions();
        return this.ownGenRelativePosY;
    }

    public void setOwnGenRelativePosition(float normalizedX, float normalizedY) {
        this.ownGenRelativePosX = normalizedX;
        this.ownGenRelativePosY = normalizedY;
        this.syncHudPositions();
    }

    private void syncHudPositions() {
        this.syncHudPositions(new Window(mc));
    }

    private void syncHudPositions(Window resolution) {
        int scaledWidth = Math.max(1, resolution.getWidth());
        int scaledHeight = Math.max(1, resolution.getHeight());
        float fontHeight = this.getHudFont().getFontHeight();
        float defaultClosestEnemyY = scaledHeight / 4.0F - fontHeight / 2.0F;
        if (Float.isNaN(this.closestEnemyRelativePosX) || Float.isNaN(this.closestEnemyRelativePosY)) {
            if (Float.isNaN(this.closestEnemyPosX) || Float.isNaN(this.closestEnemyPosY)) {
                this.closestEnemyPosX = 0.0F;
                this.closestEnemyPosY = defaultClosestEnemyY;
            }

            this.closestEnemyRelativePosX = this.closestEnemyPosX / scaledWidth;
            this.closestEnemyRelativePosY = this.closestEnemyPosY / scaledHeight;
        }

        this.closestEnemyPosX = this.closestEnemyRelativePosX * scaledWidth;
        this.closestEnemyPosY = this.closestEnemyRelativePosY * scaledHeight;
        if (Float.isNaN(this.dragonRelativePosX) || Float.isNaN(this.dragonRelativePosY)) {
            if (Float.isNaN(this.dragonPosX) || Float.isNaN(this.dragonPosY)) {
                this.dragonPosX = this.closestEnemyPosX;
                this.dragonPosY = Math.max(5.0F, this.closestEnemyPosY - fontHeight - 9.0F);
            }

            this.dragonRelativePosX = this.dragonPosX / scaledWidth;
            this.dragonRelativePosY = this.dragonPosY / scaledHeight;
        }

        this.dragonPosX = this.dragonRelativePosX * scaledWidth;
        this.dragonPosY = this.dragonRelativePosY * scaledHeight;
        if (Float.isNaN(this.magicMilkRelativePosX) || Float.isNaN(this.magicMilkRelativePosY)) {
            if (Float.isNaN(this.magicMilkPosX) || Float.isNaN(this.magicMilkPosY)) {
                this.magicMilkPosX = 0.0F;
                this.magicMilkPosY = defaultClosestEnemyY + fontHeight + 9.0F;
            }

            this.magicMilkRelativePosX = this.magicMilkPosX / scaledWidth;
            this.magicMilkRelativePosY = this.magicMilkPosY / scaledHeight;
        }

        this.magicMilkPosX = this.magicMilkRelativePosX * scaledWidth;
        this.magicMilkPosY = this.magicMilkRelativePosY * scaledHeight;
        if (Float.isNaN(this.heightRelativePosX) || Float.isNaN(this.heightRelativePosY)) {
            if (Float.isNaN(this.heightPosX) || Float.isNaN(this.heightPosY)) {
                this.heightPosX = 0.0F;
                this.heightPosY = this.magicMilkPosY + fontHeight + 9.0F;
            }

            this.heightRelativePosX = this.heightPosX / scaledWidth;
            this.heightRelativePosY = this.heightPosY / scaledHeight;
        }

        this.heightPosX = this.heightRelativePosX * scaledWidth;
        this.heightPosY = this.heightRelativePosY * scaledHeight;
        if (Float.isNaN(this.ownGenRelativePosX) || Float.isNaN(this.ownGenRelativePosY)) {
            this.ownGenRelativePosX = 0.0F;
            this.ownGenRelativePosY = (this.heightPosY + fontHeight + 9.0F) / scaledHeight;
        }

        this.ownGenPosX = this.ownGenRelativePosX * scaledWidth;
        this.ownGenPosY = this.ownGenRelativePosY * scaledHeight;
    }

    private void setClosestEnemyAbsolutePosition(float absoluteX, float absoluteY, Window resolution) {
        this.closestEnemyPosX = absoluteX;
        this.closestEnemyPosY = absoluteY;
        this.closestEnemyRelativePosX = absoluteX / Math.max(1, resolution.getWidth());
        this.closestEnemyRelativePosY = absoluteY / Math.max(1, resolution.getHeight());
    }

    private void setDragonAbsolutePosition(float absoluteX, float absoluteY, Window resolution) {
        this.dragonPosX = absoluteX;
        this.dragonPosY = absoluteY;
        this.dragonRelativePosX = absoluteX / Math.max(1, resolution.getWidth());
        this.dragonRelativePosY = absoluteY / Math.max(1, resolution.getHeight());
    }

    private void setMagicMilkAbsolutePosition(float absoluteX, float absoluteY, Window resolution) {
        this.magicMilkPosX = absoluteX;
        this.magicMilkPosY = absoluteY;
        this.magicMilkRelativePosX = absoluteX / Math.max(1, resolution.getWidth());
        this.magicMilkRelativePosY = absoluteY / Math.max(1, resolution.getHeight());
    }

    private void setHeightAbsolutePosition(float absoluteX, float absoluteY, Window resolution) {
        this.heightPosX = absoluteX;
        this.heightPosY = absoluteY;
        this.heightRelativePosX = absoluteX / Math.max(1, resolution.getWidth());
        this.heightRelativePosY = absoluteY / Math.max(1, resolution.getHeight());
    }

    private void setOwnGenAbsolutePosition(float absoluteX, float absoluteY, Window resolution) {
        this.ownGenPosX = absoluteX;
        this.ownGenPosY = absoluteY;
        this.ownGenRelativePosX = absoluteX / Math.max(1, resolution.getWidth());
        this.ownGenRelativePosY = absoluteY / Math.max(1, resolution.getHeight());
    }

    private void resetHudPositions(Window resolution) {
        float fontHeight = this.getHudFont().getFontHeight();
        float closestEnemyY = resolution.getHeight() / 4.0F - fontHeight / 2.0F;
        float magicMilkY = closestEnemyY + fontHeight + 9.0F;
        this.setClosestEnemyAbsolutePosition(0.0F, closestEnemyY, resolution);
        this.setDragonAbsolutePosition(0.0F, Math.max(5.0F, closestEnemyY - fontHeight - 9.0F), resolution);
        this.setMagicMilkAbsolutePosition(0.0F, magicMilkY, resolution);
        this.setHeightAbsolutePosition(0.0F, magicMilkY + fontHeight + 9.0F, resolution);
        this.setOwnGenAbsolutePosition(0.0F, magicMilkY + (fontHeight + 9.0F) * 2.0F, resolution);
        this.stealWarningPosition.reset();
    }

    private void ping() {
        if (this.shouldPing.isToggled()) {
            mc.player.playSound("note.pling", 1.0F, 1.0F);
        }
    }

    private BedWars.HudBoxBounds drawEnemyHudBox(List<BedWars.EnemyHudEntry> entries, float x, float textY) {
        return this.drawEnemyHudBox(this.closestEnemyLayout, entries, x, textY, 0x7D000000, Collections.emptyList(), 0);
    }

    private BedWars.HudBoxBounds drawEnemyHudBox(
            EnemyHudLayout layout,
            List<EnemyHudEntry> entries,
            float x,
            float textY,
            int background,
            List<BedTracker.Threat> warnings,
            long now) {
        if (entries.isEmpty()) {
            return null;
        }

        FeralFontRenderer font = this.getHudFont();
        float gap = font.getStringWidth("  ");
        float rowHeight = Math.max(12, font.getFontHeight() + 3);
        float maxNameWidth = 0.0F;
        float maxDistanceWidth = 0.0F;
        boolean hasItem = false;

        for (BedWars.EnemyHudEntry entry : entries) {
            maxNameWidth = Math.max(maxNameWidth, font.getStringWidth(entry.name));
            maxDistanceWidth = Math.max(maxDistanceWidth, font.getStringWidth(entry.distance));
            hasItem |= entry.heldItem != null;
        }

        float width = maxNameWidth
                + maxDistanceWidth
                + (maxDistanceWidth > 0 ? gap : 0)
                + (hasItem ? gap + 10.0F : 0.0F)
                + 13 * warnings.size();
        layout.update(width, maxNameWidth, maxDistanceWidth);
        float nameWidth = layout.nameWidth;
        float distanceWidth = layout.distanceWidth;
        Window resolution = new Window(mc);
        float left = x - 5.0F;
        float right = x + layout.width + 4.0F;
        float top = textY - 5.0F;
        float bottom = textY + (entries.size() - 1) * rowHeight + font.getFontHeight() + 3.5F;
        if (left <= 0.0F) {
            left = -3.0F;
        }

        if (right > resolution.getWidth()) {
            right = resolution.getWidth() + 3.0F;
        }

        right -= 0.5F;
        GL11.glPushAttrib(549121);

        try {
            this.enableClosestEnemyAlphaBlending();
            RenderUtils.drawRoundedRectangle(left, top, right, bottom, 8.0F, background);
            this.scissorEnemyHud(x, top, x + nameWidth + 1.0F, bottom, resolution);

            for (int i = 0; i < entries.size(); i++) {
                font.drawString(entries.get(i).name, x, textY + i * rowHeight, -1, true);
            }

            this.scissorEnemyHud(left, top, right, bottom, resolution);
            float distanceX = x + nameWidth + gap;

            for (int i = 0; i < entries.size(); i++) {
                BedWars.EnemyHudEntry entry = entries.get(i);
                font.drawString(
                        entry.distance,
                        distanceX + distanceWidth - font.getStringWidth(entry.distance),
                        textY + i * rowHeight,
                        -1,
                        true);
            }
            if (!warnings.isEmpty() && now / 400 % 2 == 0) {
                float badgeX = x + nameWidth + (distanceWidth > 0 ? gap + distanceWidth : 0) + 3;
                float badgeY = textY + (font.getFontHeight() - 9) / 2.0F;
                for (BedTracker.Threat threat : warnings) {
                    if (badgeX >= right) break;
                    drawThreatBadge(badgeX, badgeY, resolution.getScale(), threat.color);
                    badgeX += 13;
                }
            }

            if (hasItem) {
                float itemX = (distanceX + distanceWidth + gap) * 1.6F;
                GlStateManager.pushMatrix();

                try {
                    GlStateManager.scalef(0.625F, 0.625F, 0.625F);

                    for (int i = 0; i < entries.size(); i++) {
                        BedWars.EnemyHudEntry entry = entries.get(i);
                        if (entry.heldItem != null) {
                            this.renderHeldItem(entry.heldItem, itemX, (textY + i * rowHeight - 0.5F) * 1.6F);
                        }
                    }
                } finally {
                    GlStateManager.popMatrix();
                }
            }
        } finally {
            GL11.glPopAttrib();
            GlStateManager.color4f(1.0F, 1.0F, 1.0F, 1.0F);
            GlStateManager.enableBlend();
            GlStateManager.disableBlend();
        }

        return new BedWars.HudBoxBounds(left, top, right, bottom);
    }

    private static void drawThreatBadge(float x, float y, int scale, int color) {
        // Snap the badge and mirror the insets so the mark stays centered across HUD fonts and scales.
        x = Math.round(x * scale) / (float) scale;
        y = Math.round(y * scale) / (float) scale;
        float inset = Math.round(3.6F * scale) / (float) scale;
        float padding = Math.round(1.5F * scale) / (float) scale;
        float left = x + inset, right = x + 9 - inset;
        float bottom = y + 9 - padding;
        float dotTop = bottom - (right - left);
        RenderUtils.drawRoundedRectangle(x, y, x + 9, y + 9, 2, color);
        RenderUtils.drawRoundedRectangle(left, y + padding, right, dotTop - 1, 1, 0xFF161616);
        RenderUtils.drawRoundedRectangle(left, dotTop, right, bottom, 1, 0xFF161616);
    }

    private void scissorEnemyHud(float left, float top, float right, float bottom, Window resolution) {
        int scale = resolution.getScale();
        int x1 = Math.max(0, (int) Math.floor(left * scale));
        int x2 = Math.min(mc.width, (int) Math.ceil(right * scale));
        int y1 = Math.max(0, (int) Math.floor(mc.height - bottom * scale));
        int y2 = Math.min(mc.height, (int) Math.ceil(mc.height - top * scale));
        GL11.glEnable(GL11.GL_SCISSOR_TEST);
        GL11.glScissor(x1, y1, Math.max(0, x2 - x1), Math.max(0, y2 - y1));
    }

    private void enableClosestEnemyAlphaBlending() {
        GlStateManager.enableBlend();
        GlStateManager.blendFuncSeparate(770, 771, 1, 0);
    }

    private static final class DragonConeVisual {
        private Vec3d position;
        private long lastRenderNanos;

        private DragonConeVisual() {}

        private Vec3d update(DragonDivePrediction.Result prediction) {
            if (prediction.impact == null) {
                this.position = null;
                this.lastRenderNanos = 0L;
                return null;
            }

            long now = System.nanoTime();
            Vec3d target = prediction.impact;
            if (this.position != null && !(this.position.squaredDistanceTo(target) > 16.0)) {
                double elapsed = Math.min(0.1, Math.max(0.0, (now - this.lastRenderNanos) / 1.0E9));
                double progress = 1.0 - Math.exp(-elapsed / 0.045);
                this.position = new Vec3d(
                        this.position.x + (target.x - this.position.x) * progress,
                        this.position.y + (target.y - this.position.y) * progress,
                        this.position.z + (target.z - this.position.z) * progress);
            } else {
                this.position = target;
            }

            this.lastRenderNanos = now;
            Box surface = prediction.impactSurface;
            double x = Math.max(surface.minX, Math.min(surface.maxX, this.position.x));
            double y = Math.max(surface.minY, Math.min(surface.maxY, this.position.y));
            double z = Math.max(surface.minZ, Math.min(surface.maxZ, this.position.z));
            switch (prediction.impactFace) {
                case WEST:
                    x = surface.minX - 0.04;
                    break;
                case EAST:
                    x = surface.maxX + 0.04;
                    break;
                case DOWN:
                    y = surface.minY - 0.04;
                    break;
                case UP:
                    y = surface.maxY + 0.04;
                    break;
                case NORTH:
                    z = surface.minZ - 0.04;
                    break;
                case SOUTH:
                    z = surface.maxZ + 0.04;
            }

            this.position = new Vec3d(x, y, z);
            return this.position;
        }
    }

    private class EditPositionsScreen extends Screen {
        private static final int DRAG_NONE = 0;
        private static final int DRAG_CLOSEST_ENEMY = 1;
        private static final int DRAG_MAGIC_MILK = 2;
        private static final int DRAG_DRAGON = 3;
        private static final int DRAG_HEIGHT = 4;
        private static final int DRAG_OWN_GEN = 5;
        private static final int DRAG_STEAL_WARNING = 6;
        private static final long ARROW_HOLD_DELAY_MS = 300L;
        private static final long ARROW_INITIAL_REPEAT_MS = 120L;
        private static final long ARROW_MIN_REPEAT_MS = 40L;
        private static final double ARROW_ACCELERATION_HALF_LIFE_MS = 1500.0;
        private ButtonWidget resetPositions;
        private BedWars.HudBoxBounds closestEnemyBounds;
        private BedWars.HudBoxBounds magicMilkBounds;
        private BedWars.HudBoxBounds dragonBounds;
        private BedWars.HudBoxBounds heightBounds;
        private BedWars.HudBoxBounds ownGenBounds;
        private BedWars.HudBoxBounds stealWarningBounds;
        private int dragging = 0;
        private float closestEnemyX;
        private float closestEnemyY;
        private float magicMilkX;
        private float magicMilkY;
        private float dragonX;
        private float dragonY;
        private float heightX;
        private float heightY;
        private float ownGenX;
        private float ownGenY;
        private float dragStartX;
        private float dragStartY;
        private int lastMouseX;
        private int lastMouseY;
        private int heldArrowBox = 0;
        private int heldArrowKey;
        private long arrowHoldStartedAt;
        private long lastArrowNudgeAt;

        private EditPositionsScreen() {}

        public void init() {
            super.init();
            this.buttons.add(
                    this.resetPositions =
                            new ButtonWidget(1, this.width - 95, this.height - 25, 90, 20, "Reset positions"));
            BedWars.this.syncHudPositions(new Window(this.minecraft));
            this.syncEditorPositions();
        }

        public void render(int mouseX, int mouseY, float partialTicks) {
            Window resolution = new Window(this.minecraft);
            if (this.dragging == 0) {
                BedWars.this.syncHudPositions(resolution);
                this.syncEditorPositions();
            }

            this.updateHeldArrowMovement();
            fill(0, 0, this.width, this.height, -1308622848);
            BedWars.this.setClosestEnemyAbsolutePosition(this.closestEnemyX, this.closestEnemyY, resolution);
            BedWars.this.setMagicMilkAbsolutePosition(this.magicMilkX, this.magicMilkY, resolution);
            BedWars.this.setDragonAbsolutePosition(this.dragonX, this.dragonY, resolution);
            BedWars.this.setHeightAbsolutePosition(this.heightX, this.heightY, resolution);
            BedWars.this.setOwnGenAbsolutePosition(this.ownGenX, this.ownGenY, resolution);
            List<BedWars.EnemyHudEntry> previewEntries = new ArrayList<>();
            int previewPlayers = Math.max(1, (int) BedWars.this.closestEnemy.getInput());

            for (int i = 0; i < previewPlayers; i++) {
                String name = this.minecraft.player.getDisplayName().getString();
                String distance = BedWars.this.formatDistance(16 + i * 3);
                previewEntries.add(
                        new BedWars.EnemyHudEntry(name, distance, this.minecraft.player.getDisplayItemInHand()));
            }

            BedTracker tracker = BedWars.this.bedTracker;
            this.closestEnemyBounds = tracker.enabled.isToggled() && tracker.showHud.isToggled()
                    ? BedWars.this.drawEnemyHudBox(
                            BedWars.this.closestEnemyLayout,
                            Collections.singletonList(new EnemyHudEntry("§aBed: §cPlayer", "12 blocks", null)),
                            this.closestEnemyX,
                            this.closestEnemyY,
                            tracker.backgroundColor(),
                            Collections.emptyList(),
                            0)
                    : BedWars.this.drawEnemyHudBox(previewEntries, this.closestEnemyX, this.closestEnemyY);
            this.magicMilkBounds = BedWars.this.drawHudBox("§7Magic Milk: §a30.0s", this.magicMilkX, this.magicMilkY);
            this.dragonBounds = BedWars.this.drawDragonHudBox(50.0, this.dragonX, this.dragonY);
            this.heightBounds = BedWars.this.drawHudBox(BedWars.this.heightText(87, 111), this.heightX, this.heightY);
            this.ownGenBounds = BedWars.this.drawOwnGenHud(
                    Arrays.asList("§7L: §b2 Diamonds §c-5 §a+2", "§7R: §b4 Diamonds"), this.ownGenX, this.ownGenY);
            this.stealWarningBounds =
                    BedWars.this.drawStealWarnings(Collections.singletonList(BedWars.this.stealText("§cTEAM RED", 4)));
            String message = "Drag a box to reposition it.";
            int messageX = resolution.getWidth() / 2 - this.textRenderer.getWidth(message) / 2;
            int messageY = resolution.getHeight() / 2 - 10;
            GlStateManager.enableAlphaTest();
            GlStateManager.alphaFunc(516, 0.1F);
            BedWars.this.enableClosestEnemyAlphaBlending();

            try {
                RenderUtils.drawColoredString(message, '-', messageX, messageY, 2L, 0L, true, this.textRenderer);
            } finally {
                GlStateManager.color4f(1.0F, 1.0F, 1.0F, 1.0F);
                GlStateManager.disableBlend();
            }

            ClientPlatform.handleInput(this);
            super.render(mouseX, mouseY, partialTicks);
        }

        protected void keyPressed(char typedChar, int keyCode) {
            if (keyCode != 203 && keyCode != 205 && keyCode != 200 && keyCode != 208) {
                super.keyPressed(typedChar, keyCode);
            } else {
                if (!Keyboard.isRepeatEvent() && this.dragging == 0) {
                    int mouseX = Mouse.getX() * this.width / this.minecraft.width;
                    int mouseY = this.height - Mouse.getY() * this.height / this.minecraft.height - 1;
                    int hoveredBox = this.hoveredBox(mouseX, mouseY);
                    this.clearHeldArrowMovement();
                    if (hoveredBox != 0) {
                        this.heldArrowBox = hoveredBox;
                        this.heldArrowKey = keyCode;
                        this.arrowHoldStartedAt = this.lastArrowNudgeAt = System.currentTimeMillis();
                        this.moveBoxWithArrow(hoveredBox, keyCode);
                    }
                }
            }
        }

        private int hoveredBox(int mouseX, int mouseY) {
            if (this.closestEnemyBounds != null && this.closestEnemyBounds.contains(mouseX, mouseY)) {
                return 1;
            } else if (this.magicMilkBounds != null && this.magicMilkBounds.contains(mouseX, mouseY)) {
                return 2;
            } else if (this.dragonBounds != null && this.dragonBounds.contains(mouseX, mouseY)) {
                return 3;
            } else if (this.heightBounds != null && this.heightBounds.contains(mouseX, mouseY)) {
                return 4;
            } else if (this.ownGenBounds != null && this.ownGenBounds.contains(mouseX, mouseY)) {
                return 5;
            } else {
                return this.stealWarningBounds != null && this.stealWarningBounds.contains(mouseX, mouseY) ? 6 : 0;
            }
        }

        private void updateHeldArrowMovement() {
            if (this.heldArrowBox != 0) {
                if (this.dragging == 0 && Keyboard.isKeyDown(this.heldArrowKey)) {
                    long now = System.currentTimeMillis();
                    long acceleratingDuration = now - this.arrowHoldStartedAt - 300L;
                    if (acceleratingDuration >= 0L) {
                        long repeatDelay =
                                Math.max(40L, Math.round(120.0 * Math.pow(0.5, acceleratingDuration / 1500.0)));
                        if (now - this.lastArrowNudgeAt >= repeatDelay) {
                            this.moveBoxWithArrow(this.heldArrowBox, this.heldArrowKey);
                            this.lastArrowNudgeAt = now;
                        }
                    }
                } else {
                    this.clearHeldArrowMovement();
                }
            }
        }

        private void moveBoxWithArrow(int box, int keyCode) {
            int offsetX = keyCode == 203 ? -1 : (keyCode == 205 ? 1 : 0);
            int offsetY = keyCode == 200 ? -1 : (keyCode == 208 ? 1 : 0);
            Window resolution = new Window(this.minecraft);
            if (box == 1) {
                this.closestEnemyX += offsetX;
                this.closestEnemyY += offsetY;
                BedWars.this.setClosestEnemyAbsolutePosition(this.closestEnemyX, this.closestEnemyY, resolution);
            } else if (box == 2) {
                this.magicMilkX += offsetX;
                this.magicMilkY += offsetY;
                BedWars.this.setMagicMilkAbsolutePosition(this.magicMilkX, this.magicMilkY, resolution);
            } else if (box == 3) {
                this.dragonX += offsetX;
                this.dragonY += offsetY;
                BedWars.this.setDragonAbsolutePosition(this.dragonX, this.dragonY, resolution);
            } else if (box == 4) {
                this.heightX += offsetX;
                this.heightY += offsetY;
                BedWars.this.setHeightAbsolutePosition(this.heightX, this.heightY, resolution);
            } else if (box == 5) {
                this.ownGenX += offsetX;
                this.ownGenY += offsetY;
                BedWars.this.setOwnGenAbsolutePosition(this.ownGenX, this.ownGenY, resolution);
            } else if (box == 6) {
                HudPosition position = BedWars.this.stealWarningPosition;
                position.setAbsolute(position.getX() + offsetX, position.getY() + offsetY, resolution);
            }
        }

        private void clearHeldArrowMovement() {
            this.heldArrowBox = 0;
            this.heldArrowKey = 0;
            this.arrowHoldStartedAt = 0L;
            this.lastArrowNudgeAt = 0L;
        }

        protected void mouseDragged(int mouseX, int mouseY, int button, long timeSinceLastClick) {
            super.mouseDragged(mouseX, mouseY, button, timeSinceLastClick);
            if (button == 0) {
                if (this.dragging == 1) {
                    this.closestEnemyX = this.dragStartX + mouseX - this.lastMouseX;
                    this.closestEnemyY = this.dragStartY + mouseY - this.lastMouseY;
                } else if (this.dragging == 2) {
                    this.magicMilkX = this.dragStartX + mouseX - this.lastMouseX;
                    this.magicMilkY = this.dragStartY + mouseY - this.lastMouseY;
                } else if (this.dragging == 3) {
                    this.dragonX = this.dragStartX + mouseX - this.lastMouseX;
                    this.dragonY = this.dragStartY + mouseY - this.lastMouseY;
                } else if (this.dragging == 4) {
                    this.heightX = this.dragStartX + mouseX - this.lastMouseX;
                    this.heightY = this.dragStartY + mouseY - this.lastMouseY;
                } else if (this.dragging == 5) {
                    this.ownGenX = this.dragStartX + mouseX - this.lastMouseX;
                    this.ownGenY = this.dragStartY + mouseY - this.lastMouseY;
                } else if (this.dragging == 6) {
                    BedWars.this.stealWarningPosition.setAbsolute(
                            this.dragStartX + mouseX - this.lastMouseX, this.dragStartY + mouseY - this.lastMouseY);
                } else if (this.closestEnemyBounds != null && this.closestEnemyBounds.contains(mouseX, mouseY)) {
                    this.beginDragging(1, this.closestEnemyX, this.closestEnemyY, mouseX, mouseY);
                } else if (this.magicMilkBounds != null && this.magicMilkBounds.contains(mouseX, mouseY)) {
                    this.beginDragging(2, this.magicMilkX, this.magicMilkY, mouseX, mouseY);
                } else if (this.dragonBounds != null && this.dragonBounds.contains(mouseX, mouseY)) {
                    this.beginDragging(3, this.dragonX, this.dragonY, mouseX, mouseY);
                } else if (this.heightBounds != null && this.heightBounds.contains(mouseX, mouseY)) {
                    this.beginDragging(4, this.heightX, this.heightY, mouseX, mouseY);
                } else if (this.ownGenBounds != null && this.ownGenBounds.contains(mouseX, mouseY)) {
                    this.beginDragging(5, this.ownGenX, this.ownGenY, mouseX, mouseY);
                } else if (this.stealWarningBounds != null && this.stealWarningBounds.contains(mouseX, mouseY)) {
                    HudPosition position = BedWars.this.stealWarningPosition;
                    this.beginDragging(6, position.getX(), position.getY(), mouseX, mouseY);
                }
            }
        }

        private void beginDragging(int element, float elementX, float elementY, int mouseX, int mouseY) {
            this.clearHeldArrowMovement();
            this.dragging = element;
            this.dragStartX = elementX;
            this.dragStartY = elementY;
            this.lastMouseX = mouseX;
            this.lastMouseY = mouseY;
        }

        protected void mouseReleased(int mouseX, int mouseY, int state) {
            super.mouseReleased(mouseX, mouseY, state);
            if (state == 0) {
                this.dragging = 0;
            }
        }

        public void buttonClicked(ButtonWidget button) {
            if (button == this.resetPositions) {
                this.clearHeldArrowMovement();
                this.dragging = 0;
                BedWars.this.resetHudPositions(new Window(this.minecraft));
                this.syncEditorPositions();
            }
        }

        private void syncEditorPositions() {
            this.closestEnemyX = BedWars.this.closestEnemyPosX;
            this.closestEnemyY = BedWars.this.closestEnemyPosY;
            this.magicMilkX = BedWars.this.magicMilkPosX;
            this.magicMilkY = BedWars.this.magicMilkPosY;
            this.dragonX = BedWars.this.dragonPosX;
            this.dragonY = BedWars.this.dragonPosY;
            this.heightX = BedWars.this.heightPosX;
            this.heightY = BedWars.this.heightPosY;
            this.ownGenX = BedWars.this.ownGenPosX;
            this.ownGenY = BedWars.this.ownGenPosY;
        }

        public void removed() {
            this.clearHeldArrowMovement();
            super.removed();
        }

        public boolean shouldPauseGame() {
            return false;
        }
    }

    private static final class StealWarning {
        private int amount;
        private long expiresAt;
    }

    private static final class EnemyHudEntry {
        private final String name;
        private final String distance;
        private final ItemStack heldItem;

        private EnemyHudEntry(String name) {
            this(name, "", null);
        }

        private EnemyHudEntry(String name, String distance, ItemStack heldItem) {
            this.name = name;
            this.distance = distance;
            this.heldItem = heldItem;
        }
    }

    public static final class BedTracker {
        private static final Pattern BED_ROW =
                Pattern.compile("([A-Za-z]+):\\s*(\\S+)\\s+YOU\\b", Pattern.CASE_INSENSITIVE);
        private static final Pattern MATCH_KEY = Pattern.compile(
                "\\b(\\d{1,2}/\\d{1,2}/\\d{2,4})\\s+[a-z0-9_-]*[a-z][a-z0-9_-]*\\b", Pattern.CASE_INSENSITIVE);
        private static final String[] SOUNDS = {null, "mob.cat.meow", "random.anvil_land", "random.orb"};
        private static final String[] TEAM_COLORS = {
            "Black", "Blue", "Green", "Aqua", "Red", "Pink", "Yellow", "Gray",
            "Gray", "Blue", "Green", "Aqua", "Red", "Pink", "Yellow", "White"
        };
        private static final int NO_CHAT = 2;

        private final ButtonSetting enabled, alerts, prefix, ranked, showHud, onlyAlertedDistance, afterBedGone;
        private final SliderSetting range, sound, frequency, callouts, opacity;
        private final Map<UUID, PlayerEntity> players = new LinkedHashMap<>();
        private final Map<PlayerInfo, Side> sides = new HashMap<>();
        private final Set<String> playerTeams = new HashSet<>();
        private boolean teamsDirty = true, wasSpectating;
        private String serverName, sidebarTeam = "", sidebarKey;
        private List<String> sidebar;
        private int sidebarStatus;
        private boolean bedWars;
        private Boolean ownBed;
        private PlayerInfo ownInfo;
        private Team ownTeam;
        private final Map<UUID, Alert> alertsByPlayer = new HashMap<>();
        private final Map<String, TeamEntries> teamEntries = new HashMap<>();
        private final List<Threat> threats = new ArrayList<>();
        private final List<Threat> incoming = new ArrayList<>();
        private final List<Threat> threatView = Collections.unmodifiableList(this.threats);
        private final List<Threat> incomingView = Collections.unmodifiableList(this.incoming);
        private Match match = new Match();
        private Match lastMatch;
        private World world;
        private long searchAt, startedAt;
        private int searchMisses, defenders, chatMode = NO_CHAT;
        private boolean active, rankedLastTick, bedLoaded;
        private Threat closest;

        private BedTracker(BedWars module) {
            GroupSetting group = new GroupSetting("BedTracker");
            module.registerSetting(group);
            module.registerSetting(this.enabled = new ButtonSetting(group, "Enabled", false));
            module.registerSetting(this.alerts = new ButtonSetting(group, "Alerts", true));
            module.registerSetting(this.range = new SliderSetting(group, "Alerts range", " blocks", 48, 8, 128, 1));
            module.registerSetting(
                    this.sound = new SliderSetting(
                            group, "Alerts sound", 0, new String[] {"None", "Meow", "Anvil", "Ping"}));
            module.registerSetting(this.frequency = new SliderSetting(group, "Alerts frequency", "s", 5, 1, 30, 1));
            module.registerSetting(this.prefix = new ButtonSetting(group, "Prefix", true));
            module.registerSetting(this.ranked = new ButtonSetting(group, "Ranked BedWars", false));
            module.registerSetting(
                    this.callouts = new SliderSetting(
                            group, "Alert teammates", 0, new String[] {"Team chat", "Party chat", "None", "Me alone"}));
            module.registerSetting(this.showHud = new ButtonSetting(group, "Toggle HUD", true));
            module.registerSetting(
                    this.onlyAlertedDistance = new ButtonSetting(group, "Distance only when alerted", false));
            module.registerSetting(this.opacity = new SliderSetting(group, "Background opacity", "%", 47, 0, 100, 1));
            module.registerSetting(this.afterBedGone = new ButtonSetting(group, "Closest enemy after bed gone", true));
        }

        private void updateSettings(BedWars module) {
            boolean localAlerts = this.alerts.isToggled();
            this.sound.setVisible(localAlerts, module);
            this.frequency.setVisible(localAlerts, module);
            this.prefix.setVisible(localAlerts, module);
            this.onlyAlertedDistance.setVisible(this.showHud.isToggled(), module);
            this.afterBedGone.setVisible(this.showHud.isToggled(), module);
            this.opacity.setVisible(this.showHud.isToggled(), module);
        }

        private void reset() {
            this.resetRound();
            this.sidebar = null;
            this.world = null;
            this.lastMatch = null;
        }

        private void resetRound() {
            this.bedLoaded = false;
            this.match = new Match();
            this.teamsDirty = true;
            this.sides.clear();
            this.playerTeams.clear();
            this.ownInfo = null;
            this.ownTeam = null;
            this.searchAt = this.startedAt = 0;
            this.searchMisses = 0;
            this.active = false;
            this.alertsByPlayer.clear();
            this.teamEntries.clear();
            this.clearPlayers();
        }

        private void clearPlayers() {
            this.players.clear();
            this.threats.clear();
            this.incoming.clear();
            this.closest = null;
            this.defenders = 0;
        }

        private void startRound() {
            this.reset();
            this.world = mc.world;
            this.rankedLastTick = this.ranked.isToggled();
            this.startedAt = System.currentTimeMillis();
            this.searchAt = this.startedAt + 3000L;
        }

        private static boolean isRoundStart(String message, boolean ranked) {
            String text = message.trim().toLowerCase(Locale.ROOT);
            return text.startsWith("protect your bed and destroy the enemy bed")
                    || text.startsWith("destroy the enemy bed and then eliminate them")
                    || ranked && text.equals("game started!") && Utils.sidebarTitleContainsBedWars();
        }

        private static boolean spectating() {
            return !mc.player.isAlive()
                    || mc.player.isSpectator()
                    || mc.player.abilities.canFly
                    || mc.getCamera() != mc.player;
        }

        private int readSidebar() {
            List<String> lines = Utils.getSidebarLines();
            if (lines.equals(this.sidebar)) return this.sidebarStatus;
            this.sidebar = lines;
            this.sidebarStatus = Utils.getBedwarsStatus(lines);
            this.bedWars = !lines.isEmpty()
                    && Utils.stripString(lines.get(0)).replace(" ", "").equalsIgnoreCase("BEDWARS");
            Matcher row = this.bedWars ? sidebarMatch(lines, BED_ROW) : null;
            String team = row == null ? "" : row.group(1);
            if (!team.equals(this.sidebarTeam)) this.teamsDirty = true;
            this.sidebarTeam = team;
            this.ownBed = row == null ? null : bedStatus(row.group(2).replace("\uFE0F", ""));
            Matcher found = this.bedWars ? sidebarMatch(lines, MATCH_KEY) : null;
            this.sidebarKey = found == null ? null : found.group().toLowerCase(Locale.ROOT);
            return this.sidebarStatus;
        }

        private void update(BedWars module, int status) {
            boolean rankedMode = this.ranked.isToggled();
            if (this.world != mc.world || this.rankedLastTick != rankedMode) {
                this.resetRound();
                if (this.rankedLastTick != rankedMode) this.lastMatch = null;
                this.world = mc.world;
                this.rankedLastTick = rankedMode;
            }
            long now = System.currentTimeMillis();
            boolean starting = this.startedAt != 0 && now - this.startedAt < 5000;
            if ((status == 0 || status == 1) && !starting) {
                if (this.active || this.match.key != null) this.resetRound();
                return;
            }
            this.active = status == 2
                    || starting
                    || this.bedWars && (this.ownBed != null || this.match.bed != null || this.match.destroyed());
            if (!this.active) {
                this.clearPlayers();
                return;
            }

            // The start banner can arrive while the scoreboard still lists the lobby teams.
            if (!rankedMode && starting && status != 2 && this.sidebarTeam.isEmpty()) {
                this.clearPlayers();
                return;
            }
            String key = this.sidebarKey;
            if (!rankedMode && key != null && !key.equals(this.match.key)) {
                if (this.match.key != null) {
                    this.resetRound();
                    // The scoreboard can switch rounds before the start banner.
                    module.resetSpawnTracking();
                }
                if (this.lastMatch != null && key.equals(this.lastMatch.key)) this.match = this.lastMatch;
                this.teamsDirty = true;
                this.match.key = key;
                this.lastMatch = this.match;
                this.active = true;
            }
            if (!this.match.destroyed() && (module.ownBedDestroyed || Boolean.FALSE.equals(this.ownBed))) {
                this.match.destroyedUntil = now + 3000L;
                this.alertsByPlayer.clear();
                this.teamEntries.clear();
            }
            this.bedLoaded = !this.match.destroyed() && this.updateBed(module, rankedMode, now);
            this.updatePlayers(this.bedLoaded ? this.match.bed : null, now, rankedMode);
        }

        private boolean updateBed(BedWars module, boolean rankedMode, long now) {
            Vec3d known = module.ownBedCenter;
            boolean present = bedPresent(this.match.bed);
            if (known != null && known != this.match.bed && !present) {
                boolean knownPresent = bedPresent(known);
                if (knownPresent || this.match.bed == null) {
                    this.match.bed = known;
                    present = knownPresent;
                }
            }
            if (present || spectating() || this.match.bed != null && !rankedMode) return present;
            if (this.searchAt == 0) this.searchAt = now + 3000L;
            if (now < this.searchAt || !rankedMode && this.searchMisses >= 2) return false;
            BlockPos origin = module.spawnAnchor == null ? mc.player.getCommandSourceBlockPos() : module.spawnAnchor;
            Vec3d found = findOwnBedCenter(origin);
            if (found != null) this.match.bed = found;
            else this.searchMisses++;
            this.searchAt = now + 15000L;
            return found != null;
        }

        private static boolean bedPresent(Vec3d bed) {
            if (bed == null) return false;
            BlockPos pos = new BlockPos(bed.x, bed.y, bed.z);
            return mc.world.isChunkLoaded(pos, false) && BlockUtils.getBlock(pos) instanceof BedBlock;
        }

        private static boolean bedInRenderDistance(Vec3d bed) {
            Entity camera = mc.getCamera() == null ? mc.player : mc.getCamera();
            BlockPos origin = camera.getCommandSourceBlockPos();
            int range = mc.options.viewDistance;
            return Math.abs(((int) Math.floor(bed.x) >> 4) - (origin.getX() >> 4)) <= range
                    && Math.abs(((int) Math.floor(bed.z) >> 4) - (origin.getZ() >> 4)) <= range;
        }

        private boolean bedRendered() {
            Vec3d bed = this.match.bed;
            return this.bedLoaded && bed != null && bedInRenderDistance(bed) && bedPresent(bed);
        }

        private static Matcher sidebarMatch(List<String> sidebar, Pattern pattern) {
            for (String line : sidebar) {
                Matcher row = pattern.matcher(StringUtils.stripFormatting(line));
                if (row.find()) return row;
            }
            return null;
        }

        private static Boolean bedStatus(String marker) {
            if (marker.isEmpty()) return null;
            if ("✓✔√".contains(marker)) return true;
            if ("✗✘✖×xX".contains(marker) || marker.chars().allMatch(Character::isDigit)) return false;
            return null;
        }

        private void updatePlayers(Vec3d bed, long now, boolean rankedMode) {
            this.clearPlayers();
            if (mc.getNetworkHandler() == null) return;
            int mode = (int) this.callouts.getInput();
            if (mode != this.chatMode) {
                this.chatMode = mode;
                this.teamEntries.clear();
                for (Alert alert : this.alertsByPlayer.values()) alert.calloutsStarted = false;
            }
            String self = Utils.getServerName();
            PlayerInfo ownInfo = Utils.info(mc.player);
            boolean spectator = spectating();
            if (this.teamsDirty
                    || spectator != this.wasSpectating
                    || ownInfo != this.ownInfo
                    || !self.equals(this.serverName)) {
                this.refreshTeams(self, ownInfo, spectator);
            }
            if (!rankedMode && this.match.teamColor.isEmpty() && this.sidebarTeam.isEmpty()) return;
            boolean hasTeammates = !this.match.teammates.isEmpty();
            // Keep teammates and friends until after deduplication: they count as defenders.
            CombatTargeting.collectLivingPlayers(
                    this.players,
                    player -> player != mc.player
                            && !player.removed
                            && !AntiBot.isBot(player)
                            && !player.getName().equalsIgnoreCase(self)
                            && !player.getUuid().equals(mc.player.getUuid()));
            double radius = this.alertRange();
            if (!spectator && bed != null && distanceToReference(mc.player, bed, mc.player) <= 30) this.defenders++;
            for (PlayerEntity player : this.players.values()) {
                PlayerInfo info = Utils.info(player);
                if (info == null) info = mc.getNetworkHandler().getOnlinePlayer(player.getName());
                if (info == null
                        || info == ownInfo
                        || info.getProfile().getName().equalsIgnoreCase(self)) continue;
                Side side = this.sides.get(info);
                if (side == null) {
                    side = this.resolveSide(player, info);
                    this.sides.put(info, side);
                }
                boolean teammate =
                        !(rankedMode && Utils.isEnemy(player)) && (side.teammate || Utils.isFriended(player));
                if (!rankedMode && !teammate && side == Side.UNKNOWN) continue;
                double distance = bed == null ? Double.POSITIVE_INFINITY : distanceToReference(player, bed, mc.player);
                if (teammate) {
                    this.alertsByPlayer.remove(player.getUuid());
                    hasTeammates = true;
                    if (distance <= 30) this.defenders++;
                    continue;
                }
                Threat threat = new Threat(player, distance, distance < radius, side.color);
                this.threats.add(threat);
                if (threat.incoming) this.incoming.add(threat);
                if (bed != null && (this.closest == null || distance < this.closest.distance)) this.closest = threat;
            }
            if (bed != null && !spectator) this.updateAlerts(now, radius, hasTeammates);
        }

        private void refreshTeams(String self, PlayerInfo info, boolean spectator) {
            this.sides.clear();
            this.playerTeams.clear();
            this.teamsDirty = false;
            this.wasSpectating = spectator;
            this.serverName = self;
            this.ownInfo = info;
            this.ownTeam = mc.world.getScoreboard().getTeamOfMember(self);
            if (this.ownTeam == null) this.ownTeam = playerTeam(mc.player, info);
            if (this.ownTeam == null) return;
            this.playerTeams.add(this.ownTeam.getName());
            if (spectator) return;

            // A respawn can temporarily move a player to a spectator team. Keep the playing roster
            // for the match, but let a confirmed YOU row correct a provisional color from startup.
            String color = teamColor(this.ownTeam);
            String sidebarTeam = this.sidebarTeam;
            if (color.isEmpty() || !sidebarTeam.isEmpty() && !sidebarTeam.equalsIgnoreCase(teamName(color, ""))) return;
            if (!this.match.teamColor.isEmpty() && !this.match.teamColor.equalsIgnoreCase(color)) {
                if (sidebarTeam.isEmpty() || sidebarTeam.equalsIgnoreCase(teamName(this.match.teamColor, ""))) return;
                this.match.teammates.clear();
            }
            this.match.teamColor = color;
            String profileName =
                    info == null ? mc.player.getName() : info.getProfile().getName();
            for (String member : this.ownTeam.getMembers()) {
                if (!member.equalsIgnoreCase(self)
                        && !member.equalsIgnoreCase(profileName)
                        && !member.equalsIgnoreCase(mc.player.getName())) {
                    this.match.teammates.add(member.toLowerCase(Locale.ROOT));
                }
            }
        }

        private Side resolveSide(PlayerEntity player, PlayerInfo info) {
            Team team = playerTeam(player, info);
            if (team != null) this.playerTeams.add(team.getName());
            String color = teamColor(team);
            String name = info.getProfile().getName().toLowerCase(Locale.ROOT);
            String ownColor = this.match.teamColor;
            boolean sameColor = ownColor.isEmpty()
                    ? !this.sidebarTeam.isEmpty() && this.sidebarTeam.equalsIgnoreCase(teamName(color, ""))
                    : ownColor.equalsIgnoreCase(color);
            // Split team entries share a playing prefix. A color alone (e.g. gray spectators)
            // or a friend override is not enough to add someone to the permanent roster.
            if (sameColor
                    && !this.wasSpectating
                    && this.ownTeam != null
                    && team.getPrefix().equals(this.ownTeam.getPrefix())) {
                this.match.teammates.add(name);
            }
            boolean teammate = sameColor
                    || this.match.teammates.contains(name)
                    || !this.wasSpectating && (team != null && team == this.ownTeam || Utils.isTeammate(player));
            return team == null && !teammate ? Side.UNKNOWN : new Side(color, teammate);
        }

        private static Team playerTeam(PlayerEntity player, PlayerInfo info) {
            Team team = info == null ? null : info.getTeam();
            return team != null ? team : (Team) player.getScoreboardTeam();
        }

        private static String teamColor(Team team) {
            return team == null ? "" : Utils.getFirstColorCode(team.getPrefix());
        }

        private static String teamName(String code, String fallback) {
            int color = code.isEmpty() ? -1 : Character.digit(code.charAt(1), 16);
            return color < 0 ? fallback : TEAM_COLORS[color];
        }

        private void updateAlerts(long now, double radius, boolean hasTeammates) {
            boolean playSound = false;
            long interval = (long) (this.frequency.getInput() * 1000);
            for (Threat threat : this.threats) {
                Alert alert = this.alertsByPlayer.computeIfAbsent(threat.player.getUuid(), id -> new Alert());
                if (!threat.incoming) alert.lastDistance = 0;
                if (this.alerts.isToggled() && threat.incoming && now - alert.lastAlert >= interval) {
                    int distance = (int) threat.distance + 1;
                    int delta = distance - alert.lastDistance;
                    String change =
                            alert.lastDistance == 0 || delta == 0 ? "" : " &7(" + (delta > 0 ? "+" : "") + delta + "m)";
                    String tag = this.prefix.isToggled() ? "&c[BedTracker] &7> " : "";
                    Utils.sendRawMessage(tag + threat.teamCode + threat.player.getName() + " &fis " + distance
                            + " blocks from your bed!" + change);
                    alert.lastDistance = distance;
                    alert.lastAlert = now;
                    playSound = true;
                }
                if (this.chatMode != NO_CHAT && (hasTeammates || this.chatMode == 3)) {
                    this.updateCallouts(threat, alert, radius, now);
                }
            }
            String alertSound = SOUNDS[(int) this.sound.getInput()];
            if (playSound && alertSound != null) mc.player.playSound(alertSound, 1.0F, 1.0F);
        }

        private void updateCallouts(Threat threat, Alert alert, double radius, long now) {
            double inner = radius / 2;
            if (!alert.calloutsStarted) {
                alert.calloutsStarted = true;
                alert.outerArmed = threat.distance > radius;
                alert.innerArmed = threat.distance > inner;
                return;
            }
            String team = threat.teamName();
            if (alert.outerArmed && threat.incoming) {
                TeamEntries entries = this.teamEntries.computeIfAbsent(team, name -> new TeamEntries());
                entries.count = now - entries.lastEntry > 10000L ? 1 : entries.count + 1;
                entries.lastEntry = now;
                this.callout(team + (entries.count == 1 ? " incoming" : " incoming (" + entries.count + ")"));
            }
            alert.outerArmed = threat.distance >= radius + 10 || alert.outerArmed && !threat.incoming;
            if (alert.innerArmed && threat.distance < inner) {
                this.callout(
                        this.defenders == 0
                                ? team + " within " + (int) inner + " blocks, no defenders at base!"
                                : team + " getting close to our bed!");
            }
            alert.innerArmed = threat.distance >= inner + 10 || alert.innerArmed && threat.distance >= inner;
        }

        private void callout(String message) {
            if (this.chatMode == 3) Utils.sendRawMessage("&c[BedTracker] &7> " + message);
            else mc.player.sendChat((this.chatMode == 0 ? "/ac " : "/pc ") + message);
        }

        private boolean isActive() {
            return this.enabled.isToggled() && this.active && this.world == mc.world;
        }

        private int backgroundColor() {
            return Utils.mergeAlpha(0, Math.round((float) (255 * this.opacity.getInput() / 100)));
        }

        private EnemyHudEntry hudEntry(boolean rendered) {
            if (this.match.destroyed()) return new EnemyHudEntry("§cBed destroyed, good luck");
            if (this.match.bed == null)
                return new EnemyHudEntry(
                        this.searchMisses >= 2 && !this.ranked.isToggled() ? "Bed: not found" : "Bed: searching…");
            if (!rendered) return new EnemyHudEntry("Bed: out of render");
            if (this.closest == null) return new EnemyHudEntry("§aBed: §rSafe");
            String label = (this.defenders == 0 ? "§c" : this.baseAtRisk() ? "§e" : "§a") + "Bed: ";
            String distance = !this.onlyAlertedDistance.isToggled() || this.closest.incoming
                    ? ((int) this.closest.distance + 1) + " blocks"
                    : "";
            return new EnemyHudEntry(label + this.closest.teamCode + this.closest.player.getName(), distance, null);
        }

        public List<Threat> threats() {
            return this.threatView;
        }

        public List<Threat> incoming() {
            return this.incomingView;
        }

        public Threat closest() {
            return this.closest;
        }

        public double alertRange() {
            return this.range.getInput();
        }

        public boolean baseAtRisk() {
            return this.incoming.size() > this.defenders;
        }

        public static final class Threat {
            public final PlayerEntity player;
            public final double distance;
            public final boolean incoming;
            public final int color;
            private final String teamCode;

            private Threat(PlayerEntity player, double distance, boolean incoming, String teamCode) {
                this.player = player;
                this.distance = distance;
                this.incoming = incoming;
                this.color = teamCode.isEmpty()
                        ? Utils.getColorFromEntity(player)
                        : 0xFF000000 | mc.textRenderer.getColor(Character.toLowerCase(teamCode.charAt(1)));
                this.teamCode = teamCode.isEmpty() ? "§r" : teamCode;
            }

            private String teamName() {
                return BedTracker.teamName(this.teamCode, this.player.getName());
            }
        }

        private static final class Side {
            static final Side UNKNOWN = new Side("", false);
            final String color;
            final boolean teammate;

            Side(String color, boolean teammate) {
                this.color = color;
                this.teammate = teammate;
            }
        }

        private static final class Match {
            final Set<String> teammates = new HashSet<>();
            String key, teamColor = "";
            Vec3d bed;
            long destroyedUntil;

            boolean destroyed() {
                return this.destroyedUntil != 0;
            }
        }

        private static final class Alert {
            long lastAlert;
            int lastDistance;
            boolean calloutsStarted, outerArmed, innerArmed;
        }

        private static final class TeamEntries {
            long lastEntry;
            int count;
        }
    }

    private static final class EnemyHudLayout {
        private boolean initialized;
        private float width;
        private float nameWidth;
        private float distanceWidth;
        private float fromWidth;
        private float fromNameWidth;
        private float fromDistanceWidth;
        private float targetWidth;
        private float targetNameWidth;
        private float targetDistanceWidth;
        private long startedAt;

        private EnemyHudLayout() {}

        private void update(float newWidth, float newNameWidth, float newDistanceWidth) {
            long now = System.currentTimeMillis();
            if (!this.initialized) {
                this.width = this.fromWidth = this.targetWidth = newWidth;
                this.nameWidth = this.fromNameWidth = this.targetNameWidth = newNameWidth;
                this.distanceWidth = this.fromDistanceWidth = this.targetDistanceWidth = newDistanceWidth;
                this.startedAt = now;
                this.initialized = true;
            } else {
                float progress = Math.min(1.0F, (float) (now - this.startedAt) / 100.0F);
                float eased = progress * progress * (3.0F - 2.0F * progress);
                this.width = this.fromWidth + (this.targetWidth - this.fromWidth) * eased;
                this.nameWidth = this.fromNameWidth + (this.targetNameWidth - this.fromNameWidth) * eased;
                this.distanceWidth =
                        this.fromDistanceWidth + (this.targetDistanceWidth - this.fromDistanceWidth) * eased;
                if (Float.compare(this.targetWidth, newWidth) != 0
                        || Float.compare(this.targetNameWidth, newNameWidth) != 0
                        || Float.compare(this.targetDistanceWidth, newDistanceWidth) != 0) {
                    this.fromWidth = this.width;
                    this.fromNameWidth = this.nameWidth;
                    this.fromDistanceWidth = this.distanceWidth;
                    this.targetWidth = newWidth;
                    this.targetNameWidth = newNameWidth;
                    this.targetDistanceWidth = newDistanceWidth;
                    this.startedAt = now;
                }
            }
        }
    }

    private static final class HudBoxBounds {
        private final float left;
        private final float top;
        private final float right;
        private final float bottom;

        private HudBoxBounds(float left, float top, float right, float bottom) {
            this.left = left;
            this.top = top;
            this.right = right;
            this.bottom = bottom;
        }

        private boolean contains(int mouseX, int mouseY) {
            return mouseX >= this.left && mouseX <= this.right && mouseY >= this.top && mouseY <= this.bottom;
        }
    }
}
