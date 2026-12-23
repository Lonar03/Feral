package pool.party.feral.module.impl.render;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.render.Window;
import net.minecraft.client.render.entity.EntityRenderDispatcher;
import net.minecraft.client.render.model.entity.HumanoidModel;
import net.minecraft.client.render.pipeline.RenderTarget;
import net.minecraft.client.render.platform.GLX;
import net.minecraft.client.render.platform.GlStateManager;
import net.minecraft.entity.Entity;
import net.minecraft.entity.living.LivingEntity;
import net.minecraft.entity.living.player.PlayerEntity;
import net.minecraft.util.math.Box;
import org.lwjgl.opengl.GL11;
import pool.party.feral.Feral;
import pool.party.feral.mixin.impl.accessor.IAccessorEntityRenderer;
import pool.party.feral.module.Module;
import pool.party.feral.module.ModuleManager;
import pool.party.feral.module.impl.client.Settings;
import pool.party.feral.module.impl.player.Freecam;
import pool.party.feral.module.impl.world.AntiBot;
import pool.party.feral.module.setting.impl.ButtonSetting;
import pool.party.feral.module.setting.impl.ColorSetting;
import pool.party.feral.module.setting.impl.GroupSetting;
import pool.party.feral.module.setting.impl.SliderSetting;
import pool.party.feral.platform.ornithe.ForgeEvents;
import pool.party.feral.utility.RenderUtils;
import pool.party.feral.utility.Utils;
import pool.party.feral.utility.shader.GlowShader;
import pool.party.feral.utility.shader.HeavyGlowShader;
import pool.party.feral.utility.shader.OutlineCoverage;
import pool.party.feral.utility.shader.OutlineShader;

public class PlayerESP extends Module {
    public ColorSetting color;
    public ButtonSetting teamColor;
    public ButtonSetting rainbow;
    public GroupSetting espTypes;
    public ButtonSetting twoD;
    public ButtonSetting box;
    public ButtonSetting healthBar;
    public ButtonSetting outline;
    public ButtonSetting heavyGlow;
    public ButtonSetting shaded;
    public ButtonSetting skeleton;
    public ButtonSetting ring;
    public ButtonSetting redOnDamage;
    public ButtonSetting renderSelf;
    public ButtonSetting showInvis;
    private final SliderSetting maxDistance;
    private static final float RAD_TO_DEG = (float) (180.0 / Math.PI);
    public static boolean renderingOutlinePass = false;
    private final List<PlayerESP.EspRenderState> renderStates = new ArrayList<>();
    private final List<PlayerESP.EspRenderState> visibleRenderStates = new ArrayList<>();
    private final Map<PlayerEntity, PlayerESP.EspRenderState> playerRenderStates = new HashMap<>();
    private boolean skeletonIndexReady;
    private final double[] projectedPoint = new double[3];
    private RenderUtils.ProjectionContext projectionContext;
    private int renderStateCount;
    private int visibleRenderStateCount;
    private RenderTarget outlineFramebuffer;
    private final OutlineCoverage coverage = new OutlineCoverage();
    private final OutlineShader outlineShader = new OutlineShader();
    private final HeavyGlowShader heavyGlowShader = new HeavyGlowShader();
    private final GlowShader glowShader = new GlowShader();

