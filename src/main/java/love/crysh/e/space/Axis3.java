package love.crysh.e.space;

import love.crysh.e.coordinate.SectionKey;
import love.crysh.e.coordinate.Vec3;
import love.crysh.e.internal.storage.FileSectionStore;
import love.crysh.e.internal.storage.FileSectionStore.ReadSession;
import love.crysh.e.model.BlockSystem;

import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.OptionalInt;
import java.util.concurrent.Future;

/**
 * A sparse, persistent boolean space. The simulation serializes calls to each
 * instance.
 */
public final class Axis3 implements AutoCloseable {
    public static final int DEFAULT_CACHE_CAPACITY = 4096;
    private static final int ENUMERATE_RADIUS = 15;
    private static final int ENUMERATE_CAP_RADIUS = 64;
    private static final int ACKNOWLEDGEMENTS_PER_TICK = 512;

    private final SaveIo io;
    private final ReadSession reader;
    private final BlockSystem blockSystem;
    private final SectionMap residents = new SectionMap();
    private final LinkedHashMap<SectionKey, Entry> cache = new LinkedHashMap<>(16, 0.75f, true);
    private Map<SectionKey, long[]> pending = new LinkedHashMap<>();
    private SaveBatch inFlight;
    private long batchId;
    private boolean saveRequested;
    private SectionRegion region;
    private Entry last;
    private Entry occupied;
    private int cacheCapacity = DEFAULT_CACHE_CAPACITY;
    private boolean closed;

    private Axis3(SaveIo io, BlockSystem blockSystem) {
        this.io = io;
        this.reader = io.reader();
        this.blockSystem = blockSystem;
    }

    /**
     * Opens an existing store or initializes a store with no saved terrain overrides.
     * The supplied class is instantiated once using its public no-argument constructor.
     *
     * @throws IllegalArgumentException if the block system cannot be instantiated
     */
    public static Axis3 open(Path directory, Class<? extends BlockSystem> systemClass) throws IOException {
        return open(directory, systemClass, step -> {
        });
    }

    static Axis3 open(Path directory, Class<? extends BlockSystem> systemClass, FileSectionStore.CommitHook hook)
            throws IOException {
        Objects.requireNonNull(directory, "directory");
        Objects.requireNonNull(systemClass, "systemClass");
        BlockSystem blockSystem;
        try {
            blockSystem = systemClass.getConstructor().newInstance();
        } catch (ReflectiveOperationException failure) {
            Throwable cause = failure instanceof InvocationTargetException invocation ? invocation.getCause() : failure;
            throw new IllegalArgumentException("Could not instantiate block system " + systemClass.getName()
                    + " using its public no-argument constructor", cause);
        }
        return new Axis3(SaveIo.open(directory, hook), blockSystem);
    }

    public boolean get(Vec3 position) throws IOException {
        checkOpen();
        return access(position.x(), position.y(), position.z()).section.getAt(localIndex(position));
    }

    /** Reads one block without generating or retaining a whole section. */
    public boolean probe(Vec3 position) throws IOException {
        return probe(position.x(), position.y(), position.z());
    }

    public boolean probe(int x, int y, int z) throws IOException {
        checkOpen();
        int sx = x >> 4;
        int sy = y >> 4;
        int sz = z >> 4;
        Entry resident = findResident(sx, sy, sz);
        int index = Section.localIndex(x, y, z);
        if (resident != null) {
            return resident.section.getAt(index);
        }
        long[] words = readUnloadedWords(sx, sy, sz);
        return words != null ? Section.getAt(words, index)
                : blockSystem.fillBlock(x, y, z);
    }

    /** Keeps the entity's current section resident and queues its first save if needed. */
    public void occupySection(Vec3 position) throws IOException {
        occupySection(position.x(), position.y(), position.z());
    }

    public void occupySection(int x, int y, int z) throws IOException {
        checkOpen();
        Entry previous = occupied;
        if (previous != null && previous.key.matches(x >> 4, y >> 4, z >> 4)) {
            return;
        }
        Entry entry = access(x, y, z);
        removeFromCache(entry);
        residents.put(entry);
        last = entry;
        occupied = entry;
        if (!entry.committedPresent && !entry.section.isDirty()) {
            entry.section.markDirty();
            queueEdit(entry);
        }
        if (previous != null && !isActive(previous.key)) {
            deactivate(previous);
        }
        trimCache();
    }

