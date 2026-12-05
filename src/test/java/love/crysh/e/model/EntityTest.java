package love.crysh.e.model;

import love.crysh.e.ElectronTick;
import love.crysh.e.coordinate.Vec3;
import love.crysh.e.space.Axis3;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class EntityTest {
    @TempDir
    Path directory;

    @Test
    void doesNotMoveInsideASolidBlockOrWhenAlreadySupported() throws Exception {
        try (Axis3 axis = Axis3.open(directory, FlatSystem.class)) {
            assertEquals(-1, Entity.findLandingY(axis, 0, -1, 0));
            assertEquals(0, Entity.findLandingY(axis, 0, 0, 0));
        }
    }

    @Test
    void readsPersistedAndResidentSectionsBeforeGeneratingIndividualBlocks() throws Exception {
        int x = -1;
        int z = 16;
        Path current = directory.resolve("CURRENT");
        try (Axis3 axis = Axis3.open(directory, FlatSystem.class)) {
            axis.set(Vec3.of(x, 17, z), true);
            axis.set(Vec3.of(x, 8, z), true);
            axis.set(Vec3.of(x - 1, 33, z), true);
        }
        try (Axis3 axis = Axis3.open(directory, RecordingSystem.class)) {
            byte[] checkpoint = Files.readAllBytes(current);
            assertEquals(18, Entity.findLandingY(axis, x, 49, z));
            assertEquals(List.of(Vec3.of(x, 49, z), Vec3.of(x, 48, z)), RecordingSystem.probes);
            axis.save();
            assertArrayEquals(checkpoint, Files.readAllBytes(current));

            axis.set(Vec3.of(x, 27, z), true);
            RecordingSystem.probes.clear();
            assertEquals(28, Entity.findLandingY(axis, x, 49, z));
            assertEquals(List.of(Vec3.of(x, 49, z), Vec3.of(x, 48, z)), RecordingSystem.probes);
        }
    }

    @Test
    void generatesOnlyTheBlocksProbedInAnUnsavedColumn() throws Exception {
        int x = -1;
        int z = 16;
        try (Axis3 axis = Axis3.open(directory, RecordingSystem.class)) {
            assertEquals(0, Entity.findLandingY(axis, x, 2, z));
            assertEquals(List.of(Vec3.of(x, 2, z), Vec3.of(x, 1, z), Vec3.of(x, 0, z), Vec3.of(x, -1, z)),
                    RecordingSystem.probes);
        }
    }

    @Test
    void checksTheLowestBlockWithoutWrappingBelowIt() throws Exception {
        int floor = Integer.MIN_VALUE;
        try (Axis3 axis = Axis3.open(directory, FlatSystem.class)) {
            axis.set(Vec3.of(0, Integer.MAX_VALUE, 0), true);
            for (int offset = 1; offset <= 3; offset++) {
                axis.set(Vec3.of(0, floor + offset, 0), false);
            }
            assertEquals(floor + 1, Entity.findLandingY(axis, 0, floor + 3, 0));

            axis.set(Vec3.of(0, floor, 0), false);
            assertEquals(floor, Entity.findLandingY(axis, 0, floor + 3, 0));
            assertEquals(floor, Entity.findLandingY(axis, 0, floor, 0));
        }
    }

    @Test
    void tickDoesNotCheckOrClearTheInterruptFlag() throws Exception {
        try (Axis3 axis = Axis3.open(directory, RecordingSystem.class)) {
            Vec3 before = Entity.getVec3();
            Thread.currentThread().interrupt();
            try {
                ElectronTick.tick(axis, 1);
                assertEquals(before, Entity.getVec3());
                assertEquals(List.of(before, Vec3.of(before.x(), before.y() - 1, before.z())), RecordingSystem.probes);
                assertTrue(Thread.currentThread().isInterrupted());
            } finally {
                Thread.interrupted();
            }
        }
    }

    public static final class RecordingSystem implements BlockSystem {
        private static final List<Vec3> probes = new ArrayList<>();

        public RecordingSystem() {
            probes.clear();
        }

        @Override
        public boolean fillBlock(int x, int y, int z) {
            probes.add(Vec3.of(x, y, z));
            return y < 0;
        }
    }
}
