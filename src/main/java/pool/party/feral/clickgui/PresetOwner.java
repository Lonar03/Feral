package pool.party.feral.clickgui;

import java.util.List;
import pool.party.feral.module.impl.player.BedDefense.Preset;

/** What the preset window shows and edits. Methods that return text return an error, or null when it worked. */
public interface PresetOwner {
    String NAME_USED = "That name is already used.", NAME_IN_FILE = "That preset name is already in the file.";

    String title();

    String listTitle();

    String recordHint();

    boolean canReorder();

    List<Preset> orderedPresets();

    boolean isEnabled(Preset preset);

    void togglePreset(Preset preset);

    void movePreset(Preset preset, int to);

    /** Renames it, or deletes it when the name is null. */
    String editCustomPreset(Preset preset, String requestedName);

    String duplicatePreset(Preset preset, String requestedName);

    boolean isRecording();

    String beginRecording(String requestedName);

    void cancelRecording();
}
