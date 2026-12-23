package pool.party.feral.module.impl.render;

import java.awt.Color;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.render.entity.EntityRenderDispatcher;
import net.minecraft.client.render.platform.GlStateManager;
import net.minecraft.entity.Entity;
import net.minecraft.entity.living.player.PlayerEntity;
import net.minecraft.world.World;
import org.lwjgl.opengl.GL11;
import pool.party.feral.helper.LocrawHelper;
import pool.party.feral.module.Module;
import pool.party.feral.module.ModuleManager;
import pool.party.feral.module.impl.minigames.BedWars.BedTracker;
import pool.party.feral.module.impl.world.AntiBot;
import pool.party.feral.module.setting.impl.ButtonSetting;
import pool.party.feral.module.setting.impl.GroupSetting;
import pool.party.feral.module.setting.impl.SliderSetting;
import pool.party.feral.platform.ornithe.ForgeEvents;
import pool.party.feral.utility.DirectionalArrowRenderer;
import pool.party.feral.utility.RenderUtils;
import pool.party.feral.utility.Utils;
import pool.party.feral.utility.font.FeralFontRenderer;
import pool.party.feral.utility.font.FontManager;

public class Arrows extends Module {
    private final DirectionalArrowRenderer arrowRenderer = new DirectionalArrowRenderer();
    private final SliderSetting arrow, range, radius, scale, font;
    private final ButtonSetting tiltArrow, teamColor, hideTeammates, renderFriends, renderEnemies;
    private final ButtonSetting renderDistance, renderOnlyOffScreen;
    private final SliderSetting bedArrows, bedDistance, distanceTextScale, incomingScale;
    private final ButtonSetting blinkWhenClose, dynamicColor;
    private static final Color FAR = new Color(0xB0B6C0);
    private static final Color APPROACHING = new Color(0xFFC400);
    private static final Color CLOSE = new Color(0xFF3333);
    private static final Color AT_BED = new Color(0xFF4FD8);
    private static final int FRIEND_COLOR = 0xFF00FF00;
    private static final int ENEMY_COLOR = 0xFFFF0000;
    private final List<ArrowRenderState> renderStates = new ArrayList<>();
    private int renderStateCount;
    private World gameWorld;
    private List<String> lastSidebar;
    private boolean lastHypixel, lastGameHint, lastInGame;
    private int lastBedDistance = -1;
    private String bedLabel;

    public Arrows() {
        super("Arrows", Module.category.render);
        this.registerSetting(this.arrow = new SliderSetting("Arrow", 0, DirectionalArrowRenderer.STYLES));
        this.registerSetting(this.radius = new SliderSetting("Circle radius", 50.0, 30.0, 200.0, 5.0));
        this.registerSetting(this.scale = new SliderSetting("Sscale", 1.0, 0.5, 3.0, 0.1));
        this.registerSetting(this.range = new SliderSetting("Range", " block", 200.0, 25.0, 300.0, 5.0));
        this.registerSetting(this.font = FontManager.createFontSetting("Font"));
        this.registerSetting(this.tiltArrow = new ButtonSetting("Tilt arrow", false));
        this.registerSetting(this.teamColor = new ButtonSetting("Team color", true));
        this.registerSetting(this.hideTeammates = new ButtonSetting("Hide teammates", true));
        this.registerSetting(this.renderFriends = new ButtonSetting("Render friends (green)", true));
        this.registerSetting(this.renderEnemies = new ButtonSetting("Render enemies (red)", true));
        this.registerSetting(this.renderDistance = new ButtonSetting("Render distance", true));
        this.registerSetting(this.renderOnlyOffScreen = new ButtonSetting("Render only offscreen", false));
        GroupSetting bedTracker = new GroupSetting("BedTracker");
        this.registerSetting(bedTracker);
        this.registerSetting(
                this.bedArrows =
                        new SliderSetting(bedTracker, "Arrows shown", 0, new String[] {"All", "Incoming", "Closest"}));
        this.registerSetting(
                this.bedDistance = new SliderSetting(
                        bedTracker, "Distance reference", 2, new String[] {"From me", "From bed", "Both"}));
        this.registerSetting(
                this.distanceTextScale = new SliderSetting(bedTracker, "Distance text scale", 0.8, 0.5, 1.5, 0.05));
        this.registerSetting(this.blinkWhenClose = new ButtonSetting(bedTracker, "Blink when close", true));
        this.registerSetting(this.dynamicColor = new ButtonSetting(bedTracker, "Dynamic color", true));
        this.registerSetting(
                this.incomingScale = new SliderSetting(bedTracker, "Arrow above incoming", 1.0, 0, 2, 0.1));
    }

