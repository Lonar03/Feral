// Ported from the AutoToss Raven script, modified for Feral
package pool.party.feral.module.impl.player;

import java.util.Locale;
import net.minecraft.client.gui.screen.game.inventory.SurvivalInventoryScreen;
import net.minecraft.client.options.KeyBinding;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import pool.party.feral.event.PreUpdateEvent;
import pool.party.feral.helper.LocrawHelper;
import pool.party.feral.module.Module;
import pool.party.feral.module.ModuleManager;
import pool.party.feral.module.setting.impl.ButtonSetting;
import pool.party.feral.module.setting.impl.DescriptionSetting;
import pool.party.feral.module.setting.impl.KeySetting;
import pool.party.feral.module.setting.impl.SliderSetting;
import pool.party.feral.platform.ornithe.ForgeEvents;
import pool.party.feral.utility.Utils;

/**
 * Drops your Bed Wars resources (ctrl+Q from the inventory) on a key, or automatically when you fall below the map's
 * build limit with nothing under you. Never use an estimated limit to discard items.
 */
public class AutoToss extends Module {
    private static final long KEY_DEBOUNCE_MS = 150L;
    private static final long AUTO_COOLDOWN_MS = 2000L;
    private static final int OPEN_TIMEOUT_TICKS = 3;
    private static final String[] LOBBY_MARKERS = {"lobby", "click to play", "select a game"};

    private final SliderSetting delay;
    private final ButtonSetting iron;
    private final ButtonSetting gold;
    private final ButtonSetting diamonds;
    private final ButtonSetting emeralds;
    private final KeySetting tossKey;
    private final ButtonSetting auto;
    private final SliderSetting heightOffset;
    private final ButtonSetting disableOnPearl;
    private final ButtonSetting disableOnBridgeEgg;
    private final ButtonSetting lobbyCheck;

    private boolean tossing;
    private int ticksWaitingForScreen;
    private int delayTicks;
    private boolean prevKey;
    private long lastKeyToss;
    private long autoCooldownUntil;
    private boolean automaticToss;

    public AutoToss() {
        super("Auto Toss", Module.category.player);
        this.registerSetting(
                new DescriptionSetting("Drops your Bed Wars resources on a key, or when falling into the void."));
        this.registerSetting(this.delay = new SliderSetting("Delay", " ticks", 0.0, 0.0, 10.0, 1.0));
        this.registerSetting(this.iron = new ButtonSetting("Iron", true));
        this.registerSetting(this.gold = new ButtonSetting("Gold", true));
        this.registerSetting(this.diamonds = new ButtonSetting("Diamonds", true));
        this.registerSetting(this.emeralds = new ButtonSetting("Emeralds", true));
        this.registerSetting(this.tossKey = new KeySetting("Toss key", 0));
        this.registerSetting(this.auto = new ButtonSetting("Auto", false));
        this.registerSetting(this.heightOffset = new SliderSetting("Height offset", " blocks", 3.0, 0.0, 40.0, 1.0));
        this.registerSetting(this.disableOnPearl = new ButtonSetting("Disable on pearl", true));
        this.registerSetting(this.disableOnBridgeEgg = new ButtonSetting("Disable on bridge egg", true));
        this.registerSetting(this.lobbyCheck = new ButtonSetting("Lobby check", true));
    }

    @Override
    public void onEnable() {
        this.tossing = false;
        this.ticksWaitingForScreen = 0;
        this.delayTicks = 0;
        this.prevKey = false;
        this.lastKeyToss = 0L;
        this.autoCooldownUntil = 0L;
    }

    @Override
    public void onDisable() {
        if (this.tossing && Utils.nullCheck() && mc.screen instanceof SurvivalInventoryScreen) {
            mc.player.closeMenu();
        }
        this.tossing = false;
    }

    @ForgeEvents.SubscribeEvent
    public void onWorldLoad(ForgeEvents.WorldEvent.Load e) {
        this.tossing = false;
    }

    public boolean automatic() {
        return isEnabled() && auto.isToggled();
    }

    @ForgeEvents.SubscribeEvent
    public void onPreUpdate(PreUpdateEvent e) {
        boolean keyNow = this.tossKey.isPressed();
        if (!LocrawHelper.canPlay()) {
            if (this.tossing) this.onDisable();
            this.prevKey = keyNow;
            return;
        }
        long now = System.currentTimeMillis();
        AntiVoid rescue = ModuleManager.antiVoid;
        boolean saving = rescue != null && rescue.saving();
        if (keyNow && !this.prevKey && now - this.lastKeyToss > KEY_DEBOUNCE_MS) {
            this.lastKeyToss = now;
            if (!saving && !this.tossing && this.hasTossableItem(false)) this.startToss(false);
        }
        this.prevKey = keyNow;

        boolean descending = !mc.player.onGround && mc.player.velocityY < 0 && !LocrawHelper.isRising();
        // A delayed automatic toss may still have stacks left when the fall ends.
        if (this.tossing && this.automaticToss && (saving || !descending)) {
            this.tossing = false;
            if (mc.screen instanceof SurvivalInventoryScreen && !saving) mc.player.closeMenu();
            return;
        }
        if (saving) return;
        if (!this.tossing && descending && this.auto.isToggled() && now >= this.autoCooldownUntil) {
            int min = LocrawHelper.getMinBuild();
            if (min <= 0 || mc.player.y > min + this.heightOffset.getInput()) return;
            if (rescue != null && rescue.protectsFall(now)) return;
            if (!this.hasTossableItem(true) || this.inLobby() || Utils.hasVoidSupport(1)) return;
            this.autoCooldownUntil = now + AUTO_COOLDOWN_MS;
            this.startToss(true);
        }
        if (this.tossing) this.tickToss();
    }

