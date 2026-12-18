package app.smallthings.email.legacy.mailstore;


import app.smallthings.email.feature.search.sql.StoreSql;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.util.LongSparseArray;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import app.smallthings.email.compat.legacy.di.DI;
import app.smallthings.email.compat.legacy.mailstore.MoreMessages;
import app.smallthings.email.compat.legacy.message.controller.MessageReference;
import app.smallthings.email.legacy.helper.Utility;
import app.smallthings.email.legacy.mail.Address;
import app.smallthings.email.legacy.mail.Body;
import app.smallthings.email.legacy.mail.BodyPart;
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
import app.smallthings.email.legacy.mail.internet.BinaryTempFileBody;
import app.smallthings.email.legacy.mail.internet.MimeBodyPart;
import app.smallthings.email.legacy.mail.internet.MimeMessage;
import app.smallthings.email.legacy.mail.internet.MimeMultipart;
import app.smallthings.email.legacy.mail.internet.MimeUtility;
import app.smallthings.email.legacy.mail.message.MessageHeaderParser;
import app.smallthings.email.legacy.mailstore.LockableDatabase.DbCallback;
import app.smallthings.email.legacy.message.extractors.AttachmentInfoExtractor;

import app.smallthings.email.core.preference.GeneralSettingsManager;
import app.smallthings.email.feature.account.AccountId;
import app.smallthings.email.feature.mail.message.list.LocalMessageUidPrefixProvider;
import app.smallthings.email.legacy.storage.messages.StoredMime;

import java.io.File;
import java.util.Objects;
import java.util.Collections;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import app.smallthings.email.backend.ThreadHeaderBackend;
import app.smallthings.email.feature.search.sql.LocalQuery;
import app.smallthings.email.feature.search.sql.FolderSql;
import app.smallthings.email.legacy.logging.Log;


public class LocalFolder {
    private static final String TAG = "LocalFolder";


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

