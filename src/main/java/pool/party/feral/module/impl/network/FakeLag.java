package pool.party.feral.module.impl.network;

import java.util.Set;
import org.jetbrains.annotations.Nullable;
import pool.party.feral.Feral;
import pool.party.feral.event.GameTickEvent;
import pool.party.feral.lag.api.EnumLagDirection;
import pool.party.feral.lag.api.LagRequest;
import pool.party.feral.lag.timeout.ModuleBackedTimeout;
import pool.party.feral.module.Module;
import pool.party.feral.module.ModuleManager;
import pool.party.feral.module.setting.impl.SliderSetting;
import pool.party.feral.platform.ornithe.ForgeEvents;
import pool.party.feral.utility.Utils;

public class FakeLag extends Module {
    private static final String[] MODE_LABELS = new String[] {"Inbound", "Outbound", "Both"};
    private final SliderSetting mode;
    private final SliderSetting packetDelaySlider;
    private int appliedMode = -1;
    private long appliedDelayMs = -1L;

    @Nullable
    private LagRequest activeLagRequest;

    public FakeLag() {
        super("Fake Lag", Module.category.network);
        this.registerSetting(this.mode = new SliderSetting("Mode", 1, MODE_LABELS));
        this.registerSetting(this.packetDelaySlider = new SliderSetting("Packet delay", "ms", 0.0, 0.0, 1500.0, 20.0));
    }

    @Override
    public String getInfo() {
        return (int) this.packetDelaySlider.getInput() + "ms";
    }

    @Override
    public void guiUpdate() {
        if (this.isEnabled()) {
            if (this.packetDelaySlider.getInput() <= 0.0) {
                this.disable();
            } else {
                int m = (int) this.mode.getInput();
                long d = (long) this.packetDelaySlider.getInput();
                if (m != this.appliedMode || d != this.appliedDelayMs) {
                    this.appliedMode = m;
                    this.appliedDelayMs = d;
                    this.rebindLagRequest();
                }
            }
        }
    }

    private void rebindLagRequest() {
        if (this.activeLagRequest != null) {
            this.activeLagRequest.getTimeout().forceTimeOut();
        }

        this.activeLagRequest = new LagRequest(this.lagDirectionsForMode(), new ModuleBackedTimeout(this));
        Feral.lagHandler.requestLag(this.activeLagRequest);
    }

    private Set<EnumLagDirection> lagDirectionsForMode() {
        return EnumLagDirection.forMode((int) this.mode.getInput());
    }

    @Override
    public void onEnable() {
        if (mc.isSingleplayer()) {
            Utils.sendMessage("&cFake lag cannot be enabled in singleplayer.");
            this.disable();
        } else if (ModuleManager.blink.isEnabled()) {
            Utils.sendMessage("&cCannot use fake lag with blink!");
            this.disable();
        } else {
            this.appliedMode = (int) this.mode.getInput();
            this.appliedDelayMs = (long) this.packetDelaySlider.getInput();
            this.rebindLagRequest();
        }
    }

    @Override
    public void onDisable() {
        if (this.activeLagRequest != null) {
            this.activeLagRequest.getTimeout().forceTimeOut();
            this.activeLagRequest = null;
        }

        this.appliedMode = -1;
        this.appliedDelayMs = -1L;
    }

    @ForgeEvents.SubscribeEvent
    public void onGameTick(GameTickEvent e) {
        if (this.isEnabled()) {
            if (Utils.nullCheck() && mc.world != null) {
                long delayMs = (long) this.packetDelaySlider.getInput();
                if (delayMs > 0L) {
                    Set<EnumLagDirection> directions = this.lagDirectionsForMode();
                    if (directions.contains(EnumLagDirection.INBOUND)) {
                        Feral.lagHandler.releaseExpiredPackets(EnumLagDirection.INBOUND, delayMs);
                    }

                    if (directions.contains(EnumLagDirection.OUTBOUND)) {
                        Feral.lagHandler.releaseExpiredPackets(EnumLagDirection.OUTBOUND, delayMs);
                    }
                }
            } else {
                this.disable();
            }
        }
    }

    @ForgeEvents.SubscribeEvent
    public void onTick(ForgeEvents.TickEvent.ClientTickEvent e) {
        if (e.phase == ForgeEvents.TickEvent.Phase.END) {
            if (mc.world == null && this.isEnabled()) {
                this.disable();
            }
        }
    }
}
