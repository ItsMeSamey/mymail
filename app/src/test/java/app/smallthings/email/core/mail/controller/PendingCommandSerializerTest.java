package app.smallthings.email.legacy.controller;


import java.util.HashMap;

import app.smallthings.email.legacy.FakeLegacyAccount;

import app.smallthings.email.legacy.LegacyMailRobolectricTest;
import app.smallthings.email.legacy.controller.MessagingControllerCommands.PendingAppend;
import app.smallthings.email.legacy.controller.MessagingControllerCommands.PendingCommand;
import app.smallthings.email.legacy.controller.MessagingControllerCommands.PendingEmptyTrash;
import app.smallthings.email.legacy.controller.MessagingControllerCommands.PendingMoveOrCopy;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;



public class PendingCommandSerializerTest extends LegacyMailRobolectricTest {
    static final int DATABASE_ID = 123;
    static final String UID = "uid";
    static final long SOURCE_FOLDER_ID = 42;
    static final long DEST_FOLDER_ID = 23;
    static final HashMap<String, String> UID_MAP = new HashMap<>();
    public static final boolean IS_COPY = true;

    static {
        UID_MAP.put("uid_1", "uid_other_1");
        UID_MAP.put("uid_2", "uid_other_2");
    }


    private final IncomingMailboxScope scope = new IncomingMailboxScope(FakeLegacyAccount.INSTANCE.getACCOUNT());

    PendingCommandSerializer pendingCommandSerializer = PendingCommandSerializer.getInstance();


    @Test
    public void localJournalTapeUsesTheLegacyWriterAndReviewLanes() {
        int[] expected = {2, 83, 4, 101, 6, 103, 121, 121};
        for (int i = 0; i < expected.length; i++) {
            assertEquals(expected[i], PendingCommandSerializer.journalPlan(i >>> 1, (i & 1) != 0));
        }
    }

    @Test
    public void testSerializeDeserialize__scopedEmptyTrash() {
        PendingCommand pendingCommand = PendingEmptyTrash.create(SOURCE_FOLDER_ID, "remote-trash", scope);

        String serializedCommand = pendingCommandSerializer.serialize(pendingCommand);
        PendingEmptyTrash unserializedCommand = (PendingEmptyTrash) pendingCommandSerializer.unserialize(
                DATABASE_ID, pendingCommand.getCommandName(), serializedCommand);

        assertEquals(DATABASE_ID, unserializedCommand.databaseId);
        assertEquals(SOURCE_FOLDER_ID, unserializedCommand.folderId);
        assertEquals("remote-trash", unserializedCommand.folderServerId);
    }

    @Test
    public void testSerializeDeserialize__withArguments() {
        PendingCommand pendingCommand = PendingAppend.create(SOURCE_FOLDER_ID, UID);

        String serializedCommand = pendingCommandSerializer.serialize(pendingCommand);
        PendingAppend unserializedCommand = (PendingAppend) pendingCommandSerializer.unserialize(
                DATABASE_ID, pendingCommand.getCommandName(), serializedCommand);

        assertEquals(DATABASE_ID, unserializedCommand.databaseId);
        assertEquals(SOURCE_FOLDER_ID, unserializedCommand.folderId);
        assertEquals(UID, unserializedCommand.uid);
    }

    @Test
    public void testSerializeDeserialize__withComplexArguments() {
        PendingCommand pendingCommand = PendingMoveOrCopy.create(
                SOURCE_FOLDER_ID, DEST_FOLDER_ID, IS_COPY, UID_MAP);

        String serializedCommand = pendingCommandSerializer.serialize(pendingCommand);
        PendingMoveOrCopy unserializedCommand = (PendingMoveOrCopy) pendingCommandSerializer.unserialize(
                DATABASE_ID, pendingCommand.getCommandName(), serializedCommand);

        assertEquals(DATABASE_ID, unserializedCommand.databaseId);
        assertEquals(SOURCE_FOLDER_ID, unserializedCommand.srcFolderId);
        assertEquals(DEST_FOLDER_ID, unserializedCommand.destFolderId);
        assertEquals(UID_MAP, unserializedCommand.newUidMap);
    }


    private static final String NAMED_SCOPE = "{\"protocol\":\"imap\",\"host\":\"host\",\"port\":993,"
            + "\"security\":\"SSL_TLS_REQUIRED\",\"authentication\":\"PLAIN\",\"username\":\"username\","
            + "\"autoDetectNamespace\":true,\"folderDelimiter\":\"/\",\"version\":1}";
    private static final String FIRST_RETAIL_SCOPE = "{\"V\":\"imap\",\"W\":\"host\",\"X\":993,"
            + "\"Y\":\"SSL_TLS_REQUIRED\",\"Z\":\"PLAIN\",\"a0\":\"username\",\"c0\":true,\"e0\":\"/\"}";
    private static final String RECENT_RETAIL_SCOPE = "{\"f\":\"imap\",\"g\":\"host\",\"h\":993,"
            + "\"i\":\"SSL_TLS_REQUIRED\",\"j\":\"PLAIN\",\"k\":\"username\",\"m\":true,\"o\":\"/\"}";

