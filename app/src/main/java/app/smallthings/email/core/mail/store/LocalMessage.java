package app.smallthings.email.legacy.mailstore;

import app.smallthings.email.compat.html.cleaner.ReaderHtmlCache;


import java.io.IOException;
import java.io.OutputStream;
import java.util.Date;
import java.util.Objects;
import app.smallthings.email.feature.search.sql.StoreSql;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import app.smallthings.email.compat.legacy.message.controller.MessageReference;
import app.smallthings.email.android.BuildConfig;
import app.smallthings.email.legacy.mail.Address;
import app.smallthings.email.core.android.account.LegacyAccount;
import app.smallthings.email.core.common.mail.Flag;
import app.smallthings.email.feature.search.sql.LocalQuery;
import app.smallthings.email.core.common.exception.MessagingException;
import app.smallthings.email.legacy.mail.MimeType;
import app.smallthings.email.legacy.mail.internet.AddressHeaderBuilder;
import app.smallthings.email.legacy.mail.internet.MimeMessage;
import app.smallthings.email.legacy.mail.message.MessageHeaderParser;
import app.smallthings.email.compat.legacy.message.extractors.PreviewResult.PreviewType;
import app.smallthings.email.feature.account.AccountId;
import app.smallthings.email.legacy.logging.Log;
import app.smallthings.email.core.preference.GeneralSettingsManager;
import app.smallthings.email.feature.mail.message.list.LocalMessageUidPrefixProvider;


public class LocalMessage extends MimeMessage {
    // Captured when this local message is materialized, before its selected MIME is extracted.
    private final long readerProjectionEpoch = ReaderHtmlCache.shared.currentProjectionEpoch();
    public long getReaderProjectionEpoch() { return readerProjectionEpoch; }

    private static final String TAG = "LocalMessage";

    private final LocalStore localStore;

    private long databaseId;
    private long uidValidity;

    public long getUidValidity() { return uidValidity; }
    private String loadedDraftRevision;
    LocalFolder.ReaderBodyStamp pendingReaderBodyStamp;
    LocalFolder.ReaderBodyStamp readerBodyStamp;
    private long rootId;
    private long threadId;
    private long messagePartId;
    private MessageReference messageReference;
    private int attachmentCount;
    private String subject;
    private String preview = "";
    private String mimeType;
    private PreviewType previewType;
    private boolean headerNeedsUpdating = false;
    private LocalFolder mFolder;
    private final GeneralSettingsManager generalSettingsManager;
    private final LocalMessageUidPrefixProvider localMessageUidPrefixProvider;

    LocalMessage(LocalStore localStore, String uid, LocalFolder folder, GeneralSettingsManager generalSettingsManager,
        LocalMessageUidPrefixProvider localMessageUidPrefixProvider) {
        this.localStore = localStore;
        this.mUid = uid;
        this.mFolder = folder;
        this.generalSettingsManager = generalSettingsManager;
        this.localMessageUidPrefixProvider = localMessageUidPrefixProvider;
    }

    LocalMessage(LocalStore localStore, long databaseId, LocalFolder folder, GeneralSettingsManager generalSettingsManager,
        LocalMessageUidPrefixProvider localMessageUidPrefixProvider) {
        this.localStore = localStore;
        this.databaseId = databaseId;
        this.mFolder = folder;
        this.generalSettingsManager = generalSettingsManager;
        this.localMessageUidPrefixProvider = localMessageUidPrefixProvider;
    }


