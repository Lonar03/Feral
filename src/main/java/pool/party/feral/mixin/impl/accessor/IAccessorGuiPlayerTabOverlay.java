package pool.party.feral.mixin.impl.accessor;

import net.minecraft.client.gui.overlay.PlayerTabOverlay;
import net.minecraft.text.Text;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import pool.party.feral.platform.ornithe.ForgeEvents;

@ForgeEvents.SideOnly(ForgeEvents.Side.CLIENT)
@Mixin(PlayerTabOverlay.class)
public interface IAccessorGuiPlayerTabOverlay {
    @Accessor("header")
    Text getHeader();

    @Accessor("footer")
    Text getFooter();
}
