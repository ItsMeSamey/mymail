package app.smallthings.email.legacy.provider;


import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.OutputStream;
import java.util.List;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;

import app.smallthings.email.compat.legacy.di.DI;
import app.smallthings.email.legacy.helper.MimeTypeUtil;
import app.smallthings.email.legacy.mailstore.LocalStoreProvider;
import app.smallthings.email.feature.account.AccountId;
import app.smallthings.email.feature.account.AccountIdFactory;
import app.smallthings.email.legacy.logging.Log;
import app.smallthings.email.core.common.exception.MessagingException;
import app.smallthings.email.legacy.mailstore.LocalStore;
import app.smallthings.email.legacy.mailstore.LocalStore.AttachmentInfo;


/**
 * A simple ContentProvider that allows file access to attachments.
 */
public class AttachmentProvider extends ContentProvider {
    private static final String TAG = "AttachmentProvider";

    public static Uri CONTENT_URI;

    private static final String[] DEFAULT_PROJECTION = new String[] {
            AttachmentProviderColumns._ID,
            AttachmentProviderColumns.DATA,
    };

    public static class AttachmentProviderColumns {
        public static final String _ID = "_id";
        public static final String DATA = "_data";
        public static final String DISPLAY_NAME = "_display_name";
        public static final String SIZE = "_size";
    }


    public static Uri getAttachmentUri(AccountId accountId, long id) {
        return CONTENT_URI.buildUpon()
                .appendPath(accountId.toString())
                .appendPath(Long.toString(id))
                .build();
    }

    @Override
    public boolean onCreate() {
        String packageName = getContext().getPackageName();
        String authority = packageName + ".attachmentprovider";
        CONTENT_URI = Uri.parse("content://" + authority);

        return true;
    }

    @Override
    public String getType(@NonNull Uri uri) {
        List<String> segments = uri.getPathSegments();
        AccountId accountId = parseAccountId(segments);
        if (accountId == null || segments.size() < 2) {
            return MimeTypeUtil.DEFAULT_ATTACHMENT_MIME_TYPE;
        }
        String id = segments.get(1);
        String mimeType = (segments.size() < 3) ? null : segments.get(2);

        return getType(accountId, id, mimeType);
    }

    @Override
    public ParcelFileDescriptor openFile(@NonNull Uri uri, @NonNull String mode) throws FileNotFoundException {
        List<String> segments = uri.getPathSegments();
        AccountId accountId = parseAccountId(segments);
        if (accountId == null || segments.size() < 2) {
            throw new FileNotFoundException("Attachment missing or cannot be opened!");
        }
        String attachmentId = segments.get(1);

        ParcelFileDescriptor parcelFileDescriptor = openAttachment(accountId, attachmentId);
        if (parcelFileDescriptor == null) {
            throw new FileNotFoundException("Attachment missing or cannot be opened!");
        }
        return parcelFileDescriptor;
    }

    @Override
    public Cursor query(@NonNull Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {

        String[] columnNames = (projection == null) ? DEFAULT_PROJECTION : projection;

        List<String> segments = uri.getPathSegments();
        AccountId accountId = parseAccountId(segments);
        if (accountId == null || segments.size() < 2) {
            return null;
        }
        String id = segments.get(1);

        final AttachmentInfo attachmentInfo;
        try {
            attachmentInfo = DI.get(LocalStoreProvider.class).getInstance(accountId).getAttachmentInfo(id);
        } catch (MessagingException e) {
            Log.e(TAG, e, "Unable to retrieve attachment info from local store for ID: %s", id);
            return null;
        }

        if (attachmentInfo == null) {
            Log.d(TAG, "No attachment info for ID: %s", id);
            return null;
        }

        MatrixCursor ret = new MatrixCursor(columnNames);
        Object[] values = new Object[columnNames.length];
        for (int i = 0, count = columnNames.length; i < count; i++) {
            String column = columnNames[i];
            if (AttachmentProviderColumns._ID.equals(column)) {
                values[i] = id;
            } else if (AttachmentProviderColumns.DATA.equals(column)) {
                values[i] = uri.toString();
            } else if (AttachmentProviderColumns.DISPLAY_NAME.equals(column)) {
                values[i] = attachmentInfo.name;
            } else if (AttachmentProviderColumns.SIZE.equals(column)) {
                values[i] = attachmentInfo.size;
            }
        }
        ret.addRow(values);
        return ret;
    }

    @Override
    public int update(@NonNull Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException();
    }

    @Override
    public int delete(@NonNull Uri uri, String arg1, String[] arg2) {
        throw new UnsupportedOperationException();
    }

    @Override
    public Uri insert(@NonNull Uri uri, ContentValues values) {
        throw new UnsupportedOperationException();
    }

    @Nullable
    private AccountId parseAccountId(List<String> segments) {
        if (segments.isEmpty()) {
            return null;
        }

        try {
            return AccountIdFactory.INSTANCE.of(segments.get(0));
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private String getType(AccountId accountId, String id, String mimeType) {
        String type;

        try {
            final LocalStore localStore = DI.get(LocalStoreProvider.class).getInstance(accountId);

            AttachmentInfo attachmentInfo = localStore.getAttachmentInfo(id);
            if (mimeType != null) {
                type = mimeType;
            } else if (attachmentInfo != null && attachmentInfo.type != null) {
                type = attachmentInfo.type;
            } else {
                type = MimeTypeUtil.DEFAULT_ATTACHMENT_MIME_TYPE;
            }
        } catch (MessagingException e) {
            Log.e(TAG, e, "Unable to retrieve LocalStore for %s", accountId);
            type = MimeTypeUtil.DEFAULT_ATTACHMENT_MIME_TYPE;
        }

        return type;
    }

    @Nullable
    private ParcelFileDescriptor openAttachment(AccountId accountId, String attachmentId) {
        try {
            LocalStore localStore = DI.get(LocalStoreProvider.class).getInstance(accountId);
            return openAttachmentPipe(localStore, attachmentId);
        } catch (MessagingException | IOException e) {
            Log.e(TAG, "Unable to open attachment data");
            return null;
        }
    }

    @VisibleForTesting
    static ParcelFileDescriptor openAttachmentPipe(LocalStore localStore, String attachmentId) throws IOException {
        ParcelFileDescriptor[] pipe = ParcelFileDescriptor.createReliablePipe();
        boolean started = false;
        try {
            Thread worker = new Thread(() -> streamAttachment(localStore, attachmentId, pipe[1]), "Attachment stream");
            worker.setDaemon(true);
            worker.start();
            started = true;
            return pipe[0];
        } finally {
            if (!started) {
                try {
                    pipe[0].close();
                } finally {
                    pipe[1].close();
                }
            }
        }
    }

    private static void streamAttachment(LocalStore localStore, String attachmentId, ParcelFileDescriptor writer) {
        try (OutputStream output = new ParcelFileDescriptor.AutoCloseOutputStream(writer)) {
            try {
                localStore.writeAttachmentDataToOutputStream(attachmentId, output);
            } catch (IOException | RuntimeException e) {
                // A normal EOF would let a partial copy be published to a viewer.
                writer.closeWithError("Attachment data unavailable");
            }
        } catch (IOException ignored) {
            // The reader can close early when it is no longer interested in the attachment.
        }
    }
}
