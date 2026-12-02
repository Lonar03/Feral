package pool.party.feral.mixin.impl.accessor;

import net.minecraft.client.entity.living.player.LocalClientPlayerEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import pool.party.feral.platform.ornithe.ForgeEvents;

@ForgeEvents.SideOnly(ForgeEvents.Side.CLIENT)
@Mixin(LocalClientPlayerEntity.class)
public interface IAccessorEntityPlayerSP {
    @Accessor("sentX")
    double getLastReportedPosX();

    @Accessor("sentX")
    void setLastReportedPosX(double x);

    @Accessor("sentY")
    double getLastReportedPosY();

    @Accessor("sentY")
    void setLastReportedPosY(double y);

    @Accessor("sentZ")
    double getLastReportedPosZ();

    @Accessor("sentZ")
    void setLastReportedPosZ(double z);

    @Accessor("sentYaw")
    float getLastReportedYaw();

    @Accessor("sentYaw")
    void setLastReportedYaw(float yaw);

    @Accessor("sentPitch")
    float getLastReportedPitch();

    @Accessor("sentPitch")
    void setLastReportedPitch(float pitch);

    @Accessor("ticksSinceSentPosition")
    int getTicksSinceSentPosition();

    @Accessor("ticksSinceSentPosition")
    void setTicksSinceSentPosition(int ticks);

    @Accessor("sentSprinting")
    boolean getSentSprinting();

    @Accessor("sentSprinting")
    void setSentSprinting(boolean sprint);
}
