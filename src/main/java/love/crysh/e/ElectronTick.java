package love.crysh.e;

import java.io.IOException;
import java.util.function.LongSupplier;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import love.crysh.e.model.Entity;
import love.crysh.e.space.Axis3;

public final class ElectronTick {
    private static final Logger LOGGER = LoggerFactory.getLogger(ElectronTick.class);

    private static final int TICKS_PER_DAY = 24_000;
    private static final int DAYS_PER_YEAR = 365;
    private static final int TICKS_PER_YEAR = TICKS_PER_DAY * DAYS_PER_YEAR;

    private static long measuredThroughTick = -1;
    private static long measuredSinceNanos;

    private ElectronTick() {
    }

    public static void tick(Axis3 axis, long tickCount) throws IOException {
        tick(axis, tickCount, System::nanoTime);
    }

    static void startTiming(long completedTicks, long now) {
        measuredThroughTick = completedTicks;
        measuredSinceNanos = now;
    }

    static void tick(Axis3 axis, long tickCount, LongSupplier nanoTime) throws IOException {
        if (measuredThroughTick < 0) {
            startTiming(Math.max(0, tickCount - 1), nanoTime.getAsLong());
        }
        Entity.tick(axis);
        if (tickCount > 0 && tickCount % TICKS_PER_YEAR == 0) {
            long now = nanoTime.getAsLong();
            long elapsed = now - measuredSinceNanos;
            long ticks = tickCount - measuredThroughTick;
            Object tps = elapsed > 0 ? Math.round(ticks * 1_000_000_000.0 / elapsed) : "n/a";
            startTiming(tickCount, now);

            long days = tickCount / TICKS_PER_DAY;
            LOGGER.info("tickCount={}, days={}, years={}, tps={}", tickCount, days, days / DAYS_PER_YEAR, tps);
        }
    }

}
