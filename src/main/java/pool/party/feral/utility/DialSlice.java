package pool.party.feral.utility;

import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import pool.party.feral.Feral;
import pool.party.feral.event.PostSetSliderEvent;
import pool.party.feral.module.Module;
import pool.party.feral.module.ModuleManager;
import pool.party.feral.module.impl.client.Dial;
import pool.party.feral.module.setting.Setting;
import pool.party.feral.module.setting.impl.ButtonSetting;
import pool.party.feral.module.setting.impl.GroupSetting;
import pool.party.feral.module.setting.impl.KeySetting;
import pool.party.feral.module.setting.impl.SliderSetting;
import pool.party.feral.platform.ClientPlatform;
import pool.party.feral.platform.ornithe.ForgeEvents;
import pool.party.feral.script.Manager;
import pool.party.feral.utility.profile.ProfileModule;

/**
 * What a Dial slice points at. The id is the same text everywhere (profile, export, {@code .dial add}):
 *
 * <pre>
 * KillAura               toggle a module ("sc-name" for a script)
 * KillAura.Sort mode     flip a toggle / cycle a mode (profile key of the setting)
 * KillAura.Sort mode=Health  set a mode or a number, pick again to go back
 * Clutch.Select keybind  press a bind key for one tick
 * profile legit          load a profile
 * cmd /play duels        send a chat message or server command
 * feral friend clear     run a Feral command, without the prefix so it survives a prefix change
 * script name/entry      run an entry a script registered with dial.add
 * </pre>
 *
 * Ids that don't resolve (anymore) stay usable as {@link Kind#MISSING}, so the ring can show them greyed out.
 */
public final class DialSlice {
    public enum Kind {
        MODULE,
        SETTING,
        SET,
        PROFILE,
        CMD,
        FERAL,
        SCRIPT,
        KEY,
        MISSING
    }

    /** What the current state means, for its color in the ring. */
    public enum Tone {
        NONE,
        ON,
        OFF,
        /** A set slice whose value is active. */
        DIAL,
        /** A set slice whose setting still has its own value. */
        OLD
    }

    /** Per setting id: what it was before a set slice changed it, so picking that slice again goes back. */
    private static final Map<String, Original> ORIGINALS = new HashMap<>();

    public final Kind kind;
    /** The id with the real spelling of every name. */
    public final String id;

    public final Module module;
    public final Setting setting;
    /** Option/number to set, or the part after the keyword for the other kinds. */
    private final String value;
    /** Name the user gave this slice, or null. Set by the Dial, it isn't part of the id. */
    public String customName;

    private DialSlice(Kind kind, String id, Module module, Setting setting, String value) {
        this.kind = kind;
        this.id = id;
        this.module = module;
        this.setting = setting;
        this.value = value;
    }

    /* ------------------------------------------------------------------------- ids */

    public static String idOf(Module module) {
        if (module instanceof ProfileModule) {
            return "profile " + module.getName();
        }
        return module.moduleCategory() == Module.category.scripts && !(module instanceof Manager)
                ? "sc-" + module.getName()
                : module.getName();
    }

    public static String idOf(Module module, Setting setting) {
        return idOf(module) + "." + setting.getProfileKey();
    }

    /** Id that sets {@code slider} to {@code value} (option index for modes). */
    public static String idOf(Module module, SliderSetting slider, double value) {
        return idOf(module, slider) + "=" + valueName(slider, value);
    }

