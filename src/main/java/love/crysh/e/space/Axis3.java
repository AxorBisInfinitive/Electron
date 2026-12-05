package love.crysh.e.space;

import love.crysh.e.coordinate.SectionKey;
import love.crysh.e.coordinate.Vec3;
import love.crysh.e.internal.storage.FileSectionStore;

import java.io.IOException;
import java.nio.LongBuffer;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.NavigableMap;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;

/**
 * A sparse, persistent boolean space. The simulation serializes calls to each
 * instance.
 */
public final class Axis3 implements AutoCloseable {
    public static final int DEFAULT_CACHE_CAPACITY = 4096;
    private static final int ENUMERATE_RADIUS = 15;
    private static final int ENUMERATE_CAP_RADIUS = 64;

    private final FileSectionStore store;
    private final SectionMap residents = new SectionMap();
    private final LinkedHashMap<SectionKey, Entry> cache = new LinkedHashMap<>(16, 0.75f, true);
    private final Set<Entry> dirty = new LinkedHashSet<>();
    private SectionRegion region;
    private Entry last;
    private int cacheCapacity = DEFAULT_CACHE_CAPACITY;
    private boolean closed;

    private Axis3(FileSectionStore store) {
        this.store = store;
    }

    /**
     * Opens an existing store or initializes an empty one at the given directory.
     */
    public static Axis3 open(Path directory) throws IOException {
        return open(directory, step -> {
        });
    }

    static Axis3 open(Path directory, FileSectionStore.CommitHook hook) throws IOException {
        return new Axis3(FileSectionStore.open(Objects.requireNonNull(directory), hook));
    }

    public boolean get(Vec3 position) throws IOException {
        checkOpen();
        Entry entry = access(position);
        return entry != null && entry.section != null && entry.section.getAt(localIndex(position));
    }

    public void set(Vec3 position, boolean value) throws IOException {
        checkWritable();
        Entry entry = access(position);
        if (entry == null || entry.section == null) {
            if (!value) {
                return;
            }
            if (entry == null) {
                entry = new Entry(SectionKey.ofBlock(position), null);
            }
            entry.section = Section.of();
        }
        if (!entry.section.setAt(localIndex(position), value)) {
            return;
        }
        removeFromCache(entry);
        if (entry.section.isEmpty() && !entry.committedPresent) {
            dirty.remove(entry);
            retireEmpty(entry);
            trimCache();
            return;
        }
        residents.put(entry);
        last = entry;
        dirty.add(entry);
    }

    public void updateRegion(Vec3 target, int radiusInSections) throws IOException {
        checkWritable();
        SectionRegion next = new SectionRegion(SectionKey.ofBlock(target), radiusInSections);
        if (next.equals(region)) {
            return;
        }
        SectionRegion previous = region;
        SectionRegion.Shift shift = radiusInSections <= ENUMERATE_CAP_RADIUS ? next.unitShiftFrom(previous) : null;
        List<Entry> staged = new ArrayList<>();
        if (!store.isEmpty()) {
            if (shift != null) {
                next.forEachCap(shift, key -> stagePoint(key, staged));
            } else if (radiusInSections <= ENUMERATE_RADIUS) {
                next.forEach(key -> {
                    if (previous == null || !previous.contains(key)) {
                        stagePoint(key, staged);
                    }
                });
            } else {
                next.forEachXRange((minX, maxX) -> store.scan(minX, maxX,
                        key -> next.contains(key) && (previous == null || !previous.contains(key))
                                && residents.get(key) == null,
                        (key, words) -> staged.add(new Entry(key, Section.fromStoredWords(words)))));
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

    /** Durably commits the whole batch of pending changes. */
    public void save() throws IOException {
        checkOpen();
        if (store.needsRecovery() && store.recover()) {
            finishCommit();
        }
        if (dirty.isEmpty()) {
            return;
        }
        NavigableMap<SectionKey, LongBuffer> changed = new TreeMap<>();
        for (Entry entry : dirty) {
            Section section = entry.section;
            changed.put(entry.key, section.isEmpty() ? null : section.wordsForSave());
        }
        store.commit(changed);
        finishCommit();
    }

    /** Saves the outstanding changes before closing the store. */
    @Override
    public void close() throws IOException {
        if (!closed) {
            save();
            closed = true;
            store.close();
        }
    }

    private Entry access(Vec3 position) throws IOException {
        int sx = position.x() >> 4;
        int sy = position.y() >> 4;
        int sz = position.z() >> 4;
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
        if (region != null && region.contains(sx, sy, sz)) {
            return null;
        }
        SectionKey key = new SectionKey(sx, sy, sz);
        Section section = readSection(key);
        if (cacheCapacity == 0) {
            return section == null ? null : new Entry(key, section);
        }
        Entry entry = new Entry(key, section);
        putInCache(entry);
        last = entry;
        trimCache();
        return entry;
    }

    private Section readSection(SectionKey key) throws IOException {
        long[] words = store.read(key);
        return words == null ? null : Section.fromStoredWords(words);
    }

    private void stagePoint(SectionKey key, List<Entry> staged) throws IOException {
        if (residents.get(key) == null) {
            Section section = readSection(key);
            if (section != null) {
                staged.add(new Entry(key, section));
            }
        }
    }

    private void activate(Entry entry) {
        if (entry != null) {
            removeFromCache(entry);
            if (entry.section == null) {
                removeResident(entry);
            }
        }
    }

    private void deactivate(Entry entry) {
        if (entry != null && !entry.section.isDirty()) {
            if (cacheCapacity == 0) {
                removeResident(entry);
            } else {
                putInCache(entry);
            }
        }
    }

    private void retireEmpty(Entry entry) {
        entry.section = null;
        if (cacheCapacity == 0 || isActive(entry.key)) {
            removeResident(entry);
        } else {
            putInCache(entry);
        }
    }

    private void finishCommit() {
        for (Entry entry : dirty) {
            entry.section.markClean();
            entry.committedPresent = !entry.section.isEmpty();
            if (entry.committedPresent) {
                if (!isActive(entry.key)) {
                    deactivate(entry);
                }
            } else {
                retireEmpty(entry);
            }
        }
        dirty.clear();
        trimCache();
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

    private void checkWritable() throws IOException {
        checkOpen();
        if (store.needsRecovery()) {
            throw new IOException("Axis3 commit outcome is unresolved; retry save before modifying the store");
        }
    }

    private static final class Entry {
        final SectionKey key;
        Section section;
        boolean committedPresent;
        boolean cached;

        Entry(SectionKey key, Section section) {
            this.key = key;
            this.section = section;
            committedPresent = section != null;
        }
    }

    private static final class SectionMap {
        private Entry[] slots = new Entry[16];
        private int size;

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
