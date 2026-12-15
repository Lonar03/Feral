package pool.party.feral.mixin.impl.client;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.block.state.BlockState;
import net.minecraft.entity.living.player.PlayerEntity;
import net.minecraft.item.BlockItem;
import net.minecraft.item.ItemStack;
import net.minecraft.item.PlaceableItem;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import pool.party.feral.module.ModuleManager;
import pool.party.feral.module.impl.player.BedDefense;

@Mixin({BlockItem.class, PlaceableItem.class})
public abstract class MixinBlockItem {
    @WrapOperation(
            method = "useOn",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lnet/minecraft/world/World;setBlockState(Lnet/minecraft/util/math/BlockPos;Lnet/minecraft/block/state/BlockState;I)Z"))
    private boolean feral$recordDefensePlacement(
            World world,
            BlockPos pos,
            BlockState state,
            int flags,
            Operation<Boolean> original,
            ItemStack stack,
            PlayerEntity player) {
        boolean placed = original.call(world, pos, state, flags);
        BedDefense defense = ModuleManager.bedDefense;
        if (placed && world.isClient && defense != null && defense.isRecording()) {
            defense.recordPlacedBlock(world, player, pos, state.getBlock());
        }
        if (placed && world.isClient && ModuleManager.waterHelper != null) {
            ModuleManager.waterHelper.recordPlacedBlock(player, pos);
        }
        return placed;
    }
}
