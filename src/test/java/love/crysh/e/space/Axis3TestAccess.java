package love.crysh.e.space;

import love.crysh.e.internal.storage.FileSectionStore.CommitHook;
import love.crysh.e.model.FlatSystem;

import java.io.IOException;
import java.nio.file.Path;

public final class Axis3TestAccess {
    private Axis3TestAccess() {
    }

    public static Axis3 open(Path directory, CommitHook hook) throws IOException {
        return Axis3.open(directory, FlatSystem.class, hook);
    }
}
