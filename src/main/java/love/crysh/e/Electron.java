package love.crysh.e;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.channels.ClosedByInterruptException;
import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import love.crysh.e.model.BlockSystem;
import love.crysh.e.model.FlatSystem;
import love.crysh.e.space.Axis3;

public final class Electron {
    private static final Logger LOGGER = LoggerFactory.getLogger(Electron.class);
    private static final Path DEFAULT_AXIS_DIRECTORY = Path.of("axis3");
    private static final long SAVE_INTERVAL_NANOS = TimeUnit.MINUTES.toNanos(5);
    private static final long SHUTDOWN_WAIT_MILLIS = 10_000;

    private static final Class<? extends BlockSystem> system = FlatSystem.class;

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
        CountDownLatch stopped = new CountDownLatch(1);
        Thread shutdownHook = new Thread(() -> {
            owner.interrupt();
            try {
                stopped.await(SHUTDOWN_WAIT_MILLIS, TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }, "electron-shutdown");
        Runtime.getRuntime().addShutdownHook(shutdownHook);
        try (Axis3 axis = Axis3.open(directory, system)) {
            long lastRequest = System.nanoTime();
            while (!Thread.currentThread().isInterrupted()) {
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
                if (Thread.currentThread().isInterrupted()) {
                    break;
                }
                try {
                    ElectronTick.tick(axis);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                } catch (ClosedByInterruptException e) {
                    if (!Thread.currentThread().isInterrupted()) {
                        throw e;
                    }
                    break;
                }
                tickCount++;
            }
        } finally {
            stopped.countDown();
            try {
                Runtime.getRuntime().removeShutdownHook(shutdownHook);
            } catch (IllegalStateException e) {
                // The JVM is already running its shutdown hooks.
            }
        }
    }
}