    @Override
    public void guiUpdate() {
        boolean labels = this.renderDistance.isToggled();
        this.bedDistance.setVisible(labels, this);
        this.distanceTextScale.setVisible(labels, this);
        this.blinkWhenClose.setVisible(labels, this);
        this.dynamicColor.setVisible(labels, this);
    }

    @ForgeEvents.SubscribeEvent
    public void onClientTick(ForgeEvents.TickEvent.ClientTickEvent event) {
        if (event.phase == ForgeEvents.TickEvent.Phase.END) {
            this.updateRenderStates();
        }
    }

    @Override
    public void onDisable() {
        this.reset();
    }

    @ForgeEvents.SubscribeEvent
    public void onWorldUnload(ForgeEvents.WorldEvent.Unload event) {
        this.reset();
    }

    private void reset() {
        this.clearStates();
        this.lastSidebar = null;
    }

    @ForgeEvents.SubscribeEvent
    public void onRenderTick(ForgeEvents.TickEvent.RenderTickEvent event) {
        if (event.phase != ForgeEvents.TickEvent.Phase.END
                || mc.screen != null
                || !this.canRender()
                || this.renderStateCount == 0) return;
        try {
            BedTracker tracker = this.activeTracker();
            Entity viewer = mc.getCamera() == null ? mc.player : mc.getCamera();
            boolean labels = this.renderDistance.isToggled();
            boolean flash = labels && tracker != null && flashOn();
            boolean offscreen = this.renderOnlyOffScreen.isToggled();
            boolean tilt = this.tiltArrow.isToggled();
            int style = (int) this.arrow.getInput();
            double radius = this.radius.getInput();
            double scale = this.scale.getInput();
            FeralFontRenderer font = null;
            boolean prepared = false;
            boolean clearDepth = false;
            for (int i = 0; i < this.renderStateCount; i++) {
                ArrowRenderState state = this.renderStates.get(i);
                boolean bed = state.threat != null && tracker != null;
                if (bed && state.player == viewer || offscreen && RenderUtils.isInViewFrustum(state.player)) continue;
                if (!prepared) {
                    if (labels || DirectionalArrowRenderer.usesFont(style)) font = this.getArrowFontRenderer();
                    this.arrowRenderer.prepare(tilt);
                    // Flat HUD elements share a depth plane. Tilted arrows can obscure the next label.
                    clearDepth = i + 1 < this.renderStateCount
                            && GL11.glIsEnabled(GL11.GL_DEPTH_TEST)
                            && (tilt || GL11.glGetInteger(GL11.GL_DEPTH_FUNC) != GL11.GL_LEQUAL);
                    prepared = true;
                } else if (clearDepth) {
                    GlStateManager.clear(GL11.GL_DEPTH_BUFFER_BIT);
                }
                if (this.arrowRenderer.renderPrepared(
                                state.player,
                                event.renderTickTime,
                                style,
                                radius,
                                scale,
                                state.color,
                                labels && !bed,
                                font)
                        && labels
                        && bed) {
                    this.drawBedLabels(tracker, state.threat, font, viewer, flash);
                }
            }
        } catch (Exception ignored) {
        }
    }

    private void clearStates() {
        for (int i = 0; i < this.renderStateCount; i++) {
            ArrowRenderState state = this.renderStates.get(i);
            state.player = null;
            state.threat = null;
        }
        this.renderStateCount = 0;
        this.gameWorld = null;
    }

    private void updateRenderStates() {
        this.clearStates();
        if (!Utils.nullCheck()) return;
        BedTracker tracker = this.activeTracker();
        if (!inGame(tracker)) return;
        this.gameWorld = mc.world;
        if (tracker != null) {
            this.updateBedArrows(tracker);
            return;
        }
        double range = this.range.getInput();
        for (PlayerEntity player : mc.world.players) {
            if (player == null
                    || player == mc.player
                    || mc.player.distanceTo(player) > range
                    || AntiBot.isBot(player)
                    || this.hideTeammates.isToggled() && Utils.isTeammate(player)) continue;
            int color = -1;
            if (this.renderFriends.isToggled() && Utils.isFriended(player)) {
                color = FRIEND_COLOR;
            } else if (this.renderEnemies.isToggled() && Utils.isEnemy(player)) {
                color = ENEMY_COLOR;
            } else if (this.teamColor.isToggled()) {
                color = Utils.getColorFromEntity(player);
            }
            this.addRenderState(player, color, null);
        }
    }

