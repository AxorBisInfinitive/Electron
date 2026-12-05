package love.crysh.e.model;

import love.crysh.e.coordinate.SectionKey;
import love.crysh.e.coordinate.Vec3;
import love.crysh.e.internal.storage.FileSectionStore;
import love.crysh.e.space.Axis3;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class EntityTest {
    @TempDir
    Path directory;

    @AfterEach
    void resetEntity() throws ReflectiveOperationException {
        placeEntity(0, 0, 0);
    }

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
    void tickDigsOnFlatGroundThenTurnsAndMovesWithoutCheckingTheInterruptFlag() throws Exception {
        placeEntity(0, 0, 0);
        try (Axis3 axis = Axis3.open(directory, FlatSystem.class)) {
            Thread.currentThread().interrupt();
            try {
                Entity.tick(axis);
                assertTrue(Thread.currentThread().isInterrupted());
            } finally {
                Thread.interrupted();
            }
            assertFalse(axis.get(Vec3.of(0, -1, 0)));
            assertEquals(Vec3.of(0, 0, -1), Entity.getVec3());
            assertEquals(Direction.NEGATIVE_Z, Entity.getDirection());
        }
    }

    @Test
    void diggingCanMakeTheSameStepTooHigh() throws Exception {
        placeEntity(0, 0, 0);
        Vec3 step = Vec3.of(1, 0, 0);
        try (Axis3 axis = Axis3.open(directory, FlatSystem.class)) {
            axis.set(step, true);
            Entity.move(axis);
            assertEquals(Vec3.of(0, -1, 0), Entity.getVec3());
            assertEquals(Direction.POSITIVE_X, Entity.getDirection());
            assertTrue(axis.get(step));
            assertFalse(axis.get(Vec3.of(0, -1, 0)));
        }
    }

    @Test
    void flatRuleKeepsTheDigAndTurnWhenTheNewDirectionIsBlocked() throws Exception {
        placeEntity(0, 0, 0);
        try (Axis3 axis = Axis3.open(directory, FlatSystem.class)) {
            axis.set(Vec3.of(0, 0, -1), true);
            Entity.move(axis);
            assertEquals(Vec3.of(0, -1, 0), Entity.getVec3());
            assertEquals(Direction.NEGATIVE_Z, Entity.getDirection());
            assertFalse(axis.get(Vec3.of(0, -1, 0)));
        }
    }

    @Test
    void addingAndClimbingCanEachRaiseTheEntityOneBlockInTheSameMove() throws Exception {
        placeEntity(15, 15, 0);
        try (Axis3 axis = Axis3.open(directory, FlatSystem.class)) {
            axis.set(Vec3.of(15, 14, 0), true);
            axis.set(Vec3.of(16, 15, 0), true);
            axis.set(Vec3.of(16, 16, 0), true);
            Entity.move(axis);
            assertEquals(Vec3.of(16, 17, 0), Entity.getVec3());
            assertTrue(axis.get(Vec3.of(15, 15, 0)));
        }
        try (FileSectionStore store = FileSectionStore.open(directory, step -> {});
                var reader = store.openReader()) {
            assertNotNull(reader.read(new SectionKey(0, 1, 0)));
        }
    }

    @Test
    void cannotWalkThroughATallWallOrClimbWithoutOverheadClearance() throws Exception {
        placeEntity(0, 0, 0);
        try (Axis3 axis = Axis3.open(directory, FlatSystem.class)) {
            axis.set(Vec3.of(1, 0, 0), true);
            axis.set(Vec3.of(1, 1, 0), true);
            axis.set(Vec3.of(1, 2, 0), true);
            Entity.move(axis);
            assertEquals(Vec3.of(0, 1, 0), Entity.getVec3());

            placeEntity(10, 0, 0);
            axis.set(Vec3.of(11, 0, 0), true);
            axis.set(Vec3.of(11, 1, 0), true);
            axis.set(Vec3.of(10, 2, 0), true);
            Entity.move(axis);
            assertEquals(Vec3.of(10, 1, 0), Entity.getVec3());
            assertTrue(axis.get(Vec3.of(10, 0, 0)));
            assertFalse(axis.get(Vec3.of(11, 2, 0)));
        }
    }

    @Test
    void oneLowerAddsAndTurnsTowardTheNewColumn() throws Exception {
        placeEntity(0, 0, 0);
        try (Axis3 axis = Axis3.open(directory, FlatSystem.class)) {
            axis.set(Vec3.of(1, -1, 0), false);
            Entity.move(axis);
            assertEquals(Vec3.of(0, 0, -1), Entity.getVec3());
            assertEquals(Direction.NEGATIVE_Z, Entity.getDirection());
            assertTrue(axis.get(Vec3.of(0, 0, 0)));
        }
    }

    @Test
    void steppingOffADropOnlyMaterializesPositionsTheEntityOccupies() throws Exception {
        placeEntity(15, 32, 0);
        try (Axis3 axis = Axis3.open(directory, RecordingSystem.class)) {
            axis.set(Vec3.of(15, 31, 0), true);
            RecordingSystem.probes.clear();
            Entity.move(axis);
            assertEquals(Vec3.of(16, 0, 0), Entity.getVec3());
            assertTrue(axis.get(Vec3.of(15, 32, 0)));
            assertTrue(RecordingSystem.probes.contains(Vec3.of(16, 20, 0)));
            assertFalse(RecordingSystem.probes.contains(Vec3.of(17, 20, 0)));
        }
        try (FileSectionStore store = FileSectionStore.open(directory, step -> {});
                var reader = store.openReader()) {
            assertNotNull(reader.read(new SectionKey(0, 2, 0)));
            assertNotNull(reader.read(new SectionKey(1, 0, 0)));
            assertNull(reader.read(new SectionKey(1, 2, 0)));
            assertNull(reader.read(new SectionKey(1, 1, 0)));
            assertNull(reader.read(new SectionKey(1, -1, 0)));
        }
    }

    @Test
    void fallingMaterializesTheStartAndLandingButNotTheIntermediateSections() throws Exception {
        placeEntity(0, 49, 0);
        try (Axis3 axis = Axis3.open(directory, RecordingSystem.class)) {
            Entity.fall(axis);
            assertEquals(Vec3.of(0, 0, 0), Entity.getVec3());
            var intermediate = RecordingSystem.probes.stream().filter(pos -> pos.y() >= 16 && pos.y() < 48).toList();
            assertEquals(32, intermediate.size());
            for (int i = 0; i < intermediate.size(); i++) {
                assertEquals(Vec3.of(0, 47 - i, 0), intermediate.get(i));
            }
        }
        try (FileSectionStore store = FileSectionStore.open(directory, step -> {});
                var reader = store.openReader()) {
            assertNotNull(reader.read(new SectionKey(0, 3, 0)));
            assertNotNull(reader.read(new SectionKey(0, 0, 0)));
            assertNull(reader.read(new SectionKey(0, 2, 0)));
            assertNull(reader.read(new SectionKey(0, 1, 0)));
            assertNull(reader.read(new SectionKey(0, -1, 0)));
        }
    }

    @Test
    void fallingWithoutSupportStillMaterializesTheMinimumCoordinate() throws Exception {
        int floor = Integer.MIN_VALUE;
        placeEntity(0, floor + 32, 0);
        try (Axis3 axis = Axis3.open(directory, EmptySystem.class)) {
            Entity.tick(axis);
            assertEquals(Vec3.of(0, floor, 0), Entity.getVec3());
            assertEquals(Direction.POSITIVE_X, Entity.getDirection());
        }
        try (FileSectionStore store = FileSectionStore.open(directory, step -> {});
                var reader = store.openReader()) {
            assertNotNull(reader.read(new SectionKey(0, SectionKey.MIN, 0)));
            assertNull(reader.read(new SectionKey(0, SectionKey.MIN + 1, 0)));
        }
    }

    @Test
    void moveDoesNotWrapHorizontallyOrAboveTheWorld() throws Exception {
        placeEntity(Integer.MAX_VALUE, 0, 0);
        try (Axis3 axis = Axis3.open(directory, FlatSystem.class)) {
            Entity.move(axis);
            assertEquals(Vec3.of(Integer.MAX_VALUE, 0, 0), Entity.getVec3());
            assertTrue(axis.get(Vec3.of(Integer.MAX_VALUE, -1, 0)));

            placeEntity(0, Integer.MAX_VALUE, 0);
            axis.set(Vec3.of(0, Integer.MAX_VALUE - 1, 0), true);
            axis.set(Vec3.of(1, Integer.MAX_VALUE, 0), true);
            Entity.move(axis);
            assertEquals(Vec3.of(0, Integer.MAX_VALUE, 0), Entity.getVec3());
            assertFalse(axis.get(Entity.getVec3()));
        }
    }

    private static void placeEntity(int x, int y, int z) throws ReflectiveOperationException {
        setEntityField("x", x);
        setEntityField("y", y);
        setEntityField("z", z);
        setEntityField("dir", Direction.POSITIVE_X);
    }

    private static void setEntityField(String name, Object value) throws ReflectiveOperationException {
        var field = Entity.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(null, value);
    }

    public static final class EmptySystem implements BlockSystem {
        public EmptySystem() {
        }

        @Override
        public boolean fillBlock(int x, int y, int z) {
            return false;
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
