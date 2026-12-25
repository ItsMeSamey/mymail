
package app.smallthings.email.legacy.mailstore;


import java.io.ByteArrayInputStream;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import app.smallthings.email.feature.search.sql.FolderSql;
import java.util.List;
import java.util.Map;

import app.smallthings.email.feature.search.sql.StoreSql;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import androidx.core.database.CursorKt;
import app.smallthings.email.compat.legacy.di.DI;
import app.smallthings.email.compat.legacy.mailstore.MessageListRepository;
import app.smallthings.email.legacy.controller.MessagingControllerCommands;
import app.smallthings.email.legacy.controller.MessagingControllerCommands.PendingCommand;
import app.smallthings.email.legacy.controller.PendingCommandSerializer;
import app.smallthings.email.legacy.helper.Utility;
import app.smallthings.email.legacy.mail.Body;
import app.smallthings.email.core.common.mail.Flag;
import app.smallthings.email.feature.mail.folder.FolderType;
import app.smallthings.email.core.common.exception.MessagingException;
import app.smallthings.email.legacy.mail.internet.MessageExtractor;
import app.smallthings.email.legacy.mail.Part;
import app.smallthings.email.legacy.mail.internet.MimeMessage;
import app.smallthings.email.legacy.mailstore.LocalFolder.DataLocation;
import app.smallthings.email.legacy.mailstore.LockableDatabase.SchemaDefinition;
import app.smallthings.email.legacy.message.extractors.AttachmentInfoExtractor;
import kotlin.time.Clock;
import app.smallthings.email.core.preference.GeneralSettingsManager;
import app.smallthings.email.feature.account.AccountId;
import app.smallthings.email.feature.mail.message.list.LocalMessageUidPrefixProvider;
import app.smallthings.email.feature.search.sql.LocalQuery;
import app.smallthings.email.legacy.logging.Log;

/**
 * <pre>
 * Implements a SQLite database backed local store for Messages.
 * </pre>
 */
public class LocalStore {
    private static final String TAG = "LocalStore";

    static final String[] EMPTY_STRING_ARRAY = new String[0];
    static final byte[] EMPTY_BYTE_ARRAY = new byte[0];

    // queryV2: local_query::ENVELOPE followed by any query-specific suffix.
    static final int MSG_INDEX_SUBJECT = 0;
    static final int MSG_INDEX_SENDER_LIST = 1;
    static final int MSG_INDEX_DATE = 2;
    static final int MSG_INDEX_UID = 3;
    static final int MSG_INDEX_FLAGS = 4;
    static final int MSG_INDEX_ID = 5;
    static final int MSG_INDEX_TO = 6;
    static final int MSG_INDEX_CC = 7;
    static final int MSG_INDEX_BCC = 8;
    static final int MSG_INDEX_REPLY_TO = 9;
    static final int MSG_INDEX_ATTACHMENT_COUNT = 10;
    static final int MSG_INDEX_INTERNAL_DATE = 11;
    static final int MSG_INDEX_MESSAGE_ID_HEADER = 12;
    static final int MSG_INDEX_FOLDER_ID = 13;
    static final int MSG_INDEX_PREVIEW = 14;
    static final int MSG_INDEX_THREAD_ID = 15;
    static final int MSG_INDEX_THREAD_ROOT_ID = 16;
    static final int MSG_INDEX_FLAG_COLUMNS = 17;
    static final int MSG_INDEX_MESSAGE_PART_ID = 22;
    static final int MSG_INDEX_MIME_TYPE = 23;
    static final int MSG_INDEX_HEADER_DATA = 24;
    static final int MSG_INDEX_UID_VALIDITY = 25;
    static final int MSG_INDEX_NOTIFICATION_ID = 26;
    static final int MSG_INDEX_NOTIFICATION_TIMESTAMP = 27;

    // The shared folder projection starts with the same 13 fields as the drawer.
    static final int FOLDER_ID_INDEX = 0;
    static final int FOLDER_NAME_INDEX = 1;
    static final int TYPE_INDEX = 2;
    static final int FOLDER_SERVER_ID_INDEX = 3;
    static final int LOCAL_ONLY_INDEX = 4;
    static final int FOLDER_TOP_GROUP_INDEX = 5;
    static final int FOLDER_SYNC_ENABLED_INDEX = 6;
    static final int FOLDER_VISIBLE_INDEX = 7;
    static final int FOLDER_NOTIFICATIONS_ENABLED_INDEX = 8;
    static final int FOLDER_VISIBLE_LIMIT_INDEX = 10;
    static final int MORE_MESSAGES_INDEX = 11;
    static final int FOLDER_LAST_CHECKED_INDEX = 12;
    static final int FOLDER_STATUS_INDEX = 13;