    private boolean inGame(BedTracker tracker) {
        String mode = LocrawHelper.getMode();
        if (LocrawHelper.isLimbo() || LocrawHelper.getLobbyName() != null || "LOBBY".equalsIgnoreCase(mode))
            return false;
        List<String> sidebar = Utils.getSidebarLines();
        boolean hypixel = Utils.isHypixel();
        boolean gameHint = tracker != null || mode != null || LocrawHelper.getMap() != null || !hypixel;
        if (hypixel != lastHypixel || gameHint != lastGameHint || !sidebar.equals(lastSidebar)) {
            lastInGame = checkSidebar(sidebar, hypixel, gameHint);
            // getSidebarLines builds a fresh snapshot of at most 16 strings on every tick.
            lastSidebar = sidebar;
            lastHypixel = hypixel;
            lastGameHint = gameHint;
        }
        return lastInGame;
    }

    private static boolean checkSidebar(List<String> sidebar, boolean hypixel, boolean gameHint) {
        if (hypixel && Utils.hasLobbyId(sidebar)) return false;
        int bedWars = Utils.getBedwarsStatus(sidebar);
        int skyWars = Utils.getSkyWarsStatus(sidebar);
        if (bedWars == 0 || bedWars == 1 || skyWars == 0 || skyWars == 1) return false;
        for (int i = 1; i < sidebar.size(); i++) {
            String line = Utils.stripString(sidebar.get(i)).trim();
            if (line.equals("Waiting...") || line.startsWith("Waiting for players") || line.startsWith("Starting in"))
                return false;
        }
        return bedWars == 2 || skyWars == 2 || gameHint;
    }

    private boolean canRender() {
        return this.gameWorld != null && this.gameWorld == mc.world && mc.player != null;
    }

    private void addRenderState(PlayerEntity player, int color, BedTracker.Threat threat) {
        if (this.renderStateCount == this.renderStates.size()) this.renderStates.add(new ArrowRenderState());
        ArrowRenderState state = this.renderStates.get(this.renderStateCount++);
        state.player = player;
        state.color = color;
        state.threat = threat;
    }

    private BedTracker activeTracker() {
        return ModuleManager.bedwars == null ? null : ModuleManager.bedwars.activeBedTracker();
    }

    private void updateBedArrows(BedTracker tracker) {
        int mode = (int) this.bedArrows.getInput();
        double range = this.range.getInput();
        BedTracker.Threat closest = tracker.closest();
        Entity viewer = mc.getCamera() == null ? mc.player : mc.getCamera();
        for (BedTracker.Threat threat : tracker.threats()) {
            if (threat.player == viewer) continue;
            if (!threat.incoming
                    && (mode == 1 || threat != closest && (mode != 0 || viewer.distanceTo(threat.player) > range)))
                continue;
            int color = this.teamColor.isToggled() && threat.color != -1
                    ? threat.color
                    : this.renderEnemies.isToggled() ? ENEMY_COLOR : -1;
            this.addRenderState(threat.player, color, threat);
        }
    }

    private void drawBedLabels(
            BedTracker tracker, BedTracker.Threat threat, FeralFontRenderer font, Entity viewer, boolean flash) {
        int mode = (int) this.bedDistance.getInput();
        boolean showPlayer = mode != 1;
        boolean showBed = mode != 0 && threat == tracker.closest();
        if (!showPlayer && !showBed) return;
        float textScale = (float) (this.distanceTextScale.getInput() * this.scale.getInput());
        double radius = this.radius.getInput() - 13 * this.scale.getInput();
        double x = this.arrowRenderer.x(radius);
        double y = this.arrowRenderer.y(radius);
        boolean blink = this.blinkWhenClose.isToggled();
        boolean dynamic = this.dynamicColor.isToggled();
        if (showPlayer) {
            double distance = viewer.distanceTo(threat.player);
            int color = !dynamic
                    ? -1
                    : distance < 9 ? 0xFFFF5555 : distance < 16 ? 0xFFFFAA00 : distance < 26 ? 0xFFFFFF55 : -1;
            if (threat.incoming && (!blink || flash)) color = CLOSE.getRGB();
            drawLabel(font, DirectionalArrowRenderer.meters((int) distance), x, y, textScale, color);
        }
        if (showBed) {
            float bedScale = showPlayer ? textScale * 0.75F : textScale;
            int color = dynamic ? bedColor(threat.distance, tracker.alertRange()) : -1;
            if (blink && flash && threat.incoming && tracker.baseAtRisk()) color = CLOSE.getRGB();
            if (bedLabel == null || lastBedDistance != (int) threat.distance) {
                lastBedDistance = (int) threat.distance;
                bedLabel = lastBedDistance + "b";
            }
            drawLabel(font, bedLabel, x, showPlayer ? y - 9 * bedScale - 2 : y, bedScale, color);
        }
    }

