package love.crysh.e;

import love.crysh.e.model.BlockSystem;
import love.crysh.e.space.Axis3;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.Logger;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.Property;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

final class ElectronTickTest {
    @TempDir
    Path directory;

    @Test
    void logsAtYearBoundariesAndTheTickLimitOnlyOnce() throws Exception {
        var messages = new ArrayList<String>();
        var logger = (Logger) LogManager.getLogger(ElectronTick.class);
        var appender = new AbstractAppender("year-log-test", null, null, true, Property.EMPTY_ARRAY) {
            @Override
            public void append(LogEvent event) {
                messages.add(event.getMessage().getFormattedMessage());
            }
        };
        appender.start();
        logger.addAppender(appender);
        try (Axis3 axis = Axis3.open(directory, SolidSystem.class)) {
            long limit = 19_710_000;
            ElectronTick.startTiming(0, 0);
            ElectronTick.tick(axis, 0, limit, ElectronTickTest::unexpectedClockRead);
            ElectronTick.tick(axis, 8_759_999, limit, ElectronTickTest::unexpectedClockRead);
            ElectronTick.tick(axis, 8_760_000, limit, () -> 500_000_000);
            ElectronTick.tick(axis, 8_760_001, limit, ElectronTickTest::unexpectedClockRead);
            ElectronTick.tick(axis, 17_520_000, limit, () -> 2_500_000_000L);
            ElectronTick.tick(axis, limit, limit, () -> 3_000_000_000L);

            long exactYear = 2_154_960_000L;
            ElectronTick.startTiming(exactYear - 8_760_000, 0);
            ElectronTick.tick(axis, exactYear, exactYear, () -> 1_000_000_000);

            assertEquals(List.of(
                    "tickCount=8760000, days=365, years=1.00, tps=17520000, progress=44.44%, eta=0.63s",
                    "tickCount=17520000, days=730, years=2.00, tps=4380000, progress=88.89%, eta=0.50s",
                    "tickCount=19710000, days=821, years=2.25, tps=4380000, progress=100.00%, eta=0.00s",
                    "tickCount=2154960000, days=89790, years=246.00, tps=8760000, progress=100.00%, eta=0.00s"),
                    messages);
        } finally {
            logger.removeAppender(appender);
            appender.stop();
        }
    }

    private static long unexpectedClockRead() {
        throw new AssertionError("The clock should not be read on an ordinary tick");
    }

    public static final class SolidSystem implements BlockSystem {
        public SolidSystem() {
        }

        @Override
        public boolean fillBlock(int x, int y, int z) {
            return true;
        }
    }
}
