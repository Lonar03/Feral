package pool.party.feral.mixin.impl.accessor;

import net.minecraft.client.gui.GameGui;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import pool.party.feral.platform.ornithe.ForgeEvents;

@ForgeEvents.SideOnly(ForgeEvents.Side.CLIENT)
@Mixin(GameGui.class)
public interface IAccessorGuiIngame {
    @Accessor("overlayMessage")
    String getRecordPlaying();

    @Accessor("title")
    String getDisplayedTitle();

    @Accessor("subtitle")
    String getDisplayedSubTitle();
}
