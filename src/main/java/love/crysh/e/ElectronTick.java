package love.crysh.e;

import java.nio.channels.ClosedByInterruptException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import love.crysh.e.space.Axis3;

public final class ElectronTick {
    private static final Logger LOGGER = LoggerFactory.getLogger(ElectronTick.class);

    private ElectronTick() {

    }

    public static void tick(Axis3 axis) throws InterruptedException, ClosedByInterruptException {
        int tickCount = Electron.getTickCount();

        if (tickCount % 50 == 0) {
            LOGGER.info("tick: {} pos: {}", tickCount, Entity.getVec3());
        }

        Thread.sleep(50);
    }
}
