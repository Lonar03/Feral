package pool.party.feral.event;

import net.minecraft.world.HitResult;
import pool.party.feral.platform.ornithe.ForgeEvents;

@ForgeEvents.Cancelable
public class PreAttackEvent extends ForgeEvents.Event {
    public final HitResult objectMouseOver;

    public PreAttackEvent(HitResult objectMouseOver) {
        this.objectMouseOver = objectMouseOver;
    }
}
