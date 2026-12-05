package love.crysh.e;

import love.crysh.e.space.Axis3;

public final class ElectronTick {
    private ElectronTick() {

    }

    public static void tick(Axis3 axis) throws InterruptedException {
        int tickCount = Electron.getTickCount();

        if (tickCount % 50 == 0) {
            System.out.println("tick: %d pos: %s".formatted(tickCount, Entity.getVec3()));
        }

        Thread.sleep(50);
    }
}
