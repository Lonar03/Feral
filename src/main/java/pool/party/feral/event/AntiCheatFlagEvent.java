package pool.party.feral.event;

import net.minecraft.entity.Entity;
import pool.party.feral.platform.ornithe.ForgeEvents;

public class AntiCheatFlagEvent extends ForgeEvents.Event {
    public String flag;
    public Entity entity;

    public AntiCheatFlagEvent(String flag, Entity entity) {
        this.flag = flag;
        this.entity = entity;
    }
}