    public PlayerESP() {
        super("PlayerESP", Module.category.render, 0);
        this.liteModule = true;
        this.registerSetting(this.espTypes = new GroupSetting("Types"));
        this.registerSetting(this.twoD = new ButtonSetting(this.espTypes, "2D", false));
        this.registerSetting(this.box = new ButtonSetting(this.espTypes, "Box", false));
        this.registerSetting(this.outline = new ButtonSetting(this.espTypes, "Outline (Light Glow)", false));
        this.registerSetting(this.heavyGlow = new ButtonSetting(this.espTypes, "Outline (Heavy Glow)", false));
        this.registerSetting(this.ring = new ButtonSetting(this.espTypes, "Ring", false));
        this.registerSetting(this.shaded = new ButtonSetting(this.espTypes, "Shaded", false));
        this.registerSetting(this.skeleton = new ButtonSetting(this.espTypes, "Skeleton", false));
        this.registerSetting(this.color = new ColorSetting("Color", 0, 255, 0));
        this.registerSetting(this.rainbow = new ButtonSetting("Rainbow", false));
        this.registerSetting(this.healthBar = new ButtonSetting("Health bar", true));
        this.registerSetting(this.redOnDamage = new ButtonSetting("Red on damage", true));
        this.registerSetting(this.renderSelf = new ButtonSetting("Render self", false));
        this.registerSetting(this.teamColor = new ButtonSetting("Team color", false));
        this.registerSetting(this.showInvis = new ButtonSetting("Show invis", true));
        this.registerSetting(this.maxDistance = new SliderSetting("Max distance", 128.0, 32.0, 256.0, 8.0));
    }

    @Override
    public void onDisable() {
        this.clearRenderStates();
        mc.executeTask(this::releaseOutlineBuffers);
    }

    @ForgeEvents.SubscribeEvent
    public void onWorldUnload(ForgeEvents.WorldEvent.Unload event) {
        this.clearRenderStates();
        this.releaseOutlineBuffers();
    }

    private void releaseOutlineBuffers() {
        if (this.outlineFramebuffer == null || renderingOutlinePass || !GLX.useFbo()) {
            return;
        }
        int framebuffer = GL11.glGetInteger(36006);
        this.outlineFramebuffer.destroyBuffers();
        this.outlineFramebuffer = null;
        this.coverage.release();
        GLX.bindFramebuffer(GLX.GL_FRAMEBUFFER, framebuffer);
    }

    @ForgeEvents.SubscribeEvent
    public void onClientTick(ForgeEvents.TickEvent.ClientTickEvent event) {
        if (event.phase == ForgeEvents.TickEvent.Phase.END) {
            if (!this.heavyGlow.isToggled() && !this.outline.isToggled()) {
                this.releaseOutlineBuffers();
            }
            if (Utils.nullCheck() && mc.world != null) {
                this.updateRenderStates();
            } else {
                this.clearRenderStates();
            }
        }
    }

    @ForgeEvents.SubscribeEvent
    public void onRenderPlayerEvent(ForgeEvents.RenderPlayerEvent.Post e) {
        if (this.skeleton.isToggled() && e.entityPlayer != null && Utils.nullCheck()) {
            if (!this.skeletonIndexReady) {
                this.indexSkeletonPlayers();
            }
            PlayerESP.EspRenderState renderState = this.playerRenderStates.get(e.entityPlayer);
            if (renderState != null) {
                this.renderSkeleton(
                        e.entityPlayer,
                        e.renderer.getModel(),
                        this.resolveBaseRenderColor(renderState),
                        e.partialRenderTick);
            }
        }
    }

    private void indexSkeletonPlayers() {
        for (int i = 0; i < this.renderStateCount; i++) {
            EspRenderState state = this.renderStates.get(i);
            if (state.entity instanceof PlayerEntity) {
                this.playerRenderStates.put((PlayerEntity) state.entity, state);
            }
        }
        this.skeletonIndexReady = true;
    }

    @ForgeEvents.SubscribeEvent(priority = ForgeEvents.EventPriority.HIGHEST)
    public void onRenderWorld(ForgeEvents.RenderWorldLastEvent e) {
        this.visibleRenderStateCount = 0;
        if (Utils.nullCheck()) {
            boolean renderWorldTypes = this.box.isToggled()
                    || this.shaded.isToggled()
                    || this.healthBar.isToggled()
                    || this.ring.isToggled();
            boolean captureVisibleStates =
                    this.outline.isToggled() || this.heavyGlow.isToggled() || this.twoD.isToggled();
            if (this.renderStateCount != 0 && (renderWorldTypes || captureVisibleStates)) {
                for (int i = 0; i < this.renderStateCount; i++) {
                    PlayerESP.EspRenderState renderState = this.renderStates.get(i);
                    LivingEntity entity = renderState.entity;
                    if (entity != null && RenderUtils.isInViewFrustum(entity)) {
                        renderState.renderColor = this.resolveBaseRenderColor(renderState);
                        if (renderWorldTypes) {
                            this.render(entity, renderState.renderColor);
                        }

                        if (captureVisibleStates) {
                            this.addVisibleRenderState(renderState);
                        }
                    }
                }
            }
        }
    }

