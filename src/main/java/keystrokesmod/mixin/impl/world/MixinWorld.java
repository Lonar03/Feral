package keystrokesmod.mixin.impl.world;

import keystrokesmod.module.ModuleManager;
import keystrokesmod.module.impl.combat.Displace;
import keystrokesmod.utility.SharedBlockHighlightCache;
import keystrokesmod.utility.WorldEntityScan.MembershipVersion;
import net.minecraft.block.state.BlockState;
import net.minecraft.entity.Entity;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(World.class)
public class MixinWorld implements MembershipVersion {
    @Unique
    private long feral$entityMembershipVersion;

    @Override
    public long feral$getEntityMembershipVersion() {
        return this.feral$entityMembershipVersion;
    }

    // Normal joins/leaves (including bulk loading, unloads and the client script APIs) notify after
    // changing the list. Invalidate before world listeners can run in response to the notification.
    @Inject(
            method = {"notifyEntityAdded", "notifyEntityRemoved"},
            at = @At("HEAD"))
    private void feral$entityMembershipChanged(Entity entity, CallbackInfo info) {
        this.feral$invalidateEntityMembership();
    }

    // This vanilla insertion path skips the normal add notification.
    @Inject(method = "addEntityAlways", at = @At("RETURN"))
    private void feral$entityAddedAlways(Entity entity, CallbackInfo info) {
        this.feral$invalidateEntityMembership();
    }

    @Unique
    private void feral$invalidateEntityMembership() {
        if (((World) (Object) this).isClient) {
            this.feral$entityMembershipVersion++;
        }
    }

    @Inject(
            method = "setBlockState(Lnet/minecraft/util/math/BlockPos;Lnet/minecraft/block/state/BlockState;I)Z",
            at = @At("RETURN"))
    private void feral$invalidateVoidBlock(
            BlockPos pos, BlockState state, int flags, CallbackInfoReturnable<Boolean> info) {
        if (info.getReturnValueZ()) {
            World world = (World) (Object) this;
            if (world.isClient) SharedBlockHighlightCache.get().updateWater(world, pos);
            this.feral$invalidateVoidTerrain(pos.getX(), pos.getY(), pos.getZ(), pos.getX(), pos.getY(), pos.getZ());
        }
    }

    @Inject(method = "notifyRegionChanged(IIIIII)V", at = @At("RETURN"))
    private void feral$invalidateVoidChunks(int x1, int y1, int z1, int x2, int y2, int z2, CallbackInfo info) {
        if (y1 == 0 && y2 >= 255) {
            World world = (World) (Object) this;
            if (world.isClient) SharedBlockHighlightCache.get().invalidateWater(world, x1, z1, x2, z2);
            this.feral$invalidateVoidTerrain(x1, y1, z1, x2, y2, z2);
        }
    }

    private void feral$invalidateVoidTerrain(int x1, int y1, int z1, int x2, int y2, int z2) {
        World world = (World) (Object) this;
        if (world.isClient) {
            Displace displace = ModuleManager.displace;
            if (displace != null && displace.isEnabled()) {
                displace.invalidateVoidTerrain(world, x1, y1, z1, x2, y2, z2);
            }
        }
    }
}
