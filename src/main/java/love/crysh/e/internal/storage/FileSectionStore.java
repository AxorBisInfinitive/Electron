package love.crysh.e.internal.storage;

import love.crysh.e.coordinate.SectionKey;

import java.io.EOFException;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.LongBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NavigableMap;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.zip.CRC32C;

public final class FileSectionStore implements AutoCloseable {
    private static final int CURRENT_MAGIC = 0x31584941;
    private static final int PAGE_MAGIC = 0x31475053;
    private static final int SECTION_MAGIC = 0x31434553;
    private static final int MAX_PAGE_ENTRIES = 96;
    private static final int MAX_PAYLOAD = 4096;
    private static final int CURRENT_BYTES = 64;
    private static final int SECTION_WORDS = 64;
    private static final int SECTION_BYTES = 12 + SECTION_WORDS * Long.BYTES;
    private static final int SLOT_BYTES = 12 + 24;
    private static final int MAX_OPEN_SEGMENTS = 16;
    private static final int MAX_CACHED_PAGES = 256;
    private static final UUID ZERO = new UUID(0, 0);
    private static final UUID JOURNAL_SEGMENT = new UUID(0, 1);
    private static final int JOURNAL_SLOT_MAGIC = 0x314A5841;
    private static final int JOURNAL_SLOT_BYTES = 4 + 2 * Long.BYTES + CURRENT_BYTES + Integer.BYTES;
    // Separate the bootstrap, each descriptor, and each marker from their neighbors.
    private static final int JOURNAL_BLOCK = 4096;
    private static final long JOURNAL_DATA_START = 5L * JOURNAL_BLOCK;

    private final Path directory;
    private final FileChannel directoryChannel;
    private final FileChannel lockChannel;
    private final FileLock writerLock;
    private final CommitHook hook;
    private FileChannel journal;
    private JournalState journalState;
    private final ReadSession writerReader;
    private Manifest current;
    private Manifest pending;

    private FileSectionStore(Path directory, FileChannel directoryChannel, FileChannel lockChannel,
            FileLock writerLock, CommitHook hook) {
        this.directory = directory;
        this.directoryChannel = directoryChannel;
        this.lockChannel = lockChannel;
        this.writerLock = writerLock;
        this.hook = hook;
        this.writerReader = new ReadSession(directory, null);
    }

