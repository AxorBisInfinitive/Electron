package love.crysh.e.model;

import java.io.IOException;
import java.util.OptionalInt;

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

    public static void tick(Axis3 axis) throws IOException {
        fall(axis);
    }

    public static void fall(Axis3 axis) throws IOException {
        y = findLandingY(axis, x, y, z);
    }

    static int findLandingY(Axis3 axis, int x, int startY, int z) throws IOException {
        if (startY == Integer.MIN_VALUE) {
            return startY;
        }
        OptionalInt solid = axis.findSolidAtOrBelow(x, startY, z);
        if (solid.isEmpty()) {
            return Integer.MIN_VALUE;
        }
        int solidY = solid.getAsInt();
        return solidY == startY ? startY : solidY + 1;
    }
}
