package keystrokesmod.module.impl.zombies;

import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import keystrokesmod.Feral;
import keystrokesmod.command.Command;
import keystrokesmod.command.CommandInput;
import keystrokesmod.module.Module;
import keystrokesmod.module.ModuleManager;
import keystrokesmod.module.setting.impl.ButtonSetting;
import keystrokesmod.module.setting.impl.DescriptionSetting;
import keystrokesmod.module.setting.impl.KeySetting;
import keystrokesmod.module.setting.impl.SliderSetting;
import keystrokesmod.module.setting.impl.TextSetting;
import keystrokesmod.platform.ornithe.ForgeEvents.ClientChatReceivedEvent;
import keystrokesmod.platform.ornithe.ForgeEvents.SubscribeEvent;
import keystrokesmod.platform.ornithe.ForgeEvents.TickEvent.ClientTickEvent;
import keystrokesmod.platform.ornithe.ForgeEvents.TickEvent.Phase;
import keystrokesmod.platform.ornithe.ForgeEvents.WorldEvent.Load;
import keystrokesmod.utility.PacketUtils;
import keystrokesmod.utility.Utils;
import net.minecraft.client.entity.living.player.LocalClientPlayerEntity;
import net.minecraft.network.packet.c2s.play.ArmSwingC2SPacket;
import net.minecraft.network.packet.c2s.play.PlayerInteractEntityC2SPacket;
import net.minecraft.util.math.Vec3d;

/**
 * "Quintet" experiment harness for the Hypixel Zombies lobby-counter glitch.
 *
 * <p>Known symptom: after some prior glitch, the first player to join a lobby is shown as
 * {@code 0/4} instead of {@code 1/4}. The counter is then off by one, so the fourth player only
 * reaches {@code 3/4}, the game never starts, and a fifth player is what fills the last slot.
 *
 * <p>What is not known is how to *induce* the offset. This module does not assume a single cause;
 * it lets you sweep two axes and watch the join counts:
 * <ul>
 *   <li><b>Method</b> - which packet sequence to send against your own entity: attack, use,
 *       both, interact-only, interact-at-only, or swing-only.</li>
 *   <li><b>Trigger</b> - when to send it: on world load, on death, on respawn, on a chat
 *       keyword, or on a manual key. The "player and spectator" mismatch most plausibly happens
 *       around a death/respawn or world transition, so timing is as important as the packet.</li>
 * </ul>
 *
 * <p>Repeat / repeat-interval let you send burst patterns. The lobby watcher prints every join
 * count and calls out {@code 0/max} (the offset signature) and a shifted lobby reaching
 * {@code max/max} (the fifth player).
 */
public class FivePlayerLobby extends Module {
    private static final String[] MAP_NAMES = {"Dead End", "Bad Blood", "Alien Arcadium", "Prison"};
    private static final String[] MAP_COMMANDS = {
        "/play arcade_zombies_dead_end",
        "/play arcade_zombies_bad_blood",
        "/play arcade_zombies_alien_arcadium",
        "/play arcade_zombies_prison"
    };
    private static final Pattern JOIN_PATTERN = Pattern.compile("^(\\S+) (?:has )?joined\\.? \\((\\d+)/(\\d+)\\)!?$");
    private static final String TAG = "§d[Quintet] ";

    private final SliderSetting method;
    private final SliderSetting trigger;
    private final SliderSetting delaySec;
    private final SliderSetting repeatCount;
    private final SliderSetting repeatIntervalMs;
    private final TextSetting keyword;
    private final KeySetting manualKey;
    private final SliderSetting map;
    private final ButtonSetting alerts;
    private final ButtonSetting debugLog;

    private long worldLoadedAt = System.currentTimeMillis();
    private boolean keyWasDown = false;
    private boolean wasDead = false;

    /** A join showed 0/max, so this lobby's counter is off by one. */
    private boolean counterShifted = false;

    private long nextActionAt = 0L;
    private int actionsRemaining = 0;

