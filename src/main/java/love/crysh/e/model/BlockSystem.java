package love.crysh.e.model;

public interface BlockSystem {
    /**
     * Returns whether a world block is solid. Results must be stable for the same coordinates.
     */
    boolean fillBlock(int x, int y, int z);
}
