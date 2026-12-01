package app.smallthings.email.legacy.provider;


import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;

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
    private static final Object tempFileWriteMonitor = new Object();

    private static volatile File activeCopy;
    private static final TemporaryFileCleanup cleanup = new TemporaryFileCleanup(TAG, CACHE_DIRECTORY, name -> {
        File writing = activeCopy;
        return writing != null && name.equals(writing.getName());
    });
    private static String AUTHORITY;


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
        synchronized (tempFileWriteMonitor) {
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
        }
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
