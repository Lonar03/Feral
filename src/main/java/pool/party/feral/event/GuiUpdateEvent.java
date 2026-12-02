package pool.party.feral.event;

import net.minecraft.client.gui.screen.Screen;
import pool.party.feral.platform.ornithe.ForgeEvents;

public class GuiUpdateEvent extends ForgeEvents.Event {
    public Screen guiScreen;
    public boolean opened;

    public GuiUpdateEvent(Screen guiScreen, boolean opened) {
        this.guiScreen = guiScreen;
        this.opened = opened;
    }

    /** Screen state at the start of vanilla's GUI handling for this tick. */
    public static final class Sample extends ForgeEvents.Event {
        public final Screen screen;

        public Sample(Screen screen) {
            this.screen = screen;
        }
    }
}
