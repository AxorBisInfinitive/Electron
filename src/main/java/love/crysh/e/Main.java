package love.crysh.e;

import java.io.IOException;

public final class Main {
    private Main() {
    }

    public static void main(String[] args) throws IOException {
        System.out.println("Starting Electron.");
        Electron.run();
        System.out.println("Stopped Electron.");
    }
}