    private static final class AttachmentPlans {
        static final String INFO = LocalFolder.uidPlan("ATTACHMENT");
        static final String PAYLOAD = LocalFolder.uidPlan("PAYLOAD");
        static final String PIN = LocalFolder.uidPlan("PIN_FILE");
    }

    /**
     * Maximum number of UIDs to check for existence at once.
     *
     * @see LocalFolder#extractNewMessages(List)
     */
    static final int UID_CHECK_BATCH_SIZE = 500;

    private final PendingCommandSerializer pendingCommandSerializer;
    private final AttachmentInfoExtractor attachmentInfoExtractor;
    private final StorageFilesProvider storageFilesProvider;

    private final AccountId accountId;
    private final LockableDatabase database;
    private final OutboxStateRepository outboxStateRepository;
    private GeneralSettingsManager generalSettingsManager;
    private LocalMessageUidPrefixProvider localMessageUidPrefixProvider;

    static LocalStore createInstance(AccountId accountId, Context context, GeneralSettingsManager generalSettingsManager,
        LocalMessageUidPrefixProvider localMessageUidPrefixProvider) throws MessagingException {
        return new LocalStore(accountId, context, generalSettingsManager, localMessageUidPrefixProvider);
    }

    /**
     * local://localhost/path/to/database/uuid.db
     * This constructor is only used by {@link LocalStoreProvider#getInstance(AccountId)}
     */
    private LocalStore(
        final AccountId accountId,
        final Context context,
        final GeneralSettingsManager generalSettingsManager,
        LocalMessageUidPrefixProvider localMessageUidPrefixProvider
    ) throws MessagingException {
        pendingCommandSerializer = PendingCommandSerializer.getInstance();
        attachmentInfoExtractor = DI.get(AttachmentInfoExtractor.class);
        StorageFilesProviderFactory storageFilesProviderFactory = DI.get(StorageFilesProviderFactory.class);
        storageFilesProvider = storageFilesProviderFactory.createStorageFilesProvider(accountId);
        this.localMessageUidPrefixProvider = localMessageUidPrefixProvider;
        this.accountId = accountId;
        this.generalSettingsManager = generalSettingsManager;
        SchemaDefinitionFactory schemaDefinitionFactory = DI.get(SchemaDefinitionFactory.class);
        SchemaDefinition schemaDefinition = schemaDefinitionFactory.createSchemaDefinition();

        database = new LockableDatabase(context, storageFilesProvider, schemaDefinition, generalSettingsManager);
        database.open();

        Clock clock = DI.get(Clock.class);
        outboxStateRepository = new OutboxStateRepository(database, clock);
    }

    public AccountId getAccountId() {
        return accountId;
    }

    public OutboxStateRepository getOutboxStateRepository() {
        return outboxStateRepository;
    }

    public LocalFolder getFolder(String serverId) {
        return new LocalFolder(this, serverId, generalSettingsManager, localMessageUidPrefixProvider);
    }

    public LocalFolder getFolder(long folderId) {
        return new LocalFolder(this, folderId, generalSettingsManager, localMessageUidPrefixProvider);
    }

    public LocalFolder getFolder(String serverId, String name, FolderType type) {
        return new LocalFolder(this, serverId, name, type, generalSettingsManager, localMessageUidPrefixProvider);
    }

    public List<LocalFolder> getPersonalNamespaces(boolean forceListAll) throws MessagingException {
        return database.execute(false, db -> {
            try (Cursor rows = db.rawQuery(FolderSql.NAMESPACES.getSql(), null)) {
                List<LocalFolder> folders = new ArrayList<>(rows.getCount());
                while (rows.moveToNext()) {
                    if (rows.isNull(FOLDER_ID_INDEX)) continue;
                    LocalFolder folder = getFolder(rows.getLong(FOLDER_ID_INDEX));
                    folder.open(rows);
                    folders.add(folder);
                }
                return folders;
            }
        });
    }

    public void delete() {
        database.delete();
    }

    public void resetVisibleLimits(int visibleLimit) throws MessagingException {
        database.execute(false, db -> {
            db.execSQL(FolderSql.RESET_LIMITS.getSql(), new Object[] { visibleLimit });
            return null;
        });
    }