    void populateFromGetMessageCursor(Cursor cursor) throws MessagingException {
        setSubject(cursor.getString(LocalStore.MSG_INDEX_SUBJECT));

        Address[] from = Address.unpack(cursor.getString(LocalStore.MSG_INDEX_SENDER_LIST));
        if (from.length > 0) {
            this.setFrom(from[0]);
        }
        this.setInternalSentDate(new Date(cursor.getLong(LocalStore.MSG_INDEX_DATE)));
        this.setUid(cursor.getString(LocalStore.MSG_INDEX_UID));
        this.databaseId = cursor.getLong(LocalStore.MSG_INDEX_ID);
        this.uidValidity = cursor.getLong(LocalStore.MSG_INDEX_UID_VALIDITY);
        mTo = getAddressesOrNull(Address.unpack(cursor.getString(LocalStore.MSG_INDEX_TO)));
        mCc = getAddressesOrNull(Address.unpack(cursor.getString(LocalStore.MSG_INDEX_CC)));
        mBcc = getAddressesOrNull(Address.unpack(cursor.getString(LocalStore.MSG_INDEX_BCC)));
        headerNeedsUpdating = true;
        this.setReplyTo(Address.unpack(cursor.getString(LocalStore.MSG_INDEX_REPLY_TO)));

        this.attachmentCount = cursor.getInt(LocalStore.MSG_INDEX_ATTACHMENT_COUNT);
        this.setInternalDate(new Date(cursor.getLong(LocalStore.MSG_INDEX_INTERNAL_DATE)));
        this.setMessageId(cursor.getString(LocalStore.MSG_INDEX_MESSAGE_ID_HEADER));

        previewType = LocalQuery.INSTANCE.previewType(cursor, LocalStore.MSG_INDEX_PREVIEW);
        preview = previewType == PreviewType.TEXT ? cursor.getString(LocalStore.MSG_INDEX_PREVIEW) : "";

        if (this.mFolder == null) {
            final LocalFolder f = new LocalFolder(this.localStore,
                cursor.getLong(LocalStore.MSG_INDEX_FOLDER_ID),
                generalSettingsManager,
                localMessageUidPrefixProvider);
            f.open();
            this.mFolder = f;
        }

        threadId = cursor.getLong(LocalStore.MSG_INDEX_THREAD_ID);
        rootId = cursor.getLong(LocalStore.MSG_INDEX_THREAD_ROOT_ID);
        int flags = LocalQuery.INSTANCE.envelopeFlagActions(cursor, LocalStore.MSG_INDEX_FLAGS,
                LocalStore.MSG_INDEX_FLAG_COLUMNS);
        for (int changed = (flags >>> 16) | (flags & 0xffff); changed != 0; changed &= changed - 1) {
            int bit = Integer.numberOfTrailingZeros(changed);
            setFlagInternal(LocalQuery.INSTANCE.flagAt(bit), (flags & (1 << bit)) != 0);
        }

        setMessagePartId(cursor.getLong(LocalStore.MSG_INDEX_MESSAGE_PART_ID));
        MimeType mimeType = MimeType.parseOrNull(cursor.getString(LocalStore.MSG_INDEX_MIME_TYPE));
        this.mimeType = mimeType != null ? mimeType.toString() : DEFAULT_MIME_TYPE;

        byte[] header = cursor.getBlob(LocalStore.MSG_INDEX_HEADER_DATA);
        if (header != null) {
            MessageHeaderParser.parse(header, this::addRawHeader);
        } else {
            Log.d(TAG, "No headers available for this message!");
        }

        headerNeedsUpdating = false;
    }

    @VisibleForTesting
    void setMessagePartId(long messagePartId) {
        this.messagePartId = messagePartId;
    }

    public long getMessagePartId() {
        return messagePartId;
    }

    @Override
    public String getMimeType() {
        return mimeType;
    }

    /* Custom version of writeTo that updates the MIME message based on localMessage
     * changes.
     */

    public PreviewType getPreviewType() {
        return previewType;
    }

    public String getPreview() {
        return preview;
    }

    @Override
    public String getSubject() {
        return subject;
    }


    @Override
    public void setSubject(String subject) {
        this.subject = subject;
        headerNeedsUpdating = true;
    }


    @Override
    public void setMessageId(String messageId) {
        mMessageId = messageId;
        headerNeedsUpdating = true;
    }