    private PendingEmptyTrash readEmpty(String scopeJson) {
        return (PendingEmptyTrash) pendingCommandSerializer.unserialize(DATABASE_ID, "empty_trash",
                "{\"folderId\":42,\"folderServerId\":\"remote-trash\",\"mailboxScope\":" + scopeJson + "}");
    }

    @Test
    public void namedAndBothRetailScopesMatchAndWriteCanonicalKeys() {
        for (String wire : new String[]{ NAMED_SCOPE, FIRST_RETAIL_SCOPE, RECENT_RETAIL_SCOPE }) {
            PendingEmptyTrash command = readEmpty(wire);
            assertTrue(command.mailboxScope.matches(FakeLegacyAccount.INSTANCE.getACCOUNT()));
            String written = pendingCommandSerializer.serialize(command);
            assertTrue(written.contains("\"version\":1"));
            assertTrue(written.contains("\"folderDelimiter\":\"/\""));
            assertTrue(written.contains("\"protocol\":\"imap\""));
            assertFalse(written.contains("\"V\":"));
            assertFalse(written.contains("\"f\":"));
            PendingEmptyTrash restored = (PendingEmptyTrash) pendingCommandSerializer.unserialize(DATABASE_ID,
                    "empty_trash", written);
            assertTrue(restored.mailboxScope.matches(FakeLegacyAccount.INSTANCE.getACCOUNT()));
        }
    }

    @Test
    public void optionalCertificateAndPathAndChangedMailboxSurviveTranslation() {
        String wire = FIRST_RETAIL_SCOPE.replace("\"W\":\"host\"", "\"W\":\"different.invalid\"")
                .replace("\"c0\":true", "\"b0\":\"example-alias\",\"c0\":false,\"d0\":\"mail\"");
        PendingEmptyTrash command = readEmpty(wire);
        assertEquals("different.invalid", command.mailboxScope.host);
        assertEquals("example-alias", command.mailboxScope.certificateAlias);
        assertEquals("mail", command.mailboxScope.pathPrefix);
        assertFalse(command.mailboxScope.autoDetectNamespace);
        assertFalse(command.mailboxScope.matches(FakeLegacyAccount.INSTANCE.getACCOUNT()));
    }

    @Test
    public void unknownMixedDuplicatePartialAndFutureScopesRemainUnmatchedAndVerbatimOnRewrite() {
        String[] rejected = {
                "{}", "[1]", "42",
                RECENT_RETAIL_SCOPE.replace("\"g\"", "\"W\""),
                RECENT_RETAIL_SCOPE.replace("\"h\":993", "\"h\":\"993\""),
                RECENT_RETAIL_SCOPE.replace("\"m\":true", "\"m\":true,\"m\":true"),
                RECENT_RETAIL_SCOPE.replace(",\"o\":\"/\"", ""),
                FIRST_RETAIL_SCOPE.replace("\"e0\":\"/\"", "\"e0\":null"),
                NAMED_SCOPE.replace(",\"version\":1", ""),
                NAMED_SCOPE.replace("\"version\":1", "\"version\":2"),
                NAMED_SCOPE.replace("\"version\":1", "\"version\":1,\"future\":[1, 2]"),
        };
        for (String wire : rejected) {
            PendingEmptyTrash command = readEmpty(wire);
            assertFalse(command.mailboxScope.matches(FakeLegacyAccount.INSTANCE.getACCOUNT()));
            assertTrue(pendingCommandSerializer.serialize(command).contains("\"mailboxScope\":" + wire));
        }
    }

    @Test
    public void previouslyHeldFolderActionStaysHeldAfterDecoding() {
        String data = "{\"srcFolderId\":42,\"destFolderId\":23,\"newUidMap\":{\"17\":\"tmp\"},"
                + "\"sourceServerId\":\"INBOX\",\"destinationServerId\":\"Archive\",\"uidValidity\":23,"
                + "\"needsReview\":true,\"reviewId\":\"synthetic-review\",\"mailboxScope\":" + FIRST_RETAIL_SCOPE + "}";
        PendingMoveOrCopy command = (PendingMoveOrCopy) pendingCommandSerializer.unserialize(DATABASE_ID,
                "move_or_copy", data);
        assertTrue(command.needsReview);
        assertEquals("synthetic-review", command.reviewId);
        assertEquals(Long.valueOf(23), command.uidValidity);
        assertTrue(command.mailboxScope.matches(FakeLegacyAccount.INSTANCE.getACCOUNT()));
    }

    @Test(expected = IllegalArgumentException.class)
    public void testDeserialize__withUnknownCommandName__shouldFail() {
        PendingCommand pendingCommand = PendingEmptyTrash.create(SOURCE_FOLDER_ID, "remote-trash", scope);

        String serializedCommand = pendingCommandSerializer.serialize(pendingCommand);
        pendingCommandSerializer.unserialize(DATABASE_ID,  "BAD_COMMAND_NAME", serializedCommand);
    }

}
