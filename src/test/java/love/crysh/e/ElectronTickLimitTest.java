package love.crysh.e;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import love.crysh.e.coordinate.Vec3;
import love.crysh.e.model.FlatSystem;
import love.crysh.e.space.Axis3;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

final class ElectronTickLimitTest {
    @TempDir
    Path directory;

    @Test
    void stopsAtLimitAndSavesChangesFromTheLastTick() throws Exception {
        long start = Electron.getTickCount();
        long limit = start + 2;
        var positions = new ArrayList<Long>();
        Vec3 changed = Vec3.of(0, 5, 0);
        Electron.run(() -> Axis3.open(directory, FlatSystem.class), (axis, tickCount) -> {
            positions.add(tickCount);
            if (tickCount == limit) {
                axis.set(changed, true);
            } else if (tickCount > limit) {
                fail("Ran a tick past the limit");
            }
        }, new Electron.Shutdown(), limit);

        assertEquals(List.of(start + 1, limit), positions);
        assertEquals(limit, Electron.getTickCount());
        try (Axis3 reopened = Axis3.open(directory, FlatSystem.class)) {
            assertTrue(reopened.get(changed));
        }
    }

    @Test
    void zeroLimitDoesNotRunATick() throws Exception {
        long start = Electron.getTickCount();
        Electron.run(() -> Axis3.open(directory, FlatSystem.class),
                (axis, tickCount) -> fail("Ran a tick with a zero limit"), new Electron.Shutdown(), 0);
        assertEquals(start, Electron.getTickCount());
    }
}
