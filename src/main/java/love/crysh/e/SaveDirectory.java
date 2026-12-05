package love.crysh.e;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.regex.Pattern;

import love.crysh.e.model.BlockSystem;
import love.crysh.e.space.Axis3;

import static java.nio.file.StandardOpenOption.CREATE_NEW;
import static java.nio.file.StandardOpenOption.READ;
import static java.nio.file.StandardOpenOption.WRITE;

final class SaveDirectory {
    private static final DateTimeFormatter TIMESTAMP = DateTimeFormatter.ofPattern("uuuu-MM-dd_HH-mm-ss", Locale.ROOT);
    private static final Pattern DEVICE_NAME = Pattern.compile("(?i)(CON|PRN|AUX|NUL|COM[1-9\\u00B9\\u00B2\\u00B3]"
            + "|LPT[1-9\\u00B9\\u00B2\\u00B3])(?: *\\..*)?");
    private static final String MARKER = "electron.save";
    private static final String VERSION = "Electron save 1\n";

    private SaveDirectory() {
    }

    static Path resolve(Path root, String name, LocalDateTime startedAt) {
        if (name == null) {
            return root.resolve(TIMESTAMP.format(startedAt));
        }
        if (name.isBlank() || name.endsWith(".") || name.endsWith(" ") || DEVICE_NAME.matcher(name).matches()
                || name.chars().anyMatch(c -> c < 32 || "<>:\"/\\|?*".indexOf(c) >= 0)) {
            throw new IllegalArgumentException("electron.saveName must be a valid single directory name");
        }
        return root.resolve(name);
    }

    static Axis3 open(Path directory, boolean requireNew, Class<? extends BlockSystem> system) throws IOException {
        Path target = directory.toAbsolutePath().normalize();
        Path parent = target.getParent();
        if (parent == null) {
            throw new IOException("Invalid Electron save directory: " + target);
        }
        Files.createDirectories(parent);
        try {
            Files.createDirectory(target);
        } catch (FileAlreadyExistsException e) {
            if (requireNew) {
                throw new IOException("Save directory already exists: " + target
                        + ". Set -Delectron.saveName to choose a save.", e);
            }
            validate(target);
            return Axis3.open(target, system);
        }

        Axis3 axis = Axis3.open(target, system);
        try {
            writeVersion(target, parent);
            return axis;
        } catch (IOException | RuntimeException failure) {
            try {
                axis.close();
            } catch (IOException | RuntimeException closeFailure) {
                failure.addSuppressed(closeFailure);
            }
            throw failure;
        }
    }

    private static void validate(Path target) throws IOException {
        Path marker = target.resolve(MARKER);
        if (!Files.isDirectory(target, LinkOption.NOFOLLOW_LINKS)
                || !Files.isRegularFile(marker, LinkOption.NOFOLLOW_LINKS)
                || Files.size(marker) != VERSION.length()
                || !VERSION.equals(Files.readString(marker, StandardCharsets.US_ASCII))) {
            throw new IOException("Unsupported Electron save: " + target);
        }
        if (!Files.isRegularFile(target.resolve("CURRENT"), LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("CURRENT is missing from Electron save: " + target);
        }
    }

    private static void writeVersion(Path target, Path parent) throws IOException {
        try (FileChannel channel = FileChannel.open(target.resolve(MARKER), CREATE_NEW, WRITE)) {
            var version = StandardCharsets.US_ASCII.encode(VERSION);
            while (version.hasRemaining()) {
                channel.write(version);
            }
            channel.force(true);
        }
        if (!System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows")) {
            // The version marker and reserved directories are outside Axis3's commit protocol.
            for (Path path : new Path[] {target, parent, parent.getParent()}) {
                if (path != null) {
                    try (FileChannel channel = FileChannel.open(path, READ)) {
                        channel.force(true);
                    }
                }
            }
        }
    }
}
