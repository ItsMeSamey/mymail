package app.smallthings.email.legacy.mailstore;


import android.content.ContentValues;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import app.smallthings.email.compat.legacy.di.DI;
import app.smallthings.email.compat.legacy.mailstore.MoreMessages;
import app.smallthings.email.compat.legacy.message.controller.MessageReference;
import app.smallthings.email.legacy.helper.Utility;
import app.smallthings.email.legacy.mail.Address;
import app.smallthings.email.legacy.mail.Body;
import app.smallthings.email.legacy.mail.BodyPart;
import app.smallthings.email.legacy.mail.BoundaryGenerator;
import app.smallthings.email.legacy.mail.FetchProfile;
import app.smallthings.email.core.android.account.FixedAccountSettings;
import app.smallthings.email.core.android.account.LegacyAccount;
import app.smallthings.email.core.android.account.LegacyAccountManager;
import app.smallthings.email.core.common.mail.Flag;
import app.smallthings.email.feature.mail.folder.FolderType;
import app.smallthings.email.legacy.mail.Message;
import app.smallthings.email.legacy.mail.MessageRetrievalListener;
import app.smallthings.email.core.common.exception.MessagingException;
import app.smallthings.email.legacy.mail.Multipart;
import app.smallthings.email.legacy.mail.Part;
import app.smallthings.email.legacy.mail.filter.CountingOutputStream;
import app.smallthings.email.legacy.mail.internet.BinaryTempFileBody;
import app.smallthings.email.legacy.mail.internet.MimeBodyPart;
import app.smallthings.email.legacy.mail.internet.MimeHeader;
import app.smallthings.email.legacy.mail.internet.MimeMessage;
import app.smallthings.email.legacy.mail.internet.MimeMultipart;
import app.smallthings.email.legacy.mail.internet.MimeUtility;
import app.smallthings.email.legacy.mail.internet.SizeAware;
import app.smallthings.email.legacy.mail.message.MessageHeaderParser;
import app.smallthings.email.legacy.mailstore.LockableDatabase.DbCallback;
import app.smallthings.email.legacy.message.extractors.AttachmentInfoExtractor;

import app.smallthings.email.core.preference.GeneralSettingsManager;
import app.smallthings.email.feature.account.AccountId;
import app.smallthings.email.feature.mail.message.list.LocalMessageUidPrefixProvider;
import org.apache.commons.io.IOUtils;
import org.apache.james.mime4j.util.MimeUtil;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.util.Objects;
import java.util.Collections;
import java.util.function.LongConsumer;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import app.smallthings.email.legacy.logging.Log;
import app.smallthings.email.legacy.storage.ReaderPartIndex;


public class LocalFolder {
    private static final String TAG = "LocalFolder";

    private static final int MAX_BODY_SIZE_FOR_DATABASE = 16 * 1024;
    private static final long INVALID_MESSAGE_PART_ID = -1;


    private final LocalStore localStore;
    private final AttachmentInfoExtractor attachmentInfoExtractor;
    private final GeneralSettingsManager generalSettingsManager;
    private final LocalMessageUidPrefixProvider localMessageUidPrefixProvider;

    private final LegacyAccountManager accountManager;

    private String status = null;
    private long lastChecked = 0;
    private FolderType type = FolderType.REGULAR;
    private String serverId = null;
    private String name;
    private long databaseId = -1L;
    private int visibleLimit = -1;

    private boolean visible = true;
    private boolean syncEnabled = false;
    private boolean notificationsEnabled = false;

    private boolean isInTopGroup = false;

    private MoreMessages moreMessages = MoreMessages.UNKNOWN;
    private boolean localOnly = false;


    public LocalFolder(LocalStore localStore, String serverId, GeneralSettingsManager generalSettingsManager,
        LocalMessageUidPrefixProvider localMessageUidPrefixProvider) {
        this(localStore, serverId, null, generalSettingsManager, localMessageUidPrefixProvider);
    }

    public LocalFolder(LocalStore localStore, String serverId, String name, GeneralSettingsManager generalSettingsManager,
        LocalMessageUidPrefixProvider localMessageUidPrefixProvider) {
        this(localStore, serverId, name, FolderType.REGULAR, generalSettingsManager, localMessageUidPrefixProvider);
    }

    public LocalFolder(LocalStore localStore, String serverId, String name, FolderType type,
        GeneralSettingsManager generalSettingsManager, LocalMessageUidPrefixProvider localMessageUidPrefixProvider) {
        this.localStore = localStore;
        this.serverId = serverId;
        this.name = name;
        this.type = type;
        this.generalSettingsManager = generalSettingsManager;
        this.accountManager = DI.get(LegacyAccountManager.class);
        attachmentInfoExtractor = localStore.getAttachmentInfoExtractor();
        this.localMessageUidPrefixProvider = localMessageUidPrefixProvider;
    }

    public LocalFolder(LocalStore localStore, long databaseId, GeneralSettingsManager generalSettingsManager,
        LocalMessageUidPrefixProvider localMessageUidPrefixProvider) {
        super();
        this.localStore = localStore;
        this.databaseId = databaseId;
        attachmentInfoExtractor = localStore.getAttachmentInfoExtractor();
        this.generalSettingsManager = generalSettingsManager;
        this.accountManager = DI.get(LegacyAccountManager.class);
        this.localMessageUidPrefixProvider = localMessageUidPrefixProvider;
    }

    public FolderType getType() {
        return type;
    }

    public long getLastChecked() {
        return lastChecked;
    }

    public long getDatabaseId() {
        return databaseId;
    }

    public AccountId getAccountId() {
        return localStore.getAccountId();
    }

    public boolean getSignatureUse() {
        return getAccount().getSignatureUse();
    }

    public void open() throws MessagingException {
        if (isOpen()) {
            return;
        }

        this.localStore.getDatabase().execute(false, new DbCallback<Void>() {
            @Override
            public Void doDbWork(final SQLiteDatabase db) throws MessagingException {
                Cursor cursor = null;
                try {
                    String baseQuery = "SELECT " + LocalStore.GET_FOLDER_COLS + " FROM folders ";

                    if (serverId != null) {
                        cursor = db.rawQuery(baseQuery + "where folders.server_id = ?", new String[] { serverId });
                    } else {
                        cursor = db.rawQuery(baseQuery + "where folders.id = ?", new String[] { Long.toString(
                                databaseId) });
                    }

                    if (cursor.moveToFirst() && !cursor.isNull(LocalStore.FOLDER_ID_INDEX)) {
                        open(cursor);
                    } else {
                        throw new MessagingException("LocalFolder.open(): Folder not found: " +
                                serverId + " (" + databaseId + ")", true);
                    }
                } finally {
                    Utility.closeQuietly(cursor);
                }
                return null;
            }
        });
    }

    void open(Cursor cursor) throws MessagingException {
        databaseId = cursor.getLong(LocalStore.FOLDER_ID_INDEX);
        serverId = cursor.getString(LocalStore.FOLDER_SERVER_ID_INDEX);
        visibleLimit = cursor.getInt(LocalStore.FOLDER_VISIBLE_LIMIT_INDEX);
        status = cursor.getString(LocalStore.FOLDER_STATUS_INDEX);
        // Only want to set the local variable stored in the super class.  This class
        // does a DB update on setLastChecked
        lastChecked = cursor.getLong(LocalStore.FOLDER_LAST_CHECKED_INDEX);
        isInTopGroup = cursor.getInt(LocalStore.FOLDER_TOP_GROUP_INDEX) == 1;
        visible = cursor.getInt(LocalStore.FOLDER_VISIBLE_INDEX) == 1;
        notificationsEnabled = cursor.getInt(LocalStore.FOLDER_NOTIFICATIONS_ENABLED_INDEX) == 1;
        syncEnabled = cursor.getInt(LocalStore.FOLDER_SYNC_ENABLED_INDEX) == 1;
        String moreMessagesValue = cursor.getString(LocalStore.MORE_MESSAGES_INDEX);
        moreMessages = MoreMessages.fromDatabaseName(moreMessagesValue);
        name = cursor.getString(LocalStore.FOLDER_NAME_INDEX);
        localOnly = cursor.getInt(LocalStore.LOCAL_ONLY_INDEX) == 1;
        String typeString = cursor.getString(LocalStore.TYPE_INDEX);
        type = FolderTypeConverter.fromDatabaseFolderType(typeString);
    }

    public boolean isOpen() {
        return (databaseId != -1L && name != null);
    }

    public String getServerId() {
        return serverId;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) throws MessagingException {
        open();

        if (name.equals(this.name)) {
            return;
        }

        this.name = name;
        updateFolderColumn("name", name);
    }

    public void setType(FolderType type) {
        this.type = type;
        try {
            updateFolderColumn("type", FolderTypeConverter.toDatabaseFolderType(type));
        } catch (MessagingException e) {
            throw new RuntimeException(e);
        }
    }

    public boolean exists() throws MessagingException {
        return this.localStore.getDatabase().execute(false, new DbCallback<Boolean>() {
            @Override
            public Boolean doDbWork(final SQLiteDatabase db) {
                Cursor cursor = null;
                try {
                    cursor = db.rawQuery("SELECT id FROM folders where id = ?",
                            new String[] { Long.toString(getDatabaseId()) });
                    if (cursor.moveToFirst()) {
                        int folderId = cursor.getInt(0);
                        return (folderId > 0);
                    }

                    return false;
                } finally {
                    Utility.closeQuietly(cursor);
                }
            }
        });
    }

