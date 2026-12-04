package app.smallthings.email.legacy.controller;

import app.smallthings.email.legacy.controller.MessagingControllerCommands.PendingMoveAndMarkAsRead;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class CopyUidReplayCodecTest {
    private final PendingCommandSerializer serializer = PendingCommandSerializer.getInstance();
    private final String legacy = "{\"srcFolderId\":1,\"destFolderId\":2,\"newUidMap\":{\"4\":\"local\"},"
            + "\"transferStarted\":true,\"transferWithoutUidMap\":false,\"movedUids\":{}}";

    private PendingMoveAndMarkAsRead read(String json) {
        return (PendingMoveAndMarkAsRead) serializer.unserialize(7, "move_and_mark_as_read", json);
    }

    @Test public void legacyPartialEvidenceDoesNotBecomeAnAcknowledgedOmission() {
        PendingMoveAndMarkAsRead old = read(legacy);
        assertTrue(old.transferStarted);
        assertFalse(old.needsReview);
        assertFalse(old.transferWithoutUidMap);
        assertTrue(old.movedUids.isEmpty());
    }

    @Test public void unresolvedFlagOnAcceptedTransferSurvivesRestart() {
        PendingMoveAndMarkAsRead accepted = read(legacy);
        accepted.needsReview = true;
        accepted.transferWithoutUidMap = true;
        PendingMoveAndMarkAsRead restored = read(serializer.serialize(accepted));
        assertTrue(restored.needsReview);
        assertTrue(restored.transferWithoutUidMap);
        assertEquals(accepted.newUidMap, restored.newUidMap);
    }
}
