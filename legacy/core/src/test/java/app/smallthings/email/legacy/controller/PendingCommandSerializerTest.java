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

    @Test(expected = IllegalArgumentException.class)
    public void testDeserialize__withUnknownCommandName__shouldFail() {
        PendingCommand pendingCommand = PendingEmptyTrash.create(SOURCE_FOLDER_ID, "remote-trash", scope);

        String serializedCommand = pendingCommandSerializer.serialize(pendingCommand);
        pendingCommandSerializer.unserialize(DATABASE_ID,  "BAD_COMMAND_NAME", serializedCommand);
    }

}
