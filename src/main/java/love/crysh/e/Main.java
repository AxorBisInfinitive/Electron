package love.crysh.e;

import java.time.LocalDateTime;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class Main {
    private static final Logger LOGGER = LoggerFactory.getLogger(Main.class);

    private Main() {
    }

    public static void main(String[] args) {
        LocalDateTime startedAt = LocalDateTime.now();
        LOGGER.info("Starting Electron.");
        Electron.run(startedAt);
        LOGGER.info("Stopped Electron.");
    }
}
