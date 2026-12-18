package app.smallthings.email.legacy.activity.loader;


import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;

import android.content.ContentResolver;
import android.content.Context;
import androidx.loader.content.AsyncTaskLoader;

import app.smallthings.email.legacy.activity.misc.Attachment;
import app.smallthings.email.legacy.message.Attachment.LoadingState;
import de.cketti.safecontentresolver.SafeContentResolver;
import org.apache.commons.io.IOUtils;
import app.smallthings.email.legacy.logging.Log;

/**
 * Loader to fetch the content of an attachment.
 *
 * This will copy the data to a temporary file in our app's cache directory.
 */
public class AttachmentContentLoader extends AsyncTaskLoader<Attachment> {
    private static final String TAG = "AttachmentContentLoader";

    private static final String FILENAME_PREFIX = "attachment";


    private final Attachment sourceAttachment;
    private Attachment cachedResultAttachment;


    public AttachmentContentLoader(Context context, Attachment attachment) {
        super(context);
        if (attachment.getState() != LoadingState.METADATA) {
            throw new IllegalArgumentException("Attachment provided to content loader must be in METADATA state");
        }

        sourceAttachment = attachment;
    }

    public boolean matches(Attachment saved) { return sourceAttachment.sameRequest(saved); }

    @Override
    protected void onStartLoading() {
        if (cachedResultAttachment != null) {
            deliverResult(cachedResultAttachment);
        }

        if (takeContentChanged() || cachedResultAttachment == null) {
            forceLoad();
        }
    }

    @Override
    public Attachment loadInBackground() {
        Context context = getContext();

        File scratch = null;
        try {
            Log.v(TAG, "Saving attachment to temporary storage");

            InputStream in;

            if (sourceAttachment.isInternalAttachment()) {
                ContentResolver unsafeContentResolver = context.getContentResolver();
                in = unsafeContentResolver.openInputStream(sourceAttachment.uri);
            } else {
                SafeContentResolver safeContentResolver = SafeContentResolver.newInstance(context);
                in = safeContentResolver.openInputStream(sourceAttachment.uri);
            }
            if (in == null) {
                Log.w(TAG, "Error opening attachment for reading");

                cachedResultAttachment = sourceAttachment.deriveWithLoadCancelled();
                return cachedResultAttachment;
            }

            try (InputStream source = in) {
                scratch = File.createTempFile(FILENAME_PREFIX, null, context.getCacheDir());
                try (FileOutputStream out = new FileOutputStream(scratch)) {
                    IOUtils.copy(source, out);
                }
            }

            scratch.deleteOnExit();
            cachedResultAttachment = sourceAttachment.deriveWithLoadComplete(scratch.getAbsolutePath());
            scratch = null; // The completed attachment now owns its file.
            return cachedResultAttachment;
        } catch (Exception e) {
            Log.e(TAG, "Error saving attachment");
        } finally {
            if (scratch != null && !scratch.delete()) {
                Log.w(TAG, "Could not remove incomplete attachment copy");
            }
        }

        cachedResultAttachment = sourceAttachment.deriveWithLoadCancelled();
        return cachedResultAttachment;
    }
}
