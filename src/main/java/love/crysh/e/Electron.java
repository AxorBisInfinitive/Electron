package love.crysh.e;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.channels.ClosedByInterruptException;
import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import love.crysh.e.model.BlockSystem;
import love.crysh.e.model.FlatSystem;
import love.crysh.e.space.Axis3;

public final class Electron {
    private static final Logger LOGGER = LoggerFactory.getLogger(Electron.class);
    private static final Path DEFAULT_AXIS_DIRECTORY = Path.of("axis3");
    private static final long SAVE_INTERVAL_NANOS = TimeUnit.MINUTES.toNanos(5);

    private static final Class<? extends BlockSystem> system = FlatSystem.class;

    private static volatile long tickCount;

    private Electron() {
    }

    public static long getTickCount() {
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

        Shutdown shutdown = new Shutdown();
        Thread shutdownHook = new Thread(shutdown::requestAndWait, "electron-shutdown");
        Runtime.getRuntime().addShutdownHook(shutdownHook);
        try {
            run(() -> Axis3.open(directory, system), ElectronTick::tick, shutdown);
        } finally {
            try {
                Runtime.getRuntime().removeShutdownHook(shutdownHook);
            } catch (IllegalStateException e) {
                // The JVM is already running its shutdown hooks.
            }
        }
    }

    static void run(AxisOpener opener, Tick tick, Shutdown shutdown) throws IOException {
        try (Axis3 axis = opener.open()) {
            long lastRequest = System.nanoTime();
            while (!shutdown.isRequested() && !Thread.currentThread().isInterrupted()) {
                long now = System.nanoTime();
                if (now - lastRequest >= SAVE_INTERVAL_NANOS) {
                    axis.requestSave();
                    lastRequest = now;
                }
                try {
                    axis.serviceSaves();
                } catch (IOException e) {
                    LOGGER.warn("Axis3 background save failed", e);
                }
                if (shutdown.isRequested() || Thread.currentThread().isInterrupted()) {
                    break;
                }
                long nextTickCount = tickCount + 1;
                try {
                    tick.run(axis, nextTickCount);
                } catch (ClosedByInterruptException e) {
                    if (!Thread.currentThread().isInterrupted()) {
                        throw e;
                    }
                    break;
                }
                tickCount = nextTickCount;
            }
        } catch (IOException | RuntimeException | Error failure) {
            if (shutdown.isRequested()) {
                LOGGER.error("Electron failed during shutdown", failure);
            }
            throw failure;
        } finally {
            shutdown.stopped.countDown();
        }
    }

    @FunctionalInterface
    interface AxisOpener {
        Axis3 open() throws IOException;
    }

    @FunctionalInterface
    interface Tick {
        void run(Axis3 axis, long tickCount) throws IOException;
    }

    static final class Shutdown {
        private final AtomicBoolean stopRequested = new AtomicBoolean();
        private final CountDownLatch stopped = new CountDownLatch(1);

        boolean isRequested() {
            return stopRequested.get();
        }

        void requestAndWait() {
            stopRequested.set(true);
            boolean interrupted = false;
            try {
                while (true) {
                    try {
                        stopped.await();
                        return;
                    } catch (InterruptedException e) {
                        interrupted = true;
                    }
                }
            } finally {
                if (interrupted) {
                    Thread.currentThread().interrupt();
                }
            }
        }
    }
}
