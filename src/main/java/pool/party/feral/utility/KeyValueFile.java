package pool.party.feral.utility;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;

/** A text file of {@code key: value} lines, created on first use. */
public final class KeyValueFile {
    private static final String SEPARATOR = ":";
    private static final String SEPARATOR_FULL = SEPARATOR + " ";
    private final Path path;

    public KeyValueFile(String path) {
        this.path = Paths.get(path);
    }

    /** Sets {@code key} (":" is removed from it), replacing an existing line. False when it couldn't be written. */
    public boolean set(String key, String value) {
        if (key == null || key.isEmpty()) {
            return false;
        }

        key = key.replace(SEPARATOR, "");
        String entry = key + SEPARATOR_FULL + value;
        try {
            this.ensureExists();
            List<String> lines = new ArrayList<>(Files.readAllLines(this.path));
            boolean replaced = false;
            for (int i = 0; i < lines.size(); i++) {
                if (lines.get(i).startsWith(key + SEPARATOR_FULL)) {
                    lines.set(i, entry);
                    replaced = true;
                    break;
                }
            }

            if (!replaced) {
                lines.add(entry);
            }

            Files.write(this.path, lines);
            return true;
        } catch (IOException ex) {
            return false;
        }
    }

    /** Removes the line of {@code key} (":" is removed from it). False when the file couldn't be written. */
    public boolean remove(String key) {
        if (key == null || key.isEmpty()) {
            return false;
        }

        String prefix = key.replace(SEPARATOR, "") + SEPARATOR_FULL;
        try {
            this.ensureExists();
            List<String> lines = new ArrayList<>(Files.readAllLines(this.path));
            for (int i = 0; i < lines.size(); i++) {
                if (lines.get(i).startsWith(prefix)) {
                    lines.remove(i);
                    break;
                }
            }

            Files.write(this.path, lines);
            return true;
        } catch (IOException ex) {
            return false;
        }
    }

    /** The value of {@code key}, or null when it isn't set or the file can't be read. */
    public String get(String key) {
        if (key == null || key.isEmpty()) {
            return null;
        }

        try {
            this.ensureExists();
            for (String line : Files.readAllLines(this.path)) {
                if (line.startsWith(key + SEPARATOR_FULL)) {
                    return line.substring((key + SEPARATOR_FULL).length());
                }
            }
        } catch (IOException ignored) {
        }

        return null;
    }

    private void ensureExists() throws IOException {
        if (Files.notExists(this.path)) {
            Files.createDirectories(this.path.getParent());
            Files.createFile(this.path);
        }
    }
}
