package love.crysh.e.space;

import love.crysh.e.coordinate.SectionKey;
import love.crysh.e.coordinate.Vec3;
import love.crysh.e.internal.storage.FileSectionStore;
import love.crysh.e.model.FlatSystem;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

public final class Axis3Regression {
    private static final Vec3 A = Vec3.of(0, 0, 0);
    private static final Vec3 B = Vec3.of(16, 0, 0);
    private static final int SECTION_MAGIC = 0x31434553;
    private static final int RECORD_HEADER_BYTES = 2 * Integer.BYTES;
    private static final int SECTION_PAYLOAD_BYTES = 3 * Integer.BYTES + Section.WORD_COUNT * Long.BYTES;

    private Axis3Regression() { }

    public static void main(String[] args) throws Exception {
        Path directory = Path.of(args[0]);
        if (args.length == 2) {
            FileSectionStore.CommitStep crash = FileSectionStore.CommitStep.valueOf(args[1]);
            try (Axis3 axis = Axis3.open(directory, FlatSystem.class, step -> {
                if (step == crash) {
                    Runtime.getRuntime().halt(37);
                }
            })) {
                updateBatch(axis);
                axis.save();
            }
            throw new AssertionError("Crash hook did not run");
        }
        sec3();
        wrapping(directory.resolve("wrapping"));
        saveAndReopen(directory.resolve("reopen"));
        regionFailure(directory.resolve("region-failure"));
        recoverCommit(directory.resolve("recover"));
        backgroundSave(directory.resolve("background"));
        failedClose(directory.resolve("failed-close"));
        processCrash(directory.resolve("crash"));
        System.out.println("Axis3 regressions passed");
    }

    static void sec3() {
        long[] words = new long[Section.WORD_COUNT];
        words[0] = 1;
        Section section = Section.of(words);
        words[0] = 0;
        check(section.trueCount() == 1 && section.get(A) && !section.isDirty(), "array input and count");
        section.toLongArray()[0] = 0;
        section.set(A, true);
        check(section.get(A) && !section.isDirty(), "array output and no-op set");
        section.set(Vec3.of(15, 15, 15), true);
        section.set(A, false);
        check(section.trueCount() == 1 && section.isDirty(), "count after set and clear");
        section.clear();
        check(section.isEmpty() && section.isDirty(), "whole section clear");
    }

    static void wrapping(Path directory) throws IOException {
        Vec3 lo = Vec3.of(Integer.MIN_VALUE, 0, 0);
        Vec3 hi = Vec3.of(Integer.MAX_VALUE, 0, 0);
        SectionRegion region = new SectionRegion(SectionKey.ofBlock(lo), 1);
        check(region.contains(SectionKey.ofBlock(hi)), "distance at the seam");
        check(!region.contains(SectionKey.ofBlock(Vec3.of(Integer.MAX_VALUE, 16, 0))), "distance of diagonal");
        for (int axis = 0; axis < 3; axis++) {
            checkCaps(axis, 1);
            checkCaps(axis, -1);
        }
        SectionRegion half = new SectionRegion(new SectionKey(0, 0, 0), 1 << 27);
        check(half.contains(SectionKey.MIN, 0, 0) && !half.contains(SectionKey.MIN, SectionKey.MIN, 0), "half cycle");
        check(new SectionRegion(new SectionKey(0, 0, 0), 232471925)
                .contains(SectionKey.MIN, SectionKey.MIN, SectionKey.MIN), "full radius");
        try (Axis3 space = Axis3.open(directory, FlatSystem.class)) {
            check(space.getCacheCapacity() == 4096, "default cache capacity");
            space.set(lo, true);
            space.set(hi, true);
            space.save();
        }
        try (Axis3 space = Axis3.open(directory, FlatSystem.class)) {
            space.setCacheCapacity(0);
            space.updateRegion(hi, 0);
            space.updateRegion(lo, 0);
            check(space.get(hi) && space.get(lo), "independent storage keys on both sides of the seam");
            space.set(hi, false);
            space.updateRegion(A, Integer.MAX_VALUE);
            check(!space.get(hi) && space.get(lo), "dirty empty override survives all-space preloading");
            space.save();
        }
        try (Axis3 space = Axis3.open(directory, FlatSystem.class)) {
            check(!space.get(hi) && space.get(lo), "empty override affects only its own key");
            expectIOException(() -> {
                try (Axis3 second = Axis3.open(directory, FlatSystem.class)) {
                    second.get(A);
                }
            });
        }
    }