    /** Resolves an id, ignoring case and spaces in module, setting and option names. */
    public static DialSlice resolve(String text) {
        String id =
                text == null ? "" : text.replaceAll("[\\p{Cntrl}\u00a7]", "").trim();
        int space = id.indexOf(' ');
        if (space > 0) {
            String rest = id.substring(space + 1).trim();
            switch (id.substring(0, space).toLowerCase(Locale.ROOT)) {
                case "cmd":
                    String prefix = Feral.commandManager == null ? "." : Feral.commandManager.getPrefix();
                    if (rest.length() > prefix.length() && rest.startsWith(prefix) && !rest.startsWith("/")) {
                        rest = rest.substring(prefix.length());
                        return new DialSlice(Kind.FERAL, "feral " + rest, null, null, rest);
                    }
                    return new DialSlice(Kind.CMD, "cmd " + rest, null, null, rest);
                case "feral":
                    return new DialSlice(Kind.FERAL, "feral " + rest, null, null, rest);
                case "profile":
                    return Feral.profileManager == null || Feral.profileManager.getProfile(rest) == null
                            ? missing(id)
                            : new DialSlice(
                                    Kind.PROFILE,
                                    "profile "
                                            + Feral.profileManager
                                                    .getProfile(rest)
                                                    .getName(),
                                    null,
                                    null,
                                    Feral.profileManager.getProfile(rest).getName());
                case "script":
                    Dial.ScriptEntry entry = Dial.findEntry(rest);
                    return entry == null
                            ? missing(id)
                            : new DialSlice(Kind.SCRIPT, "script " + entry.id(), null, null, entry.id());
                default:
                    break;
            }
        }

        Module module = findModule(id);
        if (module != null && module.canBeEnabled()) {
            return new DialSlice(Kind.MODULE, idOf(module), module, null, null);
        }
        // Module and setting names can contain dots themselves, so try every split
        for (int dot = id.indexOf('.'); dot >= 0; dot = id.indexOf('.', dot + 1)) {
            module = findModule(id.substring(0, dot));
            DialSlice slice = module == null ? null : resolveSetting(module, id.substring(dot + 1));
            if (slice != null) {
                return slice;
            }
        }
        return missing(id);
    }

    private static DialSlice missing(String id) {
        return new DialSlice(Kind.MISSING, id, null, null, null);
    }

    private static DialSlice resolveSetting(Module module, String text) {
        Setting setting = findSetting(module, text);
        if (setting instanceof KeySetting) {
            return new DialSlice(Kind.KEY, idOf(module, setting), module, setting, null);
        }
        if (setting instanceof ButtonSetting
                || setting instanceof SliderSetting && ((SliderSetting) setting).isString) {
            return new DialSlice(Kind.SETTING, idOf(module, setting), module, setting, null);
        }
        for (int equals = text.indexOf('='); equals >= 0; equals = text.indexOf('=', equals + 1)) {
            setting = findSetting(module, text.substring(0, equals));
            if (setting instanceof SliderSetting) {
                String value = findValue((SliderSetting) setting, text.substring(equals + 1));
                if (value != null) {
                    return new DialSlice(Kind.SET, idOf(module, setting) + "=" + value, module, setting, value);
                }
            }
        }
        return null;
    }

    private static Module findModule(String name) {
        name = name.trim();
        if (name.toLowerCase(Locale.ROOT).startsWith("sc-")) {
            String script = normalize(name.substring(3));
            for (Module module : scripts()) {
                if (normalize(module.getName()).equals(script)) {
                    return module;
                }
            }
            return null;
        }
        return ModuleManager.getModule(name);
    }

    private static Setting findSetting(Module module, String key) {
        String normalized = normalize(key);
        for (Setting setting : module.getSettings()) {
            if (linkable(setting) && normalize(setting.getProfileKey()).equals(normalized)) {
                return setting;
            }
        }
        // ".dial add" also accepts a grouped setting without its group name
        for (Setting setting : module.getSettings()) {
            if (linkable(setting) && normalize(setting.getName()).equals(normalized)) {
                return setting;
            }
        }
        return null;
    }