    @ForgeEvents.SubscribeEvent(priority = ForgeEvents.EventPriority.LOW)
    public void onRenderOutline(ForgeEvents.RenderWorldLastEvent e) {
        if (Utils.nullCheck() && this.visibleRenderStateCount != 0) {
            if (this.outline.isToggled() || this.heavyGlow.isToggled()) {
                this.runOutlinePass(e.partialTicks);
            }
        }
    }

    @ForgeEvents.SubscribeEvent(priority = ForgeEvents.EventPriority.LOWEST)
    public void onRenderTwo2D(ForgeEvents.RenderWorldLastEvent e) {
        if (Utils.nullCheck() && this.visibleRenderStateCount != 0) {
            if (this.twoD.isToggled()) {
                this.renderTwoDPass(e.partialTicks);
            }
        }
    }

    private void runOutlinePass(float partialTicks) {
        if (!GLX.useFbo()) {
            return;
        }
        if (this.heavyGlow.isToggled()) {
            this.runHeavyGlowPass(partialTicks);
        } else if (this.glowShader.isValid() && this.outlineShader.isValid()) {
            GlStateManager.pushMatrix();
            GlStateManager.pushLightingAttributes();
            boolean shadows = mc.options.entityShadows;
            try {
                this.beginOutlineMask();
                ((IAccessorEntityRenderer) mc.gameRenderer).callSetupCameraTransform(partialTicks, 0);
                mc.options.entityShadows = false;
                renderingOutlinePass = true;
                try {
                    this.glowShader.use();
                    this.renderOutlinePlayers(mc.getEntityRenderDispatcher(), partialTicks, false);
                } finally {
                    this.glowShader.stop();
                    renderingOutlinePass = false;
                    mc.options.entityShadows = shadows;
                }
                mc.gameRenderer.disableLightMap();
                mc.gameRenderer.setupGuiState();
                mc.getRenderTarget().bindWrite(true);
                this.coverage.draw(this.outlineFramebuffer, this.outlineShader);
            } finally {
                mc.getRenderTarget().bindWrite(true);
                GlStateManager.popAttributes();
                GlStateManager.popMatrix();
                ((IAccessorEntityRenderer) mc.gameRenderer).callSetupCameraTransform(partialTicks, 0);
            }
        }
    }

