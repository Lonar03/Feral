package pool.party.feral.module.impl.render;

import java.awt.Color;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import net.minecraft.client.render.platform.GlStateManager;
import net.minecraft.entity.Entity;
import net.minecraft.entity.projectile.ArrowEntity;
import net.minecraft.entity.projectile.EggEntity;
import net.minecraft.entity.projectile.EnderPearlEntity;
import net.minecraft.entity.projectile.FireballEntity;
import net.minecraft.entity.projectile.ProjectileEntity;
import net.minecraft.entity.projectile.SnowballEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.util.math.Vec3d;
import pool.party.feral.mixin.impl.accessor.IAccessorEntityArrow;
import pool.party.feral.module.Module;
import pool.party.feral.module.setting.impl.ButtonSetting;
import pool.party.feral.module.setting.impl.GroupSetting;
import pool.party.feral.module.setting.impl.SliderSetting;
import pool.party.feral.platform.ornithe.ForgeEvents;
import pool.party.feral.utility.DirectionalArrowRenderer;
import pool.party.feral.utility.RenderUtils;
import pool.party.feral.utility.Utils;
import pool.party.feral.utility.font.FeralFontRenderer;
import pool.party.feral.utility.font.FontManager;

public class Indicators extends Module {
    private GroupSetting items;
    private ButtonSetting renderArrows;
    private ButtonSetting renderPearls;
    private ButtonSetting renderFireballs;
    private ButtonSetting renderEggs;
    private ButtonSetting renderSnowballs;
    private final DirectionalArrowRenderer arrowRenderer = new DirectionalArrowRenderer();
    private SliderSetting arrow;
    private SliderSetting radius;
    private SliderSetting scale;
    private SliderSetting font;
    private ButtonSetting tiltArrow;
    private ButtonSetting itemColors;
    private ButtonSetting renderItem;
    private ButtonSetting renderDistance;
    private ButtonSetting onlyWhenApproaching;
    private ButtonSetting renderOnlyOffScreen;
    private static final int APPROACH_INTERVAL_TICKS = 5;
    private static final double MIN_NET_TOWARD_BLOCKS = 1.0;
    private int tickCounter;
    private final Map<Entity, Vec3d> lastPosition = new HashMap<>();
    private final Set<Entity> entitiesToRender = new HashSet<>();

    public Indicators() {
        super("Indicators", Module.category.render);
        this.liteModule = true;
        this.registerSetting(this.arrow = new SliderSetting("Arrow", 0, DirectionalArrowRenderer.STYLES));
        this.registerSetting(this.radius = new SliderSetting("Circle radius", 50.0, 30.0, 200.0, 5.0));
        this.registerSetting(this.scale = new SliderSetting("Sscale", 1.0, 0.5, 3.0, 0.1));
        this.registerSetting(this.font = FontManager.createFontSetting("Font"));
        this.registerSetting(this.tiltArrow = new ButtonSetting("Tilt arrow", false));
        this.registerSetting(this.itemColors = new ButtonSetting("Item colors", true));
        this.registerSetting(this.renderItem = new ButtonSetting("Render item", true));
        this.registerSetting(this.renderDistance = new ButtonSetting("Render distance", true));
        this.registerSetting(this.onlyWhenApproaching = new ButtonSetting("Only when approaching", false));
        this.registerSetting(this.renderOnlyOffScreen = new ButtonSetting("Render only offscreen", false));
        this.registerSetting(this.items = new GroupSetting("Items"));
        this.registerSetting(this.renderArrows = new ButtonSetting(this.items, "Render arrows", true));
        this.registerSetting(this.renderPearls = new ButtonSetting(this.items, "Render ender pearls", true));
        this.registerSetting(this.renderFireballs = new ButtonSetting(this.items, "Render fireballs", true));
        this.registerSetting(this.renderEggs = new ButtonSetting(this.items, "Render eggs", false));
        this.registerSetting(this.renderSnowballs = new ButtonSetting(this.items, "Render snowballs", false));
    }

    @Override
    public void onDisable() {
        this.lastPosition.clear();
        this.entitiesToRender.clear();
    }

    @ForgeEvents.SubscribeEvent
    public void onClientTick(ForgeEvents.TickEvent.ClientTickEvent event) {
        if (event.phase == ForgeEvents.TickEvent.Phase.END) {
            if (Utils.nullCheck()) {
                this.tickCounter++;
                if (this.tickCounter % 5 == 0) {
                    Set<Entity> seen = new HashSet<>();
                    this.entitiesToRender.clear();
                    double px = mc.player.x;
                    double py = mc.player.y;
                    double pz = mc.player.z;

                    for (Entity en : mc.world.entities) {
                        if (en != null && en != mc.player) {
                            ItemStack itemStack = this.getTrackedItemStack(en);
                            if (itemStack != null && this.canRender(en)) {
                                seen.add(en);
                                Vec3d posThen = this.lastPosition.get(en);
                                if (this.onlyWhenApproaching.isToggled()) {
                                    if (posThen == null) {
                                        this.lastPosition.put(en, new Vec3d(en.x, en.y, en.z));
                                        continue;
                                    }

                                    double distanceThen = Math.sqrt((px - posThen.x) * (px - posThen.x)
                                            + (py - posThen.y) * (py - posThen.y)
                                            + (pz - posThen.z) * (pz - posThen.z));
                                    double distanceNow = mc.player.distanceTo(en);
                                    if (distanceThen - distanceNow <= 1.0) {
                                        this.lastPosition.put(en, new Vec3d(en.x, en.y, en.z));
                                        continue;
                                    }
                                }

                                this.entitiesToRender.add(en);
                                this.lastPosition.put(en, new Vec3d(en.x, en.y, en.z));
                            }
                        }
                    }

                    this.lastPosition.keySet().retainAll(seen);
                }
            }
        }
    }

