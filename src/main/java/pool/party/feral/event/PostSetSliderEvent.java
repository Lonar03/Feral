package pool.party.feral.event;

import pool.party.feral.platform.ornithe.ForgeEvents;

public class PostSetSliderEvent extends ForgeEvents.Event {
    public double previousVal;
    public double newVal;

    public PostSetSliderEvent(double previousVal, double newVal) {
        this.previousVal = previousVal;
        this.newVal = newVal;
    }
}