    private void runHeavyGlowPass(float partialTicks) {
        if (this.heavyGlowShader.isValid()) {
            EntityRenderDispatcher renderManager = mc.getEntityRenderDispatcher();
            boolean shadows = renderManager.shouldRenderShadow();
            int matrixMode = GL11.glGetInteger(2976);
            GL11.glMatrixMode(GL11.GL_PROJECTION);
            GL11.glPushMatrix();
            GL11.glMatrixMode(GL11.GL_MODELVIEW);
            GL11.glPushMatrix();

            try {
                this.beginOutlineMask();
                ((IAccessorEntityRenderer) mc.gameRenderer).callSetupCameraTransform(partialTicks, 0);
                renderManager.setRenderShadow(false);
                GlStateManager.disableLighting();
                GlStateManager.disableBlend();
                GlStateManager.enableAlphaTest();
                GlStateManager.alphaFunc(516, 0.001F);
                GlStateManager.depthMask(false);
                GlStateManager.activeTexture(GLX.GL_TEXTURE1);
                GlStateManager.disableTexture();
                GlStateManager.activeTexture(GLX.GL_TEXTURE0);
                GlStateManager.enableTexture();
                GlStateManager.color4f(1.0F, 1.0F, 1.0F, 1.0F);
                renderingOutlinePass = true;

                this.renderOutlinePlayers(renderManager, partialTicks, true);
                this.heavyGlowShader.stopMask();
                renderingOutlinePass = false;
                mc.gameRenderer.disableLightMap();
                mc.getRenderTarget().bindWrite(true);
                mc.gameRenderer.setupGuiState();
                GlStateManager.disableDepthTest();
                GlStateManager.depthMask(false);
                GlStateManager.disableLighting();
                GlStateManager.disableCull();
                GlStateManager.enableTexture();
                GlStateManager.enableBlend();
                GlStateManager.blendFuncSeparate(770, 771, 1, 0);
                GlStateManager.color4f(1.0F, 1.0F, 1.0F, 1.0F);
                this.heavyGlowShader.render(this.outlineFramebuffer, this.coverage);
            } finally {
                if (renderingOutlinePass) {
                    this.heavyGlowShader.stopMask();
                }
                renderingOutlinePass = false;
                renderManager.setRenderShadow(shadows);
                mc.getRenderTarget().bindWrite(true);
                GL11.glMatrixMode(GL11.GL_MODELVIEW);
                GL11.glPopMatrix();
                GL11.glMatrixMode(GL11.GL_PROJECTION);
                GL11.glPopMatrix();
                GL11.glMatrixMode(matrixMode);
                GlStateManager.activeTexture(GLX.GL_TEXTURE0);
                GlStateManager.bindTexture(0);
                GlStateManager.enableTexture();
                GlStateManager.enableDepthTest();
                GlStateManager.depthMask(true);
                GlStateManager.enableCull();
                GlStateManager.enableAlphaTest();
                GlStateManager.alphaFunc(516, 0.1F);
                GlStateManager.disableBlend();
                GlStateManager.color4f(1.0F, 1.0F, 1.0F, 1.0F);
            }
        }
    }

    private void beginOutlineMask() {
        this.outlineFramebuffer = RenderUtils.createFrameBuffer(this.outlineFramebuffer, false);
        this.outlineFramebuffer.bindWrite(true);
        GlStateManager.clearColor(0.0F, 0.0F, 0.0F, 0.0F);
        GlStateManager.clear(GL11.GL_COLOR_BUFFER_BIT);
    }

    private void renderOutlinePlayers(EntityRenderDispatcher dispatcher, float partialTicks, boolean heavy) {
        int previousColor = 0;
        for (int i = 0; i < this.visibleRenderStateCount; i++) {
            EspRenderState state = this.visibleRenderStates.get(i);
            LivingEntity entity = state.entity;
            int color = this.resolveOutlineColor(state);
            if (heavy) {
                this.heavyGlowShader.useMask(color);
            } else if (i == 0 || color != previousColor) {
                this.glowShader.setColorFromARGB(color);
            }
            previousColor = color;

            boolean invisible = entity.isInvisible();
            try {
                if (invisible && this.showInvis.isToggled()) {
                    entity.setInvisible(false);
                }
                dispatcher.render(entity, partialTicks, true);
            } finally {
                if (entity.isInvisible() != invisible) {
                    entity.setInvisible(invisible);
                }
            }
        }
    }

    private void clearRenderStates() {
        for (int i = 0; i < this.renderStateCount; i++) {
            this.renderStates.get(i).entity = null;
        }
        this.renderStateCount = 0;
        this.visibleRenderStates.clear();
        this.visibleRenderStateCount = 0;
        this.playerRenderStates.clear();
        this.skeletonIndexReady = false;
    }