    private static void checkCaps(int axis, int direction) throws IOException {
        int[] oldCoordinates = {0, 0, 0};
        int[] newCoordinates = {0, 0, 0};
        oldCoordinates[axis] = direction == 1 ? SectionKey.MAX : SectionKey.MIN;
        newCoordinates[axis] = direction == 1 ? SectionKey.MIN : SectionKey.MAX;
        for (int radius = 0; radius <= 6; radius++) {
            SectionRegion oldRegion = new SectionRegion(new SectionKey(oldCoordinates[0], oldCoordinates[1], oldCoordinates[2]), radius);
            SectionRegion newRegion = new SectionRegion(new SectionKey(newCoordinates[0], newCoordinates[1], newCoordinates[2]), radius);
            SectionRegion.Shift shift = newRegion.unitShiftFrom(oldRegion);
            Set<SectionKey> incoming = new HashSet<>();
            Set<SectionKey> outgoing = new HashSet<>();
            Set<SectionKey> expectedIncoming = new HashSet<>();
            Set<SectionKey> expectedOutgoing = new HashSet<>();
            newRegion.forEachCap(shift, key -> check(incoming.add(key), "duplicate incoming key"));
            oldRegion.forEachCap(shift.opposite(), key -> check(outgoing.add(key), "duplicate outgoing key"));
            newRegion.forEach(key -> {
                if (!oldRegion.contains(key)) {
                    expectedIncoming.add(key);
                }
            });
            oldRegion.forEach(key -> {
                if (!newRegion.contains(key)) {
                    expectedOutgoing.add(key);
                }
            });
            check(incoming.equals(expectedIncoming) && outgoing.equals(expectedOutgoing), "wrap cap equals exact difference");
        }
    }

    static void saveAndReopen(Path directory) throws IOException {
        Map<Vec3, Boolean> expected = new HashMap<>();
        Random random = new Random(71);
        try (Axis3 space = Axis3.open(directory, FlatSystem.class)) {
            for (int x = 0; x < 10_100; x++) {
                Vec3 key = Vec3.of(x * 16, 0, 0);
                space.set(key, true);
                expected.put(key, true);
            }
            space.save();
            for (int i = 0; i < 1500; i++) {
                int x = random.nextInt(10_200) - 50;
                Vec3 key = Vec3.of(x * 16, 0, i % 3);
                boolean value = random.nextBoolean();
                space.set(key, value);
                expected.put(key, value);
                if (i % 101 == 0) {
                    space.setCacheCapacity(i % 23);
                    space.updateRegion(key, i % 37);
                    space.save();
                }
                check(space.get(key) == value, "read own write");
            }
            space.setCacheCapacity(0);
            Vec3 transientKey = Vec3.of(172_000, 0, 0);
            space.set(transientKey, true);
            space.set(transientKey, false);
            expected.put(transientKey, false);
        }
        try (Axis3 space = Axis3.open(directory, FlatSystem.class)) {
            space.setCacheCapacity(5);
            space.updateRegion(Vec3.of(50_000, 0, 0), 80);
            for (Map.Entry<Vec3, Boolean> entry : expected.entrySet()) {
                check(space.get(entry.getKey()) == entry.getValue(), "persisted mismatch at " + entry.getKey());
            }
            for (Vec3 key : expected.keySet()) {
                space.set(key, false);
            }
            space.save();
        }
        try (Axis3 space = Axis3.open(directory, FlatSystem.class)) {
            space.updateRegion(A, Integer.MAX_VALUE);
            for (Vec3 key : expected.keySet()) {
                check(!space.get(key), "cleared block returned: " + key);
            }
            space.set(A, true);
        }
        try (Axis3 space = Axis3.open(directory, FlatSystem.class)) {
            check(space.get(A), "tree could not be updated after clearing the blocks");
        }
    }