    private boolean inLobby() {
        if (!this.lobbyCheck.isToggled()) return false;
        for (String line : Utils.getSidebarLines()) {
            if (line == null) continue;
            String text = Utils.stripString(line).toLowerCase(Locale.ROOT);
            for (String marker : LOBBY_MARKERS) if (text.contains(marker)) return true;
        }
        return false;
    }

    // ---- toss flow --------------------------------------------------------

    public boolean ownsInventory() {
        return isEnabled() && tossing;
    }

    boolean tossAfterShop() {
        if (!isEnabled()
                || mc.screen != null
                || mc.player.menu != mc.player.playerMenu
                || mc.player.inventory.getCursorItem() != null
                || ModuleManager.automationOwnsInventory()
                || ModuleManager.antiVoid != null && ModuleManager.antiVoid.saving()
                || !this.hasTossableItem(false)) return false;
        this.startToss(false);
        // tickToss decrements before clicking. Let vanilla finish the inventory-open tick first.
        this.delayTicks = 2;
        return true;
    }

    void cancelToss() {
        this.tossing = false;
    }

    private void startToss(boolean automatic) {
        if (mc.screen != null && !(mc.screen instanceof SurvivalInventoryScreen)) {
            return;
        }
        this.tossing = true;
        this.automaticToss = automatic;
        this.ticksWaitingForScreen = 0;
        this.delayTicks = 0;
        if (mc.screen == null) {
            openInventory();
        }
    }

    private void tickToss() {
        if (this.ticksWaitingForScreen++ >= OPEN_TIMEOUT_TICKS) {
            this.tossing = false;
            return;
        }
        if (!(mc.screen instanceof SurvivalInventoryScreen)) {
            return;
        }
        this.ticksWaitingForScreen = 0;
        if (--this.delayTicks > 0) {
            return;
        }

        // Player menu slots 9-35 are the main inventory, 36-44 the hotbar.
        for (int slot = 9; slot <= 44; slot++) {
            ItemStack stack = mc.player.inventory.getItem(slot >= 36 ? slot - 36 : slot);
            if (stack == null || !this.isTossable(stack.getItem())) {
                continue;
            }
            mc.interactionManager.clickSlot(mc.player.menu.networkId, slot, 1, 4, mc.player);
            this.delayTicks = (int) this.delay.getInput();
            if (this.delayTicks > 0) {
                return;
            }
        }

        mc.player.closeMenu();
        this.tossing = false;
    }

    /** Presses the inventory key, like the vanilla key would (works when it's unbound too). */
    private static void openInventory() {
        KeyBinding inventoryKey = mc.options.inventoryKey;
        int originalKeyCode = inventoryKey.getKeyCode();
        if (originalKeyCode == 0) {
            inventoryKey.setKeyCode(13);
            KeyBinding.resetMapping();
        }
        KeyBinding.set(inventoryKey.getKeyCode(), true);
        KeyBinding.click(inventoryKey.getKeyCode());
        KeyBinding.set(inventoryKey.getKeyCode(), false);
        if (originalKeyCode == 0) {
            inventoryKey.setKeyCode(0);
            KeyBinding.resetMapping();
        }
    }

    // ---- inventory / world helpers ---------------------------------------

    private boolean isTossable(Item item) {
        return item == Items.IRON_INGOT && this.iron.isToggled()
                || item == Items.GOLD_INGOT && this.gold.isToggled()
                || item == Items.DIAMOND && this.diamonds.isToggled()
                || item == Items.EMERALD && this.emeralds.isToggled();
    }

    private boolean hasTossableItem(boolean automatic) {
        boolean checkPearl = automatic && this.disableOnPearl.isToggled();
        boolean checkEgg = automatic && this.disableOnBridgeEgg.isToggled();
        // A later hotbar slot can veto an automatic toss even after finding resources.
        int checkThrough = checkPearl || checkEgg ? 8 : -1;
        boolean found = false;
        for (int i = 0; i < 36; i++) {
            ItemStack stack = mc.player.inventory.getItem(i);
            if (stack != null) {
                Item item = stack.getItem();
                if (i <= checkThrough && (checkPearl && item == Items.ENDER_PEARL || checkEgg && item == Items.EGG)) {
                    return false;
                }
                if (!found) found = this.isTossable(item);
            }
            if (found && i >= checkThrough) return true;
        }
        return false;
    }
}
