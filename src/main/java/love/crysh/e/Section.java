package love.crysh.e;

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Objects;

public final class Section {
    public static final int SIZE = 16;
    public static final int VOLUME = 4096;
    public static final int WORD_COUNT = 64;

    private final long[] data;
    private int trueCount;
    private boolean dirty;

    private Section(long[] data) {
        this.data = data;
        for (long word : data) {
            trueCount += Long.bitCount(word);
        }
    }

    public static Section of() {
        return new Section(new long[WORD_COUNT]);
    }

    public static Section of(long[] data) {
        if (data.length != WORD_COUNT) {
            throw new IllegalArgumentException("Invalid data length");
        }
        return new Section(data.clone());
    }

    public boolean get(Vec3 pos) {
        return getAt(index(pos));
    }

    public void set(Vec3 pos, boolean value) {
        setAt(index(pos), value);
    }

    public int trueCount() {
        return trueCount;
    }

    public boolean isEmpty() {
        return trueCount == 0;
    }

    public boolean isDirty() {
        return dirty;
    }

    public void clear() {
        if (!isEmpty()) {
            Arrays.fill(data, 0);
            trueCount = 0;
            dirty = true;
        }
    }

    public long[] toLongArray() {
        return data.clone();
    }

    boolean getAt(int index) {
        return (data[index >>> 6] & (1L << (index & 63))) != 0;
    }

    boolean setAt(int index, boolean value) {
        int word = index >>> 6;
        long mask = 1L << (index & 63);
        if (((data[word] & mask) != 0) == value) {
            return false;
        }
        data[word] ^= mask;
        trueCount += value ? 1 : -1;
        dirty = true;
        return true;
    }

    void markClean() {
        dirty = false;
    }

    void writeWords(ByteBuffer buffer) {
        for (long word : data) {
            buffer.putLong(word);
        }
    }

    static Section readWords(ByteBuffer buffer) {
        long[] words = new long[WORD_COUNT];
        for (int i = 0; i < words.length; i++) {
            words[i] = buffer.getLong();
        }
        return new Section(words);
    }

    static int localIndex(int x, int y, int z) {
        return (x & 15) | ((y & 15) << 4) | ((z & 15) << 8);
    }

    private static int index(Vec3 pos) {
        Objects.requireNonNull(pos);
        int x = pos.x();
        int y = pos.y();
        int z = pos.z();
        if ((x | y | z) < 0 || x >= SIZE || y >= SIZE || z >= SIZE) {
            throw new IndexOutOfBoundsException(pos.toString());
        }
        return localIndex(x, y, z);
    }
}