    public List<PendingCommand> getPendingCommands() throws MessagingException {
        return database.execute(false, db -> {
            Cursor rows = db.rawQuery(StoreSql.ALL.getSql(), null);
            try {
                List<PendingCommand> commands = new ArrayList<>();
                while (rows.moveToNext()) {
                    commands.add(pendingCommandSerializer.unserialize(rows.getLong(0), rows.getString(1), rows.getString(2)));
                }
                return commands;
            } finally {
                Utility.closeQuietly(rows);
            }
        });
    }

    public void addPendingCommand(PendingCommand command) throws MessagingException {
        journal(0, command, command.getCommandName(), pendingCommandSerializer.serialize(command));
    }

    public void replacePendingCommand(PendingCommand existing, PendingCommand replacement) throws MessagingException {
        journal(1, existing, null, pendingCommandSerializer.serialize(replacement));
    }

    public void removePendingCommand(PendingCommand command) throws MessagingException {
        journal(2, command, null, null);
    }

    public void removePendingCommands() throws MessagingException {
        journal(3, null, null, null);
    }

    private void journal(int operation, PendingCommand command, String name, String data) throws MessagingException {
        boolean emptyReview = command instanceof MessagingControllerCommands.PendingEmptySpam ||
                command instanceof MessagingControllerCommands.PendingEmptyTrash;
        int plan = PendingCommandSerializer.journalPlan(operation, emptyReview);
        database.execute((plan & 1) != 0, db -> {
            long inserted = 0;
            for (int steps = plan >>> 1; steps != 0; steps >>>= 3) {
                switch (steps & 7) {
                    case 1 -> inserted = StoreSql.ENQUEUE.insert(db, name, data);
                    case 2 -> {
                        if (StoreSql.REPLACE.change(db, data, command.databaseId, command.getCommandName()) != 1) {
                            throw new MessagingException("Pending command changed");
                        }
                    }
                    case 3 -> StoreSql.REMOVE.change(db, command.databaseId);
                    case 4 -> StoreSql.CLEAR.change(db);
                    case 5 -> StoreSql.FORGET_EMPTY_REVIEW.change(db, inserted);
                    case 6 -> StoreSql.FORGET_EMPTY_REVIEW.change(db, command.databaseId);
                    case 7 -> StoreSql.CLEAR_EMPTY_REVIEWS.change(db);
                    default -> throw new IllegalStateException("Invalid pending journal step");
                }
            }
            return null;
        });
    }

    static String envelopeSql(int kind, int count) {
        return LocalQuery.INSTANCE.statement(kind, Integer.toString(count), "", null);
    }

    LocalMessage readEnvelope(Cursor row, LocalFolder folder) throws MessagingException {
        if (row.isNull(MSG_INDEX_ID)) return null;
        LocalMessage message = new LocalMessage(this, null, folder, generalSettingsManager, localMessageUidPrefixProvider);
        message.populateFromGetMessageCursor(row);
        return message;
    }

    @FunctionalInterface
    interface PageReader {
        void read(Cursor rows, int at) throws MessagingException;
    }

    // A failed cursor invalidates the whole operation, never authorize a partial transfer.
    void windows(int kind, int count, String folderId, java.util.function.IntFunction<String> key, PageReader reader)
            throws MessagingException {
        if (count == 0) return;
        int limit = kind == LocalQuery.MISSING_UIDS ? UID_CHECK_BATCH_SIZE : 64;
        database.executeReadSnapshot(count > limit, db -> {
            String[] args = null;
            String sql = null;
            for (int at = 0; at < count;) {
                int n = Math.min(limit, count - at);
                int size = folderId == null ? n : n + 1;
                if (args == null || args.length != size) {
                    args = new String[size];
                    if (folderId != null) args[n] = folderId;
                    sql = envelopeSql(kind, n);
                }
                for (int i = 0; i < n; i++) args[i] = key.apply(at + i);
                try (Cursor rows = db.rawQuery(sql, args)) {
                    reader.read(rows, at);
                }
                at += n;
            }
            return null;
        });
    }

    public List<LocalMessage> getMessagesInThreads(long[] roots, int count) throws MessagingException {
        if (count < 0 || count > roots.length) throw new IllegalArgumentException("Invalid root count");
        if (count == 0) return Collections.emptyList();
        List<LocalMessage> result = new ArrayList<>(count);
        Map<Long, LocalFolder> folders = new HashMap<>();
        windows(LocalQuery.THREAD_ROWS, count, null, i -> Long.toString(roots[i]), (rows, at) -> {
            while (rows.moveToNext()) {
                long id = rows.getLong(MSG_INDEX_FOLDER_ID);
                LocalFolder folder = folders.get(id);
                if (folder == null) {
                    folder = getFolder(id);
                    folder.open();
                    folders.put(id, folder);
                }
                result.add(readEnvelope(rows, folder));
            }
        });
        return result;
    }