    @ForgeEvents.SubscribeEvent
    public void onRenderTick(ForgeEvents.TickEvent.RenderTickEvent event) {
        if (event.phase == ForgeEvents.TickEvent.Phase.END) {
            if (mc.screen == null && Utils.nullCheck()) {
                try {
                    for (Entity en : this.entitiesToRender) {
                        ItemStack itemStack = this.getTrackedItemStack(en);
                        if (itemStack != null) {
                            this.renderIndicatorFor(en, itemStack, event.renderTickTime);
                        }
                    }
                } catch (Exception var5) {
                }
            }
        }
    }

    private ItemStack getTrackedItemStack(Entity en) {
        if (en == null) {
            return null;
        } else if (en instanceof ArrowEntity) {
            return ((IAccessorEntityArrow) en).getInGround() ? null : new ItemStack(Items.ARROW);
        } else if (en instanceof ProjectileEntity) {
            return new ItemStack(Items.FIRE_CHARGE);
        } else if (en instanceof EnderPearlEntity) {
            return new ItemStack(Items.ENDER_PEARL);
        } else if (en instanceof EggEntity) {
            return new ItemStack(Items.EGG);
        } else {
            return en instanceof SnowballEntity ? new ItemStack(Items.SNOWBALL) : null;
        }
    }

    private boolean canRender(Entity entity) {
        if (entity instanceof ArrowEntity
                && !((IAccessorEntityArrow) entity).getInGround()
                && this.renderArrows.isToggled()) {
            return true;
        } else if (entity instanceof FireballEntity && this.renderFireballs.isToggled()) {
            return true;
        } else if (entity instanceof EnderPearlEntity && this.renderPearls.isToggled()) {
            return true;
        } else {
            return entity instanceof EggEntity && this.renderEggs.isToggled()
                    ? true
                    : entity instanceof SnowballEntity && this.renderSnowballs.isToggled();
        }
    }

    private void renderIndicatorFor(Entity en, ItemStack itemStack, float partialTicks) {
        if (!this.canRender(en) || this.renderOnlyOffScreen.isToggled() && RenderUtils.isInViewFrustum(en)) {
            return;
        }

        int color =
                this.itemColors.isToggled() ? this.getColorForItem(itemStack).getRGB() : -1;
        double radiusInput = this.radius.getInput();
        double scaleInput = this.scale.getInput();
        if (this.renderItem.isToggled()) {
            radiusInput += 20.0;
        }

        boolean rendered = this.arrowRenderer.render(
                en,
                partialTicks,
                (int) this.arrow.getInput(),
                radiusInput,
                scaleInput,
                this.tiltArrow.isToggled(),
                color,
                this.renderDistance.isToggled(),
                this.getIndicatorFontRenderer());
        if (rendered && this.renderItem.isToggled() && itemStack != null) {
            GlStateManager.pushMatrix();
            if (itemStack.getItem() == Items.ARROW) {
                double itemRadius = radiusInput - 26.0 * Math.max(1.0, scaleInput);
                GlStateManager.translated(this.arrowRenderer.x(itemRadius), this.arrowRenderer.y(itemRadius), 0.0);
                GlStateManager.rotatef((float) this.arrowRenderer.rotation() - 45.0F, 0.0F, 0.0F, 1.0F);
                mc.getItemRenderer().renderGuiItemModel(itemStack, -12, -4);
            } else {
                double itemRadius = radiusInput - 29.0 * Math.max(1.0, scaleInput);
                GlStateManager.translated(this.arrowRenderer.x(itemRadius), this.arrowRenderer.y(itemRadius), 0.0);
                mc.getItemRenderer().renderGuiItemModel(itemStack, -8, -9);
            }

            GlStateManager.popMatrix();
        }
    }

    private Color getColorForItem(ItemStack itemStack) {
        if (itemStack == null) {
            return Color.WHITE;
        } else if (itemStack.getItem() == Items.ENDER_PEARL) {
            return new Color(210, 0, 255);
        } else if (itemStack.getItem() == Items.FIRE_CHARGE) {
            return new Color(255, 150, 0);
        } else {
            return itemStack.getItem() == Items.EGG ? new Color(255, 238, 154) : Color.WHITE;
        }
    }

    private FeralFontRenderer getIndicatorFontRenderer() {
        return FontManager.getNametagRenderer(FontManager.getSelectedFont(this.font));
    }
}
