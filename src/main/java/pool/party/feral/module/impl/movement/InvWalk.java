package pool.party.feral.module.impl.movement;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import net.minecraft.client.entity.living.player.Input;
import net.minecraft.client.entity.living.player.LocalClientPlayerEntity;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.screen.game.inventory.ChestScreen;
import net.minecraft.client.gui.screen.game.inventory.CreativeInventoryScreen;
import net.minecraft.client.gui.screen.game.inventory.InventoryMenuScreen;
import net.minecraft.client.gui.screen.game.inventory.SurvivalInventoryScreen;
import net.minecraft.client.options.GameOptions;
import net.minecraft.client.options.KeyBinding;
import net.minecraft.inventory.CraftingInventory;
import net.minecraft.inventory.menu.InventoryMenu;
import net.minecraft.inventory.menu.PlayerMenu;
import net.minecraft.item.ItemStack;
import net.minecraft.network.packet.Packet;
import net.minecraft.network.packet.c2s.play.ClientStatusC2SPacket;
import net.minecraft.network.packet.c2s.play.CloseInventoryMenuC2SPacket;
import net.minecraft.network.packet.c2s.play.InventoryMenuClickSlotC2SPacket;
import pool.party.feral.Feral;
import pool.party.feral.clickgui.BigCatGui;
import pool.party.feral.clickgui.ClickGui;
import pool.party.feral.event.GuiUpdateEvent;
import pool.party.feral.event.PostPlayerInputEvent;
import pool.party.feral.event.PreInputEvent;
import pool.party.feral.event.PreUpdateEvent;
import pool.party.feral.event.SendPacketEvent;
import pool.party.feral.helper.KeyInputTracker;
import pool.party.feral.mixin.impl.accessor.IAccessorCloseInventoryMenuC2S;
import pool.party.feral.mixin.impl.accessor.IAccessorKeyBinding;
import pool.party.feral.module.Module;
import pool.party.feral.module.ModuleManager;
import pool.party.feral.module.impl.player.AutoToss;
import pool.party.feral.module.setting.impl.ButtonSetting;
import pool.party.feral.module.setting.impl.GroupSetting;
import pool.party.feral.module.setting.impl.SliderSetting;
import pool.party.feral.platform.ornithe.ForgeEvents.EventPriority;
import pool.party.feral.platform.ornithe.ForgeEvents.SubscribeEvent;
import pool.party.feral.platform.ornithe.ForgeEvents.WorldEvent.Unload;
import pool.party.feral.utility.PacketUtils;
import pool.party.feral.utility.Utils;

public class InvWalk extends Module {
    private static final int VANILLA = 0;
    private static final int LEGIT = 1;
    private static final int LEGIT_PLUS = 2;
    private static final int HYPIXEL = 3;
    private static final int HYPIXEL_PLUS = 4;
    private static final int NONE = 5;

    private static final int PLAYER_MENU = 0;
    private static final int OUTSIDE_SLOT = -999;
    private static final int HOTBAR_SWAP_CLICK = 2;
    private static final int CLONE_CLICK = 3;
    private static final int THROW_CLICK = 4;
    private static final int DRAG_CLICK = 5;
    private static final int HYPIXEL_CLOSE_DELAY = 3;
    private static final int HOTBAR_SWAP_CLOSE_DELAY = 1;
    private static final int CONTAINER_LOCK_TICKS = 8;
    private static final int FORWARD_BACK_KEYS = 0b00011;
    private static final int LEFT_RIGHT_KEYS = 0b01100;
    private static final int JUMP_KEY = 1 << 4;
    private static final int TRAVEL_KEYS = FORWARD_BACK_KEYS | LEFT_RIGHT_KEYS | JUMP_KEY;
    private static final int SNEAK_KEY = 1 << 5;
    private static final int SPRINT_KEY = 1 << 6;
    private static final int ALL_MOVE_KEYS = (SPRINT_KEY << 1) - 1;

