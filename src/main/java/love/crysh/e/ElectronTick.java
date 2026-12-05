package love.crysh.e;

import java.io.IOException;

import love.crysh.e.model.Entity;
import love.crysh.e.space.Axis3;

public final class ElectronTick {
    private ElectronTick() {
    }

    public static void tick(Axis3 axis) throws IOException {
        Entity.tick(axis);
    }
}
