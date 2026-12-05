package love.crysh.e.space;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;

final class Axis3Test {
    @TempDir
    Path directory;

    @Test
    void sec3MaintainsCountAndDirtyState() {
        Axis3Regression.sec3();
    }

    @Test
    void regionAndStorageWrapAtIntBoundaries() throws IOException {
        Axis3Regression.wrapping(directory);
    }

    @Test
    void cacheAndPersistentIndexSurviveBulkUpdates() throws IOException {
        Axis3Regression.saveAndReopen(directory);
    }

    @Test
    void failedRegionMoveKeepsOldRegion() throws IOException {
        Axis3Regression.regionFailure(directory);
    }

    @Test
    void unresolvedCommitRetainsDirtyBatchUntilRetry() throws IOException {
        Axis3Regression.recoverCommit(directory);
    }

    @Test
    void backgroundSaveKeepsSnapshotAndLaterEditsSeparate() throws IOException, InterruptedException {
        Axis3Regression.backgroundSave(directory);
    }

    @Test
    void failedFinalSaveReleasesStoreLock() throws IOException {
        Axis3Regression.failedClose(directory);
    }

    @Test
    void processCrashAtPublishRecoversWholeBatch() throws IOException, InterruptedException {
        Axis3Regression.processCrash(directory);
    }
}
