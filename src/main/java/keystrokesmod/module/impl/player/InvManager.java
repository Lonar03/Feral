package keystrokesmod.module.impl.player;

import java.lang.ref.WeakReference;
import java.util.ArrayDeque;
import java.util.Deque;
import keystrokesmod.Feral;
import keystrokesmod.event.GameTickEvent;
import keystrokesmod.event.GuiUpdateEvent;
import keystrokesmod.event.PrePlayerInputEvent;
import keystrokesmod.event.PreUpdateEvent;
import keystrokesmod.event.SendPacketEvent;
import keystrokesmod.module.Module;
import keystrokesmod.module.ModuleManager;
import keystrokesmod.module.setting.impl.ButtonSetting;
import keystrokesmod.module.setting.impl.GroupSetting;
import keystrokesmod.module.setting.impl.InventoryItemListSetting;
import keystrokesmod.module.setting.impl.SliderSetting;
import keystrokesmod.platform.ornithe.ForgeEvents;
import keystrokesmod.utility.Chat;
import net.minecraft.client.entity.living.player.LocalClientPlayerEntity;
import net.minecraft.client.gui.screen.game.inventory.SurvivalInventoryScreen;
import net.minecraft.inventory.menu.PlayerMenu;
import net.minecraft.network.packet.c2s.play.InventoryMenuClickSlotC2SPacket;
import org.lwjgl.input.Mouse;

public class InvManager extends Module {
    private final SliderSetting delayAfterOpen = new SliderSetting("Delay After Open", " ticks", 3, 0, 10, 1);
    private final SliderSetting speed = new SliderSetting("Speed", "x", 2, 1, 4, 0.1);
    private final ButtonSetting smartSpeed = new ButtonSetting("Smart Speed", true);
    private final ButtonSetting randomize = new ButtonSetting("Randomize", true);
    private final ButtonSetting equipArmor = new ButtonSetting("Equip Armor", true);
    private final ButtonSetting sortHotbar = new ButtonSetting("Sort Hotbar", true);
    private final ButtonSetting smartFallbacks = new ButtonSetting("Smart Fallbacks", true);
    private final ButtonSetting debug = new ButtonSetting("Debug", false);
    private final InventoryItemListSetting[] priorities = new InventoryItemListSetting[InventoryOpenPass.HOTBAR_SIZE];

    private final InventoryOpenPass inventoryPass = new InventoryOpenPass();
    private final InventoryOpenPass.ClickSink inventoryClick = this::click;
    private final Deque<Short> pendingClicks = new ArrayDeque<>();
    private SurvivalInventoryScreen activeScreen;
    private SurvivalInventoryScreen manualScreen;
    // The player menu (window 0) outlives each individual inventory screen.
    private WeakReference<PlayerMenu> transactionMenu;
    private Short rejectedClick;
    private boolean receivedContents;
    private boolean clickedThisOpening;
    private boolean handledTick;
    private boolean freezeInput;
    private boolean sendingClick;
    private boolean queuedClick;

    public InvManager() {
        super("InvManager", Module.category.player);
        this.liteModule = true;
        this.closetModule = true;
        this.registerSetting(this.delayAfterOpen);
        this.registerSetting(this.speed);
        this.registerSetting(this.smartSpeed);
        this.registerSetting(this.randomize);
        this.registerSetting(this.equipArmor);
        this.registerSetting(this.sortHotbar);
        this.registerSetting(this.smartFallbacks);
        GroupSetting hotbar = new GroupSetting("Hotbar priorities");
        this.registerSetting(hotbar);
        for (int i = 0; i < this.priorities.length; i++) {
            this.registerSetting(this.priorities[i] = new InventoryItemListSetting(hotbar, "Slot " + (i + 1), true));
        }
        this.registerSetting(this.debug);
    }

    @Override
    public void onEnable() {
        this.reset();
    }

    @Override
    public void onDisable() {
        this.reset();
    }

    @ForgeEvents.SubscribeEvent
    public void onWorldUnload(ForgeEvents.WorldEvent.Unload event) {
        this.reset();
        this.bindPlayerMenu(null);
    }

    @ForgeEvents.SubscribeEvent
    public void onScreenChange(GuiUpdateEvent event) {
        if (!event.opened || event.guiScreen != mc.screen) {
            if (this.activeScreen != null) this.outsideInventory();
            this.clearScreen();
            this.manualScreen = null;
        }
    }

    @ForgeEvents.SubscribeEvent
    public void onGameTick(GameTickEvent event) {
        this.handledTick = false;
        this.freezeInput = false;
    }

    @ForgeEvents.SubscribeEvent
    public void onPreUpdate(PreUpdateEvent event) {
        if (this.handledTick) return;
        this.handledTick = true;
        SurvivalInventoryScreen screen = openInventory();
        if (screen == null) {
            this.outsideInventory();
            this.clearScreen();
            this.manualScreen = null;
            return;
        }
        PlayerMenu playerMenu = (PlayerMenu) screen.menu;
        this.bindPlayerMenu(playerMenu);
        if (this.activeScreen != screen) {
            if (this.activeScreen != null) this.outsideInventory();
            this.clearScreen();
            this.activeScreen = screen;
        }
        boolean manual = this.manualScreen == screen || Mouse.isButtonDown(0) || Mouse.isButtonDown(1);
        this.manualScreen = null;
        if (manual
                || ModuleManager.invmove != null && !ModuleManager.invmove.allowsVanillaMenuAutomation()
                || Feral.lagHandler != null && Feral.lagHandler.isBuffering()) {
            return;
        }
        this.freezeInput = this.inventoryPass.tick(
                playerMenu,
                mc.player.inventory,
                this.equipArmor.isToggled(),
                this.sortHotbar.isToggled(),
                this.priorities,
                this.smartFallbacks.isToggled(),
                (float) this.speed.getInput(),
                this.smartSpeed.isToggled(),
                this.randomize.isToggled(),
                this.pendingClicks.isEmpty() && this.rejectedClick == null,
                this.inventoryClick);
    }

