package app.smallthings.email.legacy.mailstore;

import app.smallthings.email.compat.html.cleaner.ReaderHtmlCache;


import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.Date;
import java.util.EnumSet;
import java.util.Objects;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import app.smallthings.email.compat.legacy.message.controller.MessageReference;
import app.smallthings.email.android.BuildConfig;
import app.smallthings.email.legacy.mail.Address;
import app.smallthings.email.core.android.account.LegacyAccount;
import app.smallthings.email.core.common.mail.Flag;
import app.smallthings.email.core.common.exception.MessagingException;
import app.smallthings.email.legacy.mail.MimeType;
import app.smallthings.email.legacy.mail.internet.AddressHeaderBuilder;
import app.smallthings.email.legacy.mail.internet.MimeMessage;
import app.smallthings.email.legacy.mail.message.MessageHeaderParser;
import app.smallthings.email.legacy.mailstore.LockableDatabase.DbCallback;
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
        final String subject = cursor.getString(LocalStore.MSG_INDEX_SUBJECT);
        this.setSubject(subject == null ? "" : subject);

        Address[] from = Address.unpack(cursor.getString(LocalStore.MSG_INDEX_SENDER_LIST));
        if (from.length > 0) {
            this.setFrom(from[0]);
        }
        this.setInternalSentDate(new Date(cursor.getLong(LocalStore.MSG_INDEX_DATE)));
        this.setUid(cursor.getString(LocalStore.MSG_INDEX_UID));
        String flagList = cursor.getString(LocalStore.MSG_INDEX_FLAGS);
        if (flagList != null && flagList.length() > 0) {
            String[] flags = flagList.split(",");

            for (String flag : flags) {
                try {
                    this.setFlagInternal(Flag.valueOf(flag), true);
                }

                catch (Exception e) {
                    if (!"X_BAD_FLAG".equals(flag)) {
                        Log.w(TAG, "Unable to parse flag %s", flag);
                    }
                }
            }
        }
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

        String previewTypeString = cursor.getType(LocalStore.MSG_INDEX_PREVIEW_TYPE) == Cursor.FIELD_TYPE_STRING
                ? cursor.getString(LocalStore.MSG_INDEX_PREVIEW_TYPE) : null;
        previewType = PreviewType.fromDatabaseValue(previewTypeString);
        if (previewType == PreviewType.TEXT && cursor.getType(LocalStore.MSG_INDEX_PREVIEW) != Cursor.FIELD_TYPE_STRING) {
            previewType = PreviewType.ERROR;
        }
        if (previewType == PreviewType.TEXT) {
            preview = cursor.getString(LocalStore.MSG_INDEX_PREVIEW);
        } else {
            preview = "";
        }

        if (this.mFolder == null) {
            final LocalFolder f = new LocalFolder(this.localStore,
                cursor.getInt(LocalStore.MSG_INDEX_FOLDER_ID),
                generalSettingsManager,
                localMessageUidPrefixProvider);
            f.open();
            this.mFolder = f;
        }

        threadId = (cursor.isNull(LocalStore.MSG_INDEX_THREAD_ID)) ? -1 : cursor.getLong(LocalStore.MSG_INDEX_THREAD_ID);
        rootId = (cursor.isNull(LocalStore.MSG_INDEX_THREAD_ROOT_ID)) ? -1 : cursor.getLong(LocalStore.MSG_INDEX_THREAD_ROOT_ID);

        boolean deleted = (cursor.getInt(LocalStore.MSG_INDEX_FLAG_DELETED) == 1);
        boolean read = (cursor.getInt(LocalStore.MSG_INDEX_FLAG_READ) == 1);
        boolean flagged = (cursor.getInt(LocalStore.MSG_INDEX_FLAG_FLAGGED) == 1);
        boolean answered = (cursor.getInt(LocalStore.MSG_INDEX_FLAG_ANSWERED) == 1);
        boolean forwarded = (cursor.getInt(LocalStore.MSG_INDEX_FLAG_FORWARDED) == 1);

        setFlagInternal(Flag.DELETED, deleted);
        setFlagInternal(Flag.SEEN, read);
        setFlagInternal(Flag.FLAGGED, flagged);
        setFlagInternal(Flag.ANSWERED, answered);
        setFlagInternal(Flag.FORWARDED, forwarded);

        setMessagePartId(cursor.getLong(LocalStore.MSG_INDEX_MESSAGE_PART_ID));
        MimeType mimeType = MimeType.parseOrNull(cursor.getString(LocalStore.MSG_INDEX_MIME_TYPE));
        this.mimeType = mimeType != null ? mimeType.toString() : DEFAULT_MIME_TYPE;

        byte[] header = cursor.getBlob(LocalStore.MSG_INDEX_HEADER_DATA);
        if (header != null) {
            MessageHeaderParser.parse(new ByteArrayInputStream(header), this::addRawHeader);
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

    public void setCachedDecryptedSubject(final String decryptedSubject) throws MessagingException {
        int updatedRows = this.localStore.getDatabase().execute(true, db -> {
            EnumSet<Flag> cachedFlags = EnumSet.of(Flag.X_SUBJECT_DECRYPTED);
            cachedFlags.addAll(getFlags());
            ContentValues cv = new ContentValues();
            cv.put("subject", decryptedSubject);
            cv.put("flags", LocalStore.serializeFlags(cachedFlags));
            return db.update("messages", cv, "id = ?", new String[] { Long.toString(databaseId) });
        });
        if (updatedRows == 0) return;
        super.setFlag(Flag.X_SUBJECT_DECRYPTED, true);
        this.localStore.notifyChange();
    }

    @Override
    public void setFlag(final Flag flag, final boolean set) throws MessagingException {
        this.localStore.getDatabase().execute(true, new DbCallback<Void>() {
            @Override
            public Void doDbWork(final SQLiteDatabase db) throws MessagingException {
                if (flag == Flag.DELETED && set) {
                    delete();
                }

                LocalMessage.super.setFlag(flag, set);

                /*
                 * Set the flags on the message.
                 */
                ContentValues cv = new ContentValues();
                cv.put("flags", LocalStore.serializeFlags(getFlags()));
                cv.put("read", isSet(Flag.SEEN) ? 1 : 0);
                cv.put("flagged", isSet(Flag.FLAGGED) ? 1 : 0);
                cv.put("answered", isSet(Flag.ANSWERED) ? 1 : 0);
                cv.put("forwarded", isSet(Flag.FORWARDED) ? 1 : 0);

                db.update("messages", cv, "id = ?", new String[] { Long.toString(databaseId) });

                return null;
            }
        });

        this.localStore.notifyChange();
    }

    /** Hides a superseded revision without removing MIME data needed by in-flight upload or rollback. */
    public void markDraftSuperseded() throws MessagingException {
        localStore.getDatabase().execute(false, db -> {
            ContentValues values = new ContentValues();
            values.put("deleted", 1);
            db.update("messages", values, "id = ?", new String[] { Long.toString(databaseId) });
            return null;
        });
        localStore.notifyChange();
    }

    /*
     * If a message is being marked as deleted we want to clear out its content. Delete will not actually remove the
     * row since we need to retain the UID for synchronization purposes.
     */
    public void delete() throws MessagingException {
        localStore.getDatabase().execute(true, new DbCallback<Void>() {
            @Override
            public Void doDbWork(final SQLiteDatabase db) throws MessagingException {
                ContentValues cv = new ContentValues();
                cv.put("deleted", 1);
                cv.put("preview_type", PreviewType.NONE.databaseValue);
                cv.put("read", 0);
                cv.put("flagged", 0);
                cv.put("answered", 0);
                cv.put("forwarded", 0);
                cv.putNull("subject");
                cv.putNull("sender_list");
                cv.putNull("date");
                cv.putNull("to_list");
                cv.putNull("cc_list");
                cv.putNull("bcc_list");
                cv.putNull("preview");
                cv.putNull("reply_to_list");
                cv.putNull("message_part_id");
                cv.putNull("flags");
                cv.putNull("attachment_count");
                cv.putNull("internal_date");
                cv.putNull("mime_type");
                cv.putNull("encryption_type");

                db.update("messages", cv, "id = ?", new String[] { Long.toString(databaseId) });

                mFolder.deleteMessagePartsAndRetireFiles(messagePartId);

                getFolder().deleteFulltextIndexEntry(db, databaseId);

                return null;
            }
        });

        localStore.notifyChange();
    }

    public void debugClearLocalData() throws MessagingException {
        if (!BuildConfig.FEATURE_DEBUG) {
            throw new AssertionError("method must only be used in developer mode!");
        }

        localStore.getDatabase().execute(true, new DbCallback<Void>() {
            @Override
            public Void doDbWork(final SQLiteDatabase db) throws MessagingException {
                ContentValues cv = new ContentValues();
                cv.putNull("message_part_id");

                db.update("messages", cv, "id = ?", new String[] { Long.toString(databaseId) });

                mFolder.deleteMessagePartsAndRetireFiles(messagePartId);

                setFlag(Flag.X_DOWNLOADED_FULL, false);
                setFlag(Flag.X_DOWNLOADED_PARTIAL, false);

                return null;
            }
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