    public FivePlayerLobby() {
        super("Five Player Lobby", Module.category.zombies);
        this.registerSetting(new DescriptionSetting("§c§lEXPERIMENTAL! Do NOT test on main accounts."));
        this.registerSetting(new DescriptionSetting("§7Sweep Method x Trigger until a join shows 0/4."));
        this.registerSetting(
                method = new SliderSetting(
                        "Method",
                        FivePlayerLobby.Method.SelfAttack.ordinal(),
                        Utils.enumNames(FivePlayerLobby.Method.class)));
        this.registerSetting(
                trigger = new SliderSetting(
                        "Trigger",
                        FivePlayerLobby.Trigger.WorldLoad.ordinal(),
                        Utils.enumNames(FivePlayerLobby.Trigger.class)));
        this.registerSetting(delaySec = new SliderSetting("Start delay", " sec", 1.0, 0.0, 30.0, 0.1));
        this.registerSetting(repeatCount = new SliderSetting("Repeat", 1.0, 1.0, 40.0, 1.0));
        this.registerSetting(repeatIntervalMs = new SliderSetting("Repeat interval", " ms", 50.0, 0.0, 2000.0, 10.0));
        this.registerSetting(this.keyword = new TextSetting("Keyword", "frty1", "chat trigger", 32));
        this.registerSetting(this.manualKey = new KeySetting("Manual key", 0));
        this.registerSetting(this.map = new SliderSetting("Map", 1, MAP_NAMES));
        this.registerSetting(this.alerts = new ButtonSetting("Lobby alerts", true));
        this.registerSetting(this.debugLog = new ButtonSetting("Debug log", true));
    }

    @Override
    public void guiUpdate() {
        boolean keywordTrigger = this.getTrigger() == FivePlayerLobby.Trigger.Keyword;
        this.keyword.setVisible(keywordTrigger, this);
        this.manualKey.setVisible(this.getTrigger() == FivePlayerLobby.Trigger.Manual, this);
        boolean burst = (int) Math.round(this.repeatCount.getInput()) > 1;
        this.repeatIntervalMs.setVisible(burst, this);
    }

    @Override
    public String getInfo() {
        return this.getMethod().name() + "/" + this.getTrigger().name();
    }

    @Override
    public void onDisable() {
        super.onDisable();
        this.reset();
    }

    private void reset() {
        this.nextActionAt = 0L;
        this.actionsRemaining = 0;
        this.wasDead = false;
    }

    private FivePlayerLobby.Method getMethod() {
        return Utils.enumOption(FivePlayerLobby.Method.class, this.method);
    }

    private FivePlayerLobby.Trigger getTrigger() {
        return Utils.enumOption(FivePlayerLobby.Trigger.class, this.trigger);
    }

    private long startDelayMs() {
        return Math.max(0L, (long) (this.delaySec.getInput() * 1000.0));
    }

    @SubscribeEvent
    public void onChatReceived(ClientChatReceivedEvent event) {
        if (event.type != 0 && event.type != 1) {
            return;
        }
        String raw = event.message.getString();
        if (raw == null) {
            return;
        }
        String string = Utils.stripColor(raw).trim();
        String lower = string.toLowerCase(Locale.ROOT);

        this.watchLobby(string, lower);

        if (this.getTrigger() == FivePlayerLobby.Trigger.Keyword) {
            String trigger = this.keyword.getText().trim().toLowerCase(Locale.ROOT);
            if (!trigger.isEmpty() && lower.contains(trigger)) {
                this.schedule(this.startDelayMs(), "keyword");
            }
        }
    }

