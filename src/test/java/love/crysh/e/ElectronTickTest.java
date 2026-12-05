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
    void logsTpsOnlyAtTheEndOfEachYear() throws Exception {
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
            ElectronTick.startTiming(0, 0);
            ElectronTick.tick(axis, 0, ElectronTickTest::unexpectedClockRead);
            ElectronTick.tick(axis, 8_759_999, ElectronTickTest::unexpectedClockRead);
            ElectronTick.tick(axis, 8_760_000, () -> 500_000_000);
            ElectronTick.tick(axis, 8_760_001, ElectronTickTest::unexpectedClockRead);
            ElectronTick.tick(axis, 17_520_000, () -> 2_500_000_000L);
            ElectronTick.tick(axis, 2_154_960_000L, () -> 246_500_000_000L);

            assertEquals(List.of(
                    "tickCount=8760000, days=365, years=1, tps=17520000",
                    "tickCount=17520000, days=730, years=2, tps=4380000",
                    "tickCount=2154960000, days=89790, years=246, tps=8760000"), messages);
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