    /** Finds the first solid block at or below startY without generating whole sections. */
    public OptionalInt findSolidAtOrBelow(int x, int startY, int z) throws IOException {
        checkOpen();
        int sx = x >> 4;
        int sz = z >> 4;
        int loadedSectionY = SectionKey.MIN - 1;
        Entry resident = null;
        long[] storedWords = null;
        for (long probeY = startY; probeY >= Integer.MIN_VALUE; probeY--) {
            int y = (int) probeY;
            int sy = y >> 4;
            if (sy != loadedSectionY) {
                loadedSectionY = sy;
                resident = findResident(sx, sy, sz);
                storedWords = resident == null ? readUnloadedWords(sx, sy, sz) : null;
            }
            int index = Section.localIndex(x, y, z);
            boolean solid;
            if (resident != null) {
                solid = resident.section.getAt(index);
            } else if (storedWords != null) {
                solid = Section.getAt(storedWords, index);
            } else {
                solid = blockSystem.fillBlock(x, y, z);
            }
            if (solid) {
                return OptionalInt.of(y);
            }
        }
        return OptionalInt.empty();
    }

    public void set(Vec3 position, boolean value) throws IOException {
        set(position.x(), position.y(), position.z(), value);
    }

    public void set(int x, int y, int z, boolean value) throws IOException {
        checkOpen();
        Entry entry = access(x, y, z);
        long[] frozenWords = inFlight == null ? null : inFlight.edits.get(entry.key);
        if (!entry.section.setAt(Section.localIndex(x, y, z), value, frozenWords)) {
            return;
        }
        removeFromCache(entry);
        residents.put(entry);
        last = entry;
        queueEdit(entry);
    }

    public void updateRegion(Vec3 target, int radiusInSections) throws IOException {
        checkOpen();
        SectionRegion next = new SectionRegion(SectionKey.ofBlock(target), radiusInSections);
        if (next.equals(region)) {
            return;
        }
        SectionRegion previous = region;
        SectionRegion.Shift shift = radiusInSections <= ENUMERATE_CAP_RADIUS ? next.unitShiftFrom(previous) : null;
        List<Entry> staged = new ArrayList<>();
        if (!reader.isEmpty()) {
            if (shift != null) {
                next.forEachCap(shift, key -> stagePoint(key, staged));
            } else if (radiusInSections <= ENUMERATE_RADIUS) {
                next.forEach(key -> {
                    if (previous == null || !previous.contains(key)) {
                        stagePoint(key, staged);
                    }
                });
            } else {
                next.forEachXRange((minX, maxX) -> reader.scan(minX, maxX,
                        key -> next.contains(key) && (previous == null || !previous.contains(key))
                                && residents.get(key) == null,
                        (key, words) -> staged.add(new Entry(key, Section.fromStoredWords(words), true))));
            }
        }

        // Everything above this boundary may fail while loading. Publish only after it
        // succeeds.
        if (shift != null) {
            next.forEachCap(shift, key -> activate(residents.get(key)));
            previous.forEachCap(shift.opposite(), key -> deactivate(residents.get(key)));
        } else {
            for (Entry entry : residents.entries()) {
                boolean wasActive = previous != null && previous.contains(entry.key);
                boolean nowActive = next.contains(entry.key);
                if (nowActive && !wasActive) {
                    activate(entry);
                } else if (wasActive && !nowActive) {
                    deactivate(entry);
                }
            }
        }
        for (Entry entry : staged) {
            residents.put(entry);
        }
        region = next;
        trimCache();
    }

    public int getCacheCapacity() {
        checkOpen();
        return cacheCapacity;
    }

    public void setCacheCapacity(int capacity) {
        checkOpen();
        if (capacity < 0) {
            throw new IllegalArgumentException("Negative cache capacity");
        }
        cacheCapacity = capacity;
        trimCache();
    }

    /** Requests one background checkpoint at the next available simulation boundary. */
    public void requestSave() {
        checkOpen();
        saveRequested = true;
    }

    /** Processes a bounded part of a receipt and starts any requested save without waiting for I/O. */
    public void serviceSaves() throws IOException {
        checkOpen();
        IOException failure = finishBatch(false, ACKNOWLEDGEMENTS_PER_TICK);
        if (failure != null) {
            throw failure;
        }
        if (saveRequested) {
            if (inFlight == null) {
                saveRequested = false;
                if (!pending.isEmpty()) {
                    startBatch();
                }
            } else if (inFlight.awaitingRecovery()) {
                saveRequested = false;
                startRecovery(true);
            }
        }
    }

    /** Durably commits the state at this simulation boundary, including any already queued changes. */
    public void save() throws IOException {
        checkOpen();
        if (inFlight != null) {
            boolean triedRecovery = inFlight.recovering;
            if (inFlight.awaitingRecovery()) {
                startRecovery(false);
                triedRecovery = true;
            }
            finishBatch(true, Integer.MAX_VALUE);
            if (inFlight != null && inFlight.awaitingRecovery() && !triedRecovery) {
                startRecovery(false);
                finishBatch(true, Integer.MAX_VALUE);
            }
            if (inFlight != null && inFlight.awaitingRecovery()) {
                throw inFlight.recoveryFailure;
            }
        }
        if (!pending.isEmpty()) {
            startBatch();
            IOException failure = finishBatch(true, Integer.MAX_VALUE);
            if (failure != null) {
                throw failure;
            }
        }
        saveRequested = false;
    }

