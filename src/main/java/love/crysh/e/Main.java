package love.crysh.e;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class Main {
    private static final Logger LOGGER = LoggerFactory.getLogger(Main.class);

    private Main() {
    }

    public static void main(String[] args) {
        LOGGER.info("Starting Electron.");
        Electron.run();
        LOGGER.info("Stopped Electron.");
    }
}