    public AttachmentInfo getAttachmentInfo(String attachmentId) throws MessagingException {
        return database.execute(false, db -> {
            String[] args = {accountId.toString(), attachmentId};
            try (Cursor row = db.rawQuery(AttachmentPlans.INFO, args)) {
                if (!row.moveToFirst()) return null;
                AttachmentInfo info = new AttachmentInfo();
                info.name = row.getString(0);
                info.size = row.getLong(1);
                info.type = row.getString(2);
                return info;
            }
        });
    }

    public void writeAttachmentDataToOutputStream(String partId, OutputStream output) throws IOException {
        if (database.isInTransactionOnCurrentThread()) throw new IOException("Attachment delivery inside a transaction");
        try {
            // Materialize only the requested stream. Never hold the DB lock over
            // an external pipe, even when the viewer stalls or closes early.
            AttachmentSource source = database.executeReadSnapshot(true, db -> {
                String[] args = {accountId.toString(), partId};
                try (Cursor row = db.rawQuery(AttachmentPlans.PAYLOAD, args)) {
                    if (!row.moveToFirst()) throw new MessagingException("Attachment part is unavailable");
                    return storedPart(db, row);
                }
            });
            source.writeTo(output);
        } catch (MessagingException e) {
            throw new IOException("Unable to write stored attachment", e);
        }
    }

    @FunctionalInterface
    private interface AttachmentSource {
        void writeTo(OutputStream output) throws IOException, MessagingException;
    }

    private AttachmentSource storedPart(SQLiteDatabase db, Cursor row) throws MessagingException {
        long id = row.getLong(0);
        int location = row.getInt(2);
        String encoding = row.getString(3);
        if (location == DataLocation.IN_DATABASE) {
            byte[] bytes = row.getBlob(4);
            if (bytes == null) throw new MessagingException("Missing attachment data");
            return output -> MimeMessage.copyStoredBody(new ByteArrayInputStream(bytes), encoding, output);
        }

        FileLease lease = new FileLease(db, row);
        if (location == DataLocation.ON_DISK) {
            return output -> {
                try (InputStream input = lease.open(id)) {
                    MimeMessage.copyStoredBody(input, encoding, output);
                }
            };
        }
        if (location != DataLocation.CHILD_PART_CONTAINS_DATA) throw new MessagingException("Missing attachment data");
        LocalFolder folder = getFolder(row.getLong(6));
        LocalMessage message = folder.getMessage(row.getLong(5));
        if (message == null || message.getMessagePartId() != row.getLong(1) ||
                message.getUid() == null || !message.getUid().equals(row.getString(7)) ||
                !folder.loadMessageParts(db, message, lease)) {
            throw new MessagingException("Attachment owner changed");
        }
        Part part = findPartById(message, id);
        Body body = part == null ? null : part.getBody();
        if (body == null) throw new MessagingException("Missing nested attachment");
        return body::writeTo;
    }

    /** A single stream shares the same owner and revision across all nested leaves. */
    final class FileLease {
        private final SQLiteDatabase incarnation;
        private final String[] owner;

        private FileLease(SQLiteDatabase db, Cursor row) throws MessagingException {
            if (row.isNull(7) || row.isNull(8)) throw new MessagingException("Missing attachment identity");
            incarnation = db;
            owner = new String[] {accountId.toString(), row.getString(5), row.getString(6), row.getString(7),
                    row.getString(1), row.getString(8), null};
        }

