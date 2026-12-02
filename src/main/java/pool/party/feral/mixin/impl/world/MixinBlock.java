package pool.party.feral.mixin.impl.world;

import java.util.List;
import net.minecraft.block.Block;
import net.minecraft.block.Blocks;
import net.minecraft.block.ColoredBlock;
import net.minecraft.block.state.BlockState;
import net.minecraft.entity.Entity;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.world.World;
import net.minecraft.world.WorldView;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import pool.party.feral.event.CollisionEvent;
import pool.party.feral.module.ModuleManager;
import pool.party.feral.module.impl.minigames.BedWars;
import pool.party.feral.platform.ornithe.ForgeEvents;

@Mixin(Block.class)
public abstract class MixinBlock {
    // Ignore Block: the crosshair goes through every block it ignores (ZombieCat: isCollidable).
    @Inject(method = "canRayTrace()Z", at = @At("HEAD"), cancellable = true)
    private void feral$ignoreBlockRayTrace(CallbackInfoReturnable<Boolean> cir) {
        if (ModuleManager.ignoreBlock != null && ModuleManager.ignoreBlock.shouldIgnore((Block) (Object) this)) {
            cir.setReturnValue(false);
        }
    }

    // Bed Wars height overlay (ported from Meowtils via Meower): recolors wool at/above the build limit. Runs on the
    // chunk builder threads, so it only reads two volatile statics that BedWars sets on the client thread.
    @Inject(
            method =
                    "resolveVirtualProperties(Lnet/minecraft/block/state/BlockState;Lnet/minecraft/world/WorldView;Lnet/minecraft/util/math/BlockPos;)Lnet/minecraft/block/state/BlockState;",
            at = @At("HEAD"),
            cancellable = true)
    private void feral$heightWoolOverlay(
            BlockState state, WorldView world, BlockPos pos, CallbackInfoReturnable<BlockState> cir) {
        int limit = BedWars.woolOverlayHeight;
        if (limit > 0 && (Object) this == Blocks.WOOL && pos.getY() >= limit - 1) {
            cir.setReturnValue(state.set(ColoredBlock.COLOR, BedWars.woolOverlayColor));
        }
    }

    @Shadow
    public abstract Box getCollisionShape(World var1, BlockPos var2, BlockState var3);

    @Overwrite
    public void addCollisions(
            World worldIn, BlockPos pos, BlockState state, Box mask, List<Box> list, Entity collidingEntity) {
        Box axisalignedbb = this.getCollisionShape(worldIn, pos, state);
        CollisionEvent event = new CollisionEvent(pos, (Block) (Object) this, axisalignedbb);
        ForgeEvents.MinecraftForge.EVENT_BUS.post(event);
        axisalignedbb = event.boundingBox;
        if (axisalignedbb != null && mask.intersects(axisalignedbb)) {
            list.add(axisalignedbb);
        }
    }
}