    static void regionFailure(Path directory) throws IOException {
        Vec3 old = Vec3.of(160, 0, 0);
        try (Axis3 space = Axis3.open(directory, FlatSystem.class)) {
            space.set(old, true);
            space.save();
            space.set(A, true);
            space.save();
            space.set(B, true);
            space.save();
        }
        SectionRecord oldRecord = findSectionRecord(directory, old);
        SectionRecord newRecord = findSectionRecord(directory, A);
        SectionRecord badRecord = findSectionRecord(directory, B);
        try (Axis3 space = Axis3.open(directory, FlatSystem.class)) {
            space.setCacheCapacity(0);
            space.updateRegion(old, 0);
            oldRecord.corrupt();
            try {
                badRecord.corrupt();
                try {
                    expectIOException(() -> space.updateRegion(A, 1));
                    check(space.get(old), "failed move lost old active section");
                    expectIOException(() -> space.set(B, false));
                    newRecord.corrupt();
                    try {
                        expectIOException(() -> space.get(A));
                    } finally {
                        newRecord.restore();
                    }
                } finally {
                    badRecord.restore();
                }
            } finally {
                oldRecord.restore();
            }
            space.updateRegion(A, 1);
            check(space.get(A) && space.get(B), "retry loads both sections");
        }
    }

    static void recoverCommit(Path directory) throws IOException {
        for (FileSectionStore.CommitStep step : FileSectionStore.CommitStep.values()) {
            Path store = directory.resolve(step.name());
            AtomicReference<FileSectionStore.CommitStep> failAt = new AtomicReference<>();
            try (Axis3 axis = Axis3.open(store, FlatSystem.class, current -> {
                if (failAt.compareAndSet(current, null)) {
                    throw new IOException("injected publication failure");
                }
            })) {
                axis.set(B, true);
                axis.save();
                updateBatch(axis);
                failAt.set(step);
                expectIOException(axis::save);
                check(axis.get(A) && !axis.get(B), "pending view keeps dirty contents");
                axis.set(A, false);
                axis.set(B, true);
                axis.set(Vec3.of(32, 0, 0), true);
                axis.updateRegion(B, 0);
                axis.setCacheCapacity(0);
                axis.save();
            }
            try (Axis3 axis = Axis3.open(store, FlatSystem.class)) {
                check(!axis.get(A) && axis.get(B) && axis.get(Vec3.of(32, 0, 0)),
                        "retry must preserve changes made after the failed batch");
            }
        }
    }