    private void updateRenderStates() {
        int previousCount = this.renderStateCount;
        this.renderStateCount = 0;
        // The visible list only aliases pooled states; retiring their entity below also clears those references.
        this.visibleRenderStateCount = 0;
        this.playerRenderStates.clear();
        this.skeletonIndexReady = false;
        double maxDistSq = this.maxDistance.getInput() * this.maxDistance.getInput();
        if (Feral.DEBUG && ModuleManager.debug.debugEntities.isToggled()) {
            for (Entity entity : mc.world.entities) {
                if (entity instanceof LivingEntity
                        && entity != mc.player
                        && RenderUtils.isWithinDistanceSqToRenderView(entity, maxDistSq)) {
                    this.addRenderState((LivingEntity) entity, this.resolveStaticColor(entity));
                }
            }
        } else {
            PlayerEntity selfPlayer = (PlayerEntity) (Freecam.freeEntity == null ? mc.player : Freecam.freeEntity);
            boolean allowSelf = this.shouldRenderSelf(selfPlayer);

            for (PlayerEntity player : mc.world.players) {
                if ((player != selfPlayer || allowSelf)
                        && player.deathTicks == 0
                        && (this.showInvis.isToggled() || !player.isInvisible())
                        && RenderUtils.isWithinDistanceSqToRenderView(player, maxDistSq)
                        && (selfPlayer == player || !AntiBot.isBot(player))) {
                    this.addRenderState(player, this.resolveStaticColor(player));
                }
            }
        }
        for (int i = this.renderStateCount; i < previousCount; i++) {
            this.renderStates.get(i).entity = null;
        }
    }

    private boolean shouldRenderSelf(PlayerEntity selfPlayer) {
        return selfPlayer == mc.player
                && this.renderSelf.isToggled()
                && (!Settings.hideFirstPersonESP.isToggled() || mc.options.perspective > 0);
    }

    private void addRenderState(LivingEntity entity, int staticColor) {
        if (this.renderStateCount >= this.renderStates.size()) {
            this.renderStates.add(new PlayerESP.EspRenderState());
        }

        PlayerESP.EspRenderState renderState = this.renderStates.get(this.renderStateCount++);
        renderState.set(entity, staticColor);
    }

    private void addVisibleRenderState(PlayerESP.EspRenderState renderState) {
        if (this.visibleRenderStateCount >= this.visibleRenderStates.size()) {
            this.visibleRenderStates.add(renderState);
        } else {
            this.visibleRenderStates.set(this.visibleRenderStateCount, renderState);
        }

        this.visibleRenderStateCount++;
    }

    private int resolveStaticColor(Entity entity) {
        int rgb = this.teamColor.isToggled() ? Utils.getColorFromEntity(entity) : this.color.getColor();
        return Utils.mergeAlpha(rgb, 255);
    }

    private int resolveBaseRenderColor(PlayerESP.EspRenderState renderState) {
        return !this.teamColor.isToggled() && this.rainbow.isToggled()
                ? Utils.mergeAlpha(Utils.getChroma(2L, 0L), 255)
                : renderState.staticColor;
    }

    private int resolveOutlineColor(PlayerESP.EspRenderState renderState) {
        return this.redOnDamage.isToggled() && renderState.entity.damagedTimer != 0 ? -65536 : renderState.renderColor;
    }

    public void render(Entity en, int rgb) {
        if (this.box.isToggled() || this.shaded.isToggled() || this.healthBar.isToggled() || this.ring.isToggled()) {
            if (this.box.isToggled()) {
                RenderUtils.renderEntity(en, 1, 0.0, 0.0, rgb, this.redOnDamage.isToggled());
            }

            if (this.shaded.isToggled()
                    && (ModuleManager.murderMystery == null
                            || !ModuleManager.murderMystery.isEnabled()
                            || ModuleManager.murderMystery.isEmpty())) {
                RenderUtils.renderEntity(en, 2, 0.0, 0.0, rgb, this.redOnDamage.isToggled());
            }

            if (this.healthBar.isToggled()) {
                RenderUtils.renderEntity(en, 4, 0.0, 0.0, rgb, this.redOnDamage.isToggled());
            }

            if (this.ring.isToggled()) {
                RenderUtils.renderEntity(en, 6, 0.0, 0.0, rgb, this.redOnDamage.isToggled());
            }
        }
    }