    @Override
    public void setUid(String uid) {
        super.setUid(uid);
        this.messageReference = null;
    }

    @Override
    public boolean hasAttachments() {
        return (attachmentCount > 0);
    }

    @Override
    public void setFrom(Address from) {
        this.mFrom = new Address[] { from };
        headerNeedsUpdating = true;
    }


    @Override
    public void setReplyTo(Address[] replyTo) {
        if (replyTo == null || replyTo.length == 0) {
            mReplyTo = null;
        } else {
            mReplyTo = replyTo;
        }

        headerNeedsUpdating = true;
    }

    private Address[] getAddressesOrNull(Address[] addresses) {
        if (addresses == null || addresses.length == 0) {
            return null;
        } else {
            return addresses;
        }
    }

    public void setFlagInternal(Flag flag, boolean set) throws MessagingException {
        super.setFlag(flag, set);
    }

    @Nullable
    public LocalFolder.ReaderBodyStamp getReaderBodyStamp() {
        return readerBodyStamp;
    }

    public String getLoadedDraftRevision() {
        return loadedDraftRevision;
    }

    public void setLoadedDraftRevision(String revision) {
        loadedDraftRevision = revision;
    }

    public long getDatabaseId() {
        return databaseId;
    }

    public boolean hasCachedDecryptedSubject() {
        return isSet(Flag.X_SUBJECT_DECRYPTED);
    }

    // Only individually loaded envelopes carry a cache-write witness. This is
    // not a renderer reuse token and never authorizes reading a message body.
    private SubjectSource subjectSource;

    private static final class SubjectSource {
        final SQLiteDatabase database;
        final String revision, uid, subject, messageId;
        final long root, folder;

        SubjectSource(SQLiteDatabase db, String revision, LocalMessage message) {
            database = db;
            this.revision = revision;
            uid = message.getUid();
            subject = message.getSubject();
            messageId = message.mMessageId;
            root = message.messagePartId;
            folder = message.mFolder.getDatabaseId();
        }
    }

    void sampleSubjectSource(SQLiteDatabase db, Cursor row) {
        String revision = row.getString(row.getColumnIndexOrThrow("subject_revision"));
        if (revision != null && getUid() != null && !hasCachedDecryptedSubject()) {
            subjectSource = new SubjectSource(db, revision, this);
        }
    }

    private static final class SubjectPlan {
        static final String SQL = LocalFolder.uidPlan("CACHE_SUBJECT");
    }

    public void setCachedDecryptedSubject(final String decryptedSubject) throws MessagingException {
        SubjectSource source = subjectSource;
        if (source == null || source.root != messagePartId || source.folder != mFolder.getDatabaseId() ||
                !source.uid.equals(getUid()) || !Objects.equals(source.subject, subject) ||
                !Objects.equals(source.messageId, mMessageId)) return;

        // One implicit SQLite transaction. Never signal success inside another
        // writer or a read snapshot whose eventual outcome we don't own.
        boolean committed = localStore.getDatabase().execute(false, db -> {
            if (db != source.database || db.inTransaction()) return false;
            try (android.database.sqlite.SQLiteStatement write = db.compileStatement(SubjectPlan.SQL)) {
                write.bindString(1, getAccountId().toString());
                write.bindLong(2, databaseId);
                write.bindLong(3, source.folder);
                write.bindString(4, source.uid);
                write.bindLong(5, source.root);
                write.bindString(6, source.revision);
                write.bindLong(7, uidValidity);
                write.bindString(8, source.subject);
                if (source.messageId == null) write.bindNull(9); else write.bindString(9, source.messageId);
                if (decryptedSubject == null) write.bindNull(10); else write.bindString(10, decryptedSubject);
                return write.executeUpdateDelete() == 1;
            }
        });
        if (!committed) return;
        subjectSource = null;
        super.setFlag(Flag.X_SUBJECT_DECRYPTED, true);
        this.localStore.notifyChange();
    }

