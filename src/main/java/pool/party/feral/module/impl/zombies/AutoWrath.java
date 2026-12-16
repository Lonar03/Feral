package pool.party.feral.module.impl.zombies;

import net.minecraft.block.Blocks;
import net.minecraft.client.gui.screen.game.inventory.InventoryMenuScreen;
import net.minecraft.inventory.menu.InventoryMenu;
import net.minecraft.inventory.slot.InventorySlot;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import pool.party.feral.helper.zombies.ZombiesGameHelper;
import pool.party.feral.module.Module;
import pool.party.feral.module.setting.impl.SliderSetting;
import pool.party.feral.platform.ornithe.ForgeEvents.SubscribeEvent;
import pool.party.feral.platform.ornithe.ForgeEvents.TickEvent.Phase;
import pool.party.feral.platform.ornithe.ForgeEvents.TickEvent.RenderTickEvent;
import pool.party.feral.utility.RenderInventory;
import pool.party.feral.utility.Utils;

/** Clicks the dragon egg (Wrath) in an open container just before the round's last wave spawns. */
public class AutoWrath extends Module {
    private static final int BASE_LEAD_MS = 2000;
    private static final int MS_PER_TICK = 50;
    public static SliderSetting leadTicks;
    private boolean hasClicked = false;
    private int lastRound = 0;
    private long missingRevision = -1;

    public AutoWrath() {
        super("Auto Wrath", Module.category.zombies);
        this.registerSetting(leadTicks = new SliderSetting("Lead Ticks", 0.0, 0.0, 5.0, 1.0));
    }

    @Override
    public void onEnable() {
        this.hasClicked = false;
        this.lastRound = 0;
        this.missingRevision = -1;
    }

    @Override
    public void onDisable() {
        this.hasClicked = false;
        this.lastRound = 0;
    }

    @SubscribeEvent
    public void onRenderTick(RenderTickEvent event) {
        if (event.phase != Phase.START || !Utils.nullCheck() || !(mc.screen instanceof InventoryMenuScreen)) {
            return;
        }

        int currentRound = ZombiesGameHelper.getCurrentRound();
        if (currentRound == 0) {
            return;
        }
        if (currentRound != this.lastRound) {
            this.hasClicked = false;
            this.lastRound = currentRound;
        }

        InventoryMenu container = mc.player.menu;
        if (this.hasClicked || container == null || container.networkId <= 0) return;
        int lastWaveTimeMs = ZombiesGameHelper.getLastWaveTimeMs();
        if (lastWaveTimeMs < 0) return;
        int currentRoundTimeMs = ZombiesGameHelper.getRoundTimeMs();
        int leadMs = BASE_LEAD_MS + (int) (leadTicks.getInput() * MS_PER_TICK);
        if (lastWaveTimeMs - currentRoundTimeMs > leadMs) {
            return;
        }

        // Only remember misses. A hit is always clicked from the live menu on the same frame.
        long revision = RenderInventory.revision();
        if (this.missingRevision == revision) return;
        Item dragonEgg = Item.byBlock(Blocks.DRAGON_EGG);
        for (InventorySlot slot : container.slots) {
            ItemStack stack = slot == null ? null : slot.getItem();
            if (stack != null && stack.getItem() == dragonEgg) {
                if (slot.index == -1) return;
                mc.interactionManager.clickSlot(container.networkId, slot.index, 0, 0, mc.player);
                this.hasClicked = true;
                return;
            }
        }
        this.missingRevision = revision;
    }
}