    private final SliderSetting mode = new SliderSetting(
            "Mode", LEGIT, new String[] {"VANILLA", "LEGIT", "LEGIT+", "HYPIXEL", "HYPIXEL +", "NONE"});
    private final SliderSetting screen =
            new SliderSetting("Screen", 0, new String[] {"Inventory only", "All containers"});
    private final ButtonSetting clickGui = new ButtonSetting("Click GUI", true);
    private final GroupSetting legitPlus = new GroupSetting("LEGIT+");
    private final SliderSetting openDelay = new SliderSetting(this.legitPlus, "Open Delay", "ticks", 0, 0, 20, 1);
    private final SliderSetting closeDelay = new SliderSetting(this.legitPlus, "Close Delay", "ticks", 4, 0, 20, 1);
    private final ButtonSetting lockMoveKeys = new ButtonSetting("Lock Move Keys", false);
    private final ButtonSetting holdSprint = new ButtonSetting("Hold Sprint", true);
    private final ButtonSetting keepAction = new ButtonSetting("Keep Action", true);
    private final ButtonSetting cursorLock = new ButtonSetting("Cursor Lock", true);
    private final ButtonSetting debug = new ButtonSetting("Debug", false);

    private final Deque<TimedPacket> outgoing = new ArrayDeque<>();
    private final List<TimedPacket> cachedOpens = new ArrayList<>();
    private LocalClientPlayerEntity player;
    private InventoryMenu clickMenu;
    private ClientStatusC2SPacket openStatus;
    private CloseInventoryMenuC2SPacket playerClose;
    private InventoryMenuScreen requestedCloseScreen;
    private boolean serverInventoryOpen;
    private int activeMode = LEGIT;
    private int tick;
    private int closeDelayTicks = -1;
    private int containerLockTicks;

    private KeyBinding[] movementKeys;
    private Screen lastScreen;
    private int savedKeys;
    private int overriddenKeys;
    private boolean inputLocked;

    public InvWalk() {
        super("InvWalk", Module.category.movement);
        this.registerSetting(this.mode);
        this.registerSetting(this.screen);
        this.registerSetting(this.clickGui);
        this.registerSetting(this.legitPlus);
        this.registerSetting(this.openDelay);
        this.registerSetting(this.closeDelay);
        this.registerSetting(this.lockMoveKeys);
        this.registerSetting(this.holdSprint);
        this.registerSetting(this.keepAction);
        this.registerSetting(this.cursorLock);
        this.registerSetting(this.debug);
        this.guiUpdate();
    }

    @Override
    public void guiUpdate() {
        boolean showDelays = this.mode.is(LEGIT_PLUS);
        this.legitPlus.setVisible(showDelays, this);
        this.openDelay.setVisible(showDelays, this);
        this.closeDelay.setVisible(showDelays, this);
    }

    @Override
    public String getInfo() {
        return this.mode.getSelectedOption();
    }

    @Override
    public void onEnable() {
        GameOptions options = mc.options;
        this.movementKeys = new KeyBinding[] {
            options.forwardKey,
            options.backKey,
            options.leftKey,
            options.rightKey,
            options.jumpKey,
            options.sneakKey,
            options.sprintKey
        };
        this.activeMode = (int) this.mode.getInput();
        this.lastScreen = mc.screen;
    }

    @Override
    public void onDisable() {
        if (this.currentPlayer()) this.finishWindow();
        this.releaseKeys(mc.screen == null && mc.focused);
        this.resetSession();
    }

    public boolean allowsVanillaMenuAutomation() {
        return !this.isEnabled()
                || (this.mode.is(VANILLA) || this.mode.is(NONE))
                        && this.openStatus == null
                        && this.outgoing.isEmpty()
                        && !this.hypixelBurstActive();
    }

