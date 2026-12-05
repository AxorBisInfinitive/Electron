package love.crysh.e;

import java.util.Objects;

public final class Sec3 {

    public static final int SIZE = 16;
    public static final int VOLUME = 4096;
    public static final int WORD_COUNT = 64;

    private final long[] data;

    private Sec3(long[] data) {
        this.data = data;
    }

    public static Sec3 of() {
        return new Sec3(new long[WORD_COUNT]);
    }

    public static Sec3 of(long[] data) {
        if (data.length != WORD_COUNT) {
            throw new IllegalArgumentException("Invalid data length");
        }

        return new Sec3(data.clone());
    }

    public boolean get(Vec3 pos) {
        Objects.requireNonNull(pos);

        int index = index(pos);
        return (data[index >>> 6] & (1L << (index & 63))) != 0;
    }

    public void set(Vec3 pos, boolean value) {
        Objects.requireNonNull(pos);

        int index = index(pos);
        int word = index >>> 6;
        long mask = 1L << (index & 63);

        if (value) {
            data[word] |= mask;
        } else {
            data[word] &= ~mask;
        }
    }

    public long[] toLongArray() {
        return data.clone();
    }

    private static int index(Vec3 pos) {
        int x = pos.x();
        int y = pos.y();
        int z = pos.z();

        if ((x | y | z) < 0 || x >= SIZE || y >= SIZE || z >= SIZE) {
            throw new IndexOutOfBoundsException(pos.toString());
        }

        return x | (y << 4) | (z << 8);
    }
}