    /** Attempts a final save and releases the storage sessions even when the save fails. */
    @Override
    public void close() throws IOException {
        if (closed) {
            return;
        }
        try (io; reader) {
            save();
        } finally {
            closed = true;
            pending.clear();
            inFlight = null;
            residents.clear();
            cache.clear();
            last = null;
            occupied = null;
        }
    }

    private void queueEdit(Entry entry) {
        if (entry.pendingGeneration == batchId) {
            return;
        }
        // Only the first write to this section in the pending batch registers its bitmap.
        // A cleared section still overrides generated terrain.
        pending.put(entry.key, entry.section.wordsForSave());
        entry.pendingGeneration = batchId;
    }

    private void startBatch() {
        SaveBatch batch = new SaveBatch(++batchId, pending);
        inFlight = batch;
        pending = new LinkedHashMap<>();
        batch.task = io.commit(batch.id, batch.edits);
    }

    private void startRecovery(boolean checkpointAfterRecovery) {
        inFlight.recovering = true;
        inFlight.checkpointAfterRecovery = checkpointAfterRecovery;
        inFlight.task = io.recover(inFlight.id);
    }

    private IOException finishBatch(boolean wait, int budget) throws IOException {
        SaveBatch batch = inFlight;
        if (batch == null) {
            return null;
        }
        IOException failure = null;
        if (batch.task != null) {
            if (!wait && !batch.task.isDone()) {
                return null;
            }
            SaveIo.Result outcome = SaveIo.await(batch.task);
            if (outcome.id() != batch.id) {
                throw new IllegalStateException("Mismatched Axis3 save receipt");
            }
            batch.task = null;
            failure = outcome.failure();
            if (outcome.needsRecovery()) {
                batch.recoveryFailure = failure;
                return failure;
            }
            batch.recoveryFailure = null;
            saveRequested |= batch.checkpointAfterRecovery;
            batch.committed = outcome.root() != null;
            if (batch.committed) {
                reader.moveTo(outcome.root());
            }
            // A terminal result hands the frozen map back to the simulation.
            batch.receipts = batch.edits.entrySet().iterator();
        }
        if (batch.receipts != null) {
            applyReceipts(batch, budget);
        }
        return failure;
    }

    private void applyReceipts(SaveBatch batch, int budget) {
        while (budget-- > 0 && batch.receipts.hasNext()) {
            Entry entry = residents.get(batch.receipts.next().getKey());
            if (batch.committed) {
                entry.committedPresent = true;
            } else if (!pending.containsKey(entry.key)) {
                queueEdit(entry);
            }
            if (!pending.containsKey(entry.key)) {
                entry.section.markClean();
                if (!isActive(entry.key)) {
                    deactivate(entry);
                }
            }
            batch.receipts.remove();
        }
        if (!batch.receipts.hasNext()) {
            inFlight = null;
        }
        trimCache();
    }

    private Entry access(int x, int y, int z) throws IOException {
        int sx = x >> 4;
        int sy = y >> 4;
        int sz = z >> 4;
        Entry hit = last;
        if (hit == null || !hit.key.matches(sx, sy, sz)) {
            hit = residents.get(sx, sy, sz);
        }
        if (hit != null) {
            last = hit;
            if (hit.cached) {
                cache.get(hit.key);
            }
            return hit;
        }
        SectionKey key = new SectionKey(sx, sy, sz);
        // The active region has already loaded any saved overrides.
        Section stored = isActive(key) ? null : readSection(key);
        Entry entry = stored != null
                ? new Entry(key, stored, true)
                : new Entry(key, Section.generate(key, blockSystem), false);
        if (cacheCapacity != 0) {
            putInCache(entry);
            last = entry;
            trimCache();
        }
        return entry;
    }

    private Section readSection(SectionKey key) throws IOException {
        long[] words = reader.read(key);
        return words == null ? null : Section.fromStoredWords(words);
    }

    private Entry findResident(int sx, int sy, int sz) {
        Entry current = occupied;
        return current != null && current.key.matches(sx, sy, sz) ? current : residents.get(sx, sy, sz);
    }

    private long[] readUnloadedWords(int sx, int sy, int sz) throws IOException {
        // Any saved override in the active region is already resident.
        return region != null && region.contains(sx, sy, sz) ? null : reader.read(new SectionKey(sx, sy, sz));
    }

