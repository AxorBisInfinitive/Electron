package love.crysh.e.space;

import love.crysh.e.coordinate.SectionKey;

import java.io.IOException;

record SectionRegion(SectionKey center, int radius) {
    private static final int HALF_PERIOD = SectionKey.PERIOD >>> 1;
    private static final int FULL_RADIUS = 232471925;

    SectionRegion {
        if (radius < 0) {
            throw new IllegalArgumentException("Negative region radius");
        }
    }

    boolean contains(SectionKey key) {
        return contains(key.x(), key.y(), key.z());
    }

    boolean contains(int x, int y, int z) {
        if (radius >= FULL_RADIUS) {
            return true;
        }
        long dx = SectionKey.wrap(x - center.x());
        long dy = SectionKey.wrap(y - center.y());
        long dz = SectionKey.wrap(z - center.z());
        return dx * dx + dy * dy + dz * dz <= (long) radius * radius;
    }

    void forEach(Visitor visitor) throws IOException {
        int squared = radius * radius;
        for (int x = -radius; x <= radius; x++) {
            int yzSquared = squared - x * x;
            int yLimit = (int) Math.sqrt(yzSquared);
            for (int y = -yLimit; y <= yLimit; y++) {
                int zLimit = (int) Math.sqrt(yzSquared - y * y);
                for (int z = -zLimit; z <= zLimit; z++) {
                    visitor.visit(offset(x, y, z));
                }
            }
        }
    }

    void forEachXRange(RangeVisitor visitor) throws IOException {
        if (radius >= HALF_PERIOD) {
            visitor.visit(SectionKey.MIN, SectionKey.MAX);
            return;
        }
        int low = SectionKey.wrap(center.x() - radius);
        int high = SectionKey.wrap(center.x() + radius);
        if (low <= high) {
            visitor.visit(low, high);
        } else {
            visitor.visit(SectionKey.MIN, high);
            visitor.visit(low, SectionKey.MAX);
        }
    }

    Shift unitShiftFrom(SectionRegion old) {
        if (old == null || old.radius != radius) {
            return null;
        }
        int dx = SectionKey.wrap(center.x() - old.center.x());
        int dy = SectionKey.wrap(center.y() - old.center.y());
        int dz = SectionKey.wrap(center.z() - old.center.z());
        if (Math.abs(dx) + Math.abs(dy) + Math.abs(dz) != 1) {
            return null;
        }
        return new Shift(dx, dy, dz);
    }

    void forEachCap(Shift shift, Visitor visitor) throws IOException {
        int squared = radius * radius;
        for (int u = -radius; u <= radius; u++) {
            int remaining = squared - u * u;
            int limit = (int) Math.sqrt(remaining);
            for (int v = -limit; v <= limit; v++) {
                int end = (int) Math.sqrt(remaining - v * v);
                if (shift.x != 0) {
                    visitor.visit(offset(shift.x * end, u, v));
                } else if (shift.y != 0) {
                    visitor.visit(offset(u, shift.y * end, v));
                } else {
                    visitor.visit(offset(u, v, shift.z * end));
                }
            }
        }
    }

    private SectionKey offset(int x, int y, int z) {
        return new SectionKey(SectionKey.wrap(center.x() + x), SectionKey.wrap(center.y() + y),
                SectionKey.wrap(center.z() + z));
    }

    record Shift(int x, int y, int z) {
        Shift opposite() {
            return new Shift(-x, -y, -z);
        }
    }

    @FunctionalInterface
    interface Visitor {
        void visit(SectionKey key) throws IOException;
    }

    @FunctionalInterface
    interface RangeVisitor {
        void visit(int minX, int maxX) throws IOException;
    }
}
