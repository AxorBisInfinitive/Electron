package love.crysh.e;

public final class BlockSystem {
    private BlockSystem() {
    }

    public static boolean filllock(int x, int y, int z) {
        return y < 0;
    }
}
