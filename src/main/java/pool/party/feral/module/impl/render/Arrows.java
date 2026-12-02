package pool.party.feral.module.impl.render;

import java.awt.Color;
import java.util.ArrayList;
import net.minecraft.entity.living.player.PlayerEntity;
import pool.party.feral.module.Module;
import pool.party.feral.module.impl.world.AntiBot;
import pool.party.feral.module.setting.impl.ButtonSetting;
import pool.party.feral.module.setting.impl.SliderSetting;
import pool.party.feral.platform.ornithe.ForgeEvents;
import pool.party.feral.utility.DirectionalArrowRenderer;
import pool.party.feral.utility.RenderUtils;
import pool.party.feral.utility.Utils;
import pool.party.feral.utility.font.FeralFontRenderer;
import pool.party.feral.utility.font.FontManager;

public class Arrows extends Module {
    private final DirectionalArrowRenderer arrowRenderer = new DirectionalArrowRenderer();
    private SliderSetting arrow;
    private SliderSetting range;
    private SliderSetting radius;
    private SliderSetting scale;
    private SliderSetting font;
    private ButtonSetting tiltArrow;
    private ButtonSetting teamColor;
    private ButtonSetting hideTeammates;
    private ButtonSetting renderFriends;
    private ButtonSetting renderEnemies;
    private ButtonSetting renderDistance;
    private ButtonSetting renderOnlyOffScreen;
    private int friendColor = new Color(0, 255, 0, 255).getRGB();
    private int enemyColor = new Color(255, 0, 0, 255).getRGB();
    private final ArrayList<Arrows.ArrowRenderState> renderStates = new ArrayList<>();
    private int renderStateCount = 0;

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
    }

    @ForgeEvents.SubscribeEvent
    public void onClientTick(ForgeEvents.TickEvent.ClientTickEvent event) {
        if (event.phase == ForgeEvents.TickEvent.Phase.END) {
            this.updateRenderStates();
        }
    }

    @ForgeEvents.SubscribeEvent
    public void onRenderTick(ForgeEvents.TickEvent.RenderTickEvent event) {
        if (event.phase == ForgeEvents.TickEvent.Phase.END) {
            if (mc.screen == null && Utils.nullCheck()) {
                try {
                    for (int i = 0; i < this.renderStateCount; i++) {
                        Arrows.ArrowRenderState renderState = this.renderStates.get(i);
                        if (renderState.player != null) {
                            this.renderIndicatorFor(renderState.player, renderState.color, event.renderTickTime);
                        }
                    }
                } catch (Exception var4) {
                }
            }
        }
    }

    private void updateRenderStates() {
        this.renderStateCount = 0;
        if (Utils.nullCheck() && mc.world != null) {
            for (PlayerEntity en : mc.world.players) {
                if (en != null
                        && en != mc.player
                        && !AntiBot.isBot(en)
                        && (!Utils.isTeammate(en) || !this.hideTeammates.isToggled())
                        && !(mc.player.distanceTo(en) > this.range.getInput())) {
                    int color = -1;
                    if (this.renderFriends.isToggled() && Utils.isFriended(en)) {
                        color = this.friendColor;
                    } else if (this.renderEnemies.isToggled() && Utils.isEnemy(en)) {
                        color = this.enemyColor;
                    } else if (this.teamColor.isToggled()) {
                        color = Utils.getColorFromEntity(en);
                    }

                    if (this.renderStateCount >= this.renderStates.size()) {
                        this.renderStates.add(new Arrows.ArrowRenderState());
                    }

                    this.renderStates.get(this.renderStateCount++).set(en, color);
                }
            }
        }
    }

    private void renderIndicatorFor(PlayerEntity en, int color, float partialTicks) {
        if (!this.renderOnlyOffScreen.isToggled() || !RenderUtils.isInViewFrustum(en)) {
            this.arrowRenderer.render(
                    en,
                    partialTicks,
                    (int) this.arrow.getInput(),
                    this.radius.getInput(),
                    this.scale.getInput(),
                    this.tiltArrow.isToggled(),
                    color,
                    this.renderDistance.isToggled(),
                    this.getArrowFontRenderer());
        }
    }

    private FeralFontRenderer getArrowFontRenderer() {
        return FontManager.getNametagRenderer(FontManager.getSelectedFont(this.font));
    }

    private static final class ArrowRenderState {
        private PlayerEntity player;
        private int color;

        private ArrowRenderState() {}

        private void set(PlayerEntity player, int color) {
            this.player = player;
            this.color = color;
        }
    }
}
