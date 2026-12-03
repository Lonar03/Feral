package pool.party.feral.module.impl.player;

import java.lang.ref.WeakReference;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.function.Predicate;
import net.minecraft.block.Blocks;
import net.minecraft.client.entity.living.player.LocalClientPlayerEntity;
import net.minecraft.client.gui.screen.game.inventory.SurvivalInventoryScreen;
import net.minecraft.enchantment.Enchantment;
import net.minecraft.enchantment.EnchantmentHelper;
import net.minecraft.entity.living.player.PlayerInventory;
import net.minecraft.inventory.menu.PlayerMenu;
import net.minecraft.item.ArmorItem;
import net.minecraft.item.AxeItem;
import net.minecraft.item.BowItem;
import net.minecraft.item.HoeItem;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.PickaxeItem;
import net.minecraft.item.ShearsItem;
import net.minecraft.item.ShovelItem;
import net.minecraft.item.SwordItem;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.nbt.NbtList;
import net.minecraft.network.packet.c2s.play.InventoryMenuClickSlotC2SPacket;
import org.lwjgl.input.Mouse;
import pool.party.feral.Feral;
import pool.party.feral.event.GameTickEvent;
import pool.party.feral.event.GuiUpdateEvent;
import pool.party.feral.event.PrePlayerInputEvent;
import pool.party.feral.event.PreUpdateEvent;
import pool.party.feral.event.SendPacketEvent;
import pool.party.feral.module.Module;
import pool.party.feral.module.ModuleManager;
import pool.party.feral.module.setting.impl.ButtonSetting;
import pool.party.feral.module.setting.impl.GroupSetting;
import pool.party.feral.module.setting.impl.InventoryItemListSetting;
import pool.party.feral.module.setting.impl.SliderSetting;
import pool.party.feral.platform.ornithe.ForgeEvents;
import pool.party.feral.utility.Chat;
import pool.party.feral.utility.ItemSearchIndex;
import pool.party.feral.utility.ItemSortScoring;
import pool.party.feral.utility.Utils;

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

    // Let Auto Toss reserve the inventory before planning any clicks this tick.
    @ForgeEvents.SubscribeEvent(priority = ForgeEvents.EventPriority.LOW)
    public void onPreUpdate(PreUpdateEvent event) {
        if (this.handledTick) return;
        this.handledTick = true;
        SurvivalInventoryScreen screen = openInventory();
        if (screen == null
                || AutoToss.ownsInventory()
                || ModuleManager.noReload != null && ModuleManager.noReload.ownsInventory()) {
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
                || ModuleManager.invWalk != null && !ModuleManager.invWalk.allowsVanillaMenuAutomation()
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

    /** InvManagerv1's one-pass player-inventory planner and tick clock. */
    private static final class InventoryOpenPass {
        static final int HOTBAR_SIZE = PlayerInventory.getHotbarSize();
        private static final int STORAGE_SIZE = 36;
        private static final int OUTSIDE = -999;
        private static final String CATEGORY = "@category:";
        private static final String TOOL = CATEGORY + "tool";
        private static final String[] FAMILIES = {"sword", "pickaxe", "axe", "shovel", "hoe", "shears", "bow"};

        private enum Phase {
            ARMOR,
            HOTBAR,
            DONE
        }

        private enum Kind {
            QUICK_MOVE,
            HOTBAR_SWAP,
            REPLACE_ARMOR
        }

        private final Random seed = new Random();
        private int randomA = this.seed.nextInt();
        private int randomB = this.seed.nextInt();
        private int randomC = this.seed.nextInt();
        private int randomD = this.seed.nextInt();
        private Phase phase;
        private int scan;
        private long processed;
        private Move move;
        private int step;
        private float timer;
        private float previousX, previousY;

        InventoryOpenPass() {
            if ((this.randomA | this.randomB | this.randomC | this.randomD) == 0) this.randomD = 1;
            this.reset();
        }

        void reset() {
            this.advance(Phase.ARMOR);
            this.timer = this.previousX = this.previousY = 0.0F;
        }

        void outsideInventory(float openingDelay, boolean randomize) {
            this.advance(Phase.ARMOR);
            this.timer = openingDelay * (randomize ? this.interval(1.0F, 1.5F) : 1.0F);
            // The script seeds Smart Speed with the coordinates of menu slot 13.
            this.previousX = 4.0F;
            this.previousY = 4.0F;
        }

        void interrupt() {
            if (this.step != 0) {
                // A manual click or correction takes ownership of the cursor.
                this.advance(Phase.DONE);
            } else {
                this.move = null;
            }
        }

        void stop() {
            this.advance(Phase.DONE);
        }

        boolean tick(
                PlayerMenu menu,
                PlayerInventory inventory,
                boolean equipArmor,
                boolean sortHotbar,
                InventoryItemListSetting[] priorities,
                boolean fallbacks,
                float speed,
                boolean smartSpeed,
                boolean randomize,
                boolean transactionsReady,
                ClickSink click) {
            if (this.phase == Phase.DONE || this.timer > 0.0F && --this.timer > 0.0F) return false;
            if (!transactionsReady) return false;
            ItemStack cursor = inventory.getCursorItem();
            if (this.step == 0 && cursor != null) return false;

            if (this.move != null) {
                Move planned = this.move;
                if (!planned.matches(menu, cursor, this.step)) {
                    this.interrupt();
                } else if (this.step == 1) {
                    if (!click.send(planned.target, 0, 0)) {
                        this.stop();
                        return true;
                    }
                    this.step = 2;
                    this.delay(this.previousX - 2.0F, this.previousY, speed, smartSpeed, randomize);
                    return true;
                } else if (this.step == 2) {
                    if (!click.send(OUTSIDE, 0, 0)) {
                        this.stop();
                        return true;
                    }
                    this.finishMove();
                } else {
                    if (!click.send(
                            planned.source,
                            planned.button,
                            planned.kind == Kind.REPLACE_ARMOR ? 0 : planned.kind == Kind.QUICK_MOVE ? 1 : 2)) {
                        this.stop();
                        return true;
                    }
                    this.processed |= 1L << this.scan;
                    if (this.phase == Phase.ARMOR) this.scan++;
                    if (planned.kind == Kind.REPLACE_ARMOR) {
                        this.step = 1;
                        this.delay(planned.target, speed, smartSpeed, randomize);
                        return true;
                    }

                    // Some full-menu quick-moves are legal but don't change anything. Don't retry forever.
                    if (this.phase == Phase.HOTBAR && planned.matches(menu, inventory.getCursorItem(), 0)) this.scan++;
                    this.finishMove();
                }
            }

            if (this.phase == Phase.DONE) return true;
            if (this.phase == Phase.ARMOR && !equipArmor) this.advance(Phase.HOTBAR);
            if (this.phase == Phase.HOTBAR) {
                if (sortHotbar) {
                    while (this.scan < HOTBAR_SIZE
                            && priorities[this.scan].getItems().isEmpty()) this.scan++;
                }
                if (!sortHotbar || this.scan == HOTBAR_SIZE) {
                    this.stop();
                    return true;
                }
            }

            // Share one fresh traversal across all remaining decisions before the next vanilla click.
            Snapshot snapshot = new Snapshot(inventory, this.phase == Phase.ARMOR ? this.scan : 4);
            if (this.phase == Phase.ARMOR) {
                while (this.scan < 4) {
                    Move planned = snapshot.armor(menu, this.scan);
                    if (planned != null) {
                        this.schedule(planned, speed, smartSpeed, randomize);
                        return true;
                    }
                    this.scan++;
                }
                this.advance(Phase.HOTBAR);
            }
            if (sortHotbar) {
                for (; this.scan < HOTBAR_SIZE; this.scan++) {
                    RowMatches matches = snapshot.firstMatch(priorities[this.scan].getItems(), fallbacks);
                    if (matches == null) continue;
                    Move planned = snapshot.hotbar(menu, this.scan, matches, this.processed);
                    if (planned != null) {
                        this.schedule(planned, speed, smartSpeed, randomize);
                        return true;
                    }
                    ItemStack original = snapshot.slots[this.scan];
                    if (original != null && Math.max(0, original.size) * snapshot.score(matches, this.scan) != 0) {
                        this.processed |= 1L << this.scan;
                    }
                }
            }
            this.stop();
            return true;
        }

        private void advance(Phase next) {
            this.phase = next;
            this.scan = 0;
            this.processed = 0L;
            this.finishMove();
        }

        private void finishMove() {
            this.move = null;
            this.step = 0;
        }

        private void schedule(Move planned, float speed, boolean smartSpeed, boolean randomize) {
            this.move = planned;
            this.delay(planned.source, speed, smartSpeed, randomize);
        }

        private void delay(int slot, float speed, boolean smartSpeed, boolean randomize) {
            // The unsigned coordinates and slot rows are from InvManagerv1's grid(), not rendered GUI offsets.
            if (slot <= 8) {
                this.delay(Integer.toUnsignedLong(slot - 5), 1.0F, speed, smartSpeed, randomize);
            } else {
                this.delay(slot / 9 + 3, slot % 9, speed, smartSpeed, randomize);
            }
        }

        private void delay(float x, float y, float speed, boolean smartSpeed, boolean randomize) {
            float amount = 4.0F / speed;
            if (smartSpeed) {
                double dx = x - this.previousX;
                double dy = y - this.previousY;
                amount *= Math.max((float) Math.sqrt(dx * dx + dy * dy) * 0.5F, 1.0F);
            }
            if (randomize) amount *= this.interval(1.0F, 1.25F);
            this.timer += amount;
            this.previousX = x;
            this.previousY = y;
        }

        private float interval(float low, float high) {
            int output = this.randomD + this.randomA;
            int rotated = Integer.rotateLeft(this.randomB ^ this.randomD, 11);
            int c = this.randomC ^ this.randomA;
            this.randomC = c ^ (this.randomB << 9);
            this.randomA ^= this.randomB ^ this.randomD;
            this.randomB ^= c;
            this.randomD = rotated;
            return (output >>> 8) * 0x1.0p-24F * (high - low) + low;
        }

        private static int toMenuSlot(int slot) {
            return slot < HOTBAR_SIZE ? slot + STORAGE_SIZE : slot;
        }

        @FunctionalInterface
        interface ClickSink {
            boolean send(int slot, int button, int mode);
        }

        private static final class Move {
            final Kind kind;
            final int source, target, button;
            final ItemStack expectedSource, expectedTarget;

            Move(Kind kind, PlayerMenu menu, int source, int target, int button) {
                this.kind = kind;
                this.source = source;
                this.target = target;
                this.button = button;
                this.expectedSource = ItemStack.copyOf(menu.getSlot(source).getItem());
                this.expectedTarget = ItemStack.copyOf(menu.getSlot(target).getItem());
            }

            boolean matches(PlayerMenu menu, ItemStack cursor, int step) {
                ItemStack sourceStack = menu.getSlot(this.source).getItem();
                ItemStack targetStack = menu.getSlot(this.target).getItem();
                if (step == 0) {
                    return cursor == null
                            && ItemStack.matches(this.expectedSource, sourceStack)
                            && ItemStack.matches(this.expectedTarget, targetStack);
                }
                return sourceStack == null
                        && (step == 1
                                ? ItemStack.matches(this.expectedSource, cursor)
                                        && ItemStack.matches(this.expectedTarget, targetStack)
                                : ItemStack.matches(this.expectedTarget, cursor)
                                        && ItemStack.matches(this.expectedSource, targetStack));
            }
        }

        private static final class RowMatches {
            final long slots;
            final long categorySlots;

            RowMatches(long slots, long categorySlots) {
                this.slots = slots;
                this.categorySlots = categorySlots;
            }
        }

        private static final class Snapshot {
            final ItemStack[] slots = new ItemStack[STORAGE_SIZE];
            private final long occupied;
            private final boolean emptyMain;
            private int[] bestArmorSlot, bestArmorScore;
            private Map<String, Long> rowMasks;
            private int[] categoryScores;

            Snapshot(PlayerInventory inventory, int firstArmorSlot) {
                long occupied = 0L;
                for (int i = 0; i < this.slots.length; i++) {
                    ItemStack stack = this.slots[i] = inventory.getItem(i);
                    if (stack == null) continue;
                    occupied |= 1L << i;
                    if (firstArmorSlot < 4 && stack.getItem() instanceof ArmorItem) {
                        int type = ((ArmorItem) stack.getItem()).slot;
                        if (type >= firstArmorSlot) this.recordArmor(stack, type, i);
                    }
                }
                this.occupied = occupied;
                this.emptyMain = (occupied >>> HOTBAR_SIZE) != (1L << (STORAGE_SIZE - HOTBAR_SIZE)) - 1L;
            }

            private void recordArmor(ItemStack stack, int type, int slot) {
                int score = armorScore(stack);
                if (score == 0) return;
                if (this.bestArmorScore == null) {
                    this.bestArmorScore = new int[4];
                    this.bestArmorSlot = new int[4];
                }
                if (Integer.compareUnsigned(score, this.bestArmorScore[type]) > 0) {
                    this.bestArmorScore[type] = score;
                    this.bestArmorSlot[type] = slot;
                }
            }

            Move armor(PlayerMenu menu, int slot) {
                if (this.bestArmorScore == null || this.bestArmorScore[slot] == 0) return null;
                int target = 5 + slot;
                ItemStack equipped = menu.getSlot(target).getItem();
                int best = this.bestArmorSlot[slot];
                if (Integer.compareUnsigned(this.bestArmorScore[slot], armorScore(equipped)) <= 0) return null;
                if (equipped == null) return new Move(Kind.QUICK_MOVE, menu, toMenuSlot(best), target, 0);
                if (best < HOTBAR_SIZE) return new Move(Kind.HOTBAR_SWAP, menu, target, toMenuSlot(best), best);
                return new Move(Kind.REPLACE_ARMOR, menu, best, target, 0);
            }

            RowMatches firstMatch(List<String> rows, boolean fallbacks) {
                if (this.occupied == 0L) return null;
                for (String row : rows) {
                    if (row == null || row.isEmpty()) continue;
                    long direct = this.matchMask(row);
                    String family = fallbacks ? familyOf(row) : null;
                    long alternate = family == null ? 0L : this.matchMask(family) & ~direct;
                    // Earlier processed destinations still count when choosing the highest applicable row.
                    long matches = direct | alternate;
                    if (matches != 0L) return new RowMatches(matches, row.startsWith(CATEGORY) ? matches : alternate);
                }
                return null;
            }

            private long matchMask(String row) {
                if (this.rowMasks == null) this.rowMasks = new HashMap<>();
                Long cached = this.rowMasks.get(row);
                if (cached != null) return cached;
                long matches = 0L;
                Predicate<ItemStack> matcher = matcher(row);
                if (matcher != null) {
                    for (long remaining = this.occupied; remaining != 0L; remaining &= remaining - 1L) {
                        int slot = Long.numberOfTrailingZeros(remaining);
                        if (matcher.test(this.slots[slot])) matches |= 1L << slot;
                    }
                }
                this.rowMasks.put(row, matches);
                return matches;
            }

            int score(RowMatches matches, int slot) {
                long bit = 1L << slot;
                if ((matches.slots & bit) == 0L) return 0;
                if ((matches.categorySlots & bit) == 0L) return selectionScore(this.slots[slot], false);
                // A stack's category score is the same for all matching categories.
                if (this.categoryScores == null) this.categoryScores = new int[STORAGE_SIZE];
                int score = this.categoryScores[slot];
                if (score == 0) this.categoryScores[slot] = score = selectionScore(this.slots[slot], true);
                return score;
            }

            Move hotbar(PlayerMenu menu, int target, RowMatches matches, long processed) {
                ItemStack original = this.slots[target];
                int count = original == null ? 0 : Math.max(0, original.size);
                int max = original == null ? 0 : original.getMaxSize();
                int originalScore = this.score(matches, target);
                int best = target;
                int bestScore = count * originalScore;
                boolean merge = false;
                // A zero-score candidate could never win, including the unsigned merge check.
                long candidates = matches.slots & ~(processed | 1L << target);
                for (long remaining = candidates; remaining != 0L; remaining &= remaining - 1L) {
                    int i = Long.numberOfTrailingZeros(remaining);
                    ItemStack candidate = this.slots[i];
                    int combined = 0;
                    // Vanilla needs matching full tags, not just the script wrapper's name and enchantment list.
                    if (originalScore != 0
                            && count < max
                            && candidate.size < max
                            && ItemStack.matchesItem(original, candidate)
                            && ItemStack.matchesNbt(original, candidate)) {
                        combined = Math.min(max, count + candidate.size) * originalScore;
                    }
                    int score = this.score(matches, i) * candidate.size;
                    boolean quickMove = Integer.compareUnsigned(score - 1, combined) < 0;
                    if (quickMove) score = combined;
                    if (Integer.compareUnsigned(bestScore, score) < 0
                            && (i >= HOTBAR_SIZE || this.emptyMain || !quickMove)) {
                        best = i;
                        bestScore = score;
                        merge = quickMove;
                    }
                }
                return best == target
                        ? null
                        : new Move(
                                merge ? Kind.QUICK_MOVE : Kind.HOTBAR_SWAP,
                                menu,
                                toMenuSlot(best),
                                toMenuSlot(target),
                                merge ? 0 : target);
            }
        }

        static int armorScore(ItemStack stack) {
            if (stack == null || !(stack.getItem() instanceof ArmorItem)) return 0;
            ArmorItem armor = (ArmorItem) stack.getItem();
            float other = 0.0F;
            float protection = 0.0F;
            NbtList tags = stack.getEnchantments();
            for (int i = 0; tags != null && i < tags.size(); i++) {
                NbtCompound tag = tags.getCompound(i);
                int id = tag.getShort("id") & 0xFFFF;
                int level = tag.getShort("lvl");
                if (level < 0) continue;
                if (id >= 1 && id <= 4) {
                    other = (float) (level * 0.1 + other);
                } else if (id == 0) {
                    int quantized = Math.min(25, (int) ((level * level + 6) * 0.75 / 3.0));
                    protection = ((quantized >>> 1) + ((quantized + 1) & 62)) * 0.5F;
                }
            }
            float combined = (float) (1.0 - (1.0 - (other + protection) * 0.04) * (1.0 - armor.protection * 0.04));
            return (int) (combined * 1000.0F);
        }

        private static int selectionScore(ItemStack stack, boolean category) {
            int max = stack.getMaxDamage();
            // The script wrapper exposes raw durability, including for stacks with the Unbreakable tag.
            double durability =
                    max > 0 ? (double) Math.max(0, Math.min(max, max - stack.getDamage())) / max / 1000.0 : 0.0;
            double quality = category ? categoryQuality(stack, durability) : 0.0;
            return (int) Math.min(
                    2_000_000_000L, Math.round(Math.max(0.0, quality) * 1000.0) + 1 + Math.round(durability * 1000.0));
        }

        private static Predicate<ItemStack> matcher(String row) {
            if (row.startsWith("@")) return ItemSearchIndex.getCategoryMatcher(row);
            String id = ItemSearchIndex.getRegistryId(row);
            if (id == null) id = row;
            if (id.indexOf(':') < 0) id = "minecraft:" + id;
            Item item = ItemSearchIndex.getItemForName(id);
            // Require the same canonical ID even if the registry lookup normalizes a name.
            if (!id.equals(ItemSearchIndex.getRegistryId(item))) return null;
            if (ItemSearchIndex.isWildcard(row)) return stack -> stack.getItem() == item;
            int separator = row.indexOf(':', row.indexOf(':') + 1);
            if (separator >= 0) {
                try {
                    int meta = Integer.parseInt(row.substring(separator + 1));
                    if (meta >= 0) return stack -> stack.getItem() == item && stack.getMetadata() == meta;
                } catch (NumberFormatException ignored) {
                    // The script treats malformed metadata as unspecified.
                }
            }
            return stack -> stack.getItem() == item && (stack.getMetadata() == 0 || stack.getMaxDamage() > 0);
        }

        private static double categoryQuality(ItemStack stack, double durability) {
            Item item = stack.getItem();
            if (item instanceof SwordItem) {
                return 3.0
                        + ((SwordItem) item).getAttackDamage()
                        + EnchantmentHelper.getLevel(Enchantment.SHARPNESS.id, stack) * 1.25
                        + EnchantmentHelper.getLevel(Enchantment.FIRE_ASPECT.id, stack) * 4.0
                        + EnchantmentHelper.getLevel(Enchantment.KNOCKBACK.id, stack) * 0.1
                        + durability;
            }
            if (item instanceof PickaxeItem) return Utils.getEfficiency(stack, Blocks.STONE) + durability;
            if (item instanceof AxeItem) return Utils.getEfficiency(stack, Blocks.LOG) + durability;
            if (item instanceof ShovelItem) return Utils.getEfficiency(stack, Blocks.DIRT) + durability;
            if (item instanceof ShearsItem) return Utils.getEfficiency(stack, Blocks.WEB) + durability;
            if (item instanceof HoeItem) return stack.getMaxDamage() + durability;
            if (item instanceof BowItem) {
                return ItemSortScoring.getBowDamage(stack)
                        + EnchantmentHelper.getLevel(Enchantment.PUNCH.id, stack) * 0.15
                        + durability;
            }
            return 0.0;
        }

        private static String familyOf(String row) {
            if (row.startsWith(CATEGORY)) {
                String kind = row.substring(CATEGORY.length());
                for (int i = 1; i < 6; i++) {
                    if (FAMILIES[i].equals(kind)) return TOOL;
                }
            } else if (!row.startsWith("@") && !ItemSearchIndex.isWildcard(row)) {
                String id = ItemSearchIndex.getRegistryId(row);
                String path = id == null ? row : id.substring(id.indexOf(':') + 1);
                for (String family : FAMILIES) {
                    if (path.contains(family) || family.equals("shovel") && path.contains("spade")) {
                        return CATEGORY + family;
                    }
                }
            }
            return null;
        }
    }
}
