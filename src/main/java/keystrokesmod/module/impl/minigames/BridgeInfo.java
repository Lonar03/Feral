package keystrokesmod.module.impl.minigames;

import java.awt.Color;
import keystrokesmod.clickgui.HudPositionEditor;
import keystrokesmod.module.Module;
import keystrokesmod.module.setting.impl.ButtonSetting;
import keystrokesmod.module.setting.impl.DescriptionSetting;
import keystrokesmod.platform.ornithe.ForgeEvents;
import keystrokesmod.utility.Utils;
import net.minecraft.block.Blocks;
import net.minecraft.client.render.Window;
import net.minecraft.entity.Entity;
import net.minecraft.entity.living.ArmorStandEntity;
import net.minecraft.entity.living.player.PlayerEntity;
import net.minecraft.item.BlockItem;
import net.minecraft.item.ItemStack;
import net.minecraft.util.math.BlockPos;

public class BridgeInfo extends Module {
    private final int textRGB = new Color(0, 200, 200).getRGB();
    private final String bridge = "the brid";
    private final String start = "Defend!";
    private final String start2 = "Jump in to score!";
    private final String qt = "First player to score 5 goals wins";
    private final String enemyText = "Enemy: ";
    private final String distance = "Distance to goal: ";
    private final String enemyDistance = "Enemy distance to goal: ";
    private final String blocks = "Blocks: ";
    private static int hudX = 5;
    private static int hudY = 70;
    private String enemyName = "";
    private BlockPos g1p = null;
    private BlockPos g2p = null;
    private boolean q = false;
    private double d1 = 0.0;
    private double d2 = 0.0;
    private int blc = 0;

    public BridgeInfo() {
        super("Bridge Info", Module.category.minigames, 0);
        this.registerSetting(new DescriptionSetting(new String("Only for solos.")));
        this.registerSetting(new ButtonSetting("Edit position", () -> mc.openScreen(new BridgeInfo.EditScreen())));
    }

    @Override
    public void onDisable() {
        this.reset();
    }

    @Override
    public void onUpdate() {
        if (!this.enemyName.isEmpty() && this.isBridge()) {
            PlayerEntity enem = null;

            for (Entity e : mc.world.entities) {
                if (e instanceof PlayerEntity) {
                    if (e.getName().equals(this.enemyName)) {
                        enem = (PlayerEntity) e;
                    }
                } else if (e instanceof ArmorStandEntity) {
                    if (e.getName().contains("Defend!")) {
                        this.g1p = e.getCommandSourceBlockPos();
                    } else if (e.getName().contains("Jump in to score!")) {
                        this.g2p = e.getCommandSourceBlockPos();
                    }
                }
            }

            if (this.g1p != null && this.g2p != null) {
                this.d1 = Utils.round(mc.player.distanceTo(this.g2p.getX(), this.g2p.getY(), this.g2p.getZ()) - 1.4, 1);
                if (this.d1 < 0.0) {
                    this.d1 = 0.0;
                }

                this.d2 = enem == null
                        ? 0.0
                        : Utils.round(enem.distanceTo(this.g1p.getX(), this.g1p.getY(), this.g1p.getZ()) - 1.4, 1);
                if (this.d2 < 0.0) {
                    this.d2 = 0.0;
                }
            }

            int blc2 = 0;

            for (int i = 0; i < 9; i++) {
                ItemStack stack = mc.player.inventory.getItem(i);
                if (stack != null
                        && stack.getItem() instanceof BlockItem
                        && ((BlockItem) stack.getItem()).block.equals(Blocks.STAINED_HARDENED_CLAY)) {
                    blc2 += stack.size;
                }
            }

            this.blc = blc2;
        }
    }

    @ForgeEvents.SubscribeEvent
    public void onRenderTick(ForgeEvents.TickEvent.RenderTickEvent ev) {
        if (ev.phase == ForgeEvents.TickEvent.Phase.END && Utils.nullCheck() && this.isBridge()) {
            if (mc.screen != null || mc.options.debugEnabled) {
                return;
            }

            mc.textRenderer.draw("Enemy: " + this.enemyName, hudX, hudY, this.textRGB, true);
            mc.textRenderer.draw("Distance to goal: " + this.d1, hudX, hudY + 11, this.textRGB, true);
            mc.textRenderer.draw("Enemy distance to goal: " + this.d2, hudX, hudY + 22, this.textRGB, true);
            mc.textRenderer.draw("Blocks: " + this.blc, hudX, hudY + 33, this.textRGB, true);
        }
    }

    @ForgeEvents.SubscribeEvent
    public void onChat(ForgeEvents.ClientChatReceivedEvent c) {
        if (Utils.nullCheck()) {
            String s = Utils.stripColor(c.message.getString());
            if (s.startsWith(" ")) {
                if (s.contains("First player to score 5 goals wins")) {
                    this.q = true;
                } else if (this.q && s.contains("Opponent:")) {
                    String n = s.split(":")[1].trim();
                    if (n.contains("[")) {
                        n = n.split("] ")[1];
                    }

                    this.enemyName = n;
                    this.q = false;
                }
            }
        }
    }

    @ForgeEvents.SubscribeEvent
    public void onWorldJoin(ForgeEvents.EntityJoinWorldEvent e) {
        if (e.entity == mc.player) {
            this.reset();
        }
    }

    private boolean isBridge() {
        if (Utils.isHypixel()) {
            for (String s : Utils.getScoreBoardOld()) {
                String s2 = s.toLowerCase();
                if (s2.contains("mode") && s2.contains("the brid")) {
                    return true;
                }
            }
        }

        return false;
    }

    private void reset() {
        this.enemyName = "";
        this.q = false;
        this.g1p = null;
        this.g2p = null;
        this.d1 = 0.0;
        this.d2 = 0.0;
        this.blc = 0;
    }

    private class EditScreen extends HudPositionEditor {
        private final String[] example = {
            "Enemy: Player123", "Distance to goal: 17.2", "Enemy distance to goal: 16.3", "Blocks: 98"
        };

        private EditScreen() {
            super("Edit the HUD position by dragging.", 20);
        }

        @Override
        protected void syncAnchor(Window window) {}

        @Override
        protected float anchorX() {
            return BridgeInfo.hudX;
        }

        @Override
        protected float anchorY() {
            return BridgeInfo.hudY;
        }

        @Override
        protected void drawPreview(float x, float y, Window window) {
            BridgeInfo.hudX = (int) x;
            BridgeInfo.hudY = (int) y;
            int lineY = BridgeInfo.hudY;
            for (String line : this.example) {
                this.textRenderer.draw(line, BridgeInfo.hudX, lineY, BridgeInfo.this.textRGB, true);
                lineY += this.textRenderer.fontHeight + 2;
            }
        }

        @Override
        protected boolean hitsPreview(int mouseX, int mouseY) {
            return mouseX > BridgeInfo.hudX
                    && mouseX < BridgeInfo.hudX + 140
                    && mouseY > BridgeInfo.hudY
                    && mouseY < BridgeInfo.hudY + 41;
        }

        @Override
        protected void resetAnchor() {
            BridgeInfo.hudX = 5;
            BridgeInfo.hudY = 70;
        }
    }
}
