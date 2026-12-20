package pool.party.feral.module.impl.player;

import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.screen.game.inventory.ChestScreen;
import net.minecraft.inventory.menu.ChestMenu;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.resource.Identifier;
import net.minecraft.text.StringUtils;
import org.lwjgl.input.Mouse;
import pool.party.feral.event.PreUpdateEvent;
import pool.party.feral.module.Module;
import pool.party.feral.module.setting.impl.ButtonSetting;
import pool.party.feral.module.setting.impl.DescriptionSetting;
import pool.party.feral.module.setting.impl.GroupSetting;
import pool.party.feral.module.setting.impl.ItemListSetting;
import pool.party.feral.module.setting.impl.KeySetting;
import pool.party.feral.module.setting.impl.SliderSetting;
import pool.party.feral.platform.ornithe.ForgeEvents;
import pool.party.feral.utility.Utils;

public class ChestManager extends Module {
    private static final String[] MODES = {"None", "Steal", "Deposit", "Both", "Separate"};
    private static final int STEAL = 1, DEPOSIT = 2, BOTH = 3, SEPARATE = 4;
    private static final Set<String> RESOURCES = new HashSet<>(Arrays.asList(("diamond emerald quartz redstone "
                    + "lapis_lazuli amethyst_shard netherite_scrap ancient_debris iron_block gold_block diamond_block "
                    + "emerald_block coal_block lapis_block quartz_block redstone_block netherite_block")
            .split(" ")));

    private final Transfer deposit, steal;
    private final ButtonSetting hotbar, oresOnly, remember;
    private final SliderSetting blacklist, rememberTime;
    private final ItemListSetting sharedList, stealList, depositList;
    private final KeySetting bypassKey;

    private final ArrayDeque<Integer> slots = new ArrayDeque<>();
    private ChestMenu chest;
    private Transfer active, pending;
    private boolean bypass;
    private long expiresAt, nextAt;
    private Screen scrollScreen;
    private volatile int horizontalWheel;

    public ChestManager() {
        super("Chest Manager", Module.category.player);
        this.registerSetting(new DescriptionSetting("Scroll up to deposit / down to steal"));
        this.deposit = new Transfer("Deposit");
        this.registerSetting(this.hotbar = new ButtonSetting(this.deposit.group, "Hotbar", true));
        this.steal = new Transfer("Steal");

        GroupSetting filter = new GroupSetting("Filter");
        this.registerSetting(filter);
        this.registerSetting(this.oresOnly = new ButtonSetting(filter, "Ores only", true));
        this.registerSetting(this.blacklist = new SliderSetting(filter, "Blacklist", 0, MODES));
        this.registerSetting(this.sharedList = new ItemListSetting(filter, "Blacklisted items"));
        this.registerSetting(this.stealList = new ItemListSetting(filter, "Steal blacklist"));
        this.registerSetting(this.depositList = new ItemListSetting(filter, "Deposit blacklist"));
        this.registerSetting(this.bypassKey = new KeySetting(filter, "Bypass key", 0));
        this.registerSetting(this.remember = new ButtonSetting(filter, "Remember outside chest", true));
        this.registerSetting(this.rememberTime = new SliderSetting(filter, "Remember time", "ms", 1200, 100, 5000, 50));
    }

    private final class Transfer {
        final GroupSetting group;
        final SliderSetting delay, randomization;
        final ButtonSetting close;

        Transfer(String name) {
            registerSetting(this.group = new GroupSetting(name));
            registerSetting(this.delay = new SliderSetting(this.group, "Delay", " ticks", 1, 0, 10, 1));
            registerSetting(this.randomization = new SliderSetting(this.group, "Randomization", "%", 10, 0, 100, 1));
            registerSetting(this.close = new ButtonSetting(this.group, "Close after use", false));
        }

        int interval() {
            int ms = (int) this.delay.getInput() * 50;
            int spread = (int) Math.round(ms * this.randomization.getInput() / 100);
            return spread == 0 ? ms : ms + Utils.randomizeInt(-spread, spread);
        }
    }