    public int getUnreadMessageCount() throws MessagingException {
        if (databaseId == -1L) {
            open();
        }

        return this.localStore.getDatabase().execute(false, new DbCallback<Integer>() {
            @Override
            public Integer doDbWork(final SQLiteDatabase db) {
                int unreadMessageCount = 0;
                Cursor cursor = db.query("messages", new String[] { "COUNT(id)" },
                        "folder_id = ? AND empty = 0 AND deleted = 0 AND read=0",
                        new String[] { Long.toString(databaseId) }, null, null, null);

                try {
                    if (cursor.moveToFirst()) {
                        unreadMessageCount = cursor.getInt(0);
                    }
                } finally {
                    cursor.close();
                }

                return unreadMessageCount;
            }
        });
    }

    public void setVisibleLimit(final int visibleLimit) throws MessagingException {
        updateMoreMessagesOnVisibleLimitChange(visibleLimit, this.visibleLimit);

        this.visibleLimit = visibleLimit;
        updateFolderColumn("visible_limit", this.visibleLimit);
    }

    private void updateMoreMessagesOnVisibleLimitChange(int newVisibleLimit, int oldVisibleLimit)
            throws MessagingException {

        boolean growVisibleLimit = newVisibleLimit > oldVisibleLimit;
        boolean shrinkVisibleLimit = newVisibleLimit < oldVisibleLimit;
        boolean moreMessagesWereAvailable = getMoreMessages() == MoreMessages.TRUE;

        if (growVisibleLimit || (shrinkVisibleLimit && !moreMessagesWereAvailable)) {
            setMoreMessages(MoreMessages.UNKNOWN);
        }
    }

    private void updateFolderColumn(final String column, final Object value) throws MessagingException {
        this.localStore.getDatabase().execute(false, new DbCallback<Void>() {
            @Override
            public Void doDbWork(final SQLiteDatabase db) throws MessagingException {
                open();
                db.execSQL("UPDATE folders SET " + column + " = ? WHERE id = ?", new Object[] { value, databaseId });
                return null;
            }
        });
    }

    public boolean isVisible() {
        return visible;
    }

    public boolean isSyncEnabled() {
        return syncEnabled;
    }

    public boolean isNotificationsEnabled() {
        return notificationsEnabled;
    }

    public boolean hasMoreMessages() {
        return moreMessages != MoreMessages.FALSE;
    }

    public MoreMessages getMoreMessages() {
        return moreMessages;
    }

    public void setMoreMessages(MoreMessages moreMessages) throws MessagingException {
        this.moreMessages = moreMessages;
        updateFolderColumn("more_messages", moreMessages.getDatabaseName());
    }

    public boolean isLocalOnly() {
        return localOnly;
    }

    public void fetch(final List<LocalMessage> messages, final FetchProfile fp, final MessageRetrievalListener<LocalMessage> listener)
    throws MessagingException {
        this.localStore.getDatabase().execute(false, new DbCallback<Void>() {
            @Override
            public Void doDbWork(final SQLiteDatabase db) throws MessagingException {
                open();
                if (fp.contains(FetchProfile.Item.BODY)) {
                    for (LocalMessage message : messages) {
                        loadMessageParts(db, message);
                    }
                }
                return null;
            }
        });
    }

    /**
     * Proof of the inline MIME revision sampled by the reader. An empty token represents
     * an existing, untouched pre-extension root. Missing or unverified reads have no stamp.
     */
    public static final class ReaderBodyStamp {
        private final SQLiteDatabase incarnation;
        private final AccountId account;
        private final long folderId;
        private final String uid;
        private final long databaseId;
        private final long root;
        private final String senderList;
        private final String revision;

        private ReaderBodyStamp(SQLiteDatabase incarnation, AccountId account, long folderId, String uid,
                long databaseId, long root, String senderList, String revision) {
            this.incarnation = incarnation;
            this.account = account;
            this.folderId = folderId;
            this.uid = uid;
            this.databaseId = databaseId;
            this.root = root;
            this.senderList = senderList;
            this.revision = revision;
        }

        @Override
        public boolean equals(Object object) {
            if (!(object instanceof ReaderBodyStamp)) return false;
            ReaderBodyStamp other = (ReaderBodyStamp) object;
            return incarnation == other.incarnation && account.equals(other.account) && folderId == other.folderId &&
                    uid.equals(other.uid) && databaseId == other.databaseId && root == other.root &&
                    Objects.equals(senderList, other.senderList) && revision.equals(other.revision);
        }

        @Override
        public int hashCode() {
            return Objects.hash(System.identityHashCode(incarnation), account, folderId, uid,
                    databaseId, root, senderList, revision);
        }
    }

    // Keep this condition identical in the initial and fresh verification queries. Only
    // inline rows qualify; file handles opened later cannot be certified by SQLite.
    private static final String READER_INLINE_PROOF =
            "message_parts.id > 0 AND message_parts.root = message_parts.id " +
            "AND messages.deleted = 0 AND messages.empty = 0 " +
            "AND (messages.account_id IS NULL OR messages.account_id = ?) " +
            "AND EXISTS (SELECT 1 FROM folders f WHERE f.id = messages.folder_id AND " +
            "(f.account_id IS NULL OR f.account_id = ?)) " +
            "AND NOT EXISTS (SELECT 1 FROM messages duplicate WHERE duplicate.folder_id = messages.folder_id " +
            "AND duplicate.uid = messages.uid AND duplicate.id != messages.id) " +
            "AND coalesce(messages.attachment_count, 0) = 0 " +
            "AND length(CAST(messages.flags AS BLOB)) <= 1024 " +
            "AND instr(',' || messages.flags || ',', ',X_DOWNLOADED_FULL,') > 0 " +
            "AND (messages.sender_list IS NULL OR length(CAST(messages.sender_list AS BLOB)) <= 4096) " +
            "AND message_parts.parent = -1 AND message_parts.mime_type = messages.mime_type COLLATE NOCASE " +
            "AND ((messages.mime_type COLLATE NOCASE IN ('text/html', 'text/plain') " +
                "AND message_parts.data_location = " + DataLocation.IN_DATABASE + " " +
                "AND length(CAST(message_parts.header AS BLOB)) BETWEEN 1 AND 32768 " +
                "AND length(CAST(message_parts.encoding AS BLOB)) BETWEEN 1 AND 64 " +
                "AND message_parts.decoded_body_size BETWEEN 1 AND 131072 " +
                "AND typeof(message_parts.data) = 'blob' AND length(message_parts.data) BETWEEN 1 AND 131072 " +
                "AND NOT EXISTS (SELECT 1 FROM message_parts child WHERE child.root = message_parts.id " +
                    "AND child.id != message_parts.id)) " +
            "OR (messages.mime_type = 'multipart/alternative' COLLATE NOCASE " +
                "AND instr(',' || messages.flags || ',', ',X_DOWNLOADED_PARTIAL,') = 0 " +
                "AND message_parts.data_location = " + DataLocation.CHILD_PART_CONTAINS_DATA + " " +
                "AND length(CAST(message_parts.boundary AS BLOB)) BETWEEN 1 AND 70 " +
                "AND NOT EXISTS (SELECT 1 FROM message_parts child WHERE child.root = message_parts.id LIMIT 1 OFFSET 3) " +
                "AND EXISTS (SELECT 1 FROM message_parts t JOIN message_parts h ON h.root = t.root " +
                    "WHERE t.root = message_parts.id AND t.parent = message_parts.id AND h.parent = message_parts.id " +
                    "AND t.mime_type = 'text/plain' COLLATE NOCASE AND h.mime_type = 'text/html' COLLATE NOCASE " +
                    "AND message_parts.seq < t.seq AND t.seq < h.seq " +
                    "AND t.data_location = " + DataLocation.IN_DATABASE + " AND h.data_location = " + DataLocation.IN_DATABASE + " " +
                    "AND typeof(t.data) = 'blob' AND typeof(h.data) = 'blob' " +
                    "AND length(t.data) > 0 AND length(h.data) > 0 AND length(t.data) + length(h.data) <= 131072 " +
                    "AND t.decoded_body_size > 0 AND h.decoded_body_size > 0 " +
                    "AND t.decoded_body_size + h.decoded_body_size <= 131072 " +
                    "AND length(CAST(t.encoding AS BLOB)) BETWEEN 1 AND 64 " +
                    "AND length(CAST(h.encoding AS BLOB)) BETWEEN 1 AND 64 " +
                    "AND length(message_parts.header) > 0 AND length(t.header) > 0 AND length(h.header) > 0 " +
                    "AND length(CAST(message_parts.header AS BLOB)) + length(CAST(t.header AS BLOB)) + " +
                        "length(CAST(h.header AS BLOB)) <= 32768)))";

    private static final String READER_REVISION_JOIN =
            "LEFT JOIN reader_body_revisions reader_revision ON reader_revision.root = message_parts.id ";

    @Nullable
    private ReaderBodyStamp readerStamp(SQLiteDatabase db, String uid, long id, long root,
            String senderList, @Nullable String revision) {
        if (db.inTransaction() || revision == null || uid == null || id <= 0 || root <= 0) return null;
        return new ReaderBodyStamp(db, getAccountId(), databaseId, uid, id, root, senderList, revision);
    }

    /** Sample the initial reader identity and MIME revision in the envelope statement. */
    public LocalMessage getReaderMessage(String uid) throws MessagingException {
        return getMessage(uid, null, true);
    }