    private void stagePoint(SectionKey key, List<Entry> staged) throws IOException {
        if (residents.get(key) == null) {
            Section section = readSection(key);
            if (section != null) {
                staged.add(new Entry(key, section, true));
            }
        }
    }

    private void activate(Entry entry) {
        if (entry != null && entry.committedPresent) {
            removeFromCache(entry);
        }
    }

    private void deactivate(Entry entry) {
        if (entry != null && entry != occupied && !entry.cached && !entry.section.isDirty()) {
            if (cacheCapacity == 0) {
                removeResident(entry);
            } else {
                putInCache(entry);
            }
        }
    }

    private boolean isActive(SectionKey key) {
        return region != null && region.contains(key);
    }

    private void putInCache(Entry entry) {
        residents.put(entry);
        cache.put(entry.key, entry);
        entry.cached = true;
    }

    private void removeFromCache(Entry entry) {
        if (entry.cached) {
            cache.remove(entry.key);
            entry.cached = false;
        }
    }

    private void trimCache() {
        Iterator<Entry> oldest = cache.values().iterator();
        while (cache.size() > cacheCapacity) {
            Entry entry = oldest.next();
            oldest.remove();
            entry.cached = false;
            removeResident(entry);
        }
    }

    private void removeResident(Entry entry) {
        residents.remove(entry);
        if (entry == last) {
            last = null;
        }
    }

    private static int localIndex(Vec3 position) {
        return Section.localIndex(position.x(), position.y(), position.z());
    }

    private void checkOpen() {
        if (closed) {
            throw new IllegalStateException("Axis3 is closed");
        }
    }

    private static final class SaveBatch {
        final long id;
        final Map<SectionKey, long[]> edits;
        Future<SaveIo.Result> task;
        Iterator<Map.Entry<SectionKey, long[]>> receipts;
        IOException recoveryFailure;
        boolean recovering;
        boolean checkpointAfterRecovery;
        boolean committed;

        SaveBatch(long id, Map<SectionKey, long[]> edits) {
            this.id = id;
            this.edits = edits;
        }

        boolean awaitingRecovery() {
            return task == null && recoveryFailure != null;
        }
    }

    private static final class Entry {
        final SectionKey key;
        final Section section;
        long pendingGeneration = -1;
        boolean committedPresent;
        boolean cached;

        Entry(SectionKey key, Section section, boolean committedPresent) {
            this.key = key;
            this.section = section;
            this.committedPresent = committedPresent;
        }
    }

    private static final class SectionMap {
        private Entry[] slots = new Entry[16];
        private int size;

        void clear() {
            slots = new Entry[16];
            size = 0;
        }

        Entry get(SectionKey key) {
            return get(key.x(), key.y(), key.z());
        }

        Entry get(int x, int y, int z) {
            return slots[find(x, y, z)];
        }

        void put(Entry entry) {
            SectionKey key = entry.key;
            int slot = find(key.x(), key.y(), key.z());
            if (slots[slot] != null) {
                slots[slot] = entry;
                return;
            }
            if (size >= slots.length / 2) {
                resize(slots.length * 2);
                slot = find(key.x(), key.y(), key.z());
            }
            slots[slot] = entry;
            size++;
        }

        void remove(Entry entry) {
            SectionKey key = entry.key;
            int hole = find(key.x(), key.y(), key.z());
            if (slots[hole] != entry) {
                return;
            }
            int mask = slots.length - 1;
            for (int slot = (hole + 1) & mask; slots[slot] != null; slot = (slot + 1) & mask) {
                Entry next = slots[slot];
                int home = next.key.hashCode() & mask;
                if (((hole - home) & mask) < ((slot - home) & mask)) {
                    slots[hole] = next;
                    hole = slot;
                }
            }
            slots[hole] = null;
            size--;
            if (slots.length > 16 && size <= slots.length / 8) {
                resize(slots.length / 2);
            }
        }

        List<Entry> entries() {
            List<Entry> result = new ArrayList<>(size);
            for (Entry entry : slots) {
                if (entry != null) {
                    result.add(entry);
                }
            }
            return result;
        }

        private int find(int x, int y, int z) {
            int mask = slots.length - 1;
            int slot = SectionKey.hash(x, y, z) & mask;
            while (slots[slot] != null && !slots[slot].key.matches(x, y, z)) {
                slot = (slot + 1) & mask;
            }
            return slot;
        }

        private void resize(int capacity) {
            Entry[] old = slots;
            slots = new Entry[capacity];
            for (Entry entry : old) {
                if (entry != null) {
                    SectionKey key = entry.key;
                    slots[find(key.x(), key.y(), key.z())] = entry;
                }
            }
        }
    }
}
