package pool.party.feral.event;

import net.minecraft.entity.Entity;
import pool.party.feral.platform.ornithe.ForgeEvents;

public class StepHeightEvent extends ForgeEvents.Event {
    public Entity entity;
    public float stepHeight;

    public StepHeightEvent(Entity entity, float stepHeight) {
        this.entity = entity;
        this.stepHeight = stepHeight;
    }
}
