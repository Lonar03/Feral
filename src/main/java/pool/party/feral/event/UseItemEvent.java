package pool.party.feral.event;

import net.minecraft.item.ItemStack;
import pool.party.feral.platform.ornithe.ForgeEvents;

@ForgeEvents.Cancelable
public class UseItemEvent extends ForgeEvents.Event {
    public ItemStack usedItemStack;

    public UseItemEvent(ItemStack usedItemStack) {
        this.usedItemStack = usedItemStack;
    }
}