    @ForgeEvents.SubscribeEvent(priority = ForgeEvents.EventPriority.LAST)
    public void onInput(PrePlayerInputEvent event) {
        if (this.freezeInput && openInventory() == this.activeScreen) {
            event.setForward(0.0F);
            event.setStrafe(0.0F);
            event.setJump(false);
        }
    }

    private boolean click(int slot, int button, int mode) {
        LocalClientPlayerEntity player = mc.player;
        if (this.activeScreen == null
                || openInventory() != this.activeScreen
                || !this.ownsPlayerMenu()
                || !this.pendingClicks.isEmpty()
                || this.rejectedClick != null
                || player.networkHandler != mc.getNetworkHandler()) {
            return false;
        }
        this.queuedClick = false;
        this.sendingClick = true;
        try {
            // Same vanilla controller call as InventoryMenuScreen.clickSlot and the script API.
            mc.interactionManager.clickSlot(player.playerMenu.networkId, slot, button, mode, player);
        } finally {
            this.sendingClick = false;
        }
        if (this.queuedClick && this.debug.isToggled()) {
            Chat.print("[InvManager] Click: " + slot + ", " + button + ", " + mode);
        }
        return this.queuedClick;
    }

    @ForgeEvents.SubscribeEvent(priority = ForgeEvents.EventPriority.LAST, receiveCanceled = true)
    public void onSendPacket(SendPacketEvent event) {
        if (!(event.getPacket() instanceof InventoryMenuClickSlotC2SPacket) || !mc.isOnSameThread()) return;
        InventoryMenuClickSlotC2SPacket packet = (InventoryMenuClickSlotC2SPacket) event.getPacket();
        SurvivalInventoryScreen screen = openInventory();
        if (screen == null || screen.menu.networkId != packet.getMenuId()) return;
        this.bindPlayerMenu((PlayerMenu) screen.menu);
        if (!this.sendingClick) {
            this.manualScreen = screen;
            this.inventoryPass.interrupt();
        }
        // Vanilla has already applied our click locally, even if a different listener holds the send.
        if (this.sendingClick || !event.isCanceled()) {
            this.pendingClicks.addLast(packet.getActionId());
            if (this.sendingClick) {
                this.clickedThisOpening = true;
                this.queuedClick = !event.isCanceled();
            }
        }
    }

    public void onMenuContents(int menuId) {
        if (this.rejectedClick != null && this.matchesMenu(menuId)) this.receivedContents = true;
    }

    public void onCursorApplied() {
        if (this.rejectedClick == null || !this.receivedContents || !this.ownsPlayerMenu()) return;
        // Vanilla sends contents followed by cursor on rejection. Later outstanding clicks may have been ignored.
        this.clearTransactions();
        if (this.clickedThisOpening) this.inventoryPass.stop();
    }

    public void onMenuConfirm(int menuId, short actionId, boolean accepted) {
        if (!this.matchesMenu(menuId)) return;
        if (accepted) {
            if (this.pendingClicks.removeFirstOccurrence(actionId)
                    && this.rejectedClick != null
                    && this.rejectedClick == actionId) {
                this.rejectedClick = null;
                this.receivedContents = false;
            }
        } else if (this.rejectedClick == null && this.pendingClicks.contains(actionId)) {
            // Unrelated confirms (e.g. latency probes) are not rejected inventory clicks.
            this.rejectedClick = actionId;
            this.receivedContents = false;
        }
    }

    private boolean matchesMenu(int menuId) {
        return this.ownsPlayerMenu() && mc.player.playerMenu.networkId == menuId;
    }

    private boolean ownsPlayerMenu() {
        return mc.player != null && this.transactionMenu != null && this.transactionMenu.get() == mc.player.playerMenu;
    }

    private void bindPlayerMenu(PlayerMenu menu) {
        if (menu != null && this.transactionMenu != null && this.transactionMenu.get() == menu) return;
        this.transactionMenu = menu == null ? null : new WeakReference<>(menu);
        this.clearTransactions();
    }

    private static SurvivalInventoryScreen openInventory() {
        if (!(mc.screen instanceof SurvivalInventoryScreen)
                || mc.world == null
                || mc.player == null
                || mc.interactionManager == null
                || !mc.player.isAlive()
                || mc.player.isSpectator()
                || mc.player.abilities.creativeMode
                || !(mc.player.menu instanceof PlayerMenu)
                || mc.player.menu != mc.player.playerMenu) return null;
        SurvivalInventoryScreen screen = (SurvivalInventoryScreen) mc.screen;
        return screen.menu == mc.player.menu ? screen : null;
    }

    private void outsideInventory() {
        this.inventoryPass.outsideInventory((float) this.delayAfterOpen.getInput(), this.randomize.isToggled());
    }

    private void reset() {
        this.clearScreen();
        this.inventoryPass.reset();
        this.manualScreen = null;
    }

    private void clearScreen() {
        this.activeScreen = null;
        this.clickedThisOpening = this.freezeInput = false;
    }

    private void clearTransactions() {
        this.pendingClicks.clear();
        this.rejectedClick = null;
        this.receivedContents = false;
    }
}
