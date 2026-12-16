package pool.party.feral.utility;

import java.util.Arrays;
import java.util.function.Predicate;
import net.minecraft.block.Block;
import net.minecraft.block.Blocks;
import net.minecraft.entity.living.player.PlayerInventory;
import net.minecraft.inventory.menu.InventoryMenu;
import net.minecraft.item.BlockItem;
import net.minecraft.item.DyeColor;
import net.minecraft.item.ItemStack;

/**
 * Client-thread inventory observations shared by render callbacks. A tick, an applied inventory
 * packet or a predicted local interaction ends the current view. Gameplay decisions use live slots.
 */
public final class RenderInventory implements IMinecraftInstance {
    private static long revision;
    private static PlayerInventory inventory;
    private static InventoryMenu menu;
    private static boolean rendering;
    private static final ItemStack[] blocks = new ItemStack[PlayerInventory.getHotbarSize()];
    private static int blockSlots;
    private static long blockRevision = -1;
    private static DyeColor firstWool;

    private RenderInventory() {}

    public static void setRendering(boolean active) {
        rendering = active;
    }

    public static boolean isRendering() {
        return rendering;
    }

    public static void invalidate() {
        inventory = null;
        menu = null;
    }

    public static void clear() {
        invalidate();
        Arrays.fill(blocks, null);
        firstWool = null;
        blockSlots = 0;
        blockRevision = -1;
    }

    public static long revision() {
        // A non-render query must neither reuse nor publish values across gameplay actions.
        if (!rendering) {
            invalidate();
            return ++revision;
        }
        if (inventory != mc.player.inventory || menu != mc.player.menu) {
            inventory = mc.player.inventory;
            menu = mc.player.menu;
            revision++;
        }
        return revision;
    }

    // Only build the index if a block overlay is actually drawing. Keep slot order and let
    // each counter apply its own rules (including live block bounds and synchronized sizes).
    private static int blockSlots() {
        if (blockRevision == revision()) return blockSlots;
        blockRevision = revision;
        blockSlots = 0;
        firstWool = null;
        for (int slot = 0; slot < blocks.length; slot++) {
            ItemStack stack = mc.player.inventory.getItem(slot);
            blocks[slot] = null;
            if (stack == null || !(stack.getItem() instanceof BlockItem)) continue;
            // Wool Wars accepts the first wool even if the stack has just reached zero.
            if (firstWool == null && ((BlockItem) stack.getItem()).getBlock() == Blocks.WOOL) {
                firstWool = DyeColor.byId(stack.getMetadata());
            }
            if (stack.size > 0) {
                blocks[slot] = stack;
                blockSlots |= 1 << slot;
            }
        }
        return blockSlots;
    }

    public static DyeColor woolColor() {
        blockSlots();
        return firstWool;
    }

    /** Filter by stable block type once per revision, then recheck mutable bounds on each draw. */
    public static int matchingSlots(Predicate<Block> matches) {
        int result = 0;
        for (int slots = blockSlots(); slots != 0; slots &= slots - 1) {
            int slot = Integer.numberOfTrailingZeros(slots);
            if (matches.test(((BlockItem) blocks[slot].getItem()).getBlock())) result |= 1 << slot;
        }
        return result;
    }

    public static int countBlocks(BlockCounter counter) {
        return countBlocks(blockSlots(), counter);
    }

    public static int countBlocks(int slots, BlockCounter counter) {
        int total = 0;
        for (; slots != 0; slots &= slots - 1) {
            int slot = Integer.numberOfTrailingZeros(slots);
            total += counter.count(slot, blocks[slot]);
        }
        return total;
    }

    @FunctionalInterface
    public interface BlockCounter {
        int count(int slot, ItemStack stack);
    }
}
