package love.crysh.e;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import love.crysh.e.coordinate.Vec3;
import love.crysh.e.model.FlatSystem;
import love.crysh.e.space.Axis3;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class SaveDirectoryTest {
    @TempDir
    Path directory;

    @Test
    void defaultSaveUsesStartupTimeAndNeverReopensAnExistingDirectory() throws IOException {
        Path root = directory.resolve("saves");
        var startedAt = LocalDateTime.of(2026, 1, 2, 3, 4, 5, 987_000_000);
        Path first = SaveDirectory.resolve(root, null, startedAt);
        assertEquals(root.resolve("2026-01-02_03-04-05"), first);
        Vec3 changed = Vec3.of(1, 5, 2);
        try (Axis3 axis = SaveDirectory.open(first, true, FlatSystem.class)) {
            axis.set(changed, true);
        }
        byte[] current = Files.readAllBytes(first.resolve("CURRENT"));
        IOException failure = assertThrows(IOException.class,
                () -> SaveDirectory.open(first, true, FlatSystem.class));
        assertTrue(failure.getMessage().contains("-Delectron.saveName"));
        assertArrayEquals(current, Files.readAllBytes(first.resolve("CURRENT")));

        Path second = SaveDirectory.resolve(root, null, startedAt.plusSeconds(1));
        try (Axis3 axis = SaveDirectory.open(second, true, FlatSystem.class)) {
            assertFalse(axis.get(changed));
        }
    }

    @Test
    void namedSaveCreatesAndReopensTheSameWorldWithExclusiveWriterAccess() throws IOException {
        Path root = directory.resolve("saves");
        Path named = SaveDirectory.resolve(root, "my world", null);
        assertEquals(root.resolve("my world"), named);
        Vec3 changed = Vec3.of(1, 5, 2);
        try (Axis3 axis = SaveDirectory.open(named, false, FlatSystem.class)) {
            axis.set(changed, true);
            IOException failure = assertThrows(IOException.class,
                    () -> SaveDirectory.open(named, false, FlatSystem.class));
            assertTrue(failure.getMessage().contains("already open"));
        }
        try (Axis3 axis = SaveDirectory.open(named, false, FlatSystem.class)) {
            assertTrue(axis.get(changed));
        }
    }

    @Test
    void rejectsLegacyAndIncompleteSavesWithoutInitializingThem() throws IOException {
        Path legacy = directory.resolve("saves").resolve("copied-legacy");
        try (Axis3 axis = Axis3.open(legacy, FlatSystem.class)) {
            axis.set(Vec3.of(1, 5, 2), true);
        }
        byte[] current = Files.readAllBytes(legacy.resolve("CURRENT"));
        assertThrows(IOException.class, () -> SaveDirectory.open(legacy, false, FlatSystem.class));
        assertArrayEquals(current, Files.readAllBytes(legacy.resolve("CURRENT")));
        assertFalse(Files.exists(legacy.resolve("electron.save")));

        Path incomplete = directory.resolve("saves").resolve("incomplete");
        SaveDirectory.open(incomplete, false, FlatSystem.class).close();
        Files.delete(incomplete.resolve("CURRENT"));
        assertThrows(IOException.class, () -> SaveDirectory.open(incomplete, false, FlatSystem.class));
        assertFalse(Files.exists(incomplete.resolve("CURRENT")));
    }

    @Test
    void rejectsPathsAndInvalidDirectoryNames() {
        for (String name : List.of("", " ", ".", "..", "../outside", "a/b", "a\\b", "C:drive",
                "/absolute", "trailing.", "trailing ", "CON", "NUL.txt")) {
            assertThrows(IllegalArgumentException.class, () -> SaveDirectory.resolve(directory, name, null), name);
        }
    }
}
