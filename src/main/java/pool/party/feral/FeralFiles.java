package pool.party.feral;

import java.io.File;
import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import net.fabricmc.loader.api.FabricLoader;

/**
 * Feral's config folder, {@code .minecraft/feral/}. Raven-based builds used {@code .minecraft/keystrokes/}; that folder
 * is copied over once by {@link #migrateLegacyDirectory()} and never deleted.
 */
public final class FeralFiles {
    private static final File GAME_DIR = FabricLoader.getInstance().getGameDir().toFile();
    public static final File DIR = new File(GAME_DIR, "feral");
    private static final File LEGACY_DIR = new File(GAME_DIR, "keystrokes");

    private FeralFiles() {}

    /** Runs before anything reads the config: copies keystrokes/ to feral/ when feral/ doesn't exist yet. */
    public static void migrateLegacyDirectory() {
        if (DIR.exists() || !LEGACY_DIR.isDirectory()) {
            return;
        }
        // Copy into a temp folder and rename it at the end, so a copy that fails halfway is retried next launch.
        File temp = new File(GAME_DIR, "feral.migrating");
        Path source = LEGACY_DIR.toPath();
        Path target = temp.toPath();
        try {
            Files.walkFileTree(source, new SimpleFileVisitor<Path>() {
                @Override
                public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) throws IOException {
                    Files.createDirectories(
                            target.resolve(source.relativize(dir).toString()));
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                    Files.copy(
                            file,
                            target.resolve(source.relativize(file).toString()),
                            StandardCopyOption.COPY_ATTRIBUTES,
                            StandardCopyOption.REPLACE_EXISTING);
                    return FileVisitResult.CONTINUE;
                }
            });
            if (!temp.renameTo(DIR)) {
                throw new IOException("rename " + temp + " failed");
            }
            System.out.println("[Feral] Copied config from " + LEGACY_DIR + " to " + DIR);
        } catch (IOException e) {
            System.err.println("[Feral] Couldn't copy " + LEGACY_DIR + " to " + DIR + ": " + e);
        }
    }
}
