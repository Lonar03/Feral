// Ported from the AutoToss Raven script, modified for Feral
package pool.party.feral.module.impl.player;

import java.util.Locale;
import net.minecraft.block.Block;
import net.minecraft.block.Blocks;
import net.minecraft.block.material.Material;
import net.minecraft.client.gui.screen.game.inventory.SurvivalInventoryScreen;
import net.minecraft.client.options.KeyBinding;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.util.math.BlockPos;
import pool.party.feral.event.PreUpdateEvent;
import pool.party.feral.helper.LocrawHelper;
import pool.party.feral.module.Module;
import pool.party.feral.module.ModuleManager;
import pool.party.feral.module.setting.impl.ButtonSetting;
import pool.party.feral.module.setting.impl.DescriptionSetting;
import pool.party.feral.module.setting.impl.KeySetting;
import pool.party.feral.module.setting.impl.SliderSetting;
import pool.party.feral.platform.ornithe.ForgeEvents;
import pool.party.feral.utility.BlockUtils;
import pool.party.feral.utility.HypixelMaps;
import pool.party.feral.utility.Utils;

/**
 * Drops your Bed Wars resources (ctrl+Q from the inventory) on a key, or automatically when you fall below the map's
 * build limit with nothing under you. The map's build limit comes from {@link LocrawHelper} + {@link HypixelMaps}.
 */
public class AutoToss extends Module {
    private static final long KEY_DEBOUNCE_MS = 150L;
    private static final long AUTO_COOLDOWN_MS = 2000L;
    private static final int OPEN_TIMEOUT_TICKS = 3;
    private static final String[] WIN_PATTERNS = {
        "you have won", "has won the game", "won the game", "you are the winner", "victory!"
    };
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
    private boolean gameOver;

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
        this.gameOver = false;
    }

    @ForgeEvents.SubscribeEvent
    public void onChat(ForgeEvents.ClientChatReceivedEvent e) {
        if (e.type == 2 || e.message == null || this.gameOver) {
            return;
        }
        String lower = Utils.stripColor(e.message.getString()).toLowerCase(Locale.ROOT);
        for (String pattern : WIN_PATTERNS) {
            if (lower.contains(pattern)) {
                this.gameOver = true;
                return;
            }
        }
    }

    @ForgeEvents.SubscribeEvent
    public void onPreUpdate(PreUpdateEvent e) {
        if (!Utils.nullCheck()) {
            return;
        }
        long now = System.currentTimeMillis();

        boolean keyNow = this.tossKey.isPressed();
        if (keyNow && !this.prevKey && now - this.lastKeyToss > KEY_DEBOUNCE_MS) {
            this.lastKeyToss = now;
            if (!this.tossing && this.hasTossableItem(false)) {
                this.startToss();
            }
        }
        this.prevKey = keyNow;

        this.checkAutoTrigger(now);
        this.tickToss();
    }

    // ---- auto trigger -----------------------------------------------------

    private void checkAutoTrigger(long now) {
        if (!this.auto.isToggled()
                || this.tossing
                || now < this.autoCooldownUntil
                || mc.player.onGround
                || !LocrawHelper.isHypixel()) {
            return;
        }
        int minBuild = this.getMinBuild();
        if (minBuild <= 0 || mc.player.y > minBuild + this.heightOffset.getInput() || this.inLobby()) {
            return;
        }
        if (!this.hasTossableItem(true) || this.hasSolidBelow()) {
            return;
        }
        this.autoCooldownUntil = now + AUTO_COOLDOWN_MS;
        this.startToss();
    }

    /** Min build height of the current Bed Wars map, or 0 when unknown / not Bed Wars / game over. */
    private int getMinBuild() {
        if (this.gameOver) {
            return 0;
        }
        String gameType = LocrawHelper.getGameType();
        if (gameType != null && !gameType.equalsIgnoreCase("BEDWARS")) {
            return 0;
        }
        HypixelMaps.MapInfo info = HypixelMaps.get(LocrawHelper.getMap(), "BEDWARS");
        return info == null ? 0 : info.minBuild;
    }

    private boolean inLobby() {
        if (LocrawHelper.isLobby()) {
            return true;
        }
        if (!this.lobbyCheck.isToggled()) {
            return false;
        }
        for (String line : Utils.getSidebarLines()) {
            if (line == null) {
                continue;
            }
            String text = Utils.stripString(line).toLowerCase(Locale.ROOT).trim();
            for (String marker : LOBBY_MARKERS) {
                if (!text.isEmpty() && text.contains(marker)) {
                    return true;
                }
            }
        }
        return false;
    }

    // ---- toss flow --------------------------------------------------------

    public static boolean ownsInventory() {
        AutoToss module = (AutoToss) ModuleManager.getModule(AutoToss.class);
        return module != null && module.isEnabled() && module.tossing;
    }

    private void startToss() {
        if (this.tossing || mc.screen != null && !(mc.screen instanceof SurvivalInventoryScreen)) {
            return;
        }
        this.tossing = true;
        this.ticksWaitingForScreen = 0;
        this.delayTicks = 0;
        if (mc.screen == null) {
            openInventory();
        }
    }

    private void tickToss() {
        if (!this.tossing) {
            return;
        }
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

    /** Any solid block anywhere below you, in your column or the 4 next to it. */
    private boolean hasSolidBelow() {
        int x = (int) Math.floor(mc.player.x);
        int z = (int) Math.floor(mc.player.z);
        for (int y = (int) Math.floor(mc.player.y) - 1; y >= 1; y--) {
            if (isSolid(x, y, z)
                    || isSolid(x + 1, y, z)
                    || isSolid(x - 1, y, z)
                    || isSolid(x, y, z + 1)
                    || isSolid(x, y, z - 1)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isSolid(int x, int y, int z) {
        Block block = BlockUtils.getBlock(new BlockPos(x, y, z));
        if (block == null || block == Blocks.AIR || block.getMaterial() == Material.AIR || BlockUtils.isFluid(block)) {
            return false;
        }
        return block.getMaxY() - block.getMinY() > 0.0;
    }
}
