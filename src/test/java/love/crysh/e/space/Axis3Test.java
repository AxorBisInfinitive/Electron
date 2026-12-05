package love.crysh.e.space;

import love.crysh.e.coordinate.SectionKey;
import love.crysh.e.coordinate.Vec3;
import love.crysh.e.internal.storage.FileSectionStore;
import love.crysh.e.model.BlockSystem;
import love.crysh.e.model.FlatSystem;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.LongBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class Axis3Test {
    @TempDir
    Path directory;

    @Test
    void createsOneBlockSystemPerOpenAndUsesItForEachMissingSection() throws IOException {
        Vec3 solid = Vec3.of(-1, 1, 16);
        Vec3 air = Vec3.of(0, 1, 16);
        try (Axis3 first = Axis3.open(directory.resolve("first"), CoordinateSystem.class)) {
            assertEquals(1, CoordinateSystem.instances);
            assertTrue(first.get(solid));
            assertFalse(first.get(air));
            assertFalse(first.get(Vec3.of(-1, -1, 16)));
            assertEquals(1, CoordinateSystem.instances);
            try (Axis3 second = Axis3.open(directory.resolve("second"), CoordinateSystem.class)) {
                assertEquals(2, CoordinateSystem.instances);
                assertTrue(second.get(solid));
                assertEquals(2, CoordinateSystem.instances);
            }
        }
    }

    @Test
    void rejectsNonPublicNoArgConstructorBeforeCreatingStore() {
        Path store = directory.resolve("store");
        IllegalArgumentException failure = assertThrows(IllegalArgumentException.class,
                () -> Axis3.open(store, PrivateConstructorSystem.class));
        assertTrue(failure.getMessage().contains(PrivateConstructorSystem.class.getName()));
        assertInstanceOf(NoSuchMethodException.class, failure.getCause());
        assertTrue(Files.notExists(store));
    }

    @Test
    void preservesConstructorFailureBeforeCreatingStore() {
        Path store = directory.resolve("store");
        IllegalArgumentException failure = assertThrows(IllegalArgumentException.class,
                () -> Axis3.open(store, ThrowingSystem.class));
        assertTrue(failure.getMessage().contains(ThrowingSystem.class.getName()));
        assertSame(ThrowingSystem.FAILURE, failure.getCause());
        assertTrue(Files.notExists(store));
    }

    @Test
    void generatesTerrainAtWorldCoordinatesWithoutSavingReadsOrNoOpWrites() throws IOException {
        Vec3 ground = Vec3.of(Integer.MIN_VALUE, -1, Integer.MAX_VALUE);
        Vec3 air = Vec3.of(Integer.MIN_VALUE, 0, Integer.MAX_VALUE);
        try (Axis3 axis = Axis3.open(directory, FlatSystem.class, step -> {
            throw new AssertionError("Unmodified generated terrain must not be written");
        })) {
            axis.setCacheCapacity(1);
            axis.updateRegion(ground, 0);
            assertTrue(axis.get(ground));
            assertFalse(axis.get(air));
            assertTrue(axis.get(ground));
            assertTrue(axis.get(Vec3.of(-1, -17, -16)));
            assertTrue(axis.get(Vec3.of(0, Integer.MIN_VALUE, 0)));
            assertFalse(axis.get(Vec3.of(0, Integer.MAX_VALUE, 0)));
            axis.set(ground, true);
            axis.set(air, false);
            axis.save();
        }
    }

    @Test
    void savedBitmapOverridesTheWholeGeneratedSection() throws IOException {
        Vec3 solid = Vec3.of(0, -1, 0);
        Vec3 air = Vec3.of(1, -1, 0);
        long[] words = new long[Section.WORD_COUNT];
        int index = Section.localIndex(solid.x(), solid.y(), solid.z());
        words[index >>> 6] = 1L << (index & 63);
        var oldRecords = new TreeMap<SectionKey, LongBuffer>();
        oldRecords.put(SectionKey.ofBlock(solid), LongBuffer.wrap(words));
        try (FileSectionStore store = FileSectionStore.open(directory, step -> {
        })) {
            store.commit(oldRecords);
        }
        try (Axis3 axis = Axis3.open(directory, FlatSystem.class)) {
            axis.updateRegion(solid, 0);
            assertTrue(axis.get(solid));
            assertFalse(axis.get(air));
            assertTrue(axis.get(Vec3.of(16, -1, 0)));
        }
    }

    @Test
    void occupiedSectionIsSavedOnceEvenWhenEmptyAndCachingIsDisabled() throws IOException {
        Vec3 position = Vec3.of(-1, 1, 16);
        int[] commits = {0};
        try (Axis3 axis = Axis3.open(directory, FlatSystem.class, step -> {
            if (step == FileSectionStore.CommitStep.BEFORE_WRITE) {
                commits[0]++;
            }
        })) {
            axis.setCacheCapacity(0);
            axis.occupySection(position);
            axis.occupySection(Vec3.of(-2, 2, 17));
            axis.save();
            axis.updateRegion(position, 0);
            axis.updateRegion(Vec3.of(32, 1, 16), 0);
            assertFalse(axis.probe(position));
            axis.occupySection(position);
            axis.save();
            assertEquals(1, commits[0]);
        }
        try (Axis3 axis = Axis3.open(directory, CoordinateSystem.class, step -> {
            throw new AssertionError("A saved section without edits must not be written again");
        })) {
            axis.occupySection(position);
            assertFalse(axis.probe(position));
        }
    }

    @Test
    void probeAndScanSeeLiveChangesInTheOccupiedSectionAndAfterLeaving() throws IOException {
        Vec3 solid = Vec3.of(0, 15, 0);
        Vec3 above = Vec3.of(0, 16, 0);
        try (Axis3 axis = Axis3.open(directory, FlatSystem.class)) {
            axis.setCacheCapacity(0);
            axis.occupySection(solid);
            axis.set(solid, true);
            assertTrue(axis.probe(solid));
            assertEquals(15, axis.findSolidAtOrBelow(0, 16, 0).orElseThrow());

            axis.set(solid, false);
            assertFalse(axis.probe(solid));
            assertEquals(-1, axis.findSolidAtOrBelow(0, 16, 0).orElseThrow());

            axis.set(solid, true);
            axis.save();
            axis.occupySection(above);
            assertFalse(axis.probe(above));
            assertTrue(axis.probe(solid));
            assertEquals(15, axis.findSolidAtOrBelow(0, 16, 0).orElseThrow());
        }
    }

    @Test
    void clearedGeneratedSectionStaysEmptyAfterEvictionAndReopen() throws IOException {
        Vec3 first = Vec3.of(-16, -16, -16);
        Vec3 last = Vec3.of(-1, -1, -1);
        Vec3 neighbor = Vec3.of(0, -1, -1);
        try (Axis3 axis = Axis3.open(directory, FlatSystem.class)) {
            axis.setCacheCapacity(1);
            assertTrue(axis.get(last));
            for (int z = -16; z < 0; z++) {
                for (int y = -16; y < 0; y++) {
                    for (int x = -16; x < 0; x++) {
                        axis.set(Vec3.of(x, y, z), false);
                    }
                }
            }
            assertFalse(axis.get(first));
            assertFalse(axis.get(last));
            axis.save();
            assertTrue(axis.get(neighbor));
            assertFalse(axis.get(last));
        }
        try (Axis3 axis = Axis3.open(directory, FlatSystem.class)) {
            axis.setCacheCapacity(0);
            assertFalse(axis.get(first));
            axis.updateRegion(last, Integer.MAX_VALUE);
            assertFalse(axis.get(last));
            assertTrue(axis.get(neighbor));
        }
    }

    @Test
    void sec3MaintainsCountAndDirtyState() {
        Axis3Regression.sec3();
    }

    @Test
    void regionAndStorageWrapAtIntBoundaries() throws IOException {
        Axis3Regression.wrapping(directory);
    }

    @Test
    void cacheAndPersistentIndexSurviveBulkUpdates() throws IOException {
        Axis3Regression.saveAndReopen(directory);
    }

    @Test
    void failedRegionMoveKeepsOldRegion() throws IOException {
        Axis3Regression.regionFailure(directory);
    }

    @Test
    void unresolvedCommitRetainsDirtyBatchUntilRetry() throws IOException {
        Axis3Regression.recoverCommit(directory);
    }

    @Test
    void backgroundSaveKeepsSnapshotAndLaterEditsSeparate() throws IOException, InterruptedException {
        Axis3Regression.backgroundSave(directory);
    }

    @Test
    void failedFinalSaveReleasesStoreLock() throws IOException {
        Axis3Regression.failedClose(directory);
    }

    @Test
    void processCrashAtPublishRecoversWholeBatch() throws IOException, InterruptedException {
        Axis3Regression.processCrash(directory);
    }

    public static final class CoordinateSystem implements BlockSystem {
        private static int instances;

        public CoordinateSystem() {
            instances++;
        }

        @Override
        public boolean fillBlock(int x, int y, int z) {
            return x == -1 && y == 1 && z == 16;
        }
    }

    public static final class PrivateConstructorSystem implements BlockSystem {
        private PrivateConstructorSystem() {
        }

        @Override
        public boolean fillBlock(int x, int y, int z) {
            return false;
        }
    }

    public static final class ThrowingSystem implements BlockSystem {
        private static final IllegalStateException FAILURE = new IllegalStateException("test constructor failure");

        public ThrowingSystem() {
            throw FAILURE;
        }

        @Override
        public boolean fillBlock(int x, int y, int z) {
            return false;
        }
    }
}
