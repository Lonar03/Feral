package pool.party.feral.event;

import pool.party.feral.platform.ornithe.ForgeEvents;

@ForgeEvents.Cancelable
public class RightClickMouseEvent extends ForgeEvents.Event {
    private final boolean vanillaInput;

    public RightClickMouseEvent() {
        this(false);
    }

    public RightClickMouseEvent(boolean vanillaInput) {
        this.vanillaInput = vanillaInput;
    }

    public boolean isVanillaInput() {
        return this.vanillaInput;
    }
}
