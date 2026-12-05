package love.crysh.e;

import love.crysh.e.coordinate.Vec3;
import love.crysh.e.internal.storage.FileSectionStore.CommitStep;
import love.crysh.e.model.FlatSystem;
import love.crysh.e.space.Axis3;
import love.crysh.e.space.Axis3TestAccess;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

import static java.util.concurrent.TimeUnit.MILLISECONDS;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class ElectronShutdownTest {
    @TempDir
    Path directory;

    @Test
    void shutdownWaitsForTheCurrentTickAndFinalSaveWithoutInterruptingTheSimulation() throws Exception {
        Vec3 changed = Vec3.of(0, 5, 0);
        CountDownLatch tickStarted = new CountDownLatch(1);
        CountDownLatch finishTick = new CountDownLatch(1);
        CountDownLatch saveStarted = new CountDownLatch(1);
        CountDownLatch finishSave = new CountDownLatch(1);
        AtomicInteger ticks = new AtomicInteger();
        var shutdown = new Electron.Shutdown();
        FutureTask<Void> simulation = new FutureTask<>(() -> {
            Electron.run(() -> Axis3TestAccess.open(directory, step -> {
                if (step == CommitStep.BEFORE_WRITE) {
                    saveStarted.countDown();
                    await(finishSave);
                }
            }), (axis, tickCount) -> {
                assertEquals(1, ticks.incrementAndGet());
                tickStarted.countDown();
                await(finishTick);
                assertFalse(Thread.currentThread().isInterrupted());
                axis.set(changed, true);
            }, shutdown);
            return null;
        });
        FutureTask<Boolean> hook = new FutureTask<>(() -> {
            shutdown.requestAndWait();
            return Thread.currentThread().isInterrupted();
        });
        Thread simulationThread = Thread.ofPlatform().daemon().start(simulation);
        try {
            await(tickStarted);
            Thread hookThread = Thread.ofPlatform().daemon().start(hook);
            long deadline = System.nanoTime() + SECONDS.toNanos(5);
            while (!shutdown.isRequested() && System.nanoTime() < deadline) {
                Thread.sleep(1);
            }
            assertTrue(shutdown.isRequested());
            assertThrows(TimeoutException.class, () -> hook.get(100, MILLISECONDS));

            hookThread.interrupt();
            finishTick.countDown();
            await(saveStarted);
            assertEquals(1, ticks.get());
            assertThrows(TimeoutException.class, () -> hook.get(100, MILLISECONDS));

            finishSave.countDown();
            assertTrue(hook.get(5, SECONDS));
            simulation.get(5, SECONDS);
            try (Axis3 reopened = Axis3.open(directory, FlatSystem.class)) {
                assertTrue(reopened.get(changed));
            }
        } finally {
            finishTick.countDown();
            finishSave.countDown();
            if (!simulation.isDone()) {
                simulationThread.interrupt();
            }
        }
    }

    private static void await(CountDownLatch latch) throws IOException {
        try {
            if (!latch.await(5, SECONDS)) {
                throw new IOException("Timed out waiting for the test");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Unexpected interrupt", e);
        }
    }
}