        InputStream open(long part) throws MessagingException {
            String[] args = owner.clone();
            args[6] = Long.toString(part);
            InputStream[] opened = new InputStream[1];
            boolean handedOff = false;
            try {
                // Take the existing writer slot only through descriptor open:
                // installation can rename the file before its SQL commit.
                database.execute(true, db -> {
                    if (incarnation != db) throw new MessagingException("Attachment store changed");
                    try (Cursor row = db.rawQuery(AttachmentPlans.PIN, args)) {
                        if (!row.moveToFirst()) throw new MessagingException("Attachment changed before opening");
                    }
                    java.nio.file.Path path = getAttachmentFile(args[6]).toPath();
                    if (!Files.isDirectory(path.getParent(), LinkOption.NOFOLLOW_LINKS) ||
                            !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
                        throw new MessagingException("Missing attachment file");
                    }
                    try {
                        opened[0] = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS);
                    } catch (IOException unavailable) {
                        throw new MessagingException(unavailable);
                    }
                    return null;
                });
                handedOff = true;
                return opened[0];
            } finally {
                if (!handedOff && opened[0] != null) {
                    try { opened[0].close(); } catch (IOException ignored) { }
                }
            }
        }
    }

    static Part findPartById(Part searchRoot, long partId) throws MessagingException {
        if (searchRoot instanceof LocalMessage root && root.getMessagePartId() == partId) return root;
        return MessageExtractor.findStoredPart(searchRoot,
                part -> part instanceof LocalPart local && local.getPartId() == partId);
    }

    File getAttachmentFile(String attachmentId) {
        File attachmentDirectory = storageFilesProvider.getAttachmentDirectory();
        return new File(attachmentDirectory, attachmentId);
    }

    public static class AttachmentInfo {
        public String name;
        public long size;
        public String type;
    }

    // TODO: database should not be exposed!
    public LockableDatabase getDatabase() {
        return database;
    }

    AttachmentInfoExtractor getAttachmentInfoExtractor() {
        return attachmentInfoExtractor;
    }

    public void notifyChange() {
        LocalMessageTransactionCallbacks.runOrDefer(accountId, () -> {
            MessageListRepository messageListRepository = DI.get(MessageListRepository.class);
            messageListRepository.notifyMessageListChanged(accountId);
        });
    }

    public boolean isMessageUnread(long messageId) throws MessagingException {
        return database.execute(false, db -> {
            try (Cursor cursor = db.rawQuery(StoreSql.UNREAD.getSql(),
                    new String[] { Long.toString(messageId) })) {
                return cursor.moveToFirst();
            }
        });
    }

    /** Local write and the corresponding server evidence are one snapshot. */
    public static final class FlagTargets {
        public final List<String> uids = new ArrayList<>();
        public long generation;

        private void add(String uid, long validity) {
            if (uids.isEmpty()) generation = validity;
            else if (generation != validity) generation = 0;
            uids.add(uid);
        }
    }

    public Map<Long, FlagTargets> setFlag(List<Long> ids, Flag flag, boolean state) throws MessagingException {
        return applyFlags(ids, flag, state, false);
    }

    public Map<Long, FlagTargets> setFlagForThreads(List<Long> roots, Flag flag, boolean state) throws MessagingException {
        return applyFlags(roots, flag, state, true);
    }

    private Map<Long, FlagTargets> applyFlags(List<Long> ids, Flag flag, boolean state, boolean threads)
            throws MessagingException {
        if (ids.isEmpty()) return Collections.emptyMap();
        Map<Long, FlagTargets> targets = new HashMap<>();
        database.execute(true, db -> {
            String[] args = null;
            String[] sql = null;
            for (int start = 0; start < ids.size();) {
                int n = Math.min(UID_CHECK_BATCH_SIZE, ids.size() - start);
                if (args == null || args.length != n) {
                    args = new String[n];
                    sql = PendingCommandSerializer.flagBatchV1(flag.name(), threads, state, n);
                }
                for (int i = 0; i < n; i++) args[i] = Long.toString(ids.get(start + i));
                db.execSQL(sql[0], args);
                try (Cursor rows = db.rawQuery(sql[1], args)) {
                    while (rows.moveToNext()) {
                        targets.computeIfAbsent(rows.getLong(1), ignored -> new FlagTargets())
                                .add(rows.getString(0), rows.getLong(2));
                    }
                }
                start += n;
            }
            return null;
        });
        notifyChange();
        return targets;
    }

    public List<NotificationMessage> getNotificationMessages() throws MessagingException {
        return database.execute(false, db -> {
            String[] scope = {accountId.toString()};
            try (Cursor cursor = db.rawQuery(envelopeSql(LocalQuery.NOTIFICATIONS, 0), scope)) {
                List<NotificationMessage> messages = new ArrayList<>(cursor.getCount());
                while (cursor.moveToNext()) {
                    LocalMessage message = readEnvelope(cursor, getFolder(cursor.getLong(MSG_INDEX_FOLDER_ID)));

                    Integer notificationId = CursorKt.getIntOrNull(cursor, MSG_INDEX_NOTIFICATION_ID);
                    long notificationTimeStamp = cursor.getLong(MSG_INDEX_NOTIFICATION_TIMESTAMP);

                    messages.add(new NotificationMessage(message, notificationId, notificationTimeStamp));
                }

                return messages;
            }
        });
    }
}
