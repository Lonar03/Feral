package pool.party.feral.mixin.impl.accessor;

import java.util.List;
import net.minecraft.client.render.PostChain;
import net.minecraft.client.render.PostPass;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import pool.party.feral.platform.ornithe.ForgeEvents;

@ForgeEvents.SideOnly(ForgeEvents.Side.CLIENT)
@Mixin(PostChain.class)
public interface IAccessorShaderGroup {
    @Accessor("passes")
    List<PostPass> getListShaders();
}