    /**
     * Fetch the ordinary body and check its sampled inline revision after the MIME cursor
     * has closed. False tells the caller to discard this object and retry under its load owner.
     * A normal cold or file-backed result remains usable without any renderer reuse proof.
     */
    public boolean fetchReaderBody(LocalMessage message) throws MessagingException {
        ReaderBodyStamp expected = message.pendingReaderBodyStamp;
        message.pendingReaderBodyStamp = null;
        message.readerBodyStamp = null;
        FetchProfile profile = new FetchProfile();
        profile.add(FetchProfile.Item.BODY);
        fetch(Collections.singletonList(message), profile, null);
        if (expected == null) return true;
        ReaderBodyStamp actual = readCurrentReaderBodyStamp(message);
        if (!expected.equals(actual)) return false;
        message.readerBodyStamp = actual;
        return true;
    }

    @Nullable
    private ReaderBodyStamp readCurrentReaderBodyStamp(LocalMessage message) throws MessagingException {
        return localStore.getDatabase().execute(false, db -> {
            if (db.inTransaction()) return null;
            String account = getAccountId().toString();
            String query = "SELECT messages.sender_list, hex(reader_revision.revision) FROM messages " +
                    "JOIN message_parts ON message_parts.id = messages.message_part_id " +
                    READER_REVISION_JOIN + "WHERE " + READER_INLINE_PROOF +
                    " AND messages.folder_id = ? AND messages.uid = ? AND messages.id = ? AND message_parts.id = ?";
            String[] args = { account, account, Long.toString(databaseId), message.getUid(),
                    Long.toString(message.getDatabaseId()), Long.toString(message.getMessagePartId()) };
            try (Cursor cursor = db.rawQuery(query, args)) {
                if (!cursor.moveToFirst()) return null;
                return readerStamp(db, message.getUid(), message.getDatabaseId(), message.getMessagePartId(),
                        cursor.getString(0), cursor.getString(1));
            }
        });
    }

    /** A detached MIME part for advisory rendering. It cannot modify the stored message. */
    public static final class CachedReaderHtml extends MimeMessage {
        public final long databaseId;
        public final long messagePartId;

        @Nullable public final ReaderBodyStamp readerBodyStamp;

        private CachedReaderHtml(long databaseId, long messagePartId, String senderList,
                @Nullable ReaderBodyStamp readerBodyStamp) {
            this.readerBodyStamp = readerBodyStamp;
            this.databaseId = databaseId;
            this.messagePartId = messagePartId;
            // Match LocalMessage's envelope sender for the MIME decoder's JIS variant selection.
            Address[] from = Address.unpack(senderList);
            if (from.length > 0) {
                mFrom = new Address[] { from[0] };
            }
        }
    }

    /** Filter and bind a single root in the account store before copying anything into the cursor window. */
    @Nullable
    public CachedReaderHtml getSmallCachedHtmlForReader(String uid) throws MessagingException {
        CachedReaderHtml single = getSmallCachedReaderBody(uid, "text/html");
        if (single != null) return single;
        return getSmallCachedAlternative(uid);
    }

    /** Read either permitted single root before trying the bounded alternative fallback. */
    @Nullable
    public CachedReaderHtml getSmallCachedSwipeBody(String uid) throws MessagingException {
        CachedReaderHtml single = getSmallCachedReaderBody(uid, "text/html", "text/plain");
        return single != null ? single : getSmallCachedAlternative(uid);
    }

    @Nullable
    private CachedReaderHtml getSmallCachedAlternative(String uid) throws MessagingException {
        return getSmallCachedAlternative(uid, false);
    }

    @Nullable
    private CachedReaderHtml getSmallCachedAlternative(String uid, boolean folderPreparation) throws MessagingException {
        if (databaseId <= 0 || uid == null || uid.isEmpty() || uid.length() > 1024) return null;
        String query = "SELECT m.id, r.id, m.sender_list, r.header, r.boundary, " +
                "t.header, t.encoding, t.data, h.header, h.encoding, h.data, hex(rev.revision), t.data_location, h.data_location, t.id, h.id FROM messages m " +
                "JOIN folders f ON f.id = m.folder_id JOIN message_parts r ON r.id = m.message_part_id " +
                "LEFT JOIN reader_body_revisions rev ON rev.root = r.id " +
                "CROSS JOIN message_parts t ON t.root = r.id AND t.parent = r.id AND t.mime_type = 'text/plain' COLLATE NOCASE " +
                "CROSS JOIN message_parts h ON h.root = r.id AND h.parent = r.id AND h.mime_type = 'text/html' COLLATE NOCASE " +
                "WHERE m.folder_id = ? AND m.uid = ? AND (m.account_id IS NULL OR m.account_id = ?) " +
                "AND (f.account_id IS NULL OR f.account_id = ?) AND coalesce(m.attachment_count, 0) = 0 " +
                "AND coalesce(m.deleted, 0) = 0 AND coalesce(m.empty, 0) = 0 " +
                "AND m.mime_type = 'multipart/alternative' COLLATE NOCASE AND r.mime_type = m.mime_type COLLATE NOCASE " +
                "AND length(CAST(m.flags AS BLOB)) <= 1024 AND instr(',' || m.flags || ',', ',X_DOWNLOADED_FULL,') > 0 " +
                "AND instr(',' || m.flags || ',', ',X_DOWNLOADED_PARTIAL,') = 0 " +
                "AND (m.sender_list IS NULL OR length(CAST(m.sender_list AS BLOB)) <= 4096) " +
                "AND r.root = r.id AND r.parent = -1 AND r.data_location = ? AND r.seq < t.seq AND t.seq < h.seq " +
                "AND length(CAST(r.boundary AS BLOB)) BETWEEN 1 AND 70 " +
                (folderPreparation ?
                    "AND ((t.data_location = " + DataLocation.IN_DATABASE + " AND typeof(t.data) = 'blob' AND length(t.data) BETWEEN 1 AND 262144) " +
                    "OR (t.data_location = " + DataLocation.ON_DISK + " AND t.data IS NULL)) " +
                    "AND ((h.data_location = " + DataLocation.IN_DATABASE + " AND typeof(h.data) = 'blob' AND length(h.data) BETWEEN 1 AND 262144) " +
                    "OR (h.data_location = " + DataLocation.ON_DISK + " AND h.data IS NULL)) " +
                    "AND coalesce(length(t.data),0) + coalesce(length(h.data),0) <= 262144 " +
                    "AND h.decoded_body_size >= 8192 AND t.decoded_body_size > 0 AND t.decoded_body_size+h.decoded_body_size <= 196608 " +
                    "AND instr(',' || m.flags || ',', ',DRAFT,') = 0 AND m.encryption_type IS NULL AND coalesce(m.preview_type, '') != 'encrypted' " +
                    "AND instr(m.flags, 'X_SUBJECT_DECRYPTED') = 0 AND instr(m.flags, 'X_DRAFT_OPENPGP_INLINE') = 0 " +
                    "AND f.type NOT IN ('drafts', 'outbox') AND NOT EXISTS (SELECT 1 FROM messages alias WHERE alias.message_part_id = r.id AND alias.id != m.id) " +
                    "AND CASE WHEN " + ReaderPartIndex.CAN_CHECK_PARENTS + " THEN NOT EXISTS (SELECT 1 FROM message_parts child " +
                    "WHERE child.parent > 0 AND child.parent IN (r.id,t.id,h.id) AND child.id NOT IN (t.id,h.id)) ELSE 0 END " :
                    "AND t.data_location = " + DataLocation.IN_DATABASE + " AND h.data_location = " + DataLocation.IN_DATABASE + " " +
                    "AND typeof(t.data) = 'blob' AND typeof(h.data) = 'blob' " +
                    "AND length(t.data) > 0 AND length(h.data) > 0 AND length(t.data) + length(h.data) <= 131072 " +
                    "AND t.decoded_body_size > 0 AND h.decoded_body_size > 0 AND t.decoded_body_size + h.decoded_body_size <= 131072 ") +
                "AND length(CAST(t.encoding AS BLOB)) BETWEEN 1 AND 64 AND length(CAST(h.encoding AS BLOB)) BETWEEN 1 AND 64 " +
                "AND length(r.header) > 0 AND length(t.header) > 0 AND length(h.header) > 0 " +
                "AND length(CAST(r.header AS BLOB)) + length(CAST(t.header AS BLOB)) + length(CAST(h.header AS BLOB)) <= 32768 " +
                "AND NOT EXISTS (SELECT 1 FROM messages other WHERE other.folder_id = m.folder_id " +
                "AND other.uid = m.uid AND other.id != m.id) " +
                "AND NOT EXISTS (SELECT 1 FROM message_parts x WHERE x.root = r.id LIMIT 1 OFFSET 3) " +
                "LIMIT 1";
        String account = getAccountId().toString();
        String[] args = { Long.toString(databaseId), uid, account, account,
                Integer.toString(DataLocation.CHILD_PART_CONTAINS_DATA) };
        return localStore.getDatabase().execute(false, db -> {
            try (Cursor cursor = db.rawQuery(query, args)) {
                if (!cursor.moveToFirst()) return null;
                ReaderBodyStamp stamp = folderPreparation ? null : readerStamp(db, uid, cursor.getLong(0), cursor.getLong(1),
                        cursor.getString(2), cursor.getString(11));
                CachedReaderHtml message = new CachedReaderHtml(cursor.getLong(0), cursor.getLong(1), cursor.getString(2), stamp);
                parseHeaderBytes(message, cursor.getBlob(3));
                if (!isReaderBodyPart(message, "multipart/alternative") ||
                        (folderPreparation && !MessageViewInfoExtractor.allowsPersistentReaderPart(message))) return null;
                MimeMultipart body = new MimeMultipart("multipart/alternative", cursor.getString(4));
                message.setBody(body);
                for (int offset : new int[] { 5, 8 }) {
                    MimeBodyPart leaf = new MimeBodyPart();
                    parseHeaderBytes(leaf, cursor.getBlob(offset));
                    boolean plain = offset == 5;
                    if (!isReaderBodyPart(leaf, plain ? "text/plain" : "text/html") ||
                            (folderPreparation && !MessageViewInfoExtractor.allowsPersistentReaderPart(leaf))) return null;
                    String encoding = cursor.getString(offset + 1);
                    if (cursor.getInt(plain ? 12 : 13) == DataLocation.ON_DISK) {
                        long id = cursor.getLong(plain ? 14 : 15);
                        leaf.setBody(new FileBackedBody(localStore.getAttachmentFile(Long.toString(id)), encoding));
                    } else {
                        leaf.setBody(new BinaryMemoryBody(cursor.getBlob(offset + 2), encoding));
                    }
                    body.addBodyPart(leaf);
                }
                return message;
            }
        });
    }