    @Override
    public void guiUpdate() {
        boolean filter = !this.oresOnly.isToggled();
        boolean separate = this.blacklist.is(SEPARATE);
        this.blacklist.setVisible(filter, this);
        this.sharedList.setVisible(filter && !this.blacklist.is(0) && !separate, this);
        this.stealList.setVisible(filter && separate, this);
        this.depositList.setVisible(filter && separate, this);
        this.rememberTime.setVisible(this.remember.isToggled(), this);
    }

    @Override
    public void onDisable() {
        this.reset();
    }

    @ForgeEvents.SubscribeEvent
    public void onWorldUnload(ForgeEvents.WorldEvent.Unload event) {
        this.reset();
    }

    private void reset() {
        this.horizontalWheel = 0;
        this.scrollScreen = null;
        this.chest = null;
        this.active = this.pending = null;
        this.slots.clear();
    }

    @ForgeEvents.SubscribeEvent
    public void onMouse(ForgeEvents.MouseEvent event) {
        if (event.button == -1 && mc.screen == null) this.handleScroll(event.dwheel, false);
    }

    // Pylon polls input after pumping SDL events. Check the configured bind on the client tick,
    // and only use the gesture on the screen that received it.
    public void captureHorizontalWheel(float delta) {
        if (delta == 0 || !this.isEnabled()) return;
        this.scrollScreen = mc.screen;
        this.horizontalWheel = delta > 0 ? 120 : -120;
    }

    @ForgeEvents.SubscribeEvent
    public void onClientTick(ForgeEvents.TickEvent.ClientTickEvent event) {
        if (event.phase != ForgeEvents.TickEvent.Phase.START || this.horizontalWheel == 0) return;
        int wheel = this.horizontalWheel;
        Screen screen = this.scrollScreen;
        this.horizontalWheel = 0;
        this.scrollScreen = null;
        if (screen == mc.screen) this.handleScroll(wheel, true);
    }

    @ForgeEvents.SubscribeEvent
    public void onChestMouse(ForgeEvents.GuiScreenEvent.MouseInputEvent.Pre event) {
        if (!(event.gui instanceof ChestScreen) || event.gui != mc.screen) return;
        this.handleScroll(Mouse.getEventDWheel(), false);
    }

    private void handleScroll(int wheel, boolean horizontal) {
        if (wheel == 0) return;
        boolean bypass = this.bypassKey.isPressedForScroll(wheel);
        if (horizontal && !bypass) return;
        Transfer direction = wheel > 0 ? this.deposit : this.steal;
        if (mc.screen == null) {
            if (!this.remember.isToggled() || !Utils.nullCheck()) return;
            this.reset();
            this.pending = direction;
            this.bypass = bypass;
            this.expiresAt = Minecraft.getTime() + (long) this.rememberTime.getInput();
            return;
        }
        ChestMenu menu = openChest();
        if (menu == null) return;
        if (menu == this.chest && this.active != null) {
            // Extra notches in the same gesture must not cancel a scheduled close.
            if (direction == this.active && (!bypass || this.bypass)) return;
            if (!bypass && direction != this.active && !this.slots.isEmpty() && Math.abs(wheel) < 240) {
                this.reset();
                return;
            }
        }
        this.chest = menu;
        this.pending = null;
        this.bypass = bypass;
        this.start(direction);
    }

    private ChestMenu openChest() {
        if (!(mc.screen instanceof ChestScreen)
                || !Utils.nullCheck()
                || mc.interactionManager == null
                || !(mc.player.menu instanceof ChestMenu)
                || ((ChestScreen) mc.screen).menu != mc.player.menu) return null;
        ChestMenu menu = (ChestMenu) mc.player.menu;
        if (menu == this.chest) return menu;
        int size = menu.getChest().getSize();
        if (size != 27 && size != 54) return null;
        String title = StringUtils.stripFormatting(
                        menu.getChest().getDisplayName().getString())
                .trim();
        return title.isEmpty() || title.toLowerCase(Locale.ROOT).contains("chest") ? menu : null;
    }

