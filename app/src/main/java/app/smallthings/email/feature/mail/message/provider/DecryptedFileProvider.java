package app.smallthings.email.legacy.provider;


import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;

import android.content.Context;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.FileProvider;
import android.text.TextUtils;

import app.smallthings.email.legacy.logging.Log;

import app.smallthings.email.legacy.mailstore.util.FileFactory;
import app.smallthings.email.legacy.mail.internet.MimeUtility;
import org.apache.james.mime4j.util.MimeUtil;
import org.openintents.openpgp.util.ParcelFileDescriptorUtil;


public class DecryptedFileProvider extends FileProvider {
    private static final String TAG = "DecryptedFileProvider";

    private static final String DECRYPTED_CACHE_DIRECTORY = "decrypted";

    private static final TemporaryFileCleanup cleanup = new TemporaryFileCleanup(TAG, DECRYPTED_CACHE_DIRECTORY, name -> false);
    private static String AUTHORITY;


    @Override
    public boolean onCreate() {
        String packageName = getContext().getPackageName();
        AUTHORITY = packageName + ".decryptedfileprovider";
        return true;
    }

    public static FileFactory getFileFactory(Context context) {
        final Context applicationContext = context.getApplicationContext();

        return new FileFactory() {
            @Override
            public File createFile() throws IOException {
                File file = File.createTempFile("decrypted-", null, getDecryptedTempDirectory(applicationContext));
                cleanup.fileCreated(applicationContext);
                return file;
            }
        };
    }

    @Nullable
    public static Uri getUriForProvidedFile(@NonNull Context context, File file,
            @Nullable String encoding, @Nullable String mimeType) {
        try {
            Uri.Builder uriBuilder = FileProvider.getUriForFile(context, AUTHORITY, file).buildUpon();
            if (mimeType != null) {
                uriBuilder.appendQueryParameter("mime_type", mimeType);
            }
            if (encoding != null) {
                uriBuilder.appendQueryParameter("encoding", encoding);
            }
            return uriBuilder.build();
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    public static boolean deleteOldTemporaryFiles(Context context) {
        return cleanup.sweep(context);
    }

    private static File getDecryptedTempDirectory(Context context) {
        File directory = new File(context.getCacheDir(), DECRYPTED_CACHE_DIRECTORY);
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
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        ParcelFileDescriptor pfd = super.openFile(uri, "r");

        InputStream decodedInputStream;
        String encoding = uri.getQueryParameter("encoding");
        if (MimeUtil.isBase64Encoding(encoding)) {
            InputStream inputStream = new ParcelFileDescriptor.AutoCloseInputStream(pfd);
            decodedInputStream = MimeUtility.decodeTransfer(inputStream, true);
        } else if (MimeUtil.isQuotedPrintableEncoded(encoding)) {
            InputStream inputStream = new ParcelFileDescriptor.AutoCloseInputStream(pfd);
            decodedInputStream = MimeUtility.decodeTransfer(inputStream, false);
        } else { // no or unknown encoding
            if (!TextUtils.isEmpty(encoding)) {
                Log.e(TAG, "unsupported encoding, returning raw stream");
            }
            return pfd;
        }

        try {
            return ParcelFileDescriptorUtil.pipeFrom(decodedInputStream);
        } catch (IOException e) {
            try {
                decodedInputStream.close();
            } catch (IOException closeError) {
                e.addSuppressed(closeError);
            }
            FileNotFoundException failure = new FileNotFoundException();
            failure.initCause(e);
            throw failure;
        }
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
