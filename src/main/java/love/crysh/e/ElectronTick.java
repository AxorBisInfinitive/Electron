package love.crysh.e;

import java.io.IOException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import love.crysh.e.model.Entity;
import love.crysh.e.space.Axis3;

public final class ElectronTick {
    private static final Logger LOGGER = LoggerFactory.getLogger(ElectronTick.class);

    private static final int TICKS_PER_DAY = 24_000;
    private static final int DAYS_PER_YEAR = 365;
    private static final int TICKS_PER_YEAR = TICKS_PER_DAY * DAYS_PER_YEAR;

    private ElectronTick() {
    }

    public static void tick(Axis3 axis, long tickCount) throws IOException {
        Entity.tick(axis);
        if (tickCount > 0 && tickCount % TICKS_PER_YEAR == 0) {
            long days = tickCount / TICKS_PER_DAY;
            LOGGER.info("tickCount={}, days={}, years={}", tickCount, days, days / DAYS_PER_YEAR);
        }
    }

}
