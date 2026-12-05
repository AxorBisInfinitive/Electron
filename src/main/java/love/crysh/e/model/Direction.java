package love.crysh.e.model;

import love.crysh.e.coordinate.Vec3;

public enum Direction {

    POSITIVE_X(1, 0, 0),
    NEGATIVE_X(-1, 0, 0),
    POSITIVE_Z(0, 0, 1),
    NEGATIVE_Z(0, 0, -1),
    POSITIVE_Y(0, 1, 0),
    NEGATIVE_Y(0, -1, 0);

    private final Vec3 vec;

    Direction(int x, int y, int z) {
        this.vec = Vec3.of(x, y, z);
    }

    public Vec3 vec() {
        return vec;
    }

    public Direction left() {
        switch (this) {
            case POSITIVE_X:
                return NEGATIVE_Z;
            case POSITIVE_Z:
                return POSITIVE_X;
            case NEGATIVE_X:
                return POSITIVE_Z;
            case NEGATIVE_Z:
                return NEGATIVE_X;
            default:
                throw new AssertionError(this);
        }
    }

    public Direction right() {
        switch (this) {
            case POSITIVE_X:
                return POSITIVE_Z;
            case POSITIVE_Z:
                return NEGATIVE_X;
            case NEGATIVE_X:
                return NEGATIVE_Z;
            case NEGATIVE_Z:
                return POSITIVE_X;
            default:
                throw new AssertionError(this);
        }
    }

    public Direction opposite() {
        switch (this) {
            case POSITIVE_X:
                return NEGATIVE_X;
            case POSITIVE_Z:
                return NEGATIVE_Z;
            case NEGATIVE_X:
                return POSITIVE_X;
            case NEGATIVE_Z:
                return POSITIVE_Z;
            case POSITIVE_Y:
                return NEGATIVE_Y;
            case NEGATIVE_Y:
                return POSITIVE_Y;
            default:
                throw new AssertionError(this);
        }
    }

    public static Direction from(Vec3 dir) {
        if (POSITIVE_X.vec.equals(dir))
            return POSITIVE_X;
        if (NEGATIVE_X.vec.equals(dir))
            return NEGATIVE_X;
        if (POSITIVE_Z.vec.equals(dir))
            return POSITIVE_Z;
        if (NEGATIVE_Z.vec.equals(dir))
            return NEGATIVE_Z;
        if (POSITIVE_Y.vec.equals(dir))
            return POSITIVE_Y;
        if (NEGATIVE_Y.vec.equals(dir))
            return NEGATIVE_Y;
        throw new IllegalArgumentException("not a direction: " + dir);
    }
}