    private void renderTwoDPass(float partialTicks) {
        EntityRenderDispatcher renderManager = mc.getEntityRenderDispatcher();
        if (renderManager != null) {
            Window scaledResolution = new Window(mc);
            ((IAccessorEntityRenderer) mc.gameRenderer).callSetupCameraTransform(partialTicks, 0);
            this.projectionContext =
                    RenderUtils.captureProjectionContext(this.projectionContext, scaledResolution.getScale());
            mc.gameRenderer.setupGuiState();
            int screenWidth = scaledResolution.getWidth();
            int screenHeight = scaledResolution.getHeight();

            boolean drawing = false;
            try {
                for (int i = 0; i < this.visibleRenderStateCount; i++) {
                    drawing = this.renderTwoD(
                            this.visibleRenderStates.get(i),
                            renderManager,
                            screenWidth,
                            screenHeight,
                            partialTicks,
                            drawing);
                }
            } finally {
                if (drawing) {
                    RenderUtils.end2DEspBoxes();
                }
            }
        }
    }

    private boolean renderTwoD(
            PlayerESP.EspRenderState renderState,
            EntityRenderDispatcher renderManager,
            int screenWidth,
            int screenHeight,
            float partialTicks,
            boolean drawing) {
        LivingEntity en = renderState.entity;
        double playerX = RenderUtils.lerpX(en, partialTicks) - renderManager.cameraX;
        double playerY = RenderUtils.lerpY(en, partialTicks) - renderManager.cameraY;
        double playerZ = RenderUtils.lerpZ(en, partialTicks) - renderManager.cameraZ;
        Box bbox = en.getShape();
        double minRelX = bbox.minX - 0.1 - en.x + playerX;
        double minRelY = bbox.minY - 0.1 - en.y + playerY;
        double minRelZ = bbox.minZ - 0.1 - en.z + playerZ;
        double maxRelX = bbox.maxX + 0.1 - en.x + playerX;
        double maxRelY = bbox.maxY + 0.1 - en.y + playerY;
        double maxRelZ = bbox.maxZ + 0.1 - en.z + playerZ;
        double minX = Double.POSITIVE_INFINITY;
        double minY = Double.POSITIVE_INFINITY;
        double maxX = Double.NEGATIVE_INFINITY;
        double maxY = Double.NEGATIVE_INFINITY;
        boolean isInView = false;

        for (int corner = 0; corner < 8; corner++) {
            double x = (corner & 1) == 0 ? minRelX : maxRelX;
            double y = (corner & 2) == 0 ? minRelY : maxRelY;
            double z = (corner & 4) == 0 ? minRelZ : maxRelZ;
            if (RenderUtils.projectTo2D(this.projectionContext, x, y, z, this.projectedPoint)) {
                double depth = this.projectedPoint[2];
                if (!(depth >= 1.0003684) && !(depth <= 0.0)) {
                    isInView = true;
                    double screenX = this.projectedPoint[0];
                    double screenY = this.projectedPoint[1];
                    if (screenX < minX) {
                        minX = screenX;
                    }

                    if (screenY < minY) {
                        minY = screenY;
                    }

                    if (screenX > maxX) {
                        maxX = screenX;
                    }

                    if (screenY > maxY) {
                        maxY = screenY;
                    }
                }
            }
        }

        if (isInView) {
            minX = Math.max(0.0, minX);
            minY = Math.max(0.0, minY);
            maxX = Math.min(screenWidth, maxX);
            maxY = Math.min(screenHeight, maxY);
            if (!(maxX <= minX) && !(maxY <= minY)) {
                if (!drawing) {
                    RenderUtils.begin2DEspBoxes();
                }
                RenderUtils.draw2DEspBoxLines(minX, minY, maxX, maxY, renderState.renderColor);
                return true;
            }
        }
        return drawing;
    }

