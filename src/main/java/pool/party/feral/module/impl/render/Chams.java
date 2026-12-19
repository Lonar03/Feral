package pool.party.feral.module.impl.render;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.entity.living.player.ClientPlayerEntity;
import net.minecraft.client.render.platform.GLX;
import net.minecraft.client.render.platform.GlStateManager;
import net.minecraft.entity.Entity;
import net.minecraft.entity.living.player.PlayerEntity;
import org.lwjgl.opengl.GL11;
import pool.party.feral.module.Module;
import pool.party.feral.module.ModuleManager;
import pool.party.feral.module.impl.world.AntiBot;
import pool.party.feral.module.setting.impl.ButtonSetting;
import pool.party.feral.module.setting.impl.SliderSetting;
import pool.party.feral.platform.ornithe.ForgeEvents;
import pool.party.feral.platform.ornithe.ForgeEvents.RenderPlayerEvent;
import pool.party.feral.utility.RenderUtils.DepthLayer;

public class Chams extends Module {
    private final SliderSetting opacity = new SliderSetting("Opacity", "%", 50, 0, 100, 1);
    private final SliderSetting range = new SliderSetting("Range", " blocks", 15, 5, 200, 1).scrollable();
    private ButtonSetting ignoreBots;
    private ButtonSetting renderSelf;
    private ButtonSetting hidePlayers;
    private final List<RenderPlayerEvent.Pre> players = new ArrayList<>();
    private boolean collecting;
    private Entity drawing;
    private boolean opaque;
    public static boolean renderingHidden;

    public Chams() {
        super("Chams", Module.category.render, 0);
        this.liteModule = true;
        this.registerSetting(this.opacity);
        this.registerSetting(this.range);
        this.registerSetting(this.ignoreBots = new ButtonSetting("Ignore bots", false));
        this.registerSetting(this.hidePlayers = new ButtonSetting("Hide players", false));
        this.registerSetting(this.renderSelf = new ButtonSetting("Render self", false));
    }

    public boolean shouldRenderThroughWalls(Entity entity) {
        if (this.isEnabled() && this.opacity.getInput() > 0 && entity instanceof PlayerEntity) {
            if (entity == mc.player) {
                if (!this.renderSelf.isToggled() || mc.screen != null) {
                    return false;
                }
            } else {
                if (this.hidePlayers.isToggled() || mc.player == null) return false;
                double range = this.range.getInput();
                if (mc.player.squaredDistanceTo(entity) > range * range) return false;
            }

            return !this.ignoreBots.isToggled() || !AntiBot.isBot(entity);
        } else {
            return false;
        }
    }

    public boolean isRenderingThroughWalls() {
        // Keep Argentum from deferring the visible model while its equipment draws immediately.
        return this.drawing != null || renderingHidden;
    }

    public void beginEntities() {
        this.endPlayer();
        this.players.clear();
        this.collecting = this.isEnabled() && this.opacity.getInput() > 0;
        this.opaque = this.opacity.getInput() >= 100;
    }

    @ForgeEvents.SubscribeEvent(priority = ForgeEvents.EventPriority.LOWEST)
    public void onPreRender(RenderPlayerEvent.Pre e) {
        if (e.entity != mc.player && this.hidePlayers.isToggled()) {
            e.setCanceled(true);
        } else if (this.collecting
                && this.drawing == null
                && !e.isCanceled()
                && this.shouldRenderThroughWalls(e.entity)
                && (e.entity == mc.player || e.entity.isAlive() || !ModuleManager.noRender.isEnabled())) {
            this.drawing = e.entity;
            if (this.opaque) {
                // Draw all layers once, keeping the depth order of the body, armor and held item.
                GL11.glPushAttrib(GL11.GL_VIEWPORT_BIT);
                GL11.glDepthRange(0, 0.5);
            } else {
                this.players.add(e);
            }
        }
    }

    @ForgeEvents.SubscribeEvent(priority = ForgeEvents.EventPriority.HIGHEST)
    public void onPostRender(RenderPlayerEvent.Post e) {
        if (this.drawing == e.entity) this.endPlayer();
    }

    private void endPlayer() {
        if (this.drawing != null && this.opaque) GL11.glPopAttrib();
        this.drawing = null;
    }

    private static double viewZ(RenderPlayerEvent.Pre player) {
        return DepthLayer.viewZ(player.x, player.y, player.z);
    }

    // Wait for every player to write world depth, then blend hidden players back to front.
    public void renderHidden() {
        this.endPlayer();
        this.collecting = false;
        if (this.players.isEmpty()) return;
        float alpha = (float) (this.opacity.getInput() / 100);
        try {
            if (!DepthLayer.prepare(alpha)) return;
            if (this.players.size() > 1) this.players.sort((a, b) -> Double.compare(viewZ(a), viewZ(b)));
            renderingHidden = true;
            mc.gameRenderer.enableLightMap();
            try {
                for (int i = 0; i < this.players.size(); i++) {
                    RenderPlayerEvent.Pre e = this.players.get(i);
                    if (!DepthLayer.beginPlayer(e.x, e.y, e.z)) continue;
                    ClientPlayerEntity player = (ClientPlayerEntity) e.entity;
                    float tick = e.partialRenderTick;
                    int light = player.isOnFire() ? 15728880 : player.getLightLevel(tick);
                    GLX.multiTexCoord2f(GLX.GL_TEXTURE1, light & 65535, light >>> 16);
                    GlStateManager.color4f(1, 1, 1, 1);
                    e.renderer.render(
                            player, e.x, e.y, e.z, player.lastYaw + (player.yaw - player.lastYaw) * tick, tick);
                }
            } finally {
                DepthLayer.finish();
            }
        } finally {
            if (renderingHidden) mc.gameRenderer.disableLightMap();
            renderingHidden = false;
            this.players.clear();
        }
    }

    @Override
    public void onDisable() {
        this.endPlayer();
        this.collecting = false;
        this.players.clear();
        DepthLayer.release();
    }
}
