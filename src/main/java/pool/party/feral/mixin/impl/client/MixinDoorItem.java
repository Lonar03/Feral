package pool.party.feral.mixin.impl.client;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.block.Block;
import net.minecraft.entity.living.player.PlayerEntity;
import net.minecraft.item.DoorItem;
import net.minecraft.item.ItemStack;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.world.World;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import pool.party.feral.module.ModuleManager;
import pool.party.feral.module.impl.player.BedDefense;

@Mixin(DoorItem.class)
public abstract class MixinDoorItem {
    @WrapOperation(
            method = "useOn",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lnet/minecraft/item/DoorItem;place(Lnet/minecraft/world/World;Lnet/minecraft/util/math/BlockPos;Lnet/minecraft/util/math/Direction;Lnet/minecraft/block/Block;)V"))
    private void feral$recordDefensePlacement(
            World world,
            BlockPos pos,
            Direction facing,
            Block block,
            Operation<Void> original,
            ItemStack stack,
            PlayerEntity player) {
        original.call(world, pos, facing, block);
        BedDefense defense = ModuleManager.bedDefense;
        if (world.isClient
                && defense != null
                && defense.isRecording()
                && world.getBlockState(pos).getBlock() == block) {
            defense.recordPlacedBlock(world, player, pos, block);
        }
    }
}
