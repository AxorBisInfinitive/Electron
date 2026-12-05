package love.crysh.e;

import java.nio.channels.ClosedByInterruptException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import love.crysh.e.model.Entity;
import love.crysh.e.space.Axis3;

public final class ElectronTick {
    private static final Logger LOGGER = LoggerFactory.getLogger(ElectronTick.class);

    private ElectronTick() {

    }

    public static void tick(Axis3 axis) throws InterruptedException, ClosedByInterruptException {
        int tickCount = Electron.getTickCount();
        Entity.tick(axis);
    }
}
