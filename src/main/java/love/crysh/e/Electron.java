package love.crysh.e;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.channels.ClosedByInterruptException;
import java.nio.file.Path;
import java.time.LocalDateTime;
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
    private static final Path SAVES_DIRECTORY = Path.of("saves");
    private static final String SAVE_NAME_PROPERTY = "electron.saveName";
    private static final long SAVE_INTERVAL_NANOS = TimeUnit.MINUTES.toNanos(1);
    private static final String MAX_TICKS_PROPERTY = "electron.maxTicks";

    private static final Class<? extends BlockSystem> system = FlatSystem.class;

    private static volatile long tickCount;

    private Electron() {
    }

    public static long getTickCount() {
        return tickCount;
    }

    public static void run() {
        run(LocalDateTime.now());
    }

    static void run(LocalDateTime startedAt) {
        String name = System.getProperty(SAVE_NAME_PROPERTY);
        Path directory = SaveDirectory.resolve(SAVES_DIRECTORY, name, startedAt);
        try {
            run(directory, name == null);
        } catch (IOException e) {
            throw new UncheckedIOException("Axis3 lifecycle failed", e);
        }
    }

    public static void run(Path directory) throws IOException {
        run(directory, false);
    }

    private static void run(Path directory, boolean requireNew) throws IOException {
        if (Thread.currentThread().isInterrupted()) {
            return;
        }

        long maxTicks = maxTicksFromProperty();
        Shutdown shutdown = new Shutdown();
        Thread shutdownHook = new Thread(shutdown::requestAndWait, "electron-shutdown");
        Runtime.getRuntime().addShutdownHook(shutdownHook);
        try {
            run(() -> {
                LOGGER.info("Using save directory: {}", directory.normalize());
                Axis3 axis = SaveDirectory.open(directory, requireNew, system);
                ElectronTick.startTiming(tickCount, System.nanoTime());
                return axis;
            }, (axis, count) -> ElectronTick.tick(axis, count, maxTicks), shutdown, maxTicks);
        } finally {
            try {
                Runtime.getRuntime().removeShutdownHook(shutdownHook);
            } catch (IllegalStateException e) {
                // The JVM is already running its shutdown hooks.
            }
        }
    }

    private static long maxTicksFromProperty() {
        String value = System.getProperty(MAX_TICKS_PROPERTY);
        if (value == null) {
            return Long.MAX_VALUE;
        }
        try {
            long maxTicks = Long.parseLong(value);
            if (maxTicks >= 0) {
                return maxTicks;
            }
        } catch (NumberFormatException ignored) {
        }
        throw new IllegalArgumentException(MAX_TICKS_PROPERTY + " must be an integer from 0 to " + Long.MAX_VALUE);
    }

    static void run(AxisOpener opener, Tick tick, Shutdown shutdown) throws IOException {
        run(opener, tick, shutdown, Long.MAX_VALUE);
    }

    static void run(AxisOpener opener, Tick tick, Shutdown shutdown, long maxTicks) throws IOException {
        try (Axis3 axis = opener.open()) {
            long lastRequest = System.nanoTime();
            long completedTicks = tickCount;
            while (completedTicks < maxTicks && !shutdown.isRequested() && !Thread.currentThread().isInterrupted()) {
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
                long nextTickCount = completedTicks + 1;
                try {
                    tick.run(axis, nextTickCount);
                } catch (ClosedByInterruptException e) {
                    if (!Thread.currentThread().isInterrupted()) {
                        throw e;
                    }
                    break;
                }
                completedTicks = nextTickCount;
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
