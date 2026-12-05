package love.crysh.e.model;

public record Rule(Operation op, Turn turn) {

    private static final Rule AWALL = new Rule(Operation.ADD, Turn.STRAIGHT);
    private static final Rule AHIGHER = new Rule(Operation.DIG, Turn.STRAIGHT);
    private static final Rule AFLAT = new Rule(Operation.DIG, Turn.LEFT);
    private static final Rule ALOWER = new Rule(Operation.ADD, Turn.LEFT);
    private static final Rule ADROP = new Rule(Operation.ADD, Turn.STRAIGHT);

    public enum Ahead {
        WALL,
        HIGHER,
        FLAT,
        LOWER,
        DROP
    }

    public enum Operation {
        ADD,
        DIG
    }

    public enum Turn {
        STRAIGHT,
        LEFT,
        RIGHT
    }

    public static Rule getRule(Ahead ahead) {
        switch (ahead) {
            case WALL:
                return AWALL;
            case HIGHER:
                return AHIGHER;
            case FLAT:
                return AFLAT;
            case LOWER:
                return ALOWER;
            case DROP:
                return ADROP;
            default:
                throw new AssertionError(ahead);
        }
    }
}
