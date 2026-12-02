package pool.party.feral.mixin.impl.accessor;

import net.minecraft.item.FoodItem;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import pool.party.feral.platform.ornithe.ForgeEvents;

@ForgeEvents.SideOnly(ForgeEvents.Side.CLIENT)
@Mixin(FoodItem.class)
public interface IAccessorItemFood {
    @Accessor("alwaysEdible")
    boolean getAlwaysEdible();
}