    static void backgroundSave(Path directory) throws IOException, InterruptedException {
        Vec3 cold = Vec3.of(32, 0, 0);
        Vec3 later = Vec3.of(48, 0, 0);
        Vec3 otherBit = Vec3.of(1, 0, 0);
        AtomicBoolean pause = new AtomicBoolean();
        CountDownLatch beforeWrite = new CountDownLatch(1);
        CountDownLatch resume = new CountDownLatch(1);
        try (Axis3 axis = Axis3.open(directory, FlatSystem.class, step -> {
            if (step == FileSectionStore.CommitStep.BEFORE_WRITE && pause.compareAndSet(true, false)) {
                beforeWrite.countDown();
                try {
                    if (!resume.await(10, TimeUnit.SECONDS)) {
                        throw new IOException("Timed out waiting for test edits");
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IOException("Storage thread interrupted", e);
                }
            }
        })) {
            axis.set(B, true);
            axis.set(cold, true);
            axis.save();
            axis.setCacheCapacity(0);
            axis.updateRegion(A, 1);
            updateBatch(axis);
            for (int i = 0; i < 520; i++) {
                axis.set(Vec3.of(16000 + 16 * i, 0, 0), true);
            }
            pause.set(true);
            axis.requestSave();
            axis.serviceSaves();
            try {
                check(beforeWrite.await(10, TimeUnit.SECONDS), "worker reached the pre-encoding latch");
                axis.set(A, false);
                axis.set(otherBit, true);
                axis.set(otherBit, false);
                axis.set(B, true);
                axis.set(later, true);
                axis.updateRegion(cold, 0);
                axis.requestSave();
                axis.requestSave();
                axis.serviceSaves();
                check(!axis.get(A) && axis.get(B) && axis.get(cold) && axis.get(later),
                        "live writes, empty overrides and cold reads remain accessible while the writer is blocked");
            } finally {
                resume.countDown();
            }
            axis.save();
            check(!axis.get(A) && !axis.get(otherBit) && axis.get(B), "the final barrier commits the later changes");
        }
        List<Long> savedFirstWords = findSectionRecords(directory, A).stream()
                .map(SectionRecord::firstWord).sorted().toList();
        check(savedFirstWords.equals(List.of(0L, 1L)), "the frozen and empty bitmaps must be written separately");
        try (Axis3 axis = Axis3.open(directory, FlatSystem.class)) {
            check(!axis.get(A) && !axis.get(otherBit) && axis.get(B) && axis.get(cold) && axis.get(later)
                    && axis.get(Vec3.of(16000 + 16 * 519, 0, 0)), "both batches survive reopen");
        }
    }

    static void failedClose(Path directory) throws IOException {
        Axis3 axis = Axis3.open(directory, FlatSystem.class, step -> {
            if (step == FileSectionStore.CommitStep.BEFORE_PUBLISH) {
                throw new IOException("injected final save failure");
            }
        });
        axis.set(A, true);
        expectIOException(axis::close);
        axis.close();
        try (Axis3 reopened = Axis3.open(directory, FlatSystem.class)) {
            check(!reopened.get(A), "failed close releases the lock and keeps the old root");
            reopened.set(B, true);
        }
        try (Axis3 reopened = Axis3.open(directory, FlatSystem.class)) {
            check(reopened.get(B), "the store remains writable after a failed close");
        }
    }

    static void processCrash(Path directory) throws IOException, InterruptedException {
        for (FileSectionStore.CommitStep step : FileSectionStore.CommitStep.values()) {
            Path store = directory.resolve(step.name());
            try (Axis3 axis = Axis3.open(store, FlatSystem.class)) {
                axis.set(B, true);
            }
            String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
            String classpath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
            Process child = new ProcessBuilder(java, "-cp", classpath, Axis3Regression.class.getName(),
                    store.toString(), step.name()).inheritIO().start();
            check(child.waitFor() == 37, "child exited at publication boundary");
            try (Axis3 axis = Axis3.open(store, FlatSystem.class)) {
                boolean put = axis.get(A);
                boolean clear = !axis.get(B);
                check(put == clear, "reopen saw a partial batch");
                check(put == (step == FileSectionStore.CommitStep.AFTER_PUBLISH), "unexpected published root");
            }
        }
    }

    private static void updateBatch(Axis3 axis) throws IOException {
        axis.set(A, true);
        axis.set(B, false);
    }

    private static SectionRecord findSectionRecord(Path directory, Vec3 position) throws IOException {
        List<SectionRecord> records = findSectionRecords(directory, position);
        check(records.size() == 1, "expected one fixture record for " + SectionKey.ofBlock(position));
        return records.getFirst();
    }

    private static List<SectionRecord> findSectionRecords(Path directory, Vec3 position) throws IOException {
        SectionKey key = SectionKey.ofBlock(position);
        List<SectionRecord> matches = new ArrayList<>();
        try (Stream<Path> files = Files.list(directory)) {
            for (Path file : files.filter(Files::isRegularFile).toList()) {
                ByteBuffer data = ByteBuffer.wrap(Files.readAllBytes(file)).order(ByteOrder.LITTLE_ENDIAN);
                int checksumDistance = RECORD_HEADER_BYTES + SECTION_PAYLOAD_BYTES;
                int lastStart = data.limit() - checksumDistance - Integer.BYTES;
                for (int offset = 0; offset <= lastStart; offset++) {
                    if (data.getInt(offset) != SECTION_MAGIC || data.getInt(offset + 4) != SECTION_PAYLOAD_BYTES) {
                        continue;
                    }
                    int payload = offset + RECORD_HEADER_BYTES;
                    if (!key.matches(data.getInt(payload), data.getInt(payload + 4), data.getInt(payload + 8))) {
                        continue;
                    }
                    int checksumOffset = offset + checksumDistance;
                    matches.add(new SectionRecord(file, checksumOffset, data.get(checksumOffset),
                            data.getLong(checksumOffset - Section.WORD_COUNT * Long.BYTES)));
                }
            }
        }
        return matches;
    }

    private record SectionRecord(Path file, long checksumOffset, byte checksumByte, long firstWord) {
        void corrupt() throws IOException {
            writeChecksumByte((byte) ~checksumByte);
        }

        void restore() throws IOException {
            writeChecksumByte(checksumByte);
        }

        private void writeChecksumByte(byte value) throws IOException {
            try (FileChannel channel = FileChannel.open(file, StandardOpenOption.WRITE)) {
                ByteBuffer byteToWrite = ByteBuffer.wrap(new byte[] { value });
                while (byteToWrite.hasRemaining()) {
                    channel.write(byteToWrite, checksumOffset + byteToWrite.position());
                }
            }
        }
    }

    private static void expectIOException(IOAction action) throws IOException {
        try {
            action.run();
        } catch (IOException expected) {
            return;
        }
        throw new AssertionError("Expected IOException");
    }

    private static void check(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    @FunctionalInterface
    private interface IOAction {
        void run() throws IOException;
    }
}
