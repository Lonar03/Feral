package pool.party.feral.mixin.impl.accessor;

import net.minecraft.client.Mouse;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import pool.party.feral.platform.ornithe.ForgeEvents;

@ForgeEvents.SideOnly(ForgeEvents.Side.CLIENT)
@Mixin(Mouse.class)
public interface IAccessorMouseHelper {
    @Accessor("x")
    int getDeltaX();

    @Accessor("y")
    int getDeltaY();
}
