package love.crysh.e.model;

import love.crysh.e.coordinate.Vec3;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

final class DirectionTest {
    @Test
    void verticalDirectionsHaveOppositesAndRoundTripThroughVectors() {
        Vec3 up = Vec3.of(0, 1, 0);
        Vec3 down = Vec3.of(0, -1, 0);
        assertEquals(up, Direction.POSITIVE_Y.vec());
        assertEquals(down, Direction.NEGATIVE_Y.vec());
        assertSame(Direction.POSITIVE_Y, Direction.from(up));
        assertSame(Direction.NEGATIVE_Y, Direction.from(down));
        assertSame(Direction.NEGATIVE_Y, Direction.POSITIVE_Y.opposite());
        assertSame(Direction.POSITIVE_Y, Direction.NEGATIVE_Y.opposite());
    }

    @Test
    void leftAndRightStillOnlySupportHorizontalDirections() {
        assertSame(Direction.NEGATIVE_Z, Direction.POSITIVE_X.left());
        assertSame(Direction.POSITIVE_Z, Direction.POSITIVE_X.right());
        assertThrows(AssertionError.class, Direction.POSITIVE_Y::left);
        assertThrows(AssertionError.class, Direction.POSITIVE_Y::right);
        assertThrows(AssertionError.class, Direction.NEGATIVE_Y::left);
        assertThrows(AssertionError.class, Direction.NEGATIVE_Y::right);
    }
}
