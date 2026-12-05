package love.crysh.e;

record SectionKey(int x, int y, int z) implements Comparable<SectionKey> {
    static final int PERIOD = 1 << 28;
    static final int MIN = -(PERIOD >>> 1);
    static final int MAX = -MIN - 1;

    static int wrap(int coordinate) {
        return ((coordinate - MIN) & (PERIOD - 1)) + MIN;
    }

    static boolean isCanonical(int coordinate) {
        return coordinate >= MIN && coordinate <= MAX;
    }

    static SectionKey ofBlock(Vec3 position) {
        return new SectionKey(position.x() >> 4, position.y() >> 4, position.z() >> 4);
    }

    static int hash(int x, int y, int z) {
        int hash = x * 0x9E3779B9;
        hash ^= Integer.rotateLeft(y * 0x85EBCA6B, 11);
        hash ^= Integer.rotateLeft(z * 0xC2B2AE35, 22);
        hash ^= hash >>> 16;
        hash *= 0x7FEB352D;
        return hash ^ (hash >>> 15);
    }

    boolean matches(int sx, int sy, int sz) {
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