    @ForgeEvents.SubscribeEvent
    public void onPreUpdate(PreUpdateEvent event) {
        // Check a remembered scroll only when a chest opens.
        if (this.chest == null && (this.pending == null || !(mc.screen instanceof ChestScreen))) return;
        long now = Minecraft.getTime();
        ChestMenu menu = this.openChest();
        if (menu == null
                || this.chest != null && this.chest != menu
                || this.pending != null && (!this.remember.isToggled() || now > this.expiresAt)) {
            this.reset();
            return;
        }
        if (this.chest == null) {
            this.chest = menu;
            this.nextAt = now + 150;
            this.expiresAt = now + 1000;
            return;
        }
        if (mc.player.inventory.getCursorItem() != null) {
            if (this.active != null && this.slots.isEmpty()) this.reset();
            return;
        }
        if (this.pending != null) {
            if (now < this.nextAt) return;
            this.start(this.pending);
            if (this.active == null) return;
        }
        // Keep the direction through the grace period, bound to this exact menu.
        if (this.slots.isEmpty()) {
            if (now < this.nextAt) return;
            this.reset();
            KeepInventory.closeCurrentMenu();
            return;
        }
        // Allow 5 ms for tick jitter so a one-tick delay doesn't routinely take two.
        if (now + 5 < this.nextAt) return;
        while (!this.slots.isEmpty()) {
            int slot = this.slots.removeFirst();
            if (!this.eligible(this.chest.getSlot(slot).getItem(), this.active)) continue;
            mc.interactionManager.clickSlot(this.chest.networkId, slot, 0, 1, mc.player);
            if (this.slots.isEmpty()) break;
            int delay = this.active.interval();
            if (delay > 0) {
                this.nextAt = Minecraft.getTime() + delay;
                return;
            }
        }
        if (this.active.close.isToggled()) this.nextAt = Minecraft.getTime() + 150;
        else this.reset();
    }

    private void start(Transfer direction) {
        this.slots.clear();
        int size = this.chest.getChest().getSize();
        if (direction == this.deposit) {
            // Chest menus store the hotbar after the 27 inventory slots. Deposit it first.
            if (this.bypass || this.hotbar.isToggled()) this.enqueue(size + 27, size + 36, direction);
            this.enqueue(size, size + 27, direction);
        } else if (!this.enqueue(0, size, direction) && this.pending != null) {
            // Only a completely empty chest may still be waiting for its initial contents.
            return;
        }
        this.pending = null;
        this.active = direction;
        this.nextAt = 0;
        if (this.slots.isEmpty()) this.reset();
    }

    private boolean enqueue(int from, int to, Transfer direction) {
        boolean hasContents = false;
        for (int slot = from; slot < to; slot++) {
            ItemStack stack = this.chest.getSlot(slot).getItem();
            if (stack == null) continue;
            hasContents = true;
            if (this.eligible(stack, direction)) this.slots.addLast(slot);
        }
        return hasContents;
    }

    private boolean eligible(ItemStack stack, Transfer direction) {
        if (stack == null || stack.size <= 0) return false;
        if (this.bypass) return true;
        if (this.oresOnly.isToggled()) return isOre(stack);
        boolean depositing = direction == this.deposit;
        ItemListSetting list = this.sharedList;
        if (this.blacklist.is(SEPARATE)) list = depositing ? this.depositList : this.stealList;
        else if (!this.blacklist.is(BOTH) && !this.blacklist.is(depositing ? DEPOSIT : STEAL)) return true;
        if (list.matches(stack)) return false;
        // Older ScrollChest profiles also allowed typed names instead of picker IDs.
        String display = null;
        for (String entry : list.getItems()) {
            if (entry.indexOf(':') >= 0 || entry.trim().isEmpty()) continue;
            if (display == null) display = displayName(stack);
            String text = entry.trim().toLowerCase(Locale.ROOT);
            if (display.contains(text) || itemPath(stack).contains(text)) return false;
        }
        return true;
    }

    private static String displayName(ItemStack stack) {
        return StringUtils.stripFormatting(stack.getHoverName()).toLowerCase(Locale.ROOT);
    }

    private static String itemPath(ItemStack stack) {
        Identifier id = (Identifier) Item.REGISTRY.getKey(stack.getItem());
        return id == null ? "" : id.getPath();
    }

    private static boolean isOre(ItemStack stack) {
        String name = itemPath(stack);
        return RESOURCES.contains(name)
                || name.contains("ore")
                || name.contains("ingot")
                || name.contains("nugget")
                || name.startsWith("raw_")
                || name.equals("coal") && stack.getMetadata() == 0
                || name.equals("dye") && stack.getMetadata() == 4
                || displayName(stack).contains(" ore");
    }
}