    public void renderSkeleton(PlayerEntity player, HumanoidModel modelBiped, int color, float partialTicks) {
        GL11.glPushMatrix();
        GL11.glDisable(GL11.GL_DEPTH_TEST);
        double viewerPosX = mc.getEntityRenderDispatcher().cameraX;
        double viewerPosY = mc.getEntityRenderDispatcher().cameraY;
        double viewerPosZ = mc.getEntityRenderDispatcher().cameraZ;
        double posX = RenderUtils.lerpX(player, partialTicks) - viewerPosX;
        double posY = RenderUtils.lerpY(player, partialTicks) - viewerPosY;
        double posZ = RenderUtils.lerpZ(player, partialTicks) - viewerPosZ;
        boolean wasBlendEnabled = GL11.glIsEnabled(GL11.GL_BLEND);
        if (!wasBlendEnabled) {
            GL11.glEnable(GL11.GL_BLEND);
        }

        GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
        GL11.glColor4f((color >> 16 & 0xFF) / 255.0F, (color >> 8 & 0xFF) / 255.0F, (color & 0xFF) / 255.0F, 1.0F);
        GL11.glDisable(GL11.GL_LIGHTING);
        GL11.glEnable(GL11.GL_LINE_SMOOTH);
        GL11.glDisable(GL11.GL_TEXTURE_2D);
        GL11.glTranslated(posX, posY, posZ);
        float distance = mc.player.distanceTo(player);
        float computedLineWidth = 4.0F * ((100.0F - Math.min(distance, 100.0F)) / 100.0F);
        float lineWidth = Math.max(1.0F, computedLineWidth);
        GL11.glLineWidth(lineWidth);
        boolean isSneaking = player.isSneaking();
        float legHeight = isSneaking ? 0.6F : 0.75F;
        double legOffsetZ = isSneaking ? -0.2 : 0.0;
        GL11.glRotatef(player.bodyYaw, 0.0F, -999.0F, 0.0F);
        GL11.glTranslated(-0.15, legHeight, legOffsetZ);
        float rightLegRotX = modelBiped.rightLeg.rotationX * (float) (180.0 / Math.PI);
        float rightLegRotY = modelBiped.rightLeg.rotationY * (float) (180.0 / Math.PI);
        float rightLegRotZ = modelBiped.rightLeg.rotationZ * (float) (180.0 / Math.PI);
        GL11.glRotatef(rightLegRotX, 1.0F, 0.0F, 0.0F);
        GL11.glRotatef(-rightLegRotY, 0.0F, 1.0F, 0.0F);
        GL11.glRotatef(-rightLegRotZ, 0.0F, 0.0F, 1.0F);
        this.drawLine(0.0, 0.0, 0.0, 0.0, -legHeight, 0.0);
        GL11.glRotatef(rightLegRotZ, 0.0F, 0.0F, 1.0F);
        GL11.glRotatef(rightLegRotY, 0.0F, 1.0F, 0.0F);
        GL11.glRotatef(-rightLegRotX, 1.0F, 0.0F, 0.0F);
        GL11.glTranslated(0.3, 0.0, 0.0);
        float leftLegRotX = modelBiped.leftLeg.rotationX * (float) (180.0 / Math.PI);
        float leftLegRotY = modelBiped.leftLeg.rotationY * (float) (180.0 / Math.PI);
        float leftLegRotZ = modelBiped.leftLeg.rotationZ * (float) (180.0 / Math.PI);
        GL11.glRotatef(leftLegRotX, 1.0F, 0.0F, 0.0F);
        GL11.glRotatef(-leftLegRotY, 0.0F, 1.0F, 0.0F);
        GL11.glRotatef(-leftLegRotZ, 0.0F, 0.0F, 1.0F);
        this.drawLine(0.0, 0.0, 0.0, 0.0, -legHeight, 0.0);
        GL11.glRotatef(leftLegRotZ, 0.0F, 0.0F, 1.0F);
        GL11.glRotatef(leftLegRotY, 0.0F, 1.0F, 0.0F);
        GL11.glRotatef(-leftLegRotX, 1.0F, 0.0F, 0.0F);
        GL11.glTranslated(-0.15, 0.0, 0.0);
        this.drawLine(0.15, 0.0, 0.0, -0.15, 0.0, 0.0);
        if (isSneaking) {
            GL11.glRotatef(20.0F, 1.0F, 0.0F, 0.0F);
        }

        this.drawLine(0.0, 0.0, 0.0, 0.0, 0.65, 0.0);
        GL11.glTranslated(0.0, 0.65, 0.0);
        this.drawLine(0.35, 0.0, 0.0, -0.35, 0.0, 0.0);
        GL11.glTranslated(-0.35, 0.0, 0.0);
        float rightArmRotX = modelBiped.rightArm.rotationX * (float) (180.0 / Math.PI);
        float rightArmRotY = modelBiped.rightArm.rotationY * (float) (180.0 / Math.PI);
        float rightArmRotZ = modelBiped.rightArm.rotationZ * (float) (180.0 / Math.PI);
        GL11.glRotatef(rightArmRotX, 1.0F, 0.0F, 0.0F);
        GL11.glRotatef(-rightArmRotY, 0.0F, 1.0F, 0.0F);
        GL11.glRotatef(-rightArmRotZ, 0.0F, 0.0F, 1.0F);
        this.drawLine(0.0, 0.0, 0.0, 0.0, -0.6, 0.0);
        GL11.glRotatef(rightArmRotZ, 0.0F, 0.0F, 1.0F);
        GL11.glRotatef(rightArmRotY, 0.0F, 1.0F, 0.0F);
        GL11.glRotatef(-rightArmRotX, 1.0F, 0.0F, 0.0F);
        GL11.glTranslated(0.7, 0.0, 0.0);
        float leftArmRotX = modelBiped.leftArm.rotationX * (float) (180.0 / Math.PI);
        float leftArmRotY = modelBiped.leftArm.rotationY * (float) (180.0 / Math.PI);
        float leftArmRotZ = modelBiped.leftArm.rotationZ * (float) (180.0 / Math.PI);
        GL11.glRotatef(leftArmRotX, 1.0F, 0.0F, 0.0F);
        GL11.glRotatef(-leftArmRotY, 0.0F, 1.0F, 0.0F);
        GL11.glRotatef(-leftArmRotZ, 0.0F, 0.0F, 1.0F);
        this.drawLine(0.0, 0.0, 0.0, 0.0, -0.6, 0.0);
        GL11.glRotatef(leftArmRotZ, 0.0F, 0.0F, 1.0F);
        GL11.glRotatef(leftArmRotY, 0.0F, 1.0F, 0.0F);
        GL11.glRotatef(-leftArmRotX, 1.0F, 0.0F, 0.0F);
        GL11.glTranslated(-0.35, 0.0, 0.0);
        GL11.glRotatef(-player.bodyYaw, 0.0F, -999.0F, 0.0F);
        double headHeight = 0.4;
        GL11.glRotated(player.yaw, 0.0, -999.0, 0.0);
        GL11.glRotated(player.pitch, 999.0, 0.0, 0.0);
        this.drawLine(0.0, 0.0, 0.0, 0.0, headHeight, 0.0);
        this.drawLine(0.0, headHeight, 0.0, 0.0, headHeight, 0.25);
        if (!wasBlendEnabled) {
            GL11.glDisable(GL11.GL_BLEND);
        }

        GL11.glEnable(GL11.GL_TEXTURE_2D);
        GL11.glDisable(GL11.GL_LINE_SMOOTH);
        GL11.glEnable(GL11.GL_LIGHTING);
        GL11.glColor4f(1.0F, 1.0F, 1.0F, 1.0F);
        GL11.glEnable(GL11.GL_DEPTH_TEST);
        GL11.glPopMatrix();
    }

    private void drawLine(double x1, double y1, double z1, double x2, double y2, double z2) {
        GL11.glBegin(GL11.GL_LINES);
        GL11.glVertex3d(x1, y1, z1);
        GL11.glVertex3d(x2, y2, z2);
        GL11.glEnd();
    }

    private static final class EspRenderState {
        private LivingEntity entity;
        private int staticColor;
        private int renderColor;

        private EspRenderState() {}

        private void set(LivingEntity entity, int staticColor) {
            this.entity = entity;
            this.staticColor = staticColor;
            this.renderColor = staticColor;
        }
    }
}