    /** Prints join counts, flags the 0/max offset, and flags a shifted lobby filling up. */
    private void watchLobby(String string, String lower) {
        Matcher join = JOIN_PATTERN.matcher(string);
        if (join.matches()) {
            int count = Integer.parseInt(join.group(2));
            int max = Integer.parseInt(join.group(3));
            String name = join.group(1);
            if (count == 0) {
                this.counterShifted = true;
            }
            this.log("join " + name + " " + count + "/" + max);
            if (!this.alerts.isToggled()) {
                return;
            }
            if (count == 0) {
                this.alert("§eCounter offset: §f" + name + " shows §b0/" + max + "§f (should be 1/" + max
                        + ") — glitch signature.");
            } else if (count > max) {
                this.alert("§a§lQUINTET! §e" + name + " joined as §b" + count + "/" + max);
            } else if (this.counterShifted && count == max) {
                this.alert("§a§lQUINTET! §e" + name + " joined as §b" + count + "/" + max
                        + "§f — shifted lobby filled by a fifth.");
            }
            return;
        }

        if (lower.contains("cannot interact with self") || lower.contains("both spectator and player")) {
            if (this.alerts.isToggled()) {
                this.alert("§eGlitch message: §f" + string);
            }
            this.log("glitch message \"" + string + "\"");
        } else if (lower.contains("kick") || lower.contains("has quit")) {
            this.log("\"" + string + "\"");
        }
    }

    @SubscribeEvent
    public void onWorldLoad(Load event) {
        if (event.world == null || !event.world.isClient) {
            return;
        }
        this.worldLoadedAt = System.currentTimeMillis();
        this.counterShifted = false;
        this.wasDead = false;
        this.log("world load");
        if (this.getTrigger() == FivePlayerLobby.Trigger.WorldLoad) {
            this.schedule(this.startDelayMs(), "world load");
        }
    }

    private void schedule(long extraDelayMs, String reason) {
        this.actionsRemaining = Math.max(1, (int) Math.round(this.repeatCount.getInput()));
        this.nextActionAt = System.currentTimeMillis() + extraDelayMs;
        this.log("armed (" + reason + "): " + this.getMethod().name() + " x" + this.actionsRemaining + " in "
                + extraDelayMs + "ms");
    }

    @SubscribeEvent
    public void onTick(ClientTickEvent event) {
        if (event.phase != Phase.END || !Utils.nullCheck()) {
            return;
        }

        boolean keyDown = mc.screen == null && this.manualKey.isPressed();
        if (keyDown && !this.keyWasDown && this.getTrigger() == FivePlayerLobby.Trigger.Manual) {
            this.schedule(0L, "manual key");
        }
        this.keyWasDown = keyDown;

        if (mc.player != null) {
            boolean dead = mc.player.getHealth() <= 0.0F;
            if (dead && !this.wasDead && this.getTrigger() == FivePlayerLobby.Trigger.Death) {
                this.schedule(this.startDelayMs(), "death");
            } else if (!dead && this.wasDead && this.getTrigger() == FivePlayerLobby.Trigger.Respawn) {
                this.schedule(this.startDelayMs(), "respawn");
            }
            this.wasDead = dead;
        }

        if (this.nextActionAt != 0L && System.currentTimeMillis() >= this.nextActionAt) {
            this.fire();
            this.actionsRemaining--;
            if (this.actionsRemaining > 0) {
                this.nextActionAt = System.currentTimeMillis() + (long) this.repeatIntervalMs.getInput();
            } else {
                this.nextActionAt = 0L;
            }
        }
    }