    private static void drawLabel(FeralFontRenderer font, String text, double x, double y, float scale, int color) {
        GlStateManager.pushMatrix();
        try {
            GlStateManager.translated(x, y, 0);
            GlStateManager.scaled(scale, scale, scale);
            font.drawString(text, -font.getStringWidth(text) / 2.0F, -4.0F, color, true);
        } finally {
            GlStateManager.popMatrix();
        }
    }

    private static int bedColor(double distance, double range) {
        double half = range / 2;
        if (distance >= range + 5) {
            return fade(FAR, APPROACHING, (float) ((range + 15 - distance) / 10));
        }
        if (distance >= half) {
            return fade(APPROACHING, CLOSE, (float) ((range + 5 - distance) / (half + 5)));
        }
        return half <= 5 ? AT_BED.getRGB() : fade(CLOSE, AT_BED, (float) ((half - distance) / (half - 5)));
    }

    private static int fade(Color from, Color to, float amount) {
        double t = Math.min(1, Math.max(0, amount));
        int r = (int) (from.getRed() + (to.getRed() - from.getRed()) * t);
        int g = (int) (from.getGreen() + (to.getGreen() - from.getGreen()) * t);
        int b = (int) (from.getBlue() + (to.getBlue() - from.getBlue()) * t);
        return 0xFF000000 | r << 16 | g << 8 | b;
    }

    @ForgeEvents.SubscribeEvent
    public void onRenderWorld(ForgeEvents.RenderWorldLastEvent event) {
        double scale = this.incomingScale.getInput();
        if (mc.screen != null || !this.canRender() || scale == 0 || !flashOn()) return;
        BedTracker tracker = this.activeTracker();
        if (tracker == null || tracker.incoming().isEmpty()) return;

        EntityRenderDispatcher camera = mc.getEntityRenderDispatcher();
        double yaw = Math.toRadians(camera.cameraYaw);
        double rightX = Math.cos(yaw);
        double rightZ = Math.sin(yaw);
        boolean triangle = (int) this.arrow.getInput() == DirectionalArrowRenderer.STYLES.length - 1;
        GL11.glPushAttrib(GL11.GL_ENABLE_BIT | GL11.GL_COLOR_BUFFER_BIT | GL11.GL_LINE_BIT | GL11.GL_CURRENT_BIT);
        try {
            GL11.glDisable(GL11.GL_DEPTH_TEST);
            GL11.glDisable(GL11.GL_TEXTURE_2D);
            GL11.glDisable(GL11.GL_LIGHTING);
            GL11.glEnable(GL11.GL_BLEND);
            GL11.glEnable(GL11.GL_LINE_SMOOTH);
            GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
            GL11.glLineWidth(2.5F);
            for (BedTracker.Threat threat : tracker.incoming()) {
                PlayerEntity player = threat.player;
                if (player == mc.getCamera()) continue;
                double x = RenderUtils.lerpX(player, event.partialTicks) - camera.cameraX;
                double y = RenderUtils.lerpY(player, event.partialTicks) - camera.cameraY + player.height + 1.05;
                double z = RenderUtils.lerpZ(player, event.partialTicks) - camera.cameraZ;
                double size = scale * 0.45 * Math.max(1, Math.sqrt(x * x + y * y + z * z) / 5);
                RenderUtils.glColor(bedColor(threat.distance, tracker.alertRange()), 0.7F);
                GL11.glBegin(triangle ? GL11.GL_LINE_LOOP : GL11.GL_LINE_STRIP);
                GL11.glVertex3d(x - rightX * size, y + 2 * size, z - rightZ * size);
                GL11.glVertex3d(x, y + size, z);
                GL11.glVertex3d(x + rightX * size, y + 2 * size, z + rightZ * size);
                GL11.glEnd();
            }
        } finally {
            GL11.glPopAttrib();
        }
    }

    private static boolean flashOn() {
        return System.currentTimeMillis() / 350 % 2 == 0;
    }

    private FeralFontRenderer getArrowFontRenderer() {
        return FontManager.getNametagRenderer(FontManager.getSelectedFont(this.font));
    }

    private static final class ArrowRenderState {
        private PlayerEntity player;
        private int color;
        private BedTracker.Threat threat;
    }
}