    private static String findValue(SliderSetting slider, String text) {
        String normalized = normalize(text);
        if (slider.canBeDisabled && (normalized.equals("disabled") || normalized.equals("-1"))) {
            return "Disabled";
        }
        if (slider.isString) {
            for (String option : slider.getOptions()) {
                if (normalize(option).equals(normalized)) {
                    return option;
                }
            }
            return null;
        }
        try {
            double number = Double.parseDouble(normalized);
            return Double.isFinite(number) ? Utils.asWholeNum(number) : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static boolean linkable(Setting setting) {
        return setting instanceof SliderSetting
                || setting instanceof KeySetting
                || setting instanceof ButtonSetting && !((ButtonSetting) setting).isMethodButton;
    }

    private static Iterable<Module> scripts() {
        return Feral.scriptManager == null ? new ArrayList<>() : new ArrayList<>(Feral.scriptManager.scripts.values());
    }

    private static String normalize(String value) {
        return value.replace(" ", "").toLowerCase(Locale.ROOT);
    }

    /** Ids that continue {@code query}, for tab completion. */
    public static List<String> suggest(String query) {
        List<String> all = new ArrayList<>();
        for (int dot = query.indexOf('.'); dot >= 0; dot = query.indexOf('.', dot + 1)) {
            Module module = findModule(query.substring(0, dot));
            if (module == null) {
                continue;
            }
            int equals = query.indexOf('=', dot);
            Setting chosen = equals < 0 ? null : findSetting(module, query.substring(dot + 1, equals));
            if (chosen instanceof SliderSetting) {
                SliderSetting slider = (SliderSetting) chosen;
                // Suggestions must start with what was typed, so keep the typed setting name
                String typed = query.substring(0, equals + 1);
                if (slider.isString) {
                    for (String option : slider.getOptions()) {
                        all.add(typed + option);
                    }
                } else {
                    all.add(typed + valueName(slider, slider.getInput()));
                }
            } else {
                for (Setting setting : module.getSettings()) {
                    if (linkable(setting)) {
                        boolean number = setting instanceof SliderSetting && !((SliderSetting) setting).isString;
                        all.add(idOf(module, setting) + (number ? "=" : ""));
                    }
                }
            }
        }
        if (all.isEmpty()) {
            all.add("cmd ");
            for (Dial.ScriptEntry entry : Dial.activeEntries()) {
                all.add("script " + entry.id());
            }
            if (Feral.profileManager != null) {
                Feral.profileManager.profiles.forEach(profile -> all.add("profile " + profile.getName()));
            }
            for (Module module : Feral.getModuleManager().getModules()) {
                if (module.canBeEnabled()) {
                    all.add(idOf(module));
                }
            }
            for (Module module : scripts()) {
                all.add(idOf(module));
            }
        }
        String normalized = normalize(query);
        all.removeIf(option -> !normalize(option).startsWith(normalized));
        return all;
    }

    /* --------------------------------------------------------------------- display */

    private static String valueName(SliderSetting slider, double value) {
        if (slider.canBeDisabled && value == -1.0) {
            return "Disabled";
        }
        if (slider.isString) {
            String[] options = slider.getOptions();
            return options[(int) Math.max(0L, Math.min(options.length - 1, Math.round(value)))];
        }
        return Utils.asWholeNum(value);
    }

    private static String keyName(int code) {
        if (code == 0) return "(no key)";
        if (code == 1069) return "scroll up";
        if (code == 1070) return "scroll down";
        if (code >= 1000) return "mouse " + (code - 999);
        String name = org.lwjgl.input.Keyboard.getKeyName(code);
        return name == null ? "key " + code : name;
    }

    private static String onOff(boolean on) {
        return on ? "On" : "Off";
    }

    private String currentValue() {
        return this.setting instanceof ButtonSetting
                ? onOff(((ButtonSetting) this.setting).isToggled())
                : valueName((SliderSetting) this.setting, ((SliderSetting) this.setting).getInput());
    }

    private String groupName() {
        GroupSetting group = this.setting instanceof ButtonSetting
                ? ((ButtonSetting) this.setting).group
                : this.setting instanceof KeySetting
                        ? ((KeySetting) this.setting).group
                        : ((SliderSetting) this.setting).groupSetting;
        return group == null ? null : group.getName();
    }

    /** "Enable(d)" says nothing on its own, so those take the name of what they enable. */
    private boolean isEnableSwitch() {
        String name = this.setting.getName().trim();
        return this.setting instanceof ButtonSetting
                && (name.equalsIgnoreCase("Enable") || name.equalsIgnoreCase("Enabled"));
    }

    private String settingTitle() {
        if (!this.isEnableSwitch()) {
            return this.setting.getName();
        }
        return this.groupName() == null ? this.module.getName() : this.groupName();
    }

    /** Where a setting lives, longest version first: "Block Overlay > Outline", then "Outline". Empty for non-settings. */
    public String[] contexts() {
        if (this.setting == null) {
            return new String[0];
        }
        String name = this.module.getName();
        String group = this.groupName();
        if (group != null && !this.isEnableSwitch()) {
            return new String[] {name + " > " + group, group};
        }
        return name.equals(this.settingTitle()) ? new String[0] : new String[] {name};
    }

    /** Full name of a setting, e.g. "Block Overlay > Outline > Visible". */
    private String settingPath() {
        String[] contexts = this.contexts();
        return (contexts.length == 0 ? "" : contexts[0] + " > ") + this.settingTitle();
    }

    /** Name inside the slice: the user's own, or {@link #title()}. */
    public String displayName() {
        return this.customName != null ? this.customName : this.title();
    }

    /** Short name of what the slice does. Scripts get this one, so renaming a slice can't break them. */
    public String title() {
        switch (this.kind) {
            case MODULE:
                return this.module.getName();
            case SETTING:
            case SET:
            case KEY:
                return this.settingTitle();
            case SCRIPT:
                return this.value.substring(this.value.indexOf('/') + 1);
            case FERAL:
            case PROFILE:
            case CMD:
                return this.value;
            default:
                return this.id;
        }
    }

    /** The value a set slice changes to when picked, or null when there is nothing to change. */
    public String nextValue() {
        if (this.kind != Kind.SET) {
            return null;
        }
        Original original = this.original();
        if (original != null && original.sliceId.equals(this.id)) {
            return original.value;
        }
        return this.currentValue().equals(this.value) ? null : this.value;
    }

    public Tone tone() {
        switch (this.kind) {
            case MODULE:
                return this.module.isEnabled() ? Tone.ON : Tone.OFF;
            case SETTING:
                if (this.setting instanceof ButtonSetting) {
                    return ((ButtonSetting) this.setting).isToggled() ? Tone.ON : Tone.OFF;
                }
                return Tone.NONE;
            case SET:
                return this.value.equals(this.nextValue()) ? Tone.OLD : Tone.DIAL;
            case PROFILE:
                return Feral.currentProfile != null
                                && Feral.currentProfile.getName().equals(this.value)
                        ? Tone.ON
                        : Tone.NONE;
            default:
                return Tone.NONE;
        }
    }

    /** Current state, shown below the title. */
    public String state() {
        switch (this.kind) {
            case MODULE:
                return onOff(this.module.isEnabled());
            case SETTING:
                return this.currentValue();
            case SET:
                String next = this.nextValue();
                return this.currentValue() + (next == null ? "" : " > " + next);
            case PROFILE:
                return Feral.currentProfile != null
                                && Feral.currentProfile.getName().equals(this.value)
                        ? "Current profile"
                        : "Profile";
            case SCRIPT:
                Dial.ScriptEntry entry = Dial.findEntry(this.value);
                return entry == null ? "Script off" : entry.description;
            case CMD:
                return this.value.startsWith("/") ? "Command" : "Chat";
            case FERAL:
                return "Feral command";
            case KEY:
                return "Press " + keyName(((KeySetting) this.setting).getKey());
            default:
                return "Not found";
        }
    }

    /** Full description, e.g. "KillAura > Sort mode (cycle)". */
    public String label() {
        switch (this.kind) {
            case SETTING:
                return this.settingPath() + (this.setting instanceof ButtonSetting ? " (flip)" : " (cycle)");
            case SET:
                return this.settingPath() + " = " + this.value;
            case KEY:
                return this.settingPath() + " (press)";
            case MODULE:
                return this.module.getName();
            default:
                return this.id;
        }
    }

    /* ------------------------------------------------------------------------- run */

    /** Does what the slice is for and returns the text for the toast. */
    public String run() {
        switch (this.kind) {
            case MODULE:
                this.module.toggle();
                return this.module.getName() + (this.module.isEnabled() ? " enabled" : " disabled");
            case SETTING:
                if (this.setting instanceof ButtonSetting) {
                    ButtonSetting button = (ButtonSetting) this.setting;
                    button.toggle();
                    this.module.guiButtonToggled(button);
                    this.markUnsaved();
                } else {
                    SliderSetting slider = (SliderSetting) this.setting;
                    double next = slider.getInput() + 1.0;
                    if (next > slider.getMax()) {
                        next = slider.canBeDisabled ? -1.0 : 0.0;
                    }
                    this.setSlider(valueName(slider, next));
                }
                return this.settingPath() + " -> " + this.currentValue();
            case SET:
                this.setOrRestore();
                return this.settingPath() + " -> " + this.currentValue();
            case KEY:
                ((KeySetting) this.setting).pulse();
                return "Pressed " + this.settingPath();
            case PROFILE:
                return Feral.profileManager.loadProfile(this.value)
                        ? "Loaded profile " + this.value
                        : "Couldn't load profile " + this.value;
            case CMD:
                if (!ClientPlatform.ClientCommandHandler.instance.handle(this.value)) {
                    IMinecraftInstance.mc.player.sendChat(this.value);
                }
                return "Sent " + this.value;
            case FERAL:
                // Never falls through to the server: a Feral command in public chat would give you away
                return Feral.commandManager.handleChatMessage(Feral.commandManager.getPrefix() + this.value)
                        ? "Ran " + this.value
                        : "Chat Commands is off";
            case SCRIPT:
                Dial.ScriptEntry entry = Dial.findEntry(this.value);
                if (entry == null) {
                    return this.title() + " not found";
                }
                entry.action.run();
                return this.title() + " selected";
            default:
                return this.id + " not found";
        }
    }

    /** Called on profile load: the old values belong to the previous profile. */
    public static void forgetOriginals() {
        ORIGINALS.clear();
    }

    /** The remembered value, or null when there is none or the setting was changed outside the Dial since. */
    private Original original() {
        Original original = ORIGINALS.get(idOf(this.module, this.setting));
        return original != null && original.applied.equals(this.currentValue()) ? original : null;
    }

    private void setOrRestore() {
        String key = idOf(this.module, this.setting);
        String current = this.currentValue();
        Original original = this.original();
        if (original != null && original.sliceId.equals(this.id)) {
            ORIGINALS.remove(key);
            this.setSlider(original.value);
            return;
        }
        // Going from one set slice to another keeps the value from before the first one
        String before = original != null ? original.value : current;
        this.setSlider(this.value);
        String applied = this.currentValue();
        if (!applied.equals(before)) {
            ORIGINALS.put(key, new Original(before, applied, this.id));
        } else {
            ORIGINALS.remove(key);
        }
    }

    private static final class Original {
        final String value;
        final String applied;
        final String sliceId;

        Original(String value, String applied, String sliceId) {
            this.value = value;
            this.applied = applied;
            this.sliceId = sliceId;
        }
    }

    /** Goes through loadProfile, which already handles option names, "Disabled" and out-of-range values. */
    private void setSlider(String newValue) {
        SliderSetting slider = (SliderSetting) this.setting;
        double previous = slider.getInput();
        JsonObject data = new JsonObject();
        if (newValue.equals("Disabled") && slider.canBeDisabled) {
            data.addProperty(slider.getProfileKey(), -1);
        } else if (slider.isString) {
            data.addProperty(slider.getProfileKey(), newValue);
        } else {
            data.addProperty(slider.getProfileKey(), Double.parseDouble(newValue));
        }
        slider.loadProfile(data);
        // Updates the ClickGUI sliders and KillAura's range limits
        ForgeEvents.MinecraftForge.EVENT_BUS.post(new PostSetSliderEvent(previous, slider.getInput()));
        this.markUnsaved();
    }

    private void markUnsaved() {
        if (Feral.currentProfile != null && !this.module.ignoreOnSave) {
            Feral.currentProfile.getModule().saved = false;
        }
    }
}
