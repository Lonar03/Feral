package pool.party.feral.lag.api;

import java.util.EnumSet;
import java.util.Set;
import java.util.function.Consumer;
import net.minecraft.network.DifferentThreadException;
import net.minecraft.network.packet.Packet;
import org.jetbrains.annotations.NotNull;
import pool.party.feral.platform.ClientPlatform;
import pool.party.feral.utility.IMinecraftInstance;
import pool.party.feral.utility.Utils;

public enum EnumLagDirection implements IMinecraftInstance {
    INBOUND(packet -> {
        try {
            ((Packet) packet).handle(mc.getNetworkHandler());
        } catch (DifferentThreadException var2) {
        } catch (Exception e) {
            Utils.sendDebugMessage("error while handling packet: " + ClientPlatform.className(packet.getClass()));
        }
    }),
    OUTBOUND(packet -> mc.getNetworkHandler().sendPacket(packet));

    @NotNull
    public static final Set<EnumLagDirection> ONLY_INBOUND = EnumSet.of(INBOUND);

    @NotNull
    public static final Set<EnumLagDirection> ONLY_OUTBOUND = EnumSet.of(OUTBOUND);

    @NotNull
    public static final Set<EnumLagDirection> BIDIRECTIONAL = EnumSet.allOf(EnumLagDirection.class);

    @NotNull
    private final Consumer<Packet<?>> channel;

    EnumLagDirection(@NotNull final Consumer<Packet<?>> channel) {
        this.channel = channel;
    }

    public static Set<EnumLagDirection> forMode(int mode) {
        switch (mode) {
            case 0:
                return ONLY_INBOUND;
            case 2:
                return BIDIRECTIONAL;
            default:
                return ONLY_OUTBOUND;
        }
    }

    public void passThroughChannel(@NotNull Packet<?> packet) {
        this.channel.accept(packet);
    }
}