        localStore.getDatabase().execute(false, db -> {
            String key = serverId != null ? serverId : Long.toString(databaseId);
            FolderSql query = serverId != null ? FolderSql.BY_SERVER : FolderSql.BY_ID;
            try (Cursor rows = db.rawQuery(query.getSql(), new String[] { key })) {
                if (!rows.moveToFirst() || rows.isNull(LocalStore.FOLDER_ID_INDEX)) {
                    throw new MessagingException("LocalFolder.open(): Folder not found: " +
                            serverId + " (" + databaseId + ")", true);
                }
                open(rows);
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
        type = FolderType.fromDatabaseValue(typeString);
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
        updateFolderColumn(FolderSql.NAME, name);
    }

    public void setType(FolderType type) {
        this.type = type;
        try {
            updateFolderColumn(FolderSql.TYPE, type.getDatabaseValue());
        } catch (MessagingException e) {
            throw new RuntimeException(e);
        }
    }

    public boolean exists() throws MessagingException {
        return localStore.getDatabase().execute(false, db -> {
            try (Cursor cursor = db.rawQuery(FolderSql.EXISTS.getSql(), new String[] { Long.toString(databaseId) })) {
                return cursor.moveToFirst();
            }
        });
    }

    public int getUnreadMessageCount() throws MessagingException {
        if (databaseId == -1L) {
            open();
        }

        return localStore.getDatabase().execute(false, db -> (int) android.database.DatabaseUtils.longForQuery(
                db, LocalQuery.INSTANCE.getFolderUnread(), new String[] { Long.toString(databaseId) }));
    }

    public void setVisibleLimit(final int visibleLimit) throws MessagingException {
        updateMoreMessagesOnVisibleLimitChange(visibleLimit, this.visibleLimit);

        this.visibleLimit = visibleLimit;
        updateFolderColumn(FolderSql.LIMIT, this.visibleLimit);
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

    private void updateFolderColumn(FolderSql query, Object value) throws MessagingException {
        localStore.getDatabase().execute(false, db -> {
            open();
            db.execSQL(query.getSql(), new Object[] { value, databaseId });
            return null;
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
        updateFolderColumn(FolderSql.MORE, moreMessages.getDatabaseName());
    }

    public boolean isLocalOnly() {
        return localOnly;
    }

    public void fetch(final List<LocalMessage> messages, final FetchProfile fp, final MessageRetrievalListener<LocalMessage> listener)
    throws MessagingException {
        localStore.getDatabase().execute(false, db -> {
            open();
            if (fp.contains(FetchProfile.Item.BODY)) {
                for (LocalMessage message : messages) {
                    fetchResolvedParts(db, message);
                }
            }
            return null;
        });
    }

    /** Single resolved envelope, retaining the ordinary fetch transaction and open boundary. */
    public void fetchResolvedMessage(LocalMessage message, boolean body) throws MessagingException {
        localStore.getDatabase().execute(false, db -> {
            open();
            if (body) fetchResolvedParts(db, message);
            return null;
        });
    }

    private void fetchResolvedParts(SQLiteDatabase db, LocalMessage message) throws MessagingException {
        if (!loadMessageParts(db, message)) throw new MessagingException("Stored message changed");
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

    // Lazy holders keep plans out of ordinary folder opens and per-row JNI.
    static String uidPlan(String key) {
        return LocalQuery.INSTANCE.statement(45, key, "", null);
    }

    private static final class Envelope {
        static final String SQL = uidPlan("ENVELOPE");
    }

    private static final class Neighbor {
        static final String SQL = uidPlan("NEIGHBOR");
    }

    private static final class Reader {
        static final String SAMPLE = uidPlan("SAMPLE");
        static final String VERIFY = uidPlan("VERIFY");
    }

    private static final class InlineBody {
        static final String SQL = uidPlan("SINGLE");
    }

    private static final class AlternativeBody {
        static final String SQL = uidPlan("ALTERNATIVE");
    }

    private static final class IdleBody {
        static final String SQL = uidPlan("IDLE_HTML");
    }

    private static final class Projection {
        static final String SINGLE = uidPlan("FOLDER_HTML");
        static final String ALTERNATIVE = uidPlan("FOLDER_ALTERNATIVE");
    }

    private static final class ProjectionStamps {
        static final String SQL = uidPlan("STAMPS");
    }

    private static final class Action {
        static final String HEADER = uidPlan("HEADER");
        static final String PART = uidPlan("PART");
    }

    private static final class FolderUid {
        static final String SQL = uidPlan("UID");
    }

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
        boolean loaded = localStore.getDatabase().execute(false, db -> {
            open();
            return loadMessageParts(db, message);
        });
        return switch (LocalQuery.INSTANCE.localLoadStamp(loaded, expected != null)) {
            case 0 -> false;
            case 1 -> true;
            case 2 -> {
                ReaderBodyStamp actual = readCurrentReaderBodyStamp(message);
                if (!expected.equals(actual)) yield false;
                message.readerBodyStamp = actual;
                yield true;
            }
            default -> throw new IllegalStateException("Invalid local MIME receipt");
        };
    }

    @Nullable
    private ReaderBodyStamp readCurrentReaderBodyStamp(LocalMessage message) throws MessagingException {
        return localStore.getDatabase().execute(false, db -> {
            if (db.inTransaction()) return null;
            String account = getAccountId().toString();
            String query = Reader.VERIFY;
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
        String query = folderPreparation ? Projection.ALTERNATIVE : AlternativeBody.SQL;
        String account = getAccountId().toString();
        String[] args = { Long.toString(databaseId), uid, account, account };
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
                for (int offset = 5; offset <= 8; offset += 3) {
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
        return getSmallCachedReaderBody(uid, firstMimeType, secondMimeType, InlineBody.SQL, false);
    }

    /** One already-downloaded, small authored root, with no alternative or file-read fallback. */
    @Nullable
    public CachedReaderHtml getIdleInboxHtml(String uid) throws MessagingException {
        return getSmallCachedReaderBody(uid, "text/html", "text/html", IdleBody.SQL, false);
    }

    /** Recheck only the currently considered row IDs when the displayed folder reloads. */
    public Map<Long, String> getFolderProjectionRevisions(List<Long> ids) throws MessagingException {
        if (ids.isEmpty() || ids.size() > 12) return Collections.emptyMap();
        String[] args = new String[15];
        args[0] = Long.toString(databaseId);
        args[1] = args[2] = getAccountId().toString();
        for (int i = 0; i < ids.size(); i++) args[i + 3] = Long.toString(ids.get(i));
        java.util.Arrays.fill(args, ids.size() + 3, args.length, args[ids.size() + 2]);
        return localStore.getDatabase().execute(false, db -> {
            Map<Long, String> revisions = new HashMap<>();
            try (Cursor cursor = db.rawQuery(ProjectionStamps.SQL, args)) {
                while (cursor.moveToNext()) revisions.put(cursor.getLong(0), cursor.getString(1));
            }
            return revisions;
        });
    }

    /** Larger authored inline roots only. Folder preparation never fetches a message or resource. */
    @Nullable
    public CachedReaderHtml getFolderProjectionRoot(String uid, long expectedId) throws MessagingException {
        final int limit = 256 * 1024;
        CachedReaderHtml part = getSmallCachedReaderBody(uid, "text/html", "text/html", Projection.SINGLE, true);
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
            String query, boolean folderPreparation) throws MessagingException {
        if (databaseId <= 0 || uid == null || uid.isEmpty() || uid.length() > 1024) return null;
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

    private static final class StoredBody {
        static final String SQL = uidPlan("RESTORE");
        private static final byte[] PLAN = LocalQuery.INSTANCE.restoreBodyPlan();

        // Never cast persisted cells in SQL: Android owns their legacy coercion.
        static int location(int raw) { return (raw & ~3) == 0 ? raw : 0; }
        static boolean readsInline(int location) { return PLAN[location] != 0; }

        static int body(int location, boolean multipart, boolean root, boolean lease) {
            return PLAN[4 + location + (multipart ? 4 : 0) + (root ? 8 : 0) + (lease ? 16 : 0)];
        }

        static int parent(Part parent) {
            int facts = parent.getBody() instanceof Multipart && MimeUtility.isMultipart(parent.getMimeType()) ? 1 :
                    MimeUtility.isMessage(parent.getMimeType()) ? 2 : 0;
            return PLAN[36 + facts];
        }
    }

    private static final class DownloadedSection {
        static final String SQL = uidPlan("SECTION");
    }

    private String[] bodyOwner(LocalMessage message, @Nullable String section) {
        String[] args = new String[section == null ? 5 : 6];
        args[0] = getAccountId().toString();
        args[1] = Long.toString(message.getDatabaseId());
        args[2] = Long.toString(databaseId);
        args[3] = message.getUid();
        args[4] = Long.toString(message.getMessagePartId());
        if (section != null) args[5] = section;
        return args;
    }

    private boolean loadMessageParts(SQLiteDatabase db, LocalMessage message) throws MessagingException {
        return loadMessageParts(db, message, null);
    }

    boolean loadMessageParts(SQLiteDatabase db, LocalMessage message, @Nullable LocalStore.FileLease lease)
            throws MessagingException {
        if (!getAccountId().equals(message.getAccountId()) || message.getUid() == null) return false;
        long root = message.getMessagePartId();
        if (root <= 0) return true; // Envelope only; no MIME tree to read.
        // Single parts and flat multipart messages require no parent index.
        LongSparseArray<Part> containers = null;
        try (Cursor rows = db.rawQuery(StoredBody.SQL, bodyOwner(message, null))) {
            if (!rows.moveToFirst() || rows.getLong(0) != root) return false;
            do {
                long id = rows.getLong(0);
                int location = StoredBody.location(rows.getInt(6));
                byte[] inline = null;
                if (StoredBody.readsInline(location)) {
                    inline = rows.getBlob(8);
                    if (inline == null) throw new MessagingException("Missing inline MIME payload");
                }
                boolean isRoot = id == root;
                final Part part;
                if (isRoot) {
                    part = message;
                } else {
                    byte[] header = rows.getBlob(3);
                    if (header == null) throw new MessagingException("Missing nested MIME header");
                    long parentId = rows.getLong(1);
                    Part parent = parentId == root ? message : containers == null ? null : containers.get(parentId);
                    if (parent == null) throw new MessagingException("Missing MIME parent");
                    switch (StoredBody.parent(parent)) {
                        case 1 -> {
                            BodyPart child = new LocalBodyPart(getAccountId(), message, id, rows.getLong(4));
                            ((Multipart) parent.getBody()).addBodyPart(child);
                            part = child;
                        }
                        case 2 -> {
                            Message child = new LocalMimeMessage(getAccountId(), message, id);
                            parent.setBody(child);
                            part = child;
                        }
                        default -> throw new MessagingException("Invalid MIME parent");
                    }
                    parseHeaderBytes(part, header);
                }
                part.setServerExtra(rows.getString(2));
                String multipart = rows.getString(5);
                int action = StoredBody.body(location, multipart != null, isRoot, lease != null);
                switch (action & 7) {
                    case 1 -> {
                        MimeMultipart body = new MimeMultipart(multipart, rows.getString(11));
                        body.setPreamble(rows.getBlob(9));
                        body.setEpilogue(rows.getBlob(10));
                        part.setBody(body);
                    }
                    case 2 -> part.setBody(new BinaryMemoryBody(inline, rows.getString(7)));
                    case 3 -> {
                        File file = localStore.getAttachmentFile(Long.toString(id));
                        if (file.exists()) part.setBody(new FileBackedBody(file, rows.getString(7)));
                    }
                    case 4 -> {
                        File file = localStore.getAttachmentFile(Long.toString(id));
                        part.setBody(new FileBackedBody(file, rows.getString(7)) {
                            @Override public java.io.InputStream getInputStream() throws MessagingException {
                                return lease.open(id);
                            }
                        });
                    }
                    default -> { } // missing payload leaves the current MIME body alone
                }
                if ((action & 8) != 0) {
                    if (containers == null) containers = new LongSparseArray<>(4);
                    containers.append(id, part);
                }
            } while (rows.moveToNext());
            return true;
        }
    }

    private void parseHeaderBytes(Part part, byte[] header) throws MessagingException {
        MessageHeaderParser.parse(header, part::addRawHeader);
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
            try (Cursor row = db.rawQuery(partId == null ? Action.HEADER : Action.PART, args)) {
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
                    cursor = db.rawQuery(FolderUid.SQL,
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

    private LocalMessage getMessage(String uid, Long expectedId, boolean readerProof) throws MessagingException {
        return localStore.getDatabase().execute(false, db -> {
            open();
            // Snapshot the reader projection epoch before SQLite opens its cursor.
            LocalMessage message = new LocalMessage(localStore, uid, this, generalSettingsManager,
                    localMessageUidPrefixProvider);
            String folder = Long.toString(databaseId);
            String account = readerProof || expectedId != null ? getAccountId().toString() : null;
            String sql = readerProof ? Reader.SAMPLE : expectedId == null ? Envelope.SQL : Neighbor.SQL;
            String[] args = readerProof ? new String[] { account, account, uid, folder }
                    : expectedId == null ? new String[] { uid, folder }
                    : new String[] { uid, folder, Long.toString(expectedId), account, account };
            Cursor cursor = db.rawQuery(sql, args);
            try {
                if (!cursor.moveToNext()) return null;
                message.populateFromGetMessageCursor(cursor);
                if (expectedId == null) message.sampleSubjectSource(db, cursor);
                if (readerProof) {
                    String revision = cursor.getString(cursor.getColumnIndexOrThrow("reader_body_revision"));
                    message.pendingReaderBodyStamp = readerStamp(db, message.getUid(), message.getDatabaseId(),
                            message.getMessagePartId(), cursor.getString(LocalStore.MSG_INDEX_SENDER_LIST), revision);
                }
                return message;
            } finally {
                Utility.closeQuietly(cursor);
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

    private static final class ById {
        static final String ANY = LocalStore.envelopeSql(LocalQuery.ANY_ID, 1);
        static final String LIVE = LocalStore.envelopeSql(LocalQuery.LIVE_ID, 1);
    }

    private LocalMessage getMessageById(long messageId, boolean liveOnly) throws MessagingException {
        open();
        String sql = liveOnly ? ById.LIVE : ById.ANY;
        return localStore.getDatabase().execute(false, db -> {
            String[] args = {Long.toString(messageId), Long.toString(databaseId)};
            try (Cursor row = db.rawQuery(sql, args)) {
                return row.moveToFirst() ? localStore.readEnvelope(row, this) : null;
            }
        });
    }

    public List<LocalMessage> getMessages() throws MessagingException {
        return getMessages(true);
    }

    public List<LocalMessage> getMessages(boolean includeDeleted) throws MessagingException {
        open();
        String sql = LocalStore.envelopeSql(includeDeleted ? LocalQuery.ALL_ROWS : LocalQuery.LIVE_ROWS, 0);
        return localStore.getDatabase().execute(false, db -> {
            List<LocalMessage> result = new ArrayList<>();
            try (Cursor rows = db.rawQuery(sql, new String[] { Long.toString(databaseId) })) {
                while (rows.moveToNext()) result.add(localStore.readEnvelope(rows, this));
            }
            return Collections.unmodifiableList(result);
        });
    }

    public List<LocalMessage> getMessagesByUids(@NonNull List<String> uids) throws MessagingException {
        if (uids.size() == 1) {
            LocalMessage row = getMessage(uids.get(0));
            List<LocalMessage> result = new ArrayList<>(1);
            if (row != null) result.add(row);
            return result;
        }
        return envelopeBatch(uids, LocalQuery.UID_ROWS);
    }

    /** Retain missing and deleted slots. Callers must still compare UID and UIDVALIDITY. */
    public List<LocalMessage> getLiveMessageSlots(@NonNull List<Long> ids) throws MessagingException {
        if (ids.isEmpty()) return Collections.emptyList();
        if (ids.size() == 1) return Collections.singletonList(getLiveMessage(ids.get(0)));
        return envelopeBatch(ids, LocalQuery.LIVE_SLOTS);
    }

    private List<LocalMessage> envelopeBatch(List<?> keys, int kind) throws MessagingException {
        open();
        List<LocalMessage> result = new ArrayList<>(keys.size());
        localStore.windows(kind, keys.size(), Long.toString(databaseId), i -> Objects.toString(keys.get(i), null), (rows, at) -> {
            while (rows.moveToNext()) result.add(localStore.readEnvelope(rows, this));
        });
        if (kind == LocalQuery.LIVE_SLOTS && result.size() != keys.size()) {
            throw new MessagingException("Incomplete message selection");
        }
        return result;
    }

    public List<LocalMessage> getMessagesByReference(@NonNull List<MessageReference> refs) throws MessagingException {
        open();
        AccountId accountId = getAccountId();
        long folderId = getDatabaseId();
        List<String> uids = new ArrayList<>(refs.size());
        for (MessageReference ref : refs) {
            if (!accountId.equals(ref.getAccountId())) {
                throw new IllegalArgumentException("all message references must belong to this Account!");
            }
            if (folderId != ref.getFolderId()) {
                throw new IllegalArgumentException("all message references must belong to this LocalFolder!");
            }
            uids.add(ref.getUid());
        }
        return getMessagesByUids(uids);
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

    public void addPartToMessage(final LocalMessage message, final Part part) throws MessagingException {
        Body body = part.getBody();
        File downloaded = body instanceof BinaryTempFileBody ? ((BinaryTempFileBody) body).getFile() : null;
        try {
            open();
            String section = part.getServerExtra();
            if (body == null || section == null || message.getUid() == null || !getAccountId().equals(message.getAccountId())) {
                throw new MessagingException("Downloaded attachment is unavailable");
            }
            localStore.getDatabase().execute(true, db -> {
                String[] args = bodyOwner(message, section);
                long partId;
                try (Cursor cursor = db.rawQuery(DownloadedSection.SQL, args)) {
                    if (!cursor.moveToFirst()) throw new MessagingException("Attachment no longer belongs to this message");
                    partId = cursor.getLong(0);
                    if (partId <= 0) throw new MessagingException("Invalid attachment identity");
                    int location = cursor.getInt(1);
                    boolean stored = location == DataLocation.IN_DATABASE && cursor.getInt(2) != 0 ||
                            location == DataLocation.ON_DISK && localStore.getAttachmentFile(Long.toString(partId)).isFile();
                    if (cursor.moveToNext() || part instanceof LocalPart &&
                            (((LocalPart) part).getPartId() != partId || !getAccountId().equals(((LocalPart) part).getAccountId()))) {
                        throw new MessagingException("Attachment identity changed");
                    }
                    if (stored) return null;
                }
                try {
                    StoredMime.INSTANCE.write(db, localStore.getDatabase(), part, partId, null, attachmentInfoExtractor,
                            id -> localStore.getAttachmentFile(Long.toString(id)));
                } catch (IOException e) {
                    throw new MessagingException("Unable to store downloaded attachment", e);
                }
                return null;
            });
        } catch (java.util.concurrent.CancellationException e) {
            throw e;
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
        String uid = message.getUid();
        localStore.getDatabase().execute(false, db -> {
            StoreSql.CHANGE_UID.change(db, uid, message.getDatabaseId());
            return null;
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
        open();
        getAccount();
        localStore.getDatabase().execute(true, db -> {
            if (!ThreadHeaderBackend.INSTANCE.resetFolder(db, databaseId, serverId, this::retirePart)) {
                throw new MessagingException("Folder changed before cache reset");
            }
            return null;
        });
        moreMessages = MoreMessages.UNKNOWN;
        lastChecked = 0;
        visibleLimit = FixedAccountSettings.ALL_MESSAGES;
        localStore.notifyChange();
    }

    public void destroyLocalOnlyMessages() throws MessagingException {
        String prefix = localMessageUidPrefixProvider.get();
        if (prefix == null || prefix.isEmpty()) throw new MessagingException("Missing local UID prefix");
        destroyMessages(false, new String[] { Long.toString(databaseId), prefix, prefix });
    }

    public void destroyDeletedMessages() throws MessagingException {
        destroyMessages(true, new String[] { Long.toString(databaseId) });
    }

    private void destroyMessages(boolean deletedOnly, String[] args) throws MessagingException {
        StoreSql rows = deletedOnly ? StoreSql.DELETED_ROWS : StoreSql.LOCAL_ROWS;
        localStore.getDatabase().execute(false, (DbCallback<Void>) db -> {
            try (Cursor cursor = db.rawQuery(rows.getSql(), args)) {
                while (cursor.moveToNext()) {
                    long messageId = cursor.getLong(0);
                    long messagePartId = cursor.getLong(1);
                    destroyMessage(messageId, messagePartId, cursor.getString(2), ignored -> true, false, deletedOnly);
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

    void destroyMessage(LocalMessage message) throws MessagingException {
        destroyMessage(message.getDatabaseId(), message.getMessagePartId(), message.getUid(), db -> true, false, false);
    }

    /** Check the durable receipt inside the exact writer that discards accepted bytes. */
    public boolean destroyOutboxMessageIf(LocalMessage message, DbCallback<Boolean> isCurrent) throws MessagingException {
        return destroyMessage(message.getDatabaseId(), message.getMessagePartId(), message.getUid(), isCurrent, true, false);
    }

    private boolean destroyMessage(long messageId, long messagePartId, String uid, DbCallback<Boolean> isCurrent,
            boolean discardAcceptedSubmission, boolean deletedOnly) throws MessagingException {
        LockableDatabase database = localStore.getDatabase();
        boolean destroyed = database.execute(true, db -> {
            if (!isCurrent.doDbWork(db)) return false;
            return ThreadHeaderBackend.INSTANCE.removeLocal(db, databaseId, messageId, messagePartId, uid, deletedOnly, part -> {
                // Only a durable cleanup-only receipt permits unlinking before commit.
                if (discardAcceptedSubmission) {
                    deleteMessagePartFile(part);
                } else {
                    retirePart(part);
                }
            });
        });
        if (destroyed) localStore.notifyChange();
        return destroyed;
    }

    void compactFulltextEntries(SQLiteDatabase db) {
        db.execSQL(StoreSql.OPTIMIZE.getSql());
    }

    void detach(SQLiteDatabase db, LocalMessage message, boolean deleted) throws MessagingException {
        if (!ThreadHeaderBackend.INSTANCE.detach(db, databaseId, message.getDatabaseId(), message.getMessagePartId(),
                message.getUid(), deleted, this::retirePart)) {
            throw new MessagingException("Message changed before local removal");
        }
    }

    private void retirePart(long partId) {
        localStore.getDatabase().retireMessagePartFile(partId, () -> deleteMessagePartFile(partId));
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
        updateFolderColumn(FolderSql.IN_TOP_GROUP, isInTopGroup ? 1 : 0);
    }

    public List<String> extractNewMessages(final List<String> ids) throws MessagingException {
        open();
        List<String> result = new ArrayList<>();
        localStore.windows(LocalQuery.MISSING_UIDS, ids.size(), Long.toString(databaseId), ids::get, (rows, at) -> {
            while (rows.moveToNext()) result.add(ids.get(at + rows.getInt(0)));
        });
        return result;
    }

    private LegacyAccount getAccount() {
        LegacyAccount account = accountManager.findById(localStore.getAccountId());
        if (account == null) {
            throw new IllegalStateException("Account not found for ID: " + localStore.getAccountId());
        }
        return account;
    }

    // Note: The contents of the 'message_parts' table depend on these values.
    static class DataLocation {
        static final int MISSING = 0;
        static final int IN_DATABASE = 1;
        static final int ON_DISK = 2;
        static final int CHILD_PART_CONTAINS_DATA = 3;
    }
}
