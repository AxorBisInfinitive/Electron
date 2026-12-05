package love.crysh.e;

import java.io.Closeable;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import love.crysh.e.space.Axis3;

public final class Electron {
    private static final Path DEFAULT_AXIS_DIRECTORY = Path.of("axis3");
    private static final long SAVE_INTERVAL_NANOS = TimeUnit.MINUTES.toNanos(5);

    /**
     * 关闭钩子等待主线程收尾的上限。
     */
    private static final long SHUTDOWN_WAIT_MILLIS = 10_000;

    private static volatile int tickCount;

    private Electron() {
    }

    public static int getTickCount() {
        return tickCount;
    }

    public static void run() {
        try {
            run(DEFAULT_AXIS_DIRECTORY);
        } catch (IOException e) {
            throw new UncheckedIOException("Axis3 lifecycle failed", e);
        }
    }

    public static void run(Path directory) throws IOException {
        if (Thread.currentThread().isInterrupted()) {
            return;
        }

        Thread owner = Thread.currentThread();
        Thread shutdownHook = new Thread(() -> {
            owner.interrupt();
            try {
                owner.join(SHUTDOWN_WAIT_MILLIS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }, "electron-shutdown");
        Runtime.getRuntime().addShutdownHook(shutdownHook);
        try {
            Axis3 axis = awaitStorage(() -> Axis3.open(directory));
            Closeable closeAxis = () -> awaitStorage(() -> {
                axis.close();
                return null;
            });
            try (closeAxis) {
                long lastSave = System.nanoTime();
                while (!Thread.currentThread().isInterrupted()) {
                    if (System.nanoTime() - lastSave >= SAVE_INTERVAL_NANOS) {
                        awaitStorage(() -> {
                            axis.save();
                            return null;
                        });
                        lastSave = System.nanoTime();
                        if (Thread.currentThread().isInterrupted()) {
                            break;
                        }
                    }
                    try {
                        ElectronTick.tick(axis);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                    tickCount++;
                }
            }
        } finally {
            try {
                Runtime.getRuntime().removeShutdownHook(shutdownHook);
            } catch (IllegalStateException e) {
                // 关闭序列已在进行，钩子正在或已经执行，无需移除
            }
        }
    }

    private static <T> T awaitStorage(Callable<T> operation) throws IOException {
        FutureTask<T> task = new FutureTask<>(operation);
        Thread.startVirtualThread(task);
        boolean interrupted = false;
        try {
            while (true) {
                try {
                    return task.get();
                } catch (InterruptedException e) {
                    interrupted = true;
                } catch (ExecutionException e) {
                    Throwable cause = e.getCause();
                    if (cause instanceof IOException io) {
                        throw io;
                    }
                    if (cause instanceof RuntimeException runtime) {
                        throw runtime;
                    }
                    if (cause instanceof Error error) {
                        throw error;
                    }
                    throw new IOException("Axis3 storage operation failed", cause);
                }
            }
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }
}