    public static FileSectionStore open(Path directory, CommitHook hook) throws IOException {
        Path normalized = directory.toAbsolutePath().normalize();
        boolean windows = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows");
        if (windows) {
            Files.createDirectories(normalized);
        } else {
            createDirectory(normalized);
        }
        FileChannel directories = null;
        FileChannel locks = null;
        FileSectionStore store = null;
        try {
            locks = FileChannel.open(normalized.resolve("LOCK"), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
            FileLock writerLock = locks.tryLock();
            if (writerLock == null) {
                throw new IOException("Axis3 store is already open: " + normalized);
            }
            Path current = normalized.resolve("CURRENT");
            boolean useJournal = windows || (Files.exists(current) && Files.size(current) > CURRENT_BYTES);
            if (!useJournal) {
                directories = FileChannel.open(normalized, StandardOpenOption.READ);
                directories.force(true);
            }
            store = new FileSectionStore(normalized, directories, locks, writerLock, hook);
            store.initialize(useJournal);
            return store;
        } catch (IOException | RuntimeException failure) {
            if (store != null) {
                closeAfterFailure(store, failure);
            } else {
                closeAfterFailure(locks, failure);
                closeAfterFailure(directories, failure);
            }
            if (failure instanceof OverlappingFileLockException) {
                throw new IOException("Axis3 store is already open: " + normalized, failure);
            }
            throw failure;
        }
    }

    private static void createDirectory(Path directory) throws IOException {
        if (Files.isDirectory(directory)) {
            return;
        }
        Path parent = directory.getParent();
        if (parent != null) {
            createDirectory(parent);
        }
        try {
            Files.createDirectory(directory);
        } catch (FileAlreadyExistsException e) {
            if (!Files.isDirectory(directory)) {
                throw e;
            }
        }
        if (parent != null) {
            try (FileChannel channel = FileChannel.open(parent, StandardOpenOption.READ)) {
                channel.force(true);
            }
        }
    }

    private void initialize(boolean useJournal) throws IOException {
        boolean fresh = Files.notExists(currentPath());
        if (fresh) {
            try (var segments = Files.newDirectoryStream(directory, "segment-*.bin")) {
                if (segments.iterator().hasNext()) {
                    throw new IOException("CURRENT is missing from an existing Axis3 store");
                }
            }
        }
        if (useJournal) {
            if (fresh) {
                journal = FileChannel.open(currentPath(), StandardOpenOption.CREATE_NEW, StandardOpenOption.READ,
                        StandardOpenOption.WRITE);
                writeFully(journal, encodeManifest(new Manifest(UUID.randomUUID(), ZERO, null)).flip());
            } else {
                journal = FileChannel.open(currentPath(), StandardOpenOption.READ, StandardOpenOption.WRITE);
            }
            journalState = readJournalState();
            current = journalState.manifest;
        } else {
            if (fresh) {
                Manifest empty = new Manifest(UUID.randomUUID(), ZERO, null);
                Path staged = writeManifest(empty);
                directoryChannel.force(true);
                publish(staged);
            }
            current = readManifest();
        }
        if (current.root != null) {
            writerReader.readPage(readRoot(), current.root);
        }
        if (journal != null) {
            // A previous process may have exited after writing its marker and before forcing it.
            // Establish the recovered root before the next writer can reuse the older slot.
            if (journalState.sequence == 0) {
                writeFully(journal, 0, encodeManifest(current).flip());
            } else {
                writeJournalMarker(journalState.sequence, true);
            }
            journal.force(true);
        }
    }

    public boolean needsRecovery() {
        return pending != null;
    }

    public ReadRoot readRoot() {
        return new ReadRoot(current, journalState == null ? 0 : journalState.end);
    }

    public ReadSession openReader() {
        return new ReadSession(directory, readRoot());
    }

    /** Each read-only bitmap view supplies a PUT. A null value supplies a DELETE. */
    public void commit(NavigableMap<SectionKey, LongBuffer> changed) throws IOException {
        if (pending != null) {
            throw new IllegalStateException("Unresolved Axis3 commit");
        }
        hook.at(CommitStep.BEFORE_WRITE);
        if (journal != null) {
            commitJournal(changed);
            return;
        }
        UUID id = UUID.randomUUID();
        try {
            Manifest candidate = writeCandidate(id, changed);
            Path staged = writeManifest(candidate);
            directoryChannel.force(true);
            pending = candidate;
            hook.at(CommitStep.BEFORE_PUBLISH);
            try {
                Files.move(staged, currentPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                pending = null;
                throw e;
            }
            hook.at(CommitStep.AFTER_PUBLISH);
            directoryChannel.force(true);
            current = candidate;
            pending = null;
        } catch (IOException failure) {
            if (pending == null && !(failure instanceof FileAlreadyExistsException)) {
                try {
                    removeUnpublished(id);
                } catch (IOException cleanupFailure) {
                    failure.addSuppressed(cleanupFailure);
                }
            }
            throw failure;
        }
    }

    private Manifest writeCandidate(UUID id, NavigableMap<SectionKey, LongBuffer> changed) throws IOException {
        try (FileChannel channel = FileChannel.open(segmentPath(id), StandardOpenOption.CREATE_NEW,
                StandardOpenOption.WRITE)) {
            Location root = writeChanges(changed, id, channel);
            channel.force(true);
            return new Manifest(id, current.id, root);
        }
    }

    private Location writeChanges(NavigableMap<SectionKey, LongBuffer> changed, UUID segment, FileChannel channel)
            throws IOException {
        List<Slot> edits = new ArrayList<>(changed.size());
        for (Map.Entry<SectionKey, LongBuffer> edit : changed.entrySet()) {
            Location record = null;
            LongBuffer words = edit.getValue();
            if (words != null) {
                if (words.remaining() != SECTION_WORDS) {
                    throw new IOException("Invalid Axis3 bitmap size for " + edit.getKey());
                }
                ByteBuffer payload = buffer(SECTION_BYTES);
                putKey(payload, edit.getKey());
                for (int i = words.position(); i < words.limit(); i++) {
                    payload.putLong(words.get(i));
                }
                record = append(segment, channel, SECTION_MAGIC, payload);
            }
            edits.add(new Slot(edit.getKey(), record));
        }
        List<Slot> rewritten = rewrite(readRoot(), current.root, edits, segment, channel, true);
        while (rewritten.size() > 1) {
            rewritten = writePages(false, rewritten, segment, channel);
        }
        return rewritten.isEmpty() ? null : rewritten.getFirst().location;
    }

    private void commitJournal(NavigableMap<SectionKey, LongBuffer> changed) throws IOException {
        if (journalState.sequence == Long.MAX_VALUE || journalState.end > Long.MAX_VALUE - JOURNAL_BLOCK) {
            throw new IOException("Axis3 CURRENT journal is full");
        }
        long sequence = journalState.sequence + 1;
        long slot = journalSlot(sequence);
        long start = (journalState.end + JOURNAL_BLOCK - 1) & -(long) JOURNAL_BLOCK;
        // Discard an aborted tail. No committed snapshot has references at or above start.
        writerReader.discardJournalTail(start);
        if (journal.size() > start) {
            journal.truncate(start);
        }
        writeJournalMarker(sequence, false);
        journal.position(start);
        Location root = writeChanges(changed, JOURNAL_SEGMENT, journal);
        long end = journal.position();
        if (journal.size() < end) {
            // A deletion can produce an empty tree with no appended pages.
            writeFully(journal, end - 1, ByteBuffer.wrap(new byte[] { 0 }));
        }
        // Make the replacement data and cleared marker durable before reusing the descriptor.
        journal.force(true);

        Manifest candidate = new Manifest(UUID.randomUUID(), current.id, root);
        ByteBuffer descriptor = buffer(JOURNAL_SLOT_BYTES);
        descriptor.putInt(JOURNAL_SLOT_MAGIC).putLong(sequence).putLong(end).put(encodeManifest(candidate).flip());
        descriptor.putInt(checksum(descriptor, descriptor.position()));
        writeFully(journal, slot, descriptor.flip());
        journal.force(true);

        pending = candidate;
        hook.at(CommitStep.BEFORE_PUBLISH);
        writeJournalMarker(sequence, true);
        hook.at(CommitStep.AFTER_PUBLISH);
        journal.force(true);
        journalState = new JournalState(sequence, end, candidate);
        current = candidate;
        pending = null;
    }

    public Recovery recover() throws IOException {
        if (pending == null) {
            throw new IllegalStateException("No Axis3 commit to recover");
        }
        JournalState recovered = journal == null ? null : readJournalState();
        Manifest found = recovered == null ? readManifest() : recovered.manifest;
        if (!found.equals(current) && !found.equals(pending)) {
            throw new IOException("Unexpected CURRENT during Axis3 commit recovery");
        }
        if (found.root != null) {
            writerReader.readPage(new ReadRoot(found, recovered == null ? 0 : recovered.end), found.root);
        }
        if (recovered != null) {
            journal.force(true);
            journalState = recovered;
        } else {
            directoryChannel.force(true);
        }
        boolean committed = found.equals(pending);
        UUID discarded = pending.id;
        current = found;
        pending = null;
        IOException cleanupFailure = null;
        if (journal == null && !committed) {
            try {
                removeUnpublished(discarded);
            } catch (IOException failure) {
                cleanupFailure = failure;
            }
        }
        return new Recovery(committed, cleanupFailure);
    }

    private JournalState readJournalState() throws IOException {
        ByteBuffer bootstrap = buffer(CURRENT_BYTES);
        readFully(journal, 0, bootstrap);
        Manifest base = decodeManifest(bootstrap);
        if (base.root != null && base.root.segment.equals(JOURNAL_SEGMENT)) {
            throw new IOException("Invalid Axis3 journal bootstrap root");
        }
        long size = journal.size();
        JournalState first = readJournalSlot(journalSlot(1), size);
        JournalState second = readJournalSlot(journalSlot(2), size);
        if (first == null && second == null) {
            return new JournalState(0, JOURNAL_DATA_START, base);
        }
        if (first == null || second == null) {
            JournalState latest = first == null ? second : first;
            if (latest.sequence == 1 && !latest.manifest.parent.equals(base.id)) {
                throw new IOException("Invalid Axis3 journal parent");
            }
            return latest;
        }
        JournalState newer = first.sequence > second.sequence ? first : second;
        JournalState older = newer == first ? second : first;
        if (newer.sequence - older.sequence != 1 || newer.end < older.end
                || !newer.manifest.parent.equals(older.manifest.id)) {
            throw new IOException("Inconsistent Axis3 journal slots");
        }
        return newer;
    }

    private JournalState readJournalSlot(long slot, long size) throws IOException {
        long marker = slot + JOURNAL_BLOCK;
        if (size <= marker) {
            return null;
        }
        ByteBuffer flag = buffer(1);
        readFully(journal, marker, flag);
        byte published = flag.get();
        if (published == 0) {
            return null;
        }
        if (published != 1) {
            throw new IOException("Invalid Axis3 journal marker");
        }
        ByteBuffer descriptor = buffer(JOURNAL_SLOT_BYTES);
        readFully(journal, slot, descriptor);
        int checksumOffset = JOURNAL_SLOT_BYTES - Integer.BYTES;
        if (descriptor.getInt(checksumOffset) != checksum(descriptor, checksumOffset)
                || descriptor.getInt() != JOURNAL_SLOT_MAGIC) {
            throw new IOException("Invalid Axis3 journal descriptor");
        }
        long sequence = descriptor.getLong();
        long end = descriptor.getLong();
        if (sequence <= 0 || journalSlot(sequence) != slot || end < JOURNAL_DATA_START || end > size) {
            throw new IOException("Invalid Axis3 journal bounds");
        }
        ByteBuffer manifestBytes = buffer(CURRENT_BYTES);
        manifestBytes.put(descriptor.slice(descriptor.position(), CURRENT_BYTES)).flip();
        Manifest manifest = decodeManifest(manifestBytes);
        Location root = manifest.root;
        if (root != null && root.segment.equals(JOURNAL_SEGMENT)
                && (root.offset < JOURNAL_DATA_START || root.offset >= end)) {
            throw new IOException("Axis3 journal root is outside of the committed data");
        }
        return new JournalState(sequence, end, manifest);
    }

    private void writeJournalMarker(long sequence, boolean published) throws IOException {
        writeFully(journal, journalSlot(sequence) + JOURNAL_BLOCK,
                ByteBuffer.wrap(new byte[] { published ? (byte) 1 : 0 }));
    }

    private static long journalSlot(long sequence) {
        return ((sequence & 1L) == 1 ? 1L : 3L) * JOURNAL_BLOCK;
    }

    private List<Slot> rewrite(ReadRoot view, Location location, List<Slot> edits, UUID id, FileChannel channel, boolean root)
            throws IOException {
        if (location == null) {
            return writePages(true, edits.stream().filter(slot -> slot.location != null).toList(), id, channel);
        }
        Page page = writerReader.readPage(view, location);
        if (page.leaf) {
            NavigableMap<SectionKey, Location> merged = new TreeMap<>();
            for (Slot old : page.slots) {
                merged.put(old.key, old.location);
            }
            for (Slot edit : edits) {
                if (edit.location == null) {
                    merged.remove(edit.key);
                } else {
                    merged.put(edit.key, edit.location);
                }
            }
            List<Slot> slots = new ArrayList<>(merged.size());
            merged.forEach((key, ref) -> slots.add(new Slot(key, ref)));
            return writePages(true, slots, id, channel);
        }
        List<Slot> children = new ArrayList<>();
        int start = 0;
        for (int i = 0; i < page.slots.size(); i++) {
            Slot child = page.slots.get(i);
            int end = i + 1 == page.slots.size() ? edits.size()
                    : lowerBound(edits, page.slots.get(i + 1).key, start);
            if (start == end) {
                children.add(child);
            } else {
                children.addAll(rewrite(view, child.location, edits.subList(start, end), id, channel, false));
            }
            start = end;
        }
        return root && children.size() == 1 ? children : writePages(false, children, id, channel);
    }

    private static List<Slot> writePages(boolean leaf, List<Slot> slots, UUID id, FileChannel channel)
            throws IOException {
        int pageCount = (slots.size() + MAX_PAGE_ENTRIES - 1) / MAX_PAGE_ENTRIES;
        List<Slot> result = new ArrayList<>(pageCount);
        int offset = 0;
        for (int page = 0; page < pageCount; page++) {
            int count = (slots.size() - offset + pageCount - page - 1) / (pageCount - page);
            ByteBuffer payload = buffer(5 + count * SLOT_BYTES);
            payload.put((byte) (leaf ? 1 : 0)).putInt(count);
            for (int i = offset; i < offset + count; i++) {
                Slot slot = slots.get(i);
                putKey(payload, slot.key);
                putLocation(payload, slot.location);
            }
            result.add(new Slot(slots.get(offset).key, append(id, channel, PAGE_MAGIC, payload)));
            offset += count;
        }
        return result;
    }

    private static Location append(UUID id, FileChannel channel, int magic, ByteBuffer payload) throws IOException {
        Location location = new Location(id, channel.position());
        int bytes = payload.position();
        ByteBuffer record = buffer(12 + bytes);
        record.putInt(magic).putInt(bytes).put(payload.flip()).putInt(checksum(payload, bytes));
        writeFully(channel, record.flip());
        return location;
    }

    private static ByteBuffer encodeManifest(Manifest manifest) {
        ByteBuffer bytes = buffer(CURRENT_BYTES);
        bytes.putInt(CURRENT_MAGIC);
        putId(bytes, manifest.id);
        putId(bytes, manifest.parent);
        putLocation(bytes, manifest.root);
        bytes.putInt(checksum(bytes, bytes.position()));
        return bytes;
    }

    private Path writeManifest(Manifest manifest) throws IOException {
        Path staged = stagedPath(manifest.id);
        try (FileChannel channel = FileChannel.open(staged, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
            writeFully(channel, encodeManifest(manifest).flip());
            channel.force(true);
        }
        return staged;
    }

    private Manifest readManifest() throws IOException {
        ByteBuffer bytes = buffer(CURRENT_BYTES);
        try (FileChannel channel = FileChannel.open(currentPath(), StandardOpenOption.READ)) {
            if (channel.size() != CURRENT_BYTES) {
                throw new IOException("Invalid Axis3 CURRENT length");
            }
            readFully(channel, 0, bytes);
        }
        return decodeManifest(bytes);
    }

    private static Manifest decodeManifest(ByteBuffer bytes) throws IOException {
        if (bytes.getInt(CURRENT_BYTES - 4) != checksum(bytes, CURRENT_BYTES - 4) || bytes.getInt() != CURRENT_MAGIC) {
            throw new IOException("Invalid Axis3 CURRENT");
        }
        UUID id = readId(bytes);
        UUID parent = readId(bytes);
        if (id.equals(ZERO) || id.equals(parent)) {
            throw new IOException("Invalid Axis3 commit ID");
        }
        return new Manifest(id, parent, readLocation(bytes));
    }

    private void publish(Path staged) throws IOException {
        Files.move(staged, currentPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        directoryChannel.force(true);
    }

    private Path currentPath() {
        return directory.resolve("CURRENT");
    }

    private Path stagedPath(UUID id) {
        return directory.resolve("current-" + id + ".tmp");
    }

    private void removeUnpublished(UUID id) throws IOException {
        Files.deleteIfExists(stagedPath(id));
        Files.deleteIfExists(segmentPath(id));
    }

    private Path segmentPath(UUID segment) {
        return segmentPath(directory, segment);
    }

    private static Path segmentPath(Path directory, UUID segment) {
        return directory.resolve("segment-" + segment + ".bin");
    }

    private static int floorSlot(List<Slot> slots, SectionKey key) {
        int index = lowerBound(slots, key, 0);
        return index < slots.size() && slots.get(index).key.equals(key) ? index : index - 1;
    }

    private static int lowerBound(List<Slot> slots, SectionKey key, int low) {
        int high = slots.size();
        while (low < high) {
            int middle = (low + high) >>> 1;
            if (slots.get(middle).key.compareTo(key) < 0) {
                low = middle + 1;
            } else {
                high = middle;
            }
        }
        return low;
    }

    private static ByteBuffer buffer(int bytes) {
        return ByteBuffer.allocate(bytes).order(ByteOrder.LITTLE_ENDIAN);
    }

    private static int checksum(ByteBuffer bytes, int length) {
        CRC32C checksum = new CRC32C();
        checksum.update(bytes.array(), 0, length);
        return (int) checksum.getValue();
    }

    private static void writeFully(FileChannel channel, ByteBuffer bytes) throws IOException {
        while (bytes.hasRemaining()) {
            channel.write(bytes);
        }
    }

    private static void writeFully(FileChannel channel, long offset, ByteBuffer bytes) throws IOException {
        while (bytes.hasRemaining()) {
            channel.write(bytes, offset + bytes.position());
        }
    }

    private static void readFully(FileChannel channel, long offset, ByteBuffer bytes) throws IOException {
        while (bytes.hasRemaining()) {
            int read = channel.read(bytes, offset + bytes.position());
            if (read < 0) {
                throw new EOFException("Truncated Axis3 store record");
            }
        }
        bytes.flip();
    }

    private static void putKey(ByteBuffer bytes, SectionKey key) {
        bytes.putInt(key.x()).putInt(key.y()).putInt(key.z());
    }

    private static SectionKey readKey(ByteBuffer bytes) throws IOException {
        SectionKey key = new SectionKey(bytes.getInt(), bytes.getInt(), bytes.getInt());
        if (!SectionKey.isCanonical(key.x()) || !SectionKey.isCanonical(key.y()) || !SectionKey.isCanonical(key.z())) {
            throw new IOException("Noncanonical Axis3 section coordinate");
        }
        return key;
    }

    private static void putId(ByteBuffer bytes, UUID id) {
        bytes.putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits());
    }

    private static UUID readId(ByteBuffer bytes) {
        return new UUID(bytes.getLong(), bytes.getLong());
    }

    private static void putLocation(ByteBuffer bytes, Location location) {
        putId(bytes, location == null ? ZERO : location.segment);
        bytes.putLong(location == null ? 0 : location.offset);
    }

    private static Location readLocation(ByteBuffer bytes) throws IOException {
        UUID segment = readId(bytes);
        long offset = bytes.getLong();
        if (offset < 0 || offset > Long.MAX_VALUE - MAX_PAYLOAD - 12 || segment.equals(ZERO) && offset != 0) {
            throw new IOException("Invalid Axis3 record location");
        }
        return segment.equals(ZERO) ? null : new Location(segment, offset);
    }

    private static void closeAfterFailure(AutoCloseable resource, Throwable failure) {
        if (resource != null) {
            try {
                resource.close();
            } catch (Exception error) {
                failure.addSuppressed(error);
            }
        }
    }

    @Override
    public void close() throws IOException {
        IOException failure = new IOException("Could not close Axis3 store");
        closeAfterFailure(writerReader, failure);
        closeAfterFailure(journal, failure);
        closeAfterFailure(directoryChannel, failure);
        closeAfterFailure(writerLock, failure);
        closeAfterFailure(lockChannel, failure);
        if (failure.getSuppressed().length != 0) {
            throw failure;
        }
    }

    public static final class ReadRoot {
        private final Manifest manifest;
        private final long journalEnd;

        private ReadRoot(Manifest manifest, long journalEnd) {
            this.manifest = manifest;
            this.journalEnd = journalEnd;
        }
    }

    public record Recovery(boolean committed, IOException cleanupFailure) {
    }

    /** A read-only root and its own handles and page cache. Used serially by its owner. */
    public static final class ReadSession implements AutoCloseable {
        private final Path directory;
        private FileChannel journalReader;
        private ReadRoot root;
        private final LinkedHashMap<UUID, FileChannel> readers = new LinkedHashMap<>(16, 0.75f, true);
        private final LinkedHashMap<Location, Page> pages = new LinkedHashMap<>(32, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<Location, Page> eldest) {
                return size() > MAX_CACHED_PAGES;
            }
        };

        private ReadSession(Path directory, ReadRoot root) {
            this.directory = directory;
            this.root = root;
        }

        public void moveTo(ReadRoot root) {
            this.root = root;
        }

        public boolean isEmpty() {
            return root.manifest.root == null;
        }

        public long[] read(SectionKey key) throws IOException {
            ReadRoot view = root;
            Location location = view.manifest.root;
            while (location != null) {
                Page page = readPage(view, location);
                int index = floorSlot(page.slots, key);
                if (index < 0) {
                    return null;
                }
                Slot slot = page.slots.get(index);
                if (page.leaf) {
                    return slot.key.equals(key) ? readSection(view, key, slot.location) : null;
                }
                location = slot.location;
            }
            return null;
        }

        public void scan(int minX, int maxX, Predicate<SectionKey> needed, SectionVisitor visitor) throws IOException {
            ReadRoot view = root;
            if (view.manifest.root == null) {
                return;
            }
            SectionKey low = new SectionKey(minX, SectionKey.MIN, SectionKey.MIN);
            SectionKey high = new SectionKey(maxX, SectionKey.MAX, SectionKey.MAX);
            scan(view, view.manifest.root, low, high, needed, visitor);
        }

        private void scan(ReadRoot view, Location location, SectionKey low, SectionKey high, Predicate<SectionKey> needed,
                SectionVisitor visitor) throws IOException {
            Page page = readPage(view, location);
            int start = Math.max(0, floorSlot(page.slots, low));
            for (int i = start; i < page.slots.size(); i++) {
                Slot slot = page.slots.get(i);
                if (slot.key.compareTo(high) > 0) {
                    return;
                }
                if (page.leaf) {
                    if (slot.key.compareTo(low) >= 0 && needed.test(slot.key)) {
                        visitor.visit(slot.key, readSection(view, slot.key, slot.location));
                    }
                } else {
                    scan(view, slot.location, low, high, needed, visitor);
                }
            }
        }

        private Page readPage(ReadRoot view, Location location) throws IOException {
            checkJournalRange(view, location, 8);
            Page cached = pages.get(location);
            if (cached != null) {
                return cached;
            }
            ByteBuffer payload = readRecord(view, location, PAGE_MAGIC);
            if (payload.remaining() < 5) {
                throw new IOException("Truncated Axis3 index page");
            }
            byte kind = payload.get();
            int count = payload.getInt();
            if ((kind != 0 && kind != 1) || count <= 0 || count > MAX_PAGE_ENTRIES
                    || payload.remaining() != count * SLOT_BYTES) {
                throw new IOException("Invalid Axis3 index page");
            }
            List<Slot> slots = new ArrayList<>(count);
            SectionKey previous = null;
            for (int i = 0; i < count; i++) {
                SectionKey key = readKey(payload);
                Location reference = readLocation(payload);
                if (reference == null || previous != null && previous.compareTo(key) >= 0) {
                    throw new IOException("Invalid slot in Axis3 index page");
                }
                slots.add(new Slot(key, reference));
                previous = key;
            }
            Page page = new Page(kind == 1, slots);
            pages.put(location, page);
            return page;
        }

        private long[] readSection(ReadRoot view, SectionKey key, Location location) throws IOException {
            ByteBuffer payload = readRecord(view, location, SECTION_MAGIC);
            if (payload.remaining() != SECTION_BYTES || !readKey(payload).equals(key)) {
                throw new IOException("Invalid Axis3 section record for " + key);
            }
            long[] words = new long[SECTION_WORDS];
            long occupied = 0;
            for (int i = 0; i < words.length; i++) {
                long word = payload.getLong();
                words[i] = word;
                occupied |= word;
            }
            if (occupied == 0) {
                throw new IOException("Empty Axis3 section has a persisted record: " + key);
            }
            return words;
        }

        private ByteBuffer readRecord(ReadRoot view, Location location, int magic) throws IOException {
            checkJournalRange(view, location, 8);
            FileChannel channel = reader(location.segment);
            ByteBuffer header = buffer(8);
            readFully(channel, location.offset, header);
            if (header.getInt() != magic) {
                throw new IOException("Unexpected record in Axis3 segment " + location.segment);
            }
            int bytes = header.getInt();
            if (bytes <= 0 || bytes > MAX_PAYLOAD || channel.size() - location.offset < 12L + bytes) {
                throw new IOException("Invalid record length in Axis3 segment " + location.segment);
            }
            checkJournalRange(view, location, 12L + bytes);
            ByteBuffer payload = buffer(bytes + 4);
            readFully(channel, location.offset + 8, payload);
            if (payload.getInt(bytes) != checksum(payload, bytes)) {
                throw new IOException("Corrupt record in Axis3 segment " + location.segment);
            }
            return payload.limit(bytes);
        }

        private FileChannel reader(UUID segment) throws IOException {
            if (segment.equals(JOURNAL_SEGMENT)) {
                if (journalReader == null || !journalReader.isOpen()) {
                    journalReader = FileChannel.open(directory.resolve("CURRENT"), StandardOpenOption.READ);
                }
                return journalReader;
            }
            FileChannel existing = readers.get(segment);
            if (existing != null) {
                if (existing.isOpen()) {
                    return existing;
                }
                readers.remove(segment);
            }
            if (readers.size() == MAX_OPEN_SEGMENTS) {
                Iterator<FileChannel> iterator = readers.values().iterator();
                FileChannel oldest = iterator.next();
                iterator.remove();
                oldest.close();
            }
            FileChannel channel = FileChannel.open(segmentPath(directory, segment), StandardOpenOption.READ);
            readers.put(segment, channel);
            return channel;
        }

        private static void checkJournalRange(ReadRoot view, Location location, long bytes) throws IOException {
            if (location.segment.equals(JOURNAL_SEGMENT)
                    && (location.offset < JOURNAL_DATA_START || view.journalEnd - location.offset < bytes)) {
                throw new IOException("Axis3 record is outside the confirmed journal range");
            }
        }

        private void discardJournalTail(long start) {
            pages.keySet().removeIf(location -> location.segment.equals(JOURNAL_SEGMENT) && location.offset >= start);
        }

        @Override
        public void close() throws IOException {
            IOException failure = new IOException("Could not close Axis3 read session");
            for (FileChannel reader : readers.values()) {
                closeAfterFailure(reader, failure);
            }
            readers.clear();
            pages.clear();
            closeAfterFailure(journalReader, failure);
            if (failure.getSuppressed().length != 0) {
                throw failure;
            }
        }
    }

    private record JournalState(long sequence, long end, Manifest manifest) {
    }

    private record Manifest(UUID id, UUID parent, Location root) {
    }

    private record Location(UUID segment, long offset) {
    }

    private record Slot(SectionKey key, Location location) {
    }

    private record Page(boolean leaf, List<Slot> slots) {
    }

    public enum CommitStep {
        BEFORE_WRITE,
        BEFORE_PUBLISH, AFTER_PUBLISH
    }

    @FunctionalInterface
    public interface CommitHook {
        void at(CommitStep step) throws IOException;
    }

    @FunctionalInterface
    public interface SectionVisitor {
        void visit(SectionKey key, long[] words) throws IOException;
    }
}
