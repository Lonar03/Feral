package pool.party.feral.module.impl.combat;

import net.minecraft.entity.living.player.PlayerEntity;
import pool.party.feral.event.PrePlayerInputEvent;
import pool.party.feral.event.PreUpdateEvent;
import pool.party.feral.module.Module;
import pool.party.feral.module.setting.impl.ButtonSetting;
import pool.party.feral.module.setting.impl.DescriptionSetting;
import pool.party.feral.module.setting.impl.SliderSetting;
import pool.party.feral.platform.ornithe.ForgeEvents;
import pool.party.feral.utility.Utils;

public final class SprintReset extends Module {
    private enum Phase {
        IDLE,
        DELAY,
        STOP,
        WAIT_FOR_UNBLOCK,
        RESUME
    }

    private final SliderSetting mode, delay, duration;
    private final ButtonSetting randomize, waitForDamage, weapon;
    private final Variation delayOffset = new Variation(), reduction = new Variation(), extension = new Variation();
    private Phase phase = Phase.IDLE;
    private boolean pending;
    private long lastHit;
    private double ticksLeft;

    public SprintReset() {
        super("Sprint Reset", category.combat);
        registerSetting(new DescriptionSetting("Main"));
        registerSetting(mode = new SliderSetting("Mode", 0, new String[] {"WTap", "Sneak", "NoStop"}));
        registerSetting(delay = new SliderSetting("Delay", " ms", 200, 0, 400, 1, "Delay until reset"));
        registerSetting(duration = new SliderSetting("Stop duration", " ms", 100, 50, 300, 1));
        registerSetting(randomize = new ButtonSetting("Randomize", true));
        registerSetting(new DescriptionSetting("Conditions"));
        registerSetting(waitForDamage = new ButtonSetting("Damaged", false, "Wait for damage"));
        registerSetting(weapon = new ButtonSetting("Holding weapon", false));
        liteModule = closetModule = true;
    }

    @Override
    public String getInfo() {
        return mode.getSelectedOption();
    }

    @Override
    public void onDisable() {
        phase = Phase.IDLE;
        pending = false;
        lastHit = 0;
        ticksLeft = 0;
    }

    @ForgeEvents.SubscribeEvent
    public void onWorldUnload(ForgeEvents.WorldEvent.Unload event) {
        onDisable();
    }

    @ForgeEvents.SubscribeEvent
    public void onPreUpdate(PreUpdateEvent event) {
        PlayerEntity player = mc.player;
        if (mc.screen != null || !player.isAlive() || player.isSpectator()) {
            onDisable();
            return;
        }

        // World increments ticks between the attack and this player's update.
        if (player.getLastAttackTime() == player.ticks - 1 && player.getLastAttackedMob() != null) {
            long now = System.nanoTime();
            if (lastHit == 0 || now - lastHit >= 500_000_000L) {
                lastHit = now;
                pending = true;
            }
        }

        // A real sword block already resets sprint. Only finish a NoStop we actually started.
        if (player.isSwordBlocking()) {
            pending = false;
            ticksLeft = 0;
            phase = (phase == Phase.STOP || phase == Phase.WAIT_FOR_UNBLOCK)
                            && mode.is(2)
                            && mc.options.forwardKey.isPressed()
                    ? Phase.WAIT_FOR_UNBLOCK
                    : Phase.IDLE;
            return;
        }

        // Carry fractional ticks across transitions so rounding doesn't lengthen every tap.
        if (ticksLeft > 0 && --ticksLeft > 0) return;
        if (phase == Phase.STOP || phase == Phase.WAIT_FOR_UNBLOCK) {
            phase = Phase.RESUME;
        } else if (phase == Phase.DELAY) {
            phase = Phase.STOP;
            pending = false;
            ticksLeft += duration.getInput() / 50;
            if (randomize.isToggled()) {
                ticksLeft -= reduction.sample(30);
                if (Utils.getRandom().nextDouble() < 0.05 + 0.05 * extension.sample(30)) {
                    ticksLeft += Utils.randomizeDouble(1, 2);
                }
            }
        } else {
            phase = Phase.IDLE;
            double offset = randomize.isToggled() ? 2 * delayOffset.sample(5) : 0;
            if (!pending
                    || waitForDamage.isToggled() && player.damagedTimer != 10
                    || weapon.isToggled() && !Utils.holdingWeapon()) return;
            phase = Phase.DELAY;
            ticksLeft += delay.getInput() / 50 + offset;
        }
    }

    @ForgeEvents.SubscribeEvent(priority = ForgeEvents.EventPriority.LOW)
    public void onInput(PrePlayerInputEvent event) {
        if (!isStopping()) return;
        if (mode.is(0) && event.getForward() > 0) event.setForward(0);
        else if (mode.is(1)) event.setSneak(true);
    }

    public boolean isStopping() {
        return phase == Phase.STOP;
    }

    public boolean resumeSprint() {
        return phase == Phase.RESUME && mode.is(2);
    }

    private static final class Variation {
        private long start;
        private double from, to;

        double sample(int seconds) {
            long now = System.nanoTime();
            double progress = (now - start) / (seconds * 1e9);
            if (start == 0 || progress >= 1) {
                from = start == 0 ? Utils.getRandom().nextDouble() : to;
                do {
                    to = Utils.getRandom().nextDouble();
                } while (Math.abs(to - from) < 0.2);
                start = now;
                return from;
            }
            return from + (to - from) * progress;
        }
    }
}
