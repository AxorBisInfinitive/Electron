package love.crysh.e.coordinate;

public record SectionKey(int x, int y, int z) implements Comparable<SectionKey> {
    public static final int PERIOD = 1 << 28;
    public static final int MIN = -(PERIOD >>> 1);
    public static final int MAX = -MIN - 1;

    public static int wrap(int coordinate) {
        return ((coordinate - MIN) & (PERIOD - 1)) + MIN;
    }

    public static boolean isCanonical(int coordinate) {
        return coordinate >= MIN && coordinate <= MAX;
    }

    public static SectionKey ofBlock(Vec3 position) {
        return new SectionKey(position.x() >> 4, position.y() >> 4, position.z() >> 4);
    }

    public static int hash(int x, int y, int z) {
        int hash = x * 0x9E3779B9;
        hash ^= Integer.rotateLeft(y * 0x85EBCA6B, 11);
        hash ^= Integer.rotateLeft(z * 0xC2B2AE35, 22);
        hash ^= hash >>> 16;
        hash *= 0x7FEB352D;
        return hash ^ (hash >>> 15);
    }

    public boolean matches(int sx, int sy, int sz) {
        return x == sx && y == sy && z == sz;
    }

    @Override
    public int compareTo(SectionKey other) {
        int result = Integer.compare(x, other.x);
        if (result == 0) {
            result = Integer.compare(y, other.y);
        }
        if (result == 0) {
            result = Integer.compare(z, other.z);
        }
        return result;
    }

    @Override
    public int hashCode() {
        return hash(x, y, z);
    }
}
