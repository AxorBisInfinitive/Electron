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
        move(axis);
    }

    public static void fall(Axis3 axis) throws IOException {
        axis.occupySection(x, y, z);
        land(axis, x, y, z);
    }

    /** Applies one terrain rule, then attempts one horizontal step. */
    public static void move(Axis3 axis) throws IOException {
        axis.occupySection(x, y, z);
        if (y == Integer.MIN_VALUE || axis.probe(x, y, z)) {
            return;
        }

        long frontX = (long) x + dir.vec().x();
        long frontZ = (long) z + dir.vec().z();
        if (!inBounds(frontX, frontZ)) {
            return;
        }
        Rule rule = Rule.getRule(classify(axis, (int) frontX, y, (int) frontZ));
        switch (rule.op()) {
            case DIG -> {
                axis.set(x, y - 1, z, false);
                land(axis, x, y, z);
            }
            case ADD -> {
                if (canRise(axis, x, y, z)) {
                    axis.set(x, y, z, true);
                    occupy(axis, x, y + 1, z);
                }
            }
        }
        dir = switch (rule.turn()) {
            case STRAIGHT -> dir;
            case LEFT -> dir.left();
            case RIGHT -> dir.right();
        };
        if (y == Integer.MIN_VALUE) {
            return;
        }

        // The rule was chosen before the edit; collision uses the new height and direction.
        frontX = (long) x + dir.vec().x();
        frontZ = (long) z + dir.vec().z();
        if (!inBounds(frontX, frontZ)) {
            return;
        }
        int fx = (int) frontX;
        int fz = (int) frontZ;
        if (!axis.probe(fx, y, fz)) {
            land(axis, fx, y, fz);
        } else if (canRise(axis, x, y, z) && canRise(axis, fx, y, fz)) {
            occupy(axis, fx, y + 1, fz);
        }
    }

    private static Rule.Ahead classify(Axis3 axis, int x, int y, int z) throws IOException {
        if (axis.probe(x, y, z)) {
            return canRise(axis, x, y, z) ? Rule.Ahead.HIGHER : Rule.Ahead.WALL;
        }
        if (axis.probe(x, y - 1, z)) {
            return Rule.Ahead.FLAT;
        }
        if (y > Integer.MIN_VALUE + 1 && axis.probe(x, y - 2, z)) {
            return Rule.Ahead.LOWER;
        }
        return Rule.Ahead.DROP;
    }

    private static boolean canRise(Axis3 axis, int x, int y, int z) throws IOException {
        return y < Integer.MAX_VALUE && !axis.probe(x, y + 1, z);
    }

    private static boolean inBounds(long x, long z) {
        return x >= Integer.MIN_VALUE && x <= Integer.MAX_VALUE
                && z >= Integer.MIN_VALUE && z <= Integer.MAX_VALUE;
    }

    private static void land(Axis3 axis, int x, int startY, int z) throws IOException {
        occupy(axis, x, findLandingY(axis, x, startY, z), z);
    }

    private static void occupy(Axis3 axis, int x, int y, int z) throws IOException {
        axis.occupySection(x, y, z);
        Entity.x = x;
        Entity.y = y;
        Entity.z = z;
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