    private boolean isReaderBodyPart(Part part, String mimeType) {
        String disposition = part.getDisposition();
        return part.isMimeType(mimeType) && (disposition == null || "inline".equalsIgnoreCase(disposition.trim())) &&
                MimeUtility.getHeaderParameter(part.getContentType(), "name") == null;
    }

    @Nullable
    public CachedReaderHtml getSmallCachedReaderBody(String uid, String mimeType) throws MessagingException {
        if (!"text/html".equals(mimeType) && !"text/plain".equals(mimeType)) return null;
        return getSmallCachedReaderBody(uid, mimeType, mimeType);
    }

    @Nullable
    private CachedReaderHtml getSmallCachedReaderBody(String uid, String firstMimeType, String secondMimeType)
            throws MessagingException {
        return getSmallCachedReaderBody(uid, firstMimeType, secondMimeType, false, 1, 128 * 1024, false);
    }

    /** One already-downloaded, small authored root, with no alternative or file-read fallback. */
    @Nullable
    public CachedReaderHtml getIdleInboxHtml(String uid) throws MessagingException {
        return getSmallCachedReaderBody(uid, "text/html", "text/html", true, 1, 16 * 1024, false);
    }

    /** Recheck only the currently considered row IDs when the displayed folder reloads. */
    public Map<Long, String> getFolderProjectionRevisions(List<Long> ids) throws MessagingException {
        if (ids.isEmpty() || ids.size() > 12) return Collections.emptyMap();
        String marks = String.join(",", Collections.nCopies(ids.size(), "?"));
        String[] args = new String[ids.size() + 1];
        args[0] = Long.toString(databaseId);
        for (int i = 0; i < ids.size(); i++) args[i + 1] = Long.toString(ids.get(i));
        String query = "SELECT m.id,m.message_part_id,hex(r.revision)," +
                "instr(','||coalesce(m.flags,'')||',',',X_DOWNLOADED_FULL,') > 0," +
                "instr(','||coalesce(m.flags,'')||',',',X_DOWNLOADED_PARTIAL,') > 0," +
                "instr(','||coalesce(m.flags,'')||',',',DRAFT,') > 0," +
                "m.empty,m.deleted,m.encryption_type IS NOT NULL,coalesce(m.attachment_count,0) " +
                "FROM messages m LEFT JOIN reader_body_revisions r ON r.root=m.message_part_id " +
                "WHERE m.folder_id=? AND m.id IN (" + marks + ")";
        return localStore.getDatabase().execute(false, db -> {
            Map<Long, String> revisions = new HashMap<>();
            try (Cursor cursor = db.rawQuery(query, args)) {
                while (cursor.moveToNext()) {
                    StringBuilder value = new StringBuilder();
                    for (int i = 1; i < cursor.getColumnCount(); i++) value.append(cursor.getString(i)).append('/');
                    revisions.put(cursor.getLong(0), value.toString());
                }
            }
            return revisions;
        });
    }

    /** Larger authored inline roots only. Folder preparation never fetches a message or resource. */
    @Nullable
    public CachedReaderHtml getFolderProjectionRoot(String uid, long expectedId) throws MessagingException {
        final int limit = 256 * 1024;
        CachedReaderHtml part = getSmallCachedReaderBody(uid, "text/html", "text/html", true, 8 * 1024, 192 * 1024, true);
        if (part == null) part = getSmallCachedAlternative(uid, true);
        if (part == null || part.databaseId != expectedId) return null;
        if (part.getBody() instanceof Multipart) {
            int remaining = limit;
            Multipart alternative = (Multipart) part.getBody();
            for (int i = 0; i < alternative.getCount(); i++) {
                int size = leaseFolderProjectionBody(alternative.getBodyPart(i), remaining);
                if (size < 0) return null;
                remaining -= size;
            }
        } else if (leaseFolderProjectionBody(part, limit) < 0) return null;
        return part;
    }

