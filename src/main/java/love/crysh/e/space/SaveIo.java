package love.crysh.e.space;

import love.crysh.e.coordinate.SectionKey;
import love.crysh.e.internal.storage.FileSectionStore;
import love.crysh.e.internal.storage.FileSectionStore.ReadRoot;
import love.crysh.e.internal.storage.FileSectionStore.ReadSession;

import java.io.IOException;
import java.nio.LongBuffer;
import java.nio.file.Path;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/** Owns the writable storage session. Axis3 submits at most one operation at a time. */
final class SaveIo implements AutoCloseable {
    private static final System.Logger LOGGER = System.getLogger(SaveIo.class.getName());

    private final ExecutorService worker;
    private final FileSectionStore store;
    private final ReadSession reader;

    private SaveIo(ExecutorService worker, FileSectionStore store, ReadSession reader) {
        this.worker = worker;
        this.store = store;
        this.reader = reader;
    }

    static SaveIo open(Path directory, FileSectionStore.CommitHook hook) throws IOException {
        ExecutorService worker = Executors.newSingleThreadExecutor(Thread.ofPlatform().daemon().name("axis3-io").factory());
        try {
            return await(worker.submit(() -> {
                FileSectionStore store = FileSectionStore.open(directory, hook);
                return new SaveIo(worker, store, store.openReader());
            }));
        } catch (IOException | RuntimeException | Error failure) {
            worker.shutdown();
            throw failure;
        }
    }

    ReadSession reader() {
        return reader;
    }

    Future<Result> commit(long id, Map<SectionKey, long[]> frozen) {
        return worker.submit(() -> {
            TreeMap<SectionKey, LongBuffer> changed = new TreeMap<>();
            frozen.forEach((key, words) -> changed.put(key,
                    words == null ? null : LongBuffer.wrap(words).asReadOnlyBuffer()));
            try {
                store.commit(changed);
                return new Result(id, store.readRoot(), false, null);
            } catch (IOException failure) {
                return new Result(id, null, store.needsRecovery(), failure);
            }
        });
    }

    Future<Result> recover(long id) {
        return worker.submit(() -> {
            try {
                FileSectionStore.Recovery outcome = store.recover();
                if (outcome.committed()) {
                    return new Result(id, store.readRoot(), false, null);
                }
                if (outcome.cleanupFailure() != null) {
                    LOGGER.log(System.Logger.Level.WARNING, "Could not clean up a discarded Axis3 commit", outcome.cleanupFailure());
                }
                return new Result(id, null, false, null);
            } catch (IOException failure) {
                return new Result(id, null, true, failure);
            }
        });
    }

    static <T> T await(Future<T> task) throws IOException {
        boolean interrupted = false;
        try {
            while (true) {
                try {
                    return task.get();
                } catch (InterruptedException ignored) {
                    interrupted = true;
                } catch (ExecutionException failure) {
                    Throwable cause = failure.getCause();
                    if (cause instanceof IOException io) {
                        throw io;
                    }
                    if (cause instanceof RuntimeException runtime) {
                        throw runtime;
                    }
                    if (cause instanceof Error error) {
                        throw error;
                    }
                    throw new IOException("Axis3 I/O worker failed", cause);
                }
            }
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    @Override
    public void close() throws IOException {
        try {
            await(worker.submit(() -> {
                store.close();
                return null;
            }));
        } finally {
            worker.shutdown();
            joinWorker();
        }
    }

    private void joinWorker() {
        boolean interrupted = false;
        try {
            while (!worker.isTerminated()) {
                try {
                    worker.awaitTermination(Long.MAX_VALUE, TimeUnit.NANOSECONDS);
                } catch (InterruptedException ignored) {
                    interrupted = true;
                }
            }
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    record Result(long id, ReadRoot root, boolean needsRecovery, IOException failure) { }
}
