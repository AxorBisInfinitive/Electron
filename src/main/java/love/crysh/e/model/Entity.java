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
        axis.occupySection(getVec3());
        land(axis, x, y, z);
    }

    /** Applies one terrain rule, then attempts one horizontal step. */
    public static void move(Axis3 axis) throws IOException {
        Vec3 position = getVec3();
        axis.occupySection(position);
        if (y == Integer.MIN_VALUE || axis.probe(position)) {
            return;
        }

        Vec3 front = ahead();
        if (front == null) {
            return;
        }
        Rule rule = Rule.getRule(classify(axis, front));
        switch (rule.op()) {
            case DIG -> {
                axis.set(Vec3.of(x, y - 1, z), false);
                land(axis, x, y, z);
            }
            case ADD -> {
                if (canRise(axis, position)) {
                    axis.set(position, true);
                    occupy(axis, Vec3.of(x, y + 1, z));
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
        front = ahead();
        if (front == null) {
            return;
        }
        if (!axis.probe(front)) {
            land(axis, front.x(), y, front.z());
        } else if (canRise(axis, getVec3()) && canRise(axis, front)) {
            occupy(axis, Vec3.of(front.x(), y + 1, front.z()));
        }
    }

    private static Rule.Ahead classify(Axis3 axis, Vec3 front) throws IOException {
        if (axis.probe(front)) {
            return canRise(axis, front) ? Rule.Ahead.HIGHER : Rule.Ahead.WALL;
        }
        if (axis.probe(Vec3.of(front.x(), y - 1, front.z()))) {
            return Rule.Ahead.FLAT;
        }
        if (y > Integer.MIN_VALUE + 1 && axis.probe(Vec3.of(front.x(), y - 2, front.z()))) {
            return Rule.Ahead.LOWER;
        }
        return Rule.Ahead.DROP;
    }

    private static boolean canRise(Axis3 axis, Vec3 from) throws IOException {
        return from.y() < Integer.MAX_VALUE && !axis.probe(Vec3.of(from.x(), from.y() + 1, from.z()));
    }

    private static Vec3 ahead() {
        long nextX = (long) x + dir.vec().x();
        long nextZ = (long) z + dir.vec().z();
        return nextX < Integer.MIN_VALUE || nextX > Integer.MAX_VALUE
                || nextZ < Integer.MIN_VALUE || nextZ > Integer.MAX_VALUE
                ? null : Vec3.of((int) nextX, y, (int) nextZ);
    }

    private static void land(Axis3 axis, int x, int startY, int z) throws IOException {
        occupy(axis, Vec3.of(x, findLandingY(axis, x, startY, z), z));
    }

    private static void occupy(Axis3 axis, Vec3 position) throws IOException {
        axis.occupySection(position);
        x = position.x();
        y = position.y();
        z = position.z();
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
