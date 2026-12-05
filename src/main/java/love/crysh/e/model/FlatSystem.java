package love.crysh.e.model;

public final class FlatSystem implements BlockSystem {
    public FlatSystem() {
    }

    @Override
    public boolean fillBlock(int x, int y, int z) {
        return y < 0;
    }
}
