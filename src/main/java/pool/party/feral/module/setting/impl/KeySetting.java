package pool.party.feral.module.setting.impl;

import com.google.gson.JsonObject;
import org.lwjgl.input.Keyboard;
import org.lwjgl.input.Mouse;
import pool.party.feral.helper.MouseHelper;
import pool.party.feral.module.setting.Setting;
import pool.party.feral.platform.ornithe.ForgeEvents.SubscribeEvent;
import pool.party.feral.platform.ornithe.ForgeEvents.TickEvent.ClientTickEvent;
import pool.party.feral.platform.ornithe.ForgeEvents.TickEvent.Phase;

public class KeySetting extends Setting {
    private static final int SCROLL_UP = 1069, SCROLL_DOWN = 1070;

    /** Client ticks, counted at the start of each tick by {@link Ticker}. */
    private static long tick;

    private int key;
    public GroupSetting group;
    /** The tick in which a Dial key slice holds this key down, see {@link #pulse()}. */
    private long pulseTick = -1L;

    public KeySetting(String name, int key) {
        super(name);
        this.key = key;
    }

    public KeySetting(GroupSetting group, String name, int key) {
        super(name);
        this.group = group;
        this.key = key;
    }

    public int getKey() {
        return this.key;
    }

    @Override
    public String getName() {
        return super.getName();
    }

    @Override
    public String getProfileKey() {
        return this.group == null ? this.getName() : this.group.getName() + "." + this.getName();
    }

    public void setKey(int key) {
        this.key = key;
    }

    /** Holds the key down for the whole next client tick (Dial key slices), whatever it's bound to. */
    public void pulse() {
        this.pulseTick = tick + 1L;
    }

    public boolean isPulsing() {
        return this.pulseTick == tick;
    }

    public static final class Ticker {
        @SubscribeEvent
        public void onTick(ClientTickEvent event) {
            if (event.phase == Phase.START) tick++;
        }
    }

    public boolean isPressed() {
        if (this.isPulsing()) {
            return true;
        } else if (this.getKey() == 0) {
            return false;
        } else if (this.getKey() < 1000) {
            return Keyboard.isKeyDown(this.getKey());
        } else {
            return this.getKey() != SCROLL_UP && this.getKey() != SCROLL_DOWN
                    ? Mouse.isButtonDown(this.getKey() - 1000)
                    : MouseHelper.isScrollDown(this.getKey());
        }
    }

    /** Use the current wheel event rather than the accumulated movement for the whole tick. */
    public boolean isPressedForScroll(int wheel) {
        if (this.key == SCROLL_UP) return wheel > 0 || this.isPulsing();
        if (this.key == SCROLL_DOWN) return wheel < 0 || this.isPulsing();
        return this.isPressed();
    }

    @Override
    public void loadProfile(JsonObject data) {
        String profileKey = this.getProfileKey();
        String legacyKey = this.getName();
        String key = data.has(profileKey) ? profileKey : legacyKey;
        if (data.has(key) && data.get(key).isJsonPrimitive()) {
            int keyValue = this.key;

            try {
                keyValue = data.getAsJsonPrimitive(key).getAsInt();
            } catch (Exception var7) {
            }

            this.key = keyValue;
        }
    }
}