    private int leaseFolderProjectionBody(Part part, int limit) throws MessagingException {
        if (part.getBody() instanceof BinaryMemoryBody) {
            long size = ((BinaryMemoryBody) part.getBody()).getSize();
            return size > 0 && size <= limit ? (int) size : -1;
        }
        if (!(part.getBody() instanceof FileBackedBody)) return -1;

        // The database lookup has released its cursor. Lease only this verified local root and cap
        // the encoded bytes actually read. The selected loader verifies its own exact source digest.
        FileBackedBody stored = (FileBackedBody) part.getBody();
        java.nio.file.Path path = stored.getFile().toPath();
        if (!java.nio.file.Files.isRegularFile(path, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return -1;
        try (java.nio.channels.SeekableByteChannel stream = java.nio.file.Files.newByteChannel(path,
                java.nio.file.StandardOpenOption.READ, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            long size = stream.size();
            if (size <= 0 || size > limit) return -1;
            byte[] data = new byte[(int) size];
            java.io.DataInputStream input = new java.io.DataInputStream(java.nio.channels.Channels.newInputStream(stream));
            input.readFully(data);
            if (input.read() != -1) return -1;
            part.setBody(new BinaryMemoryBody(data, stored.getEncoding()));
            return data.length;
        } catch (IOException unavailable) {
            return -1;
        }
    }

    @Nullable
    private CachedReaderHtml getSmallCachedReaderBody(String uid, String firstMimeType, String secondMimeType,
            boolean requireComplete, int minBytes, int maxBytes, boolean folderPreparation) throws MessagingException {
        if (databaseId <= 0 || uid == null || uid.isEmpty() || uid.length() > 1024) return null;
        String query = "SELECT m.id, m.sender_list, p.header, p.encoding, p.data, p.id, m.mime_type, hex(rev.revision), p.data_location FROM messages m " +
                "JOIN folders f ON f.id = m.folder_id JOIN message_parts p ON p.id = m.message_part_id " +
                "LEFT JOIN reader_body_revisions rev ON rev.root = p.id " +
                "WHERE m.folder_id = ? AND m.uid = ? AND (m.account_id IS NULL OR m.account_id = ?) " +
                "AND (f.account_id IS NULL OR f.account_id = ?) AND coalesce(m.attachment_count, 0) = 0 " +
                "AND coalesce(m.deleted, 0) = 0 AND coalesce(m.empty, 0) = 0 " +
                "AND m.mime_type COLLATE NOCASE IN (?, ?) AND p.mime_type = m.mime_type COLLATE NOCASE " +
                "AND length(CAST(m.flags AS BLOB)) <= 1024 " +
                "AND instr(',' || m.flags || ',', ',X_DOWNLOADED_FULL,') > 0 " +
                "AND (m.sender_list IS NULL OR length(CAST(m.sender_list AS BLOB)) <= 4096) " +
                "AND p.root = p.id AND p.parent = -1 " +
                "AND length(CAST(p.header AS BLOB)) BETWEEN 1 AND 32768 " +
                "AND length(CAST(p.encoding AS BLOB)) BETWEEN 1 AND 64 " +
                "AND p.decoded_body_size BETWEEN " + minBytes + " AND " + maxBytes +
                " AND ((p.data_location = " + DataLocation.IN_DATABASE + " AND typeof(p.data) = 'blob' AND length(p.data) BETWEEN 1 AND " + (folderPreparation ? 256 * 1024 : maxBytes) + ")" +
                (folderPreparation ? " OR (p.data_location = " + DataLocation.ON_DISK + " AND p.data IS NULL)" : "") + ") " +
                (folderPreparation ? "AND m.encryption_type IS NULL AND coalesce(m.preview_type, '') != 'encrypted' " +
                        "AND instr(m.flags, 'X_SUBJECT_DECRYPTED') = 0 AND instr(m.flags, 'X_DRAFT_OPENPGP_INLINE') = 0 " +
                        "AND f.type NOT IN ('drafts', 'outbox') AND NOT EXISTS (SELECT 1 FROM messages alias " +
                        "WHERE alias.message_part_id = p.id AND alias.id != m.id) " : "") +
                (requireComplete ? "AND instr(',' || m.flags || ',', ',X_DOWNLOADED_PARTIAL,') = 0 " +
                        "AND instr(',' || m.flags || ',', ',DRAFT,') = 0 " : "") +
                "AND NOT EXISTS (SELECT 1 FROM messages other WHERE other.folder_id = m.folder_id " +
                "AND other.uid = m.uid AND other.id != m.id) " +
                // A certified single root has no other member. Also reject a row owned by another
                // root that names this part as its parent. Both lookups use child-only or root indexes.
                "AND p.id > 0 AND NOT EXISTS (SELECT 1 FROM message_parts member WHERE member.root = p.id AND member.id != p.id) " +
                "AND CASE WHEN " + ReaderPartIndex.CAN_CHECK_PARENTS +
                    " THEN NOT EXISTS (SELECT 1 FROM message_parts child WHERE child.parent > 0 AND child.parent = p.id) " +
                    "ELSE 0 END LIMIT 1";
        String account = getAccountId().toString();
        String[] args = { Long.toString(databaseId), uid, account, account, firstMimeType, secondMimeType };
        return localStore.getDatabase().execute(false, db -> {
            try (Cursor cursor = db.rawQuery(query, args)) {
                if (!cursor.moveToFirst()) return null;
                boolean file = cursor.getInt(8) == DataLocation.ON_DISK;
                ReaderBodyStamp stamp = file ? null : readerStamp(db, uid, cursor.getLong(0), cursor.getLong(5),
                        cursor.getString(1), cursor.getString(7));
                CachedReaderHtml part = new CachedReaderHtml(cursor.getLong(0), cursor.getLong(5), cursor.getString(1), stamp);
                parseHeaderBytes(part, cursor.getBlob(2));
                // The parsed header must match this row, not merely either permitted root type.
                if (!part.isMimeType(cursor.getString(6))) return null;
                if (folderPreparation && (!isReaderBodyPart(part, "text/html") ||
                        !MessageViewInfoExtractor.allowsPersistentReaderPart(part))) return null;
                if (file) {
                    part.setBody(new FileBackedBody(localStore.getAttachmentFile(Long.toString(part.messagePartId)), cursor.getString(3)));
                } else {
                    part.setBody(new BinaryMemoryBody(cursor.getBlob(4), cursor.getString(3)));
                }
                return part;
            }
        });
    }

    private void loadMessageParts(SQLiteDatabase db, LocalMessage message) throws MessagingException {
        Map<Long, Part> partById = new HashMap<>();

        String[] columns = {
                "id",                   // 0
                "type",                 // 1
                "parent",               // 2
                "mime_type",            // 3
                "decoded_body_size",    // 4
                "display_name",         // 5
                "header",               // 6
                "encoding",             // 7
                "charset",              // 8
                "data_location",        // 9
                "data",                 // 10
                "preamble",             // 11
                "epilogue",             // 12
                "boundary",             // 13
                "content_id",           // 14
                "server_extra",         // 15
        };
        Cursor cursor = db.query("message_parts", columns, "root = ?",
                new String[] { String.valueOf(message.getMessagePartId()) }, null, null, "seq");
        try {
            while (cursor.moveToNext()) {
                loadMessagePart(message, partById, cursor);
            }
        } finally {
            cursor.close();
        }
    }

    private void loadMessagePart(LocalMessage message, Map<Long, Part> partById, Cursor cursor)
            throws MessagingException {

        long id = cursor.getLong(0);
        long parentId = cursor.getLong(2);
        String mimeType = cursor.getString(3);
        long size = cursor.getLong(4);
        byte[] header = cursor.getBlob(6);
        int dataLocation = cursor.getInt(9);
        String serverExtra = cursor.getString(15);
        // TODO we don't currently cache much of the part data which is computed with AttachmentInfoExtractor,
        // TODO might want to do that at a later point?
        // String displayName = cursor.getString(5);
        // int type = cursor.getInt(1);
        // boolean inlineAttachment = (type == MessagePartType.HIDDEN_ATTACHMENT);

        final Part part;
        if (id == message.getMessagePartId()) {
            part = message;
        } else {
            Part parentPart = partById.get(parentId);
            if (parentPart == null) {
                throw new IllegalStateException("Parent part not found");
            }

            String parentMimeType = parentPart.getMimeType();
            if (MimeUtility.isMultipart(parentMimeType)) {
                BodyPart bodyPart = new LocalBodyPart(getAccountId(), message, id, size);
                ((Multipart) parentPart.getBody()).addBodyPart(bodyPart);
                part = bodyPart;
            } else if (MimeUtility.isMessage(parentMimeType)) {
                Message innerMessage = new LocalMimeMessage(getAccountId(), message, id);
                parentPart.setBody(innerMessage);
                part = innerMessage;
            } else {
                throw new IllegalStateException("Parent is neither a multipart nor a message");
            }

            parseHeaderBytes(part, header);
        }
        partById.put(id, part);
        part.setServerExtra(serverExtra);

        if (MimeUtility.isMultipart(mimeType)) {
            byte[] preamble = cursor.getBlob(11);
            byte[] epilogue = cursor.getBlob(12);
            String boundary = cursor.getString(13);

            MimeMultipart multipart = new MimeMultipart(mimeType, boundary);
            part.setBody(multipart);
            multipart.setPreamble(preamble);
            multipart.setEpilogue(epilogue);
        } else if (dataLocation == DataLocation.IN_DATABASE) {
            String encoding = cursor.getString(7);
            byte[] data = cursor.getBlob(10);

            Body body = new BinaryMemoryBody(data, encoding);
            part.setBody(body);
        } else if (dataLocation == DataLocation.ON_DISK) {
            String encoding = cursor.getString(7);

            File file = localStore.getAttachmentFile(Long.toString(id));
            if (file.exists()) {
                Body body = new FileBackedBody(file, encoding);
                part.setBody(body);
            }
        }
    }

    private void parseHeaderBytes(Part part, byte[] header) throws MessagingException {
        MessageHeaderParser.parse(new ByteArrayInputStream(header), part::addRawHeader);
    }

    /** Check one action from a reader retained outside its current filtered list. */
    public boolean hasReaderActionSource(String uid, long messageId, long partId) throws MessagingException {
        return partId > 0 && hasReaderActionRow(uid, messageId, partId);
    }

    public boolean hasReaderActionHeader(String uid, long messageId) throws MessagingException {
        return hasReaderActionRow(uid, messageId, null);
    }

    private boolean hasReaderActionRow(String uid, long messageId, @Nullable Long partId) throws MessagingException {
        if (uid == null || messageId <= 0) return false;
        return localStore.getDatabase().execute(false, db -> {
            open();
            String account = getAccountId().toString();
            final String id = Long.toString(messageId);
            final String folderId = Long.toString(databaseId);
            final String[] args = partId == null ? new String[] {id, uid, folderId, account, account} :
                    new String[] {id, uid, folderId, account, account, Long.toString(partId)};
            try (Cursor row = db.rawQuery(
                    "SELECT 1 FROM messages m JOIN folders f ON m.folder_id = f.id " +
                    "WHERE m.id = ? AND m.uid = ? AND f.id = ? AND coalesce(m.deleted, 0) = 0 AND coalesce(m.empty, 0) = 0 " +
                    "AND (m.account_id IS NULL OR m.account_id = ?) AND (f.account_id IS NULL OR f.account_id = ?) " +
                    "AND NOT EXISTS (SELECT 1 FROM messages other WHERE other.uid = m.uid " +
                    "AND other.folder_id = m.folder_id AND other.id != m.id) " +
                    (partId == null ? "AND m.message_part_id IS NULL" : "AND m.message_part_id = ?"), args)) {
                return row.moveToFirst();
            }
        });
    }

    public String getMessageUidById(final long id) throws MessagingException {
        return this.localStore.getDatabase().execute(false, new DbCallback<String>() {
            @Override
            public String doDbWork(final SQLiteDatabase db) throws MessagingException {
                open();
                Cursor cursor = null;

                try {
                    cursor = db.rawQuery(
                            "SELECT uid FROM messages WHERE id = ? AND folder_id = ?",
                            new String[] { Long.toString(id), Long.toString(LocalFolder.this.databaseId) });
                    if (!cursor.moveToNext()) {
                        return null;
                    }
                    return cursor.getString(0);
                } finally {
                    Utility.closeQuietly(cursor);
                }
            }
        });
    }

    public LocalMessage getMessage(final String uid) throws MessagingException {
        return getMessage(uid, null);
    }

    /** Local indexed neighbor metadata only. Large headers remain the selected loader's responsibility. */
    public LocalMessage getReaderNeighborEnvelope(String uid, long expectedId) throws MessagingException {
        if (uid == null || uid.isEmpty() || uid.length() > 4096 || expectedId <= 0) return null;
        return getMessage(uid, expectedId);
    }

    private LocalMessage getMessage(final String uid, final Long expectedId) throws MessagingException {
        return getMessage(uid, expectedId, false);
    }

    private LocalMessage getMessage(final String uid, final Long expectedId, boolean readerProof) throws MessagingException {
        return this.localStore.getDatabase().execute(false, new DbCallback<LocalMessage>() {
            @Override
            public LocalMessage doDbWork(final SQLiteDatabase db) throws MessagingException {
                open();
                final LocalMessage message = new LocalMessage(LocalFolder.this.localStore,
                    uid,
                    LocalFolder.this,
                    generalSettingsManager,
                    localMessageUidPrefixProvider);
                Cursor cursor = null;

                try {
                    cursor = db.rawQuery(
                            "SELECT " +
                            LocalStore.GET_MESSAGES_COLS +
                            (readerProof ? ", CASE WHEN " + READER_INLINE_PROOF +
                                " THEN hex(reader_revision.revision) END AS reader_body_revision " : "") +
                            "FROM messages " +
                            "LEFT JOIN message_parts ON (message_parts.id = messages.message_part_id) " +
                            (readerProof ? READER_REVISION_JOIN : "") +
                            "LEFT JOIN threads ON (threads.message_id = messages.id) " +
                            "WHERE uid = ? AND folder_id = ?" + (expectedId == null ? "" :
                                " AND messages.id = ? AND messages.deleted = 0 AND messages.empty = 0" +
                                " AND (messages.account_id IS NULL OR messages.account_id = ?)" +
                                " AND EXISTS(SELECT 1 FROM folders f WHERE f.id = messages.folder_id AND (f.account_id IS NULL OR f.account_id = ?))" +
                                " AND coalesce(length(CAST(header AS BLOB)), 0) <= 32768" +
                                " AND coalesce(length(CAST(subject AS BLOB)), 0) <= 4096" +
                                " AND coalesce(length(CAST(sender_list AS BLOB)), 0) <= 4096" +
                                " AND coalesce(length(CAST(to_list AS BLOB)), 0) <= 8192" +
                                " AND coalesce(length(CAST(cc_list AS BLOB)), 0) <= 8192" +
                                " AND coalesce(length(CAST(bcc_list AS BLOB)), 0) <= 8192" +
                                " AND coalesce(length(CAST(reply_to_list AS BLOB)), 0) <= 4096" +
                                " AND coalesce(length(CAST(preview AS BLOB)), 0) <= 8192" +
                                " AND coalesce(length(CAST(flags AS BLOB)), 0) <= 1024" +
                                " AND coalesce(length(CAST(uid AS BLOB)), 0) <= 4096" +
                                " AND coalesce(length(CAST(messages.message_id AS BLOB)), 0) <= 4096" +
                                " AND coalesce(length(CAST(messages.mime_type AS BLOB)), 0) <= 256" +
                                " AND coalesce(length(CAST(preview_type AS BLOB)), 0) <= 128"),
                            readerProof ? new String[] { getAccountId().toString(), getAccountId().toString(),
                                message.getUid(), Long.toString(databaseId) } :
                            expectedId == null ? new String[] { message.getUid(), Long.toString(databaseId) } :
                                new String[] { uid, Long.toString(databaseId), Long.toString(expectedId),
                                    getAccountId().toString(), getAccountId().toString() });

                    if (!cursor.moveToNext()) {
                        return null;
                    }
                    message.populateFromGetMessageCursor(cursor);
                    if (readerProof) {
                        String revision = cursor.getString(cursor.getColumnIndexOrThrow("reader_body_revision"));
                        message.pendingReaderBodyStamp = readerStamp(db, message.getUid(), message.getDatabaseId(),
                                message.getMessagePartId(), cursor.getString(LocalStore.MSG_INDEX_SENDER_LIST), revision);
                    }
                } finally {
                    Utility.closeQuietly(cursor);
                }
                return message;
            }
        });
    }

    @Nullable
    public LocalMessage getMessage(long messageId) throws MessagingException {
        return getMessageById(messageId, false);
    }

    @Nullable
    public LocalMessage getLiveMessage(long messageId) throws MessagingException {
        return getMessageById(messageId, true);
    }

    private LocalMessage getMessageById(long messageId, boolean liveOnly) throws MessagingException {
        return localStore.getDatabase().execute(false, db -> {
            open();
            final LocalMessage message = new LocalMessage(localStore,
                messageId,
                LocalFolder.this,
                generalSettingsManager,
                localMessageUidPrefixProvider);

            Cursor cursor = db.rawQuery(
                    "SELECT " +
                            LocalStore.GET_MESSAGES_COLS +
                            "FROM messages " +
                            "LEFT JOIN message_parts ON (message_parts.id = messages.message_part_id) " +
                            "LEFT JOIN threads ON (threads.message_id = messages.id) " +
                            "WHERE messages.id = ? AND folder_id = ?" + (liveOnly ? " AND empty = 0 AND deleted = 0" : ""),
                    new String[] { Long.toString(messageId), Long.toString(databaseId) });
            try {
                if (cursor.moveToNext()) {
                    message.populateFromGetMessageCursor(cursor);
                } else {
                    return null;
                }
            } finally {
                Utility.closeQuietly(cursor);
            }

            return message;
        });
    }

    public List<LocalMessage> getMessages() throws MessagingException {
        return getMessages(true);
    }

    public List<LocalMessage> getMessages(final boolean includeDeleted) throws MessagingException {
        return localStore.getDatabase().execute(false, new DbCallback<List<LocalMessage>>() {
            @Override
            public List<LocalMessage> doDbWork(final SQLiteDatabase db) throws MessagingException {
                open();
                return LocalFolder.this.localStore.getMessages(LocalFolder.this,
                        "SELECT " + LocalStore.GET_MESSAGES_COLS +
                        "FROM messages " +
                        "LEFT JOIN message_parts ON (message_parts.id = messages.message_part_id) " +
                        "LEFT JOIN threads ON (threads.message_id = messages.id) " +
                        "WHERE empty = 0 AND " +
                        (includeDeleted ? "" : "deleted = 0 AND ") +
                        "folder_id = ? ORDER BY date DESC",
                        new String[] { Long.toString(databaseId) });
            }
        });
    }

    public List<LocalMessage> getMessagesByUids(@NonNull List<String> uids) throws MessagingException {
        open();
        List<LocalMessage> messages = new ArrayList<>();
        for (String uid : uids) {
            LocalMessage message = getMessage(uid);
            if (message != null) {
                messages.add(message);
            }
        }
        return messages;
    }

    public List<LocalMessage> getMessagesByReference(@NonNull List<MessageReference> messageReferences)
            throws MessagingException {
        open();

        AccountId accountId = getAccountId();
        long folderId = getDatabaseId();

        List<LocalMessage> messages = new ArrayList<>();
        for (MessageReference messageReference : messageReferences) {
            if (!accountId.equals(messageReference.getAccountId())) {
                throw new IllegalArgumentException("all message references must belong to this Account!");
            }
            if (folderId != messageReference.getFolderId()) {
                throw new IllegalArgumentException("all message references must belong to this LocalFolder!");
            }

            LocalMessage message = getMessage(messageReference.getUid());
            if (message != null) {
                messages.add(message);
            }
        }
        return messages;
    }

    public void destroyMessages(final List<LocalMessage> messages) throws MessagingException {
        this.localStore.getDatabase().execute(true, new DbCallback<Void>() {
            @Override
            public Void doDbWork(final SQLiteDatabase db) throws MessagingException {
                for (LocalMessage message : messages) {
                    message.destroy();
                }
                return null;
            }
        });
    }

    private void moveTemporaryFile(File tempFile, String messagePartId) throws IOException {
        File destinationFile = localStore.getAttachmentFile(messagePartId);
        if (tempFile.renameTo(destinationFile)) return;
        // A cross-filesystem copy must finish before a partially written file can acquire the numeric part name.
        File staged = File.createTempFile("attachment-", null, destinationFile.getParentFile());
        try {
            try (InputStream input = new FileInputStream(tempFile); OutputStream output = new FileOutputStream(staged)) {
                IOUtils.copy(input, output);
            }
            if (!staged.renameTo(destinationFile)) throw new IOException("Unable to install downloaded attachment");
            tempFile.delete();
        } finally {
            staged.delete();
        }
    }

    private long updateOrInsertMessagePart(SQLiteDatabase db, ContentValues cv, Part part, long existingMessagePartId)
            throws IOException, MessagingException {
        byte[] headerBytes = getHeaderBytes(part);

        cv.put("mime_type", part.getMimeType());
        cv.put("header", headerBytes);
        cv.put("type", MessagePartType.UNKNOWN);

        File file = null;
        Body body = part.getBody();
        if (body instanceof Multipart) {
            multipartToContentValues(cv, (Multipart) body);
        } else if (body == null) {
            missingPartToContentValues(cv, part);
        } else if (body instanceof Message) {
            messageMarkerToContentValues(cv);
        } else {
            file = leafPartToContentValues(cv, part, body);
        }

        long messagePartId;
        if (existingMessagePartId != INVALID_MESSAGE_PART_ID) {
            messagePartId = existingMessagePartId;
            if (db.update("message_parts", cv, "id = ?", new String[] { Long.toString(messagePartId) }) != 1) {
                throw new MessagingException("Attachment changed before storage completed");
            }
        } else {
            messagePartId = localStore.getDatabase().insertMessagePart(db, cv);
        }

        if (file != null) {
            moveTemporaryFile(file, Long.toString(messagePartId));
        }

        return messagePartId;
    }

    private void multipartToContentValues(ContentValues cv, Multipart multipart) {
        cv.put("data_location", DataLocation.CHILD_PART_CONTAINS_DATA);
        cv.put("preamble", multipart.getPreamble());
        cv.put("epilogue", multipart.getEpilogue());
        cv.put("boundary", multipart.getBoundary());
    }

    private void missingPartToContentValues(ContentValues cv, Part part) throws MessagingException {
        AttachmentViewInfo attachment = attachmentInfoExtractor.extractAttachmentInfoForDatabase(part);
        cv.put("display_name", attachment.displayName);
        cv.put("data_location", DataLocation.MISSING);
        cv.put("decoded_body_size", attachment.size);

        if (MimeUtility.isMultipart(part.getMimeType())) {
            cv.put("boundary", BoundaryGenerator.getInstance().generateBoundary());
        }
    }

    private void messageMarkerToContentValues(ContentValues cv) {
        cv.put("data_location", DataLocation.CHILD_PART_CONTAINS_DATA);
    }

    private File leafPartToContentValues(ContentValues cv, Part part, Body body)
            throws MessagingException, IOException {
        AttachmentViewInfo attachment = attachmentInfoExtractor.extractAttachmentInfoForDatabase(part);
        cv.put("display_name", attachment.displayName);

        String encoding = getTransferEncoding(part);

        if (!(body instanceof SizeAware)) {
            throw new IllegalStateException("Body needs to implement SizeAware");
        }

        SizeAware sizeAwareBody = (SizeAware) body;
        long fileSize = sizeAwareBody.getSize();

        File file = null;
        int dataLocation;
        if (fileSize > MAX_BODY_SIZE_FOR_DATABASE) {
            dataLocation = DataLocation.ON_DISK;

            file = writeBodyToDiskIfNecessary(part);

            long size = decodeAndCountBytes(file, encoding, fileSize);
            cv.put("decoded_body_size", size);
        } else {
            dataLocation = DataLocation.IN_DATABASE;

            byte[] bodyData = getBodyBytes(body);
            cv.put("data", bodyData);

            long size = decodeAndCountBytes(bodyData, encoding, bodyData.length);
            cv.put("decoded_body_size", size);
        }
        cv.put("data_location", dataLocation);
        cv.put("encoding", encoding);
        cv.put("content_id", part.getContentId());

        return file;
    }

    private File writeBodyToDiskIfNecessary(Part part) throws MessagingException, IOException {
        Body body = part.getBody();
        if (body instanceof BinaryTempFileBody) {
            return ((BinaryTempFileBody) body).getFile();
        } else {
            return writeBodyToDisk(body);
        }
    }

    private File writeBodyToDisk(Body body) throws IOException, MessagingException {
        File file = File.createTempFile("body", null, BinaryTempFileBody.getTempDirectory());
        OutputStream out = new FileOutputStream(file);
        try {
            body.writeTo(out);
        } finally {
            out.close();
        }

        return file;
    }

    private long decodeAndCountBytes(byte[] bodyData, String encoding, long fallbackValue) {
        ByteArrayInputStream rawInputStream = new ByteArrayInputStream(bodyData);
        return decodeAndCountBytes(rawInputStream, encoding, fallbackValue);
    }

    private long decodeAndCountBytes(File file, String encoding, long fallbackValue)
            throws IOException {
        InputStream inputStream = new FileInputStream(file);
        try {
            return decodeAndCountBytes(inputStream, encoding, fallbackValue);
        } finally {
            inputStream.close();
        }
    }

    private long decodeAndCountBytes(InputStream rawInputStream, String encoding, long fallbackValue) {
        try (InputStream decodingInputStream = localStore.getDecodingInputStream(rawInputStream, encoding)) {

            try (CountingOutputStream countingOutputStream = new CountingOutputStream()) {
                IOUtils.copy(decodingInputStream, countingOutputStream);
                return countingOutputStream.getCount();
            }

        } catch (IOException e) {
            return fallbackValue;
        }
    }

    private byte[] getHeaderBytes(Part part) throws IOException, MessagingException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        part.writeHeaderTo(output);
        return output.toByteArray();
    }

    private byte[] getBodyBytes(Body body) throws IOException, MessagingException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        body.writeTo(output);
        return output.toByteArray();
    }

    private String getTransferEncoding(Part part) {
        String[] contentTransferEncoding = part.getHeader(MimeHeader.HEADER_CONTENT_TRANSFER_ENCODING);
        if (contentTransferEncoding.length > 0) {
            return contentTransferEncoding[0].toLowerCase(Locale.US);
        }

        return MimeUtil.ENC_7BIT;
    }

    public void addPartToMessage(final LocalMessage message, final Part part) throws MessagingException {
        Body body = part.getBody();
        File downloaded = body instanceof BinaryTempFileBody ? ((BinaryTempFileBody) body).getFile() : null;
        try {
            open();
            if (body == null || !getAccountId().equals(message.getAccountId())) {
                throw new MessagingException("Downloaded attachment is unavailable");
            }
            localStore.getDatabase().execute(true, db -> {
                String sql = "SELECT p.id, p.data_location, p.data IS NOT NULL FROM message_parts p " +
                        "JOIN messages m ON m.message_part_id = p.root " +
                        "WHERE m.id = ? AND m.folder_id = ? AND m.uid = ? AND m.message_part_id = ? " +
                        "AND m.deleted = 0 AND m.empty = 0 AND p.server_extra = ?";
                String[] args = { Long.toString(message.getDatabaseId()), Long.toString(databaseId), message.getUid(),
                        Long.toString(message.getMessagePartId()), part.getServerExtra() };
                long partId;
                try (Cursor cursor = db.rawQuery(sql, args)) {
                    if (!cursor.moveToFirst()) throw new MessagingException("Attachment no longer belongs to this message");
                    partId = cursor.getLong(0);
                    int location = cursor.getInt(1);
                    boolean stored = location == DataLocation.IN_DATABASE && cursor.getInt(2) != 0 ||
                            location == DataLocation.ON_DISK && localStore.getAttachmentFile(Long.toString(partId)).isFile();
                    if (cursor.moveToNext() || part instanceof LocalPart && ((LocalPart) part).getPartId() != partId) {
                        throw new MessagingException("Attachment identity changed");
                    }
                    if (stored) return null;
                }
                try {
                    updateOrInsertMessagePart(db, new ContentValues(), part, partId);
                } catch (IOException e) {
                    throw new MessagingException("Unable to store downloaded attachment", e);
                }
                return null;
            });
        } catch (RuntimeException e) {
            throw new MessagingException("Unable to store downloaded attachment", e);
        } finally {
            if (downloaded != null && downloaded.exists()) downloaded.delete();
        }
        localStore.notifyChange();
    }

    /**
     * Changes the stored uid of the given message (using it's internal id as a key) to
     * the uid in the message.
     */
    public void changeUid(final LocalMessage message) throws MessagingException {
        open();
        final ContentValues cv = new ContentValues();
        cv.put("uid", message.getUid());
        this.localStore.getDatabase().execute(false, new DbCallback<Void>() {
            @Override
            public Void doDbWork(final SQLiteDatabase db) {
                db.update("messages", cv, "id = ?", new String[]
                        { Long.toString(message.getDatabaseId()) });
                return null;
            }
        });

        //TODO: remove this once the UI code exclusively uses the database id
        this.localStore.notifyChange();
    }

    public void setFlags(final List<LocalMessage> messages, final Set<Flag> flags, final boolean value)
    throws MessagingException {
        open();

        // Use one transaction to set all flags
        this.localStore.getDatabase().execute(true, new DbCallback<Void>() {
            @Override
            public Void doDbWork(final SQLiteDatabase db) {

                for (LocalMessage message : messages) {
                    try {
                        message.setFlags(flags, value);
                    } catch (MessagingException e) {
                        Log.e(TAG, e, "Something went wrong while setting flag");
                    }
                }

                return null;
            }
        });
    }

    public void setFlags(final Set<Flag> flags, boolean value)
    throws MessagingException {
        open();
        for (LocalMessage message : getMessages()) {
            message.setFlags(flags, value);
        }
    }

    public void clearAllMessages() throws MessagingException {
        final String[] folderIdArg = new String[] { Long.toString(databaseId) };

        open();

        this.localStore.getDatabase().execute(true, new DbCallback<Void>() {
            @Override
            public Void doDbWork(final SQLiteDatabase db) throws MessagingException {
                Cursor cursor = db.query("messages", new String[] { "message_part_id" },
                        "folder_id = ? AND empty = 0",
                        folderIdArg, null, null, null);
                try {
                    while (cursor.moveToNext()) {
                        long messagePartId = cursor.getLong(0);
                        retireMessagePartFiles(db, messagePartId);
                    }
                } finally {
                    cursor.close();
                }

                db.execSQL("DELETE FROM threads WHERE message_id IN " +
                        "(SELECT id FROM messages WHERE folder_id = ?)", folderIdArg);
                db.execSQL("DELETE FROM messages WHERE folder_id = ?", folderIdArg);
                db.execSQL("DELETE FROM folder_extra_values WHERE folder_id = ?", folderIdArg);

                setMoreMessages(MoreMessages.UNKNOWN);
                resetLastChecked(db);

                return null;
            }
        });

        this.localStore.notifyChange();

        // Reset the stored limit only while the owning account still exists.
        getAccount();
        setVisibleLimit(FixedAccountSettings.ALL_MESSAGES);
    }

    private void resetLastChecked(SQLiteDatabase db) {
        lastChecked = 0;

        ContentValues values = new ContentValues();
        values.putNull("last_updated");
        db.update("folders", values, "id = ?", new String[] { Long.toString(databaseId) });
    }

    public void destroyLocalOnlyMessages() throws MessagingException {
        destroyMessages("uid LIKE '" + localMessageUidPrefixProvider.get() + "%'");
    }

    public void destroyDeletedMessages() throws MessagingException {
        destroyMessages("empty = 0 AND deleted = 1");
    }

    private void destroyMessages(String messageSelection) throws MessagingException {
        localStore.getDatabase().execute(false, (DbCallback<Void>) db -> {
            try (Cursor cursor = db.query(
                    "messages",
                    new String[] { "id", "message_part_id", "message_id" },
                    "folder_id = ? AND " + messageSelection,
                    new String[] { Long.toString(databaseId) },
                    null,
                    null,
                    null)
            ) {
                while (cursor.moveToNext()) {
                    long messageId = cursor.getLong(0);
                    long messagePartId = cursor.getLong(1);
                    String messageIdHeader = cursor.getString(2);
                    destroyMessage(messageId, messagePartId, messageIdHeader);
                }
            }

            compactFulltextEntries(db);

            return null;
        });
    }

    @Override
    public boolean equals(Object o) {
        if (o instanceof LocalFolder) {
            return ((LocalFolder)o).databaseId == databaseId;
        }
        return super.equals(o);
    }

    @Override
    public int hashCode() {
        long value = databaseId;
        return (int) (value ^ (value >>> 32));
    }

    void destroyMessage(LocalMessage localMessage) throws MessagingException {
        destroyMessage(localMessage.getDatabaseId(), localMessage.getMessagePartId(), localMessage.getMessageId());
    }

    /** The guard runs under the same writer transaction as attachment cleanup and row deletion. */
    public boolean destroyOutboxMessageIf(LocalMessage message, DbCallback<Boolean> isCurrent) throws MessagingException {
        return destroyMessage(message.getDatabaseId(), message.getMessagePartId(), message.getMessageId(), isCurrent, true);
    }

    private void destroyMessage(long messageId, long messagePartId, String messageIdHeader) throws MessagingException {
        destroyMessage(messageId, messagePartId, messageIdHeader, db -> true, false);
    }

    private boolean destroyMessage(
            final long messageId, final long messagePartId, final String messageIdHeader,
            DbCallback<Boolean> isCurrent, boolean discardAcceptedSubmission)
            throws MessagingException {
        boolean destroyed = localStore.getDatabase().execute(true, new DbCallback<Boolean>() {
            @Override
            public Boolean doDbWork(final SQLiteDatabase db) throws MessagingException {
                if (!isCurrent.doDbWork(db)) return false;
                if (discardAcceptedSubmission) {
                    // Outbox already committed a cleanup-only receipt. Retry can continue
                    // discarding when a previous run already unlinked some bytes.
                    forEachDiskPart(db, messagePartId, LocalFolder.this::deleteMessagePartFile);
                } else {
                    retireMessagePartFiles(db, messagePartId);
                }
                deleteMessageParts(db, messagePartId);

                deleteFulltextIndexEntry(db, messageId);

                if (hasThreadChildren(db, messageId)) {
                    // This message has children in the thread structure so we need to
                    // make it an empty message.
                    ContentValues cv = new ContentValues();
                    cv.put("id", messageId);
                    cv.put("folder_id", getDatabaseId());
                    cv.put("deleted", 0);
                    cv.put("message_id", messageIdHeader);
                    cv.put("empty", 1);

                    db.replace("messages", null, cv);

                    // Nothing else to do
                    return true;
                }

                // Get the message ID of the parent message if it's empty
                long currentId = getEmptyThreadParent(db, messageId);

                // Delete the placeholder message
                deleteMessageRow(db, messageId);

                /*
                 * Walk the thread tree to delete all empty parents without children
                 */

                while (currentId != -1) {
                    if (hasThreadChildren(db, currentId)) {
                        // We made sure there are no empty leaf nodes and can stop now.
                        break;
                    }

                    // Get ID of the (empty) parent for the next iteration
                    long newId = getEmptyThreadParent(db, currentId);

                    // Delete the empty message
                    deleteMessageRow(db, currentId);

                    currentId = newId;
                }

                return true;
            }
        });

        if (destroyed) localStore.notifyChange();
        return destroyed;
    }

    /**
     * Check whether or not a message has child messages in the thread structure.
     *
     * @param db
     *         {@link SQLiteDatabase} instance to access the database.
     * @param messageId
     *         The database ID of the message to get the children for.
     *
     * @return {@code true} if the message has children. {@code false} otherwise.
     */
    private boolean hasThreadChildren(SQLiteDatabase db, long messageId) {
        Cursor cursor = db.rawQuery(
                "SELECT 1 " +
                        "FROM threads t1 " +
                        "JOIN threads t2 ON (t2.parent = t1.id) " +
                        "WHERE t1.message_id = ? LIMIT 1",
                new String[] { Long.toString(messageId) });

        try {
            return cursor.moveToFirst();
        } finally {
            cursor.close();
        }
    }

    /**
     * Get ID of the the given message's parent if the parent is an empty message.
     *
     * @param db
     *         {@link SQLiteDatabase} instance to access the database.
     * @param messageId
     *         The database ID of the message to get the parent for.
     *
     * @return Message ID of the parent message if there exists a parent and it is empty.
     *         Otherwise {@code -1}.
     */
    private long getEmptyThreadParent(SQLiteDatabase db, long messageId) {
        Cursor cursor = db.rawQuery(
                "SELECT m.id " +
                        "FROM threads t1 " +
                        "JOIN threads t2 ON (t1.parent = t2.id) " +
                        "LEFT JOIN messages m ON (t2.message_id = m.id) " +
                        "WHERE t1.message_id = ? AND m.empty = 1",
                new String[] { Long.toString(messageId) });

        try {
            return (cursor.moveToFirst() && !cursor.isNull(0)) ? cursor.getLong(0) : -1;
        } finally {
            cursor.close();
        }
    }

    private void deleteMessageRow(SQLiteDatabase db, long messageId) {
        db.delete("messages", "id = ?", new String[] { Long.toString(messageId) });
    }

    void deleteFulltextIndexEntry(SQLiteDatabase db, long messageId) {
        String[] idArg = { Long.toString(messageId) };
        db.delete("messages_fulltext", "docid = ?", idArg);
    }

    void compactFulltextEntries(SQLiteDatabase db) {
        db.execSQL("INSERT INTO messages_fulltext(messages_fulltext) VALUES('optimize')");
    }

    void deleteMessagePartsAndRetireFiles(final long rootMessagePartId) throws MessagingException {
        localStore.getDatabase().execute(false, db -> {
            retireMessagePartFiles(db, rootMessagePartId);
            deleteMessageParts(db, rootMessagePartId);
            return null;
        });
    }

    private void deleteMessageParts(SQLiteDatabase db, long rootMessagePartId) {
        db.delete("message_parts", "root = ?", new String[] { Long.toString(rootMessagePartId) });
    }

    private void retireMessagePartFiles(SQLiteDatabase db, long rootMessagePartId) {
        LockableDatabase database = localStore.getDatabase();
        forEachDiskPart(db, rootMessagePartId, partId ->
                database.retireMessagePartFile(partId, () -> deleteMessagePartFile(partId)));
    }

    private void forEachDiskPart(SQLiteDatabase db, long rootMessagePartId, LongConsumer action) {
        try (Cursor cursor = db.query("message_parts", new String[] { "id" },
                "root = ? AND data_location = " + DataLocation.ON_DISK,
                new String[] { Long.toString(rootMessagePartId) }, null, null, null)) {
            while (cursor.moveToNext()) action.accept(cursor.getLong(0));
        }
    }

    private void deleteMessagePartFile(long partId) {
        File file = localStore.getAttachmentFile(Long.toString(partId));
        if (file.exists() && !file.delete() && generalSettingsManager.getConfig().getDebugging().isDebugLoggingEnabled()) {
            Log.d(TAG, "Could not delete retired attachment file");
        }
    }

    public boolean isInTopGroup() {
        return isInTopGroup;
    }

    public void setInTopGroup(boolean inTopGroup) throws MessagingException {
        isInTopGroup = inTopGroup;
        updateFolderColumn("top_group", isInTopGroup ? 1 : 0);
    }

    public List<String> extractNewMessages(final List<String> messageServerIds)
            throws MessagingException {

        return this.localStore.getDatabase().execute(false, new DbCallback<List<String>>() {
            @Override
            public List<String> doDbWork(final SQLiteDatabase db) throws MessagingException {
                open();

                List<String> result = new ArrayList<>();

                List<String> selectionArgs = new ArrayList<>();
                Set<String> existingMessages = new HashSet<>();
                int start = 0;

                while (start < messageServerIds.size()) {
                    StringBuilder selection = new StringBuilder();

                    selection.append("folder_id = ? AND UID IN (");
                    selectionArgs.add(Long.toString(databaseId));

                    int count = Math.min(messageServerIds.size() - start, LocalStore.UID_CHECK_BATCH_SIZE);

                    for (int i = start, end = start + count; i < end; i++) {
                        if (i > start) {
                            selection.append(",?");
                        } else {
                            selection.append("?");
                        }

                        selectionArgs.add(messageServerIds.get(i));
                    }

                    selection.append(")");

                    Cursor cursor = db.query("messages", LocalStore.UID_CHECK_PROJECTION,
                            selection.toString(), selectionArgs.toArray(LocalStore.EMPTY_STRING_ARRAY),
                            null, null, null);

                    try {
                        while (cursor.moveToNext()) {
                            String uid = cursor.getString(0);
                            existingMessages.add(uid);
                        }
                    } finally {
                        Utility.closeQuietly(cursor);
                    }

                    for (int i = start, end = start + count; i < end; i++) {
                        String messageServerId = messageServerIds.get(i);
                        if (!existingMessages.contains(messageServerId)) {
                            result.add(messageServerId);
                        }
                    }

                    existingMessages.clear();
                    selectionArgs.clear();
                    start += count;
                }

                return result;
            }
        });
    }

    private LegacyAccount getAccount() {
        LegacyAccount account = accountManager.findById(localStore.getAccountId());
        if (account == null) {
            throw new IllegalStateException("Account not found for ID: " + localStore.getAccountId());
        }
        return account;
    }

    // Note: The contents of the 'message_parts' table depend on these values.
    // TODO currently unused, might be for caching at a later point
    private static class MessagePartType {
        static final int UNKNOWN = 0;
        static final int ALTERNATIVE_PLAIN = 1;
        static final int ALTERNATIVE_HTML = 2;
        static final int TEXT = 3;
        static final int RELATED = 4;
        static final int ATTACHMENT = 5;
        static final int HIDDEN_ATTACHMENT = 6;
    }

    // Note: The contents of the 'message_parts' table depend on these values.
    static class DataLocation {
        static final int MISSING = 0;
        static final int IN_DATABASE = 1;
        static final int ON_DISK = 2;
        static final int CHILD_PART_CONTAINS_DATA = 3;
    }
}
