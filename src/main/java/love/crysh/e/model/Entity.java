package love.crysh.e.model;

import love.crysh.e.coordinate.Vec3;
import love.crysh.e.space.Axis3;

public final class Entity {
    private static int x = 0;
    private static int y = 0;
    private static int z = 0;
    private static Direction dir = Direction.POSITIVE_X;

    private Entity() {
    }

    public static int getX() {
        return x;
    }

    public static int getY() {
        return y;
    }

    public static int getZ() {
        return z;
    }

    public static Direction getDirection() {
        return dir;
    }

    public static Vec3 getVec3() {
        return Vec3.of(x, y, z);
    }

    public static void tick(Axis3 axis) {

    }
}
