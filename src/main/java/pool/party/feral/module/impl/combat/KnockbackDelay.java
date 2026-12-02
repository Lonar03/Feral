package pool.party.feral.module.impl.combat;

import net.minecraft.item.ItemStack;
import net.minecraft.network.packet.s2c.play.EntityVelocityS2CPacket;
import net.minecraft.network.packet.s2c.play.PlayerMoveS2CPacket;
import org.lwjgl.input.Mouse;
import pool.party.feral.Feral;
import pool.party.feral.event.GameTickEvent;
import pool.party.feral.event.ReceivePacketEvent;
import pool.party.feral.lag.api.EnumLagDirection;
import pool.party.feral.lag.api.LagRequest;
import pool.party.feral.lag.timeout.ModuleBackedTimeout;
import pool.party.feral.module.Module;
import pool.party.feral.module.ModuleManager;
import pool.party.feral.module.impl.network.Blink;
import pool.party.feral.module.setting.impl.ButtonSetting;
import pool.party.feral.module.setting.impl.DescriptionSetting;
import pool.party.feral.module.setting.impl.ItemListSetting;
import pool.party.feral.module.setting.impl.SliderSetting;
import pool.party.feral.platform.ornithe.ForgeEvents;
import pool.party.feral.utility.CombatTargeting;
import pool.party.feral.utility.Utils;

public class KnockbackDelay extends Module {
    private final SliderSetting distanceToTarget;
    private final SliderSetting chance;
    private final SliderSetting maximumDelay;
    private final ButtonSetting inAir;
    private final ButtonSetting lookingAtPlayer;
    private final ButtonSetting requireLeftMouse;
    private final ButtonSetting onlyWhitelistedItem;
    private final ItemListSetting whitelistedItems;
    private LagRequest inboundLagRequest;

    public KnockbackDelay() {
        super("Knockback Delay", Module.category.combat);
        this.registerSetting(this.distanceToTarget = new SliderSetting("Distance to target", 6.0, 3.0, 12.0, 0.1));
        this.registerSetting(this.chance = new SliderSetting("Chance", "%", 100.0, 0.0, 100.0, 1.0));
        this.registerSetting(this.maximumDelay = new SliderSetting("Maximum delay", "ms", 200.0, 50.0, 1000.0, 10.0));
        this.registerSetting(new DescriptionSetting("Conditions"));
        this.registerSetting(this.inAir = new ButtonSetting("In air", true));
        this.registerSetting(this.lookingAtPlayer = new ButtonSetting("Looking at player", false));
        this.registerSetting(
                this.requireLeftMouse = new ButtonSetting("Require Left mouse", false, "Require mouse down"));
        this.registerSetting(
                this.onlyWhitelistedItem =
                        new ButtonSetting("Restrict held item", false, "Item whitelist", "Restrict to listed items"));
        this.registerSetting(this.whitelistedItems = new ItemListSetting("Whitelisted items"));
        this.closetModule = true;
    }

    @Override
    public void guiUpdate() {
        this.whitelistedItems.setVisible(this.onlyWhitelistedItem.isToggled(), this);
    }

    @Override
    public void onEnable() {
        if (Blink.isDelayingInbound()) {
            Utils.sendMessage(
                    "&cKnockback Delay conflicts with Blink inbound / both. Disable Blink or use outbound-only.");
            this.disable();
        } else {
            this.inboundLagRequest = null;
        }
    }

    @Override
    public void onDisable() {
        this.flushInboundLagAndClear();
    }

    @Override
    public String getInfo() {
        return (int) this.maximumDelay.getInput() + "ms";
    }

    @ForgeEvents.SubscribeEvent(priority = ForgeEvents.EventPriority.HIGHEST)
    public void onReceivePacketHigh(ReceivePacketEvent e) {
        if (this.isEnabled() && !e.isCanceled() && (ModuleManager.freeze == null || !ModuleManager.freeze.isFrozen())) {
            if (e.getPacket() instanceof PlayerMoveS2CPacket) {
                this.flushInboundLagAndClear();
            } else if (e.getPacket() instanceof EntityVelocityS2CPacket) {
                if (Utils.nullCheck() && mc.player != null && mc.world != null) {
                    EntityVelocityS2CPacket packet = (EntityVelocityS2CPacket) e.getPacket();
                    if (packet.getId() == mc.player.getNetworkId()) {
                        if (this.conditionsFailureReason() == null) {
                            if (!(this.chance.getInput() < 100.0)
                                    || !(Math.random() * 100.0 >= this.chance.getInput())) {
                                if (!this.isInboundSessionActive()) {
                                    this.inboundLagRequest = new LagRequest(
                                            EnumLagDirection.ONLY_INBOUND, new ModuleBackedTimeout(this));
                                    Feral.lagHandler.requestLag(this.inboundLagRequest);
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    @ForgeEvents.SubscribeEvent(priority = ForgeEvents.EventPriority.LOWEST)
    public void onGameTick(GameTickEvent e) {
        if (this.isEnabled()) {
            if (!Utils.nullCheck() || mc.player == null || mc.world == null || mc.player.removed) {
                this.flushInboundLagAndClear();
            } else if (this.isInboundSessionActive()) {
                if (this.conditionsFailureReason() != null) {
                    this.flushInboundLagAndClear();
                } else {
                    Feral.lagHandler.releaseExpiredPackets(
                            EnumLagDirection.INBOUND, (long) this.maximumDelay.getInput());
                }
            }
        }
    }

    private boolean isInboundSessionActive() {
        return this.inboundLagRequest != null
                && !this.inboundLagRequest.getTimeout().isTimedOut();
    }

    public boolean isDelayingPackets() {
        return this.isInboundSessionActive();
    }

    public void flush() {
        this.flushInboundLagAndClear();
    }

    private void flushInboundLagAndClear() {
        if (this.inboundLagRequest != null) {
            this.inboundLagRequest.getTimeout().forceTimeOut();
            this.inboundLagRequest = null;
        }
    }

    private String conditionsFailureReason() {
        double maxSq = this.distanceToTarget.getInput() * this.distanceToTarget.getInput();
        if (CombatTargeting.findTarget(maxSq) == null) {
            return "no target in range";
        }

        if (this.inAir.isToggled() && mc.player.onGround) {
            return "not in air";
        }

        if (this.lookingAtPlayer.isToggled() && CombatTargeting.getMouseOverTarget(maxSq) == null) {
            return "not looking at player";
        }

        if (this.requireLeftMouse.isToggled() && !Mouse.isButtonDown(0)) {
            return "LMB not held";
        }

        if (this.onlyWhitelistedItem.isToggled()) {
            ItemStack held = mc.player.getDisplayItemInHand();
            if (held == null || !this.whitelistedItems.matches(held)) {
                return "held item not whitelisted";
            }
        }

        return null;
    }
}