    @Override
    public void setFlag(final Flag flag, final boolean set) throws MessagingException {
        localStore.getDatabase().execute(true, db -> {
            if (flag == Flag.DELETED && set) delete();
            super.setFlag(flag, set);
            StoreSql.FLAGS.change(db, getFlagMask(), databaseId);
            return null;
        });
        this.localStore.notifyChange();
    }

    /** Hides a superseded revision without removing MIME data needed by in-flight upload or rollback. */
    public void markDraftSuperseded() throws MessagingException {
        localStore.getDatabase().execute(false, db -> {
            StoreSql.SUPERSEDE.change(db, databaseId);
            return null;
        });
        localStore.notifyChange();
    }

    /*
     * If a message is being marked as deleted we want to clear out its content. Delete will not actually remove the
     * row since we need to retain the UID for synchronization purposes.
     */
    public void delete() throws MessagingException {
        localStore.getDatabase().execute(true, db -> {
            mFolder.detach(db, this, true);
            return null;
        });
        localStore.notifyChange();
    }

    public void debugClearLocalData() throws MessagingException {
        if (!BuildConfig.FEATURE_DEBUG) {
            throw new AssertionError("method must only be used in developer mode!");
        }

        localStore.getDatabase().execute(true, db -> {
            mFolder.detach(db, this, false);
            setFlag(Flag.X_DOWNLOADED_FULL, false);
            setFlag(Flag.X_DOWNLOADED_PARTIAL, false);
            return null;
        });
        localStore.notifyChange();
    }

    /*
     * Completely remove a message from the local database
     *
     * TODO: document how this updates the thread structure
     */
    @Override
    public void destroy() throws MessagingException {
        getFolder().destroyMessage(this);
    }

    public long getThreadId() {
        return threadId;
    }

    public long getRootId() {
        return rootId;
    }

    @Override
    public AccountId getAccountId() {
        return localStore.getAccountId();
    }

    public MessageReference makeMessageReference() {
        if (messageReference == null) {
            AccountId accountId = getFolder().getAccountId();
            long folderId = getFolder().getDatabaseId();
            messageReference = new MessageReference(accountId, folderId, mUid);
        }
        return messageReference;
    }

    public LocalFolder getFolder() {
        return mFolder;
    }

    @Override
    public void writeTo(OutputStream out) throws IOException, MessagingException {
        if (headerNeedsUpdating) {
            updateHeader();
        }

        super.writeTo(out);
    }

    private void updateHeader() {
        super.setSubject(subject);
        super.setReplyTo(mReplyTo);

        setRecipients("To", mTo);
        setRecipients("CC", mCc);
        setRecipients("BCC", mBcc);

        if (mFrom != null && mFrom.length > 0) {
            super.setFrom(mFrom[0]);
        }

        if (mMessageId != null) {
            super.setMessageId(mMessageId);
        }

        headerNeedsUpdating = false;
    }

    private void setRecipients(String headerName, Address[] addresses) {
        if (addresses == null || addresses.length == 0) {
            removeHeader(headerName);
        } else {
            String headerValue = AddressHeaderBuilder.createHeaderValue(addresses);
            setHeader(headerName, headerValue);
        }
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (o == null || getClass() != o.getClass()) {
            return false;
        }

        LocalMessage other = (LocalMessage) o;
        return Objects.equals(mUid, other.mUid) &&
                Objects.equals(mFolder, other.mFolder) &&
                Objects.equals(getAccountId(), other.getAccountId());
    }

    @Override
    public int hashCode() {
        final int MULTIPLIER = 31;

        int result = 1;
        final AccountId accountId = getAccountId();
        result = MULTIPLIER * result + (accountId != null ? accountId.hashCode() : 0);
        result = MULTIPLIER * result + (mFolder != null ? mFolder.hashCode() : 0);
        result = MULTIPLIER * result + mUid.hashCode();
        return result;
    }

}