    public boolean handleCloseKey(InventoryMenuScreen screen, int keyCode) {
        if (!this.isEnabled()
                || !this.mode.is(HYPIXEL)
                || !(screen instanceof SurvivalInventoryScreen)
                || !this.bindPlayer()
                || screen.menu != this.player.playerMenu
                || automationOwnsInventory()) return false;
        if (this.hypixelBurstActive()) {
            this.requestedCloseScreen = screen;
            return true;
        }
        // Vanilla continues to the drop binding after processing the inventory close key.
        if (keyCode != mc.options.dropKey.getKeyCode()) return false;
        this.player.closeMenu();
        return true;
    }

    @SubscribeEvent
    public void onWorldUnload(Unload event) {
        if (event.world == mc.world) this.resetSession();
    }

    @SubscribeEvent
    public void onGuiSample(GuiUpdateEvent.Sample event) {
        if (this.bindPlayer()) this.updateScreen(event.screen);
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public void onPreInput(PreInputEvent event) {
        if (this.bindPlayer()) this.updateScreen(mc.screen);
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public void onPreUpdate(PreUpdateEvent event) {
        if (!this.bindPlayer()) return;
        this.updateScreen(mc.screen);
        this.updateMode();
        this.tick++;

        if (this.endOfWindow()) this.clearWindow();
        if (automationOwnsInventory()) this.handOffPlayerMenu();
        this.tickQueue();
        this.updateKeys();
        if (this.containerLockTicks > 0) this.containerLockTicks--;
    }

    @SubscribeEvent(priority = EventPriority.LAST)
    public void onInput(PostPlayerInputEvent event) {
        if (!this.inputLocked || !this.currentPlayer() || this.player.input == null) return;
        // A click lock also has to hold against movement added by other input listeners.
        Input input = this.player.input;
        input.movementForward = 0;
        input.movementSideways = 0;
        input.jumping = false;
        input.sneaking = false;
    }

    // Let other menu owners cancel first, and let the shared lag handler see any replay.
    @SubscribeEvent(priority = EventPriority.LOW)
    public void onSendPacket(SendPacketEvent event) {
        Packet<?> packet = event.getPacket();
        if (!(packet instanceof ClientStatusC2SPacket)
                && !(packet instanceof InventoryMenuClickSlotC2SPacket)
                && !(packet instanceof CloseInventoryMenuC2SPacket)) return;
        if (!mc.isOnSameThread() || !this.bindPlayer()) return;
        this.updateMode();

        if (packet instanceof ClientStatusC2SPacket) {
            ClientStatusC2SPacket status = (ClientStatusC2SPacket) packet;
            if (status.getStatus() == ClientStatusC2SPacket.Status.OPEN_INVENTORY_ACHIEVEMENT
                    && this.onInventoryOpen(status)) event.setCanceled(true);
        } else if (packet instanceof CloseInventoryMenuC2SPacket) {
            if (this.onMenuClose((CloseInventoryMenuC2SPacket) packet)) event.setCanceled(true);
        } else if (this.onMenuClick((InventoryMenuClickSlotC2SPacket) packet)) {
            event.setCanceled(true);
        }
    }

    private boolean onInventoryOpen(ClientStatusC2SPacket packet) {
        // Vanilla sends this before it installs the local inventory screen.
        if (this.player.abilities.creativeMode
                || this.player.isSpectator()
                || this.player.menu != this.player.playerMenu
                || mc.screen != null && !(mc.screen instanceof SurvivalInventoryScreen)) return false;
        if (this.closeQueued()) {
            this.flushOutgoing();
            this.clearWindow();
        }
        if (automationOwnsInventory()) {
            this.handOffPlayerMenu();
            return false;
        }
        if (this.activeMode == NONE) return false;
        this.savedKeys = this.physicalKeys(ALL_MOVE_KEYS);
        if (this.activeMode == VANILLA || this.activeMode == HYPIXEL && this.playerClose == null) return false;
        this.openStatus = packet;
        if (this.activeMode == HYPIXEL_PLUS) {
            this.cachedOpens.add(new TimedPacket(packet, this.tick));
        }
        this.log("Inventory open held");
        return true;
    }

    private boolean onMenuClick(InventoryMenuClickSlotC2SPacket packet) {
        if (this.endOfWindow()) this.clearWindow();
        if (!(mc.screen instanceof InventoryMenuScreen)) return false;
        InventoryMenu menu = ((InventoryMenuScreen) mc.screen).menu;
        int id = packet.getMenuId();
        if (menu != this.player.menu || id != menu.networkId) return false;
        if (!this.supports(mc.screen)) {
            if (this.clickMenu == menu) {
                this.flushOutgoing();
                this.clearWindow();
            }
            return false;
        }
        if (id == PLAYER_MENU && automationOwnsInventory()) {
            this.handOffPlayerMenu();
            return false;
        }
        boolean hypixel = this.activeMode == HYPIXEL;
        if (id == PLAYER_MENU ? this.openStatus == null : !hypixel || this.playerClose == null) return false;
        int action = packet.getAction();
        if (this.activeMode != HYPIXEL_PLUS
                && packet.getSlot() == OUTSIDE_SLOT
                && (action == CLONE_CLICK || action == THROW_CLICK)) return true;

        if (hypixel) {
            this.queueHypixelClick(packet);
        } else if (this.activeMode == HYPIXEL_PLUS) {
            if (!this.cachedOpens.isEmpty()) {
                this.queueOpens();
                this.cachedOpens.clear();
            }
            this.queue(packet, 1);
        } else {
            if (this.activeMode == LEGIT && this.serverInventoryOpen && this.outgoing.isEmpty()) return false;
            if (!this.serverInventoryOpen) this.send(this.openStatus);
            if (this.activeMode == LEGIT_PLUS) {
                int wait = this.closeDelayTicks < 0 ? (int) this.openDelay.getInput() + 1 : 0;
                this.queue(packet, wait);
                this.closeDelayTicks = (int) this.closeDelay.getInput();
            } else {
                this.queue(packet, 0);
            }
        }
        this.clickMenu = menu;
        this.lockInput();
        this.log("Click queued (menu " + id + ", slot " + packet.getSlot() + ")");
        return true;
    }

    private void queueHypixelClick(InventoryMenuClickSlotC2SPacket packet) {
        if (packet.getMenuId() != PLAYER_MENU) {
            this.containerLockTicks = CONTAINER_LOCK_TICKS;
            this.queue(packet, 1);
            return;
        }
        if (!this.serverInventoryOpen && this.outgoing.isEmpty()) this.queue(this.openStatus, 0);
        int delay = packet.getAction() == HOTBAR_SWAP_CLICK && this.wantsMovement()
                ? HOTBAR_SWAP_CLOSE_DELAY
                : HYPIXEL_CLOSE_DELAY;
        // A hotbar swap must not shorten a mouse click's remaining wait.
        this.closeDelayTicks = Math.max(this.closeDelayTicks, delay);
        // Vanilla emits all stages of a drag together. Keep its slot-add and end packets with the start.
        boolean continuesDrag =
                packet.getAction() == DRAG_CLICK && InventoryMenu.unpackClickDragStage(packet.getClickData()) != 0;
        this.queue(packet, continuesDrag ? 0 : 1);
    }

    private boolean onMenuClose(CloseInventoryMenuC2SPacket packet) {
        int id = ((IAccessorCloseInventoryMenuC2S) packet).getWindowId();
        if (id != PLAYER_MENU) {
            if (this.clickMenu != null && this.clickMenu.networkId == id) {
                if (this.clickMenu == this.player.menu) this.flushOutgoing();
                this.clearWindow();
            }
            return false;
        }
        this.playerClose = packet;
        if (this.closeQueued()) return true;
        if (this.hypixelBurstActive()) {
            if (this.openStatus == null) return true;
            if (!this.hasItemsDroppedOnClose()) {
                // The GUI is closing, but its applied clicks can finish on the same player menu.
                this.openStatus = null;
                this.requestedCloseScreen = null;
                return true;
            }
        }
        if (this.openStatus == null) return false;
        if (this.activeMode == HYPIXEL_PLUS && !this.outgoing.isEmpty()) {
            this.queue(packet, 1);
            this.openStatus = null;
            return true;
        }
        // Slot clicks are already applied locally; send them before the menu they belong to closes.
        this.flushOutgoing();
        boolean suppress = !this.serverInventoryOpen;
        this.clearWindow();
        return suppress;
    }

    private void queueOpens() {
        int previousTick = this.cachedOpens.get(0).tick;
        for (TimedPacket open : this.cachedOpens) {
            this.queue(open.packet, open.tick - previousTick);
            previousTick = open.tick;
        }
    }

    private void queue(Packet<?> packet, int wait) {
        // The script's waits are relative to the preceding packet, starting next player tick.
        TimedPacket last = this.outgoing.peekLast();
        this.outgoing.addLast(new TimedPacket(packet, (last == null ? this.tick + 1 : last.tick) + wait));
    }

    private boolean closeQueued() {
        TimedPacket last = this.outgoing.peekLast();
        return last != null && last.packet instanceof CloseInventoryMenuC2SPacket;
    }

    private boolean hypixelBurstActive() {
        return this.activeMode == HYPIXEL && this.closeDelayTicks >= 0;
    }

    private void tickQueue() {
        while (!this.outgoing.isEmpty() && this.outgoing.peekFirst().tick <= this.tick) {
            this.send(this.outgoing.removeFirst().packet);
        }
        if (!this.outgoing.isEmpty() || this.closeDelayTicks < 0) return;
        // Closing the player menu drops its cursor stack and any crafting inputs.
        if (this.activeMode == HYPIXEL && this.hasItemsDroppedOnClose()) return;
        if (this.closeDelayTicks > 0) {
            this.closeDelayTicks--;
            return;
        }
        boolean closeScreen = this.requestedCloseScreen != null && this.requestedCloseScreen == mc.screen;
        if (this.activeMode == HYPIXEL && this.openStatus != null && !closeScreen && !this.wantsMovement()) return;

        this.closeDelayTicks = -1;
        this.requestedCloseScreen = null;
        this.sendPlayerClose();
        if (closeScreen || this.activeMode == HYPIXEL && this.openStatus == null) this.clearWindow();
        if (closeScreen) this.player.doCloseMenu();
    }

    private void sendPlayerClose() {
        this.send(this.playerClose == null ? new CloseInventoryMenuC2SPacket(PLAYER_MENU) : this.playerClose);
    }

    private void send(Packet<?> packet) {
        if (Feral.lagHandler == null) PacketUtils.sendPacketNoEvent(packet);
        else Feral.lagHandler.sendThroughLag(packet);
        if (packet instanceof ClientStatusC2SPacket) this.serverInventoryOpen = true;
        else if (packet instanceof CloseInventoryMenuC2SPacket) this.serverInventoryOpen = false;
        if (this.debug.isToggled())
            this.log("Tick " + this.tick + ": sent " + packet.getClass().getSimpleName());
    }

    private void flushOutgoing() {
        while (!this.outgoing.isEmpty()) this.send(this.outgoing.removeFirst().packet);
    }

    private boolean currentPlayer() {
        return this.player != null
                && this.player == mc.player
                && mc.world != null
                && this.player.world == mc.world
                && this.player.networkHandler != null;
    }

    private boolean bindPlayer() {
        if (!this.currentPlayer()) {
            this.resetSession();
            this.player = mc.player;
            this.lastScreen = mc.screen;
        }
        return this.currentPlayer();
    }

    private boolean endOfWindow() {
        // A server-side menu replacement invalidates pending clicks even if a close was queued.
        return this.clickMenu != null && this.clickMenu != this.player.menu
                || this.openStatus != null && !(mc.screen instanceof SurvivalInventoryScreen);
    }

    private void updateMode() {
        int selected = (int) this.mode.getInput();
        if (selected == this.activeMode) return;
        this.finishWindow();
        this.activeMode = selected;
        this.log("Mode: " + this.getInfo());
    }

    private void handOffPlayerMenu() {
        if (this.openStatus != null || this.hypixelBurstActive()) this.finishWindow();
    }

    private void finishWindow() {
        if (!this.endOfWindow()) {
            this.flushOutgoing();
            // Return a still-open, deferred player inventory to ordinary vanilla use.
            if (this.openStatus != null && !this.serverInventoryOpen) this.send(this.openStatus);
            else if (this.openStatus == null && this.hypixelBurstActive() && this.serverInventoryOpen)
                this.sendPlayerClose();
        }
        this.clearWindow();
    }

    private void clearWindow() {
        this.outgoing.clear();
        this.cachedOpens.clear();
        this.clickMenu = null;
        this.openStatus = null;
        this.requestedCloseScreen = null;
        this.serverInventoryOpen = false;
        this.closeDelayTicks = -1;
        this.containerLockTicks = 0;
    }

    private void resetSession() {
        this.releaseKeys(false);
        this.clearWindow();
        this.player = null;
        this.playerClose = null;
        this.lastScreen = null;
        this.savedKeys = 0;
        this.tick = 0;
    }

    private boolean supports(Screen screen) {
        return screen instanceof SurvivalInventoryScreen
                || this.screen.is(1)
                        && screen instanceof InventoryMenuScreen
                        && !(screen instanceof CreativeInventoryScreen);
    }

    private static boolean automationOwnsInventory() {
        return AutoToss.ownsInventory() || ModuleManager.noReload != null && ModuleManager.noReload.ownsInventory();
    }

    private boolean walksInMenu() {
        boolean ownInventory = mc.screen instanceof SurvivalInventoryScreen;
        switch (this.activeMode) {
            case VANILLA:
                return true;
            case LEGIT:
                return !ownInventory || this.openStatus != null && !this.serverInventoryOpen;
            case LEGIT_PLUS:
                return !ownInventory || this.openStatus != null && this.closeDelayTicks < 0;
            case HYPIXEL:
                return this.playerClose != null
                        && (!ownInventory || this.openStatus != null)
                        && this.closeDelayTicks < 0
                        && this.containerLockTicks == 0
                        && this.outgoing.isEmpty()
                        && !this.cursorLocked();
            case HYPIXEL_PLUS:
                return !ownInventory || this.openStatus != null && !this.serverInventoryOpen && this.outgoing.isEmpty();
            default:
                return false;
        }
    }

    private boolean cursorLocked() {
        return this.cursorLock.isToggled()
                && (mc.screen instanceof SurvivalInventoryScreen || mc.screen instanceof ChestScreen)
                && this.hasCursorItem();
    }

    private boolean hasCursorItem() {
        ItemStack cursor = this.player.inventory.getCursorItem();
        return cursor != null && cursor.size > 0;
    }

    private boolean hasItemsDroppedOnClose() {
        if (this.hasCursorItem()) return true;
        if (!(this.player.playerMenu instanceof PlayerMenu)) return false;
        CraftingInventory crafting = ((PlayerMenu) this.player.playerMenu).craftingInventory;
        for (int slot = 0; slot < crafting.getSize(); slot++) {
            if (crafting.getItem(slot) != null) return true;
        }
        return false;
    }

    private void updateKeys() {
        this.inputLocked = false;
        Screen screen = mc.screen;
        if (this.hypixelBurstActive() && screen == null) {
            this.lockInput();
        } else if (this.activeMode != NONE
                && this.clickGui.isToggled()
                && (screen instanceof ClickGui || screen != null && BigCatGui.INSTANCE.ownsScreen(screen))) {
            this.walk(false);
        } else if (this.activeMode != NONE
                && this.supports(screen)
                && !(screen instanceof SurvivalInventoryScreen && automationOwnsInventory())) {
            if (this.walksInMenu()) this.walk(true);
            else this.lockInput();
        } else {
            this.releaseKeys(screen == null && mc.focused);
        }
    }

    private boolean usesSavedKeys() {
        return this.savedKeys != 0 && this.lockMoveKeys.isToggled();
    }

    private boolean wantsMovement() {
        // Read the same intent as walk(), even while our input lock is active.
        int keys = this.usesSavedKeys() ? this.savedKeys : this.physicalKeys(TRAVEL_KEYS);
        return Integer.bitCount(keys & FORWARD_BACK_KEYS) == 1
                || Integer.bitCount(keys & LEFT_RIGHT_KEYS) == 1
                || (keys & JUMP_KEY) != 0;
    }

    private void walk(boolean allowSavedKeys) {
        boolean useSavedKeys = allowSavedKeys && this.usesSavedKeys();
        int mask = useSavedKeys ? ALL_MOVE_KEYS : ALL_MOVE_KEYS & ~SNEAK_KEY;
        int pressed = useSavedKeys ? this.savedKeys : this.physicalKeys(mask);
        if (this.holdSprint.isToggled()) pressed |= SPRINT_KEY;
        if ((this.overriddenKeys & ~mask) != 0) this.setKeys(this.overriddenKeys & ~mask, 0);
        this.setKeys(mask, pressed);
        this.overriddenKeys = mask;
    }

    private void lockInput() {
        this.inputLocked = true;
        this.setKeys(ALL_MOVE_KEYS, 0);
        this.overriddenKeys = ALL_MOVE_KEYS;
    }

    private void updateScreen(Screen screen) {
        if (screen == this.lastScreen) return;
        boolean backInGame = screen == null && mc.focused;
        this.releaseKeys(backInGame);
        if (backInGame && this.keepAction.isToggled()) {
            int held = this.physicalKeys(ALL_MOVE_KEYS);
            this.setKeys(held, held);
            repressIfHeld(mc.options.attackKey);
            repressIfHeld(mc.options.useKey);
        }
        if (!(screen instanceof SurvivalInventoryScreen)) this.savedKeys = 0;
        this.lastScreen = screen;
    }

    private int physicalKeys(int mask) {
        int down = 0;
        for (int i = 0; i < this.movementKeys.length; i++) {
            int bit = 1 << i;
            if ((mask & bit) != 0 && KeyInputTracker.isPhysicallyDown(this.movementKeys[i].getKeyCode())) down |= bit;
        }
        return down;
    }

    private void setKeys(int mask, int pressed) {
        for (int i = 0; i < this.movementKeys.length; i++) {
            int bit = 1 << i;
            if ((mask & bit) != 0) ((IAccessorKeyBinding) this.movementKeys[i]).setPressed((pressed & bit) != 0);
        }
    }

    private void releaseKeys(boolean restorePhysical) {
        if (this.overriddenKeys != 0) {
            this.setKeys(this.overriddenKeys, restorePhysical ? this.physicalKeys(this.overriddenKeys) : 0);
        }
        this.overriddenKeys = 0;
        this.inputLocked = false;
    }

    private static void repressIfHeld(KeyBinding key) {
        if (KeyInputTracker.isPhysicallyDown(key.getKeyCode())) ((IAccessorKeyBinding) key).setPressed(true);
    }

    private void log(String message) {
        if (this.debug.isToggled()) Utils.sendModuleMessage(this, message);
    }

    private static final class TimedPacket {
        private final Packet<?> packet;
        private final int tick;

        private TimedPacket(Packet<?> packet, int tick) {
            this.packet = packet;
            this.tick = tick;
        }
    }
}