    /** Sends one packet sequence for the selected method against your own entity. */
    private void fire() {
        if (!Utils.nullCheck() || mc.getNetworkHandler() == null) {
            return;
        }
        LocalClientPlayerEntity self = mc.player;
        Vec3d hit = new Vec3d(0.0, self.height / 2.0, 0.0);
        switch (this.getMethod()) {
            case SelfAttack:
                PacketUtils.sendPacketNoEvent(new ArmSwingC2SPacket());
                PacketUtils.sendPacketNoEvent(
                        new PlayerInteractEntityC2SPacket(self, PlayerInteractEntityC2SPacket.Action.ATTACK));
                break;
            case SelfUse:
                PacketUtils.sendPacketNoEvent(new PlayerInteractEntityC2SPacket(self, hit));
                PacketUtils.sendPacketNoEvent(
                        new PlayerInteractEntityC2SPacket(self, PlayerInteractEntityC2SPacket.Action.INTERACT));
                break;
            case SelfBoth:
                PacketUtils.sendPacketNoEvent(new ArmSwingC2SPacket());
                PacketUtils.sendPacketNoEvent(
                        new PlayerInteractEntityC2SPacket(self, PlayerInteractEntityC2SPacket.Action.ATTACK));
                PacketUtils.sendPacketNoEvent(new PlayerInteractEntityC2SPacket(self, hit));
                PacketUtils.sendPacketNoEvent(
                        new PlayerInteractEntityC2SPacket(self, PlayerInteractEntityC2SPacket.Action.INTERACT));
                break;
            case InteractOnly:
                PacketUtils.sendPacketNoEvent(
                        new PlayerInteractEntityC2SPacket(self, PlayerInteractEntityC2SPacket.Action.INTERACT));
                break;
            case InteractAtOnly:
                PacketUtils.sendPacketNoEvent(new PlayerInteractEntityC2SPacket(self, hit));
                break;
            case SwingOnly:
                PacketUtils.sendPacketNoEvent(new ArmSwingC2SPacket());
                break;
            default:
                break;
        }
        this.log("fired " + this.getMethod().name());
    }

    private void alert(String message) {
        Utils.sendRawMessage(TAG + message);
        if (Utils.nullCheck()) {
            mc.player.playSound("note.pling", 1.0F, 1.0F);
        }
    }

    /** Debug line with the time since the last world load, to line up timings between test runs. */
    private void log(String message) {
        if (this.debugLog.isToggled()) {
            long ms = System.currentTimeMillis() - this.worldLoadedAt;
            Utils.sendRawMessage(TAG + "§7+" + ms + "ms §f" + message);
        }
    }

    private void queueSelectedMap() {
        int index = Math.max(0, Math.min(MAP_COMMANDS.length - 1, (int) this.map.getInput()));
        if (Utils.nullCheck()) {
            mc.player.sendChat(MAP_COMMANDS[index]);
            this.log("queued " + MAP_COMMANDS[index]);
        }
    }

    public static List<Command> createCommands() {
        return Collections.singletonList(new FivePlayerLobby.QuintetCommand());
    }

    public enum Method {
        SelfAttack,
        SelfUse,
        SelfBoth,
        InteractOnly,
        InteractAtOnly,
        SwingOnly;
    }

    public enum Trigger {
        WorldLoad,
        Death,
        Respawn,
        Keyword,
        Manual;
    }

    /** {@code .quintet [fire|queue|reset]}: drive a test without waiting for the trigger. */
    private static class QuintetCommand extends Command {
        private QuintetCommand() {
            super("quintet");
        }

        @Override
        public void execute(CommandInput input) {
            Module module = ModuleManager.getModule(FivePlayerLobby.class);
            if (!(module instanceof FivePlayerLobby) || !module.isEnabled()) {
                Utils.sendRawMessage(TAG + "§cEnable Five Player Lobby first.");
                return;
            }
            FivePlayerLobby quintet = (FivePlayerLobby) module;
            String arg = input.argumentCount() == 0 ? "" : input.getArgument(0).toLowerCase(Locale.ROOT);
            switch (arg) {
                case "fire":
                    quintet.schedule(0L, "command");
                    break;
                case "queue":
                    quintet.queueSelectedMap();
                    break;
                case "reset":
                    quintet.reset();
                    Utils.sendRawMessage(TAG + "§fReset.");
                    break;
                default:
                    Utils.sendRawMessage(
                            TAG + "§fMethod §e" + quintet.getMethod().name() + "§f, trigger §e"
                                    + quintet.getTrigger().name() + "§f, shifted §e" + quintet.counterShifted
                                    + "§f, pending §e" + quintet.actionsRemaining);
                    Utils.sendRawMessage(TAG + "§7" + Feral.commandManager.getPrefix() + "quintet <fire|queue|reset>");
            }
        }

        @Override
        public List<String> suggest(CommandInput input) {
            return this.filterSuggestions(input, "fire", "queue", "reset");
        }
    }
}
