package app.smallthings.email.legacy.provider;


import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.UUID;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BooleanSupplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import android.content.Context;
import android.net.Uri;
import androidx.annotation.VisibleForTesting;
import androidx.annotation.WorkerThread;
import androidx.core.content.FileProvider;
import app.smallthings.email.legacy.logging.Log;

import org.apache.commons.io.IOUtils;


public class AttachmentTempFileProvider extends FileProvider {
    private static final String TAG = "AttachmentTempFileProvider";

    private static final String CACHE_DIRECTORY = "temp";
    private static final ReentrantLock copyLock = new ReentrantLock();
    private static final Pattern PENDING = Pattern.compile("attachment-(-?[0-9]{1,20})\\.pending");
    private static final Pattern EXPIRED_ID = Pattern.compile("expired-preview:(-?[0-9]{1,20}):[0-9a-f-]{36}");

    private static volatile File activeCopy;
    private static final TemporaryFileCleanup cleanup = new TemporaryFileCleanup(TAG, CACHE_DIRECTORY, name -> {
        File writing = activeCopy;
        return writing != null && name.equals(writing.getName());
    });
    private static String AUTHORITY;

    public static File existingCacheDirectory(File cache) {
        return new File(cache, CACHE_DIRECTORY);
    }

    @Override
    public boolean onCreate() {
        String packageName = getContext().getPackageName();
        AUTHORITY = packageName + ".tempfileprovider";
        return true;
    }

    @WorkerThread
    public static Uri createTempUriForContentUri(Context context, Uri uri, String displayName) throws IOException {
        Context applicationContext = context.getApplicationContext();

        File tempFile = stageAttachmentCopy(context, uri, getTempFileDirectory(applicationContext));
        Uri tempFileUri = FileProvider.getUriForFile(context, AUTHORITY, tempFile, displayName);

        cleanup.fileCreated(applicationContext);

        return tempFileUri;
    }

    @VisibleForTesting
    static File stageAttachmentCopy(Context context, Uri uri, File directory) throws IOException {
        copyLock.lock();
        try {
            File staged = File.createTempFile("attachment-", ".pending", directory);
            // Part IDs can be reused after deletion, so every view gets an independent snapshot of its source.
            File complete = new File(directory, "complete-" + staged.getName().replace(".pending", ""));
            activeCopy = staged;
            try {
                try (InputStream input = context.getContentResolver().openInputStream(uri)) {
                    if (input == null) throw new IOException("Attachment content unavailable");
                    try (FileOutputStream output = new FileOutputStream(staged)) {
                        IOUtils.copy(input, output);
                    }
                }
                if (complete.exists() || !staged.renameTo(complete)) {
                    throw new IOException("Could not install temporary attachment");
                }
                return complete;
            } finally {
                staged.delete();
                activeCopy = null;
            }
        } finally {
            copyLock.unlock();
        }
    }

    /** Completed copies may have outstanding URI grants. Only an unpublished staging leaf is eligible. */
    @WorkerThread
    public static String expiredCopyId(File cache, String name, BasicFileAttributes listed) {
        Matcher pending = PENDING.matcher(name);
        if (!pending.matches() || !copyLock.tryLock()) return null;
        try {
            return cleanup.withChildren(cache, null, null, directory -> {
                Path leaf = cache.toPath().getFileSystem().getPath(name);
                String presented = expiredId(name, pending.group(1), listed);
                if (presented == null) return null;
                String current = expiredId(name, pending.group(1), TemporaryFileCleanup.attributes(directory, leaf));
                return presented.equals(current) ? presented : null;
            });
        } finally {
            copyLock.unlock();
        }
    }

    @WorkerThread
    public static boolean removeExpiredCopy(File cache, String id) {
        return removeExpiredCopy(cache, id, () -> true);
    }

    @WorkerThread
    public static boolean removeExpiredCopy(File cache, String id, BooleanSupplier stillAllowed) {
        Matcher token = EXPIRED_ID.matcher(id);
        if (!token.matches() || !copyLock.tryLock()) return false;
        try {
            String serial = token.group(1);
            String name = "attachment-" + serial + ".pending";
            return cleanup.withChildren(cache, false, false, directory -> {
                Path leaf = cache.toPath().getFileSystem().getPath(name);
                if (!id.equals(expiredId(name, serial, TemporaryFileCleanup.attributes(directory, leaf))) ||
                        !stillAllowed.getAsBoolean()) return false;
                directory.deleteFile(leaf);
                return true;
            });
        } finally {
            copyLock.unlock();
        }
    }

    private static String expiredId(String name, String serial, BasicFileAttributes stat) {
        File writing = activeCopy;
        if ((writing != null && name.equals(writing.getName())) || !stat.isRegularFile() || stat.fileKey() == null ||
                stat.lastModifiedTime().toMillis() >= System.currentTimeMillis() - TemporaryFileCleanup.MINIMUM_AGE_MS) {
            return null;
        }
        // The provider rechecks this identity immediately before unlinking under the writer lock.
        String snapshot = stat.fileKey() + "|" + stat.creationTime() + "|" + stat.lastModifiedTime() + "|" + stat.size();
        return "expired-preview:" + serial + ":" + UUID.nameUUIDFromBytes(snapshot.getBytes(StandardCharsets.UTF_8));
    }

    public static Uri getMimeTypeUri(Uri contentUri, String mimeType) {
        if (!AUTHORITY.equals(contentUri.getAuthority())) {
            throw new IllegalArgumentException("Can only call this method for URIs within this authority!");
        }
        if (contentUri.getQueryParameter("mime_type") != null) {
            throw new IllegalArgumentException("Can only call this method for not yet typed URIs!");
        }
        return contentUri.buildUpon().appendQueryParameter("mime_type", mimeType).build();
    }

    public static boolean deleteOldTemporaryFiles(Context context) {
        return cleanup.sweep(context);
    }

    private static File getTempFileDirectory(Context context) {
        File directory = new File(context.getCacheDir(), CACHE_DIRECTORY);
        if (!directory.exists()) {
            if (!directory.mkdir()) {
                Log.e(TAG, "Error creating directory: %s", directory.getAbsolutePath());
            }
        }

        return directory;
    }


    @Override
    public String getType(Uri uri) {
        return uri.getQueryParameter("mime_type");
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException();
    }

    @Override
    public void onTrimMemory(int level) {
        if (level < TRIM_MEMORY_COMPLETE) {
            return;
        }
        final Context context = getContext();
        if (context == null) {
            return;
        }

        cleanup.schedule(context.getApplicationContext(), null);
    }
}
