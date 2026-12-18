package app.smallthings.email.legacy.mail.internet;


import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

import app.smallthings.email.core.common.exception.MessagingException;
import app.smallthings.email.legacy.mail.filter.Base64OutputStream;
import app.smallthings.email.legacy.logging.Log;
import org.apache.commons.io.IOUtils;
import app.smallthings.email.legacy.mail.filter.SignSafeOutputStream;
import org.apache.james.mime4j.util.MimeUtil;


/**
 * A Body that is backed by a temp file. The Body exposes a getOutputStream method that allows
 * the user to write to the temp file. After the write the body is available via getInputStream
 * and writeTo one time. After writeTo is called, or the InputStream returned from
 * getInputStream is closed the file is deleted and the Body should be considered disposed of.
 */
public class BinaryTempFileBody implements RawDataBody, SizeAware {
    private static final String TAG = "BinaryTempFileBody";

    private static File mTempDirectory;

    private File mFile;

    String mEncoding = null;

    public static void setTempDirectory(File tempDirectory) {
        mTempDirectory = tempDirectory;
    }

    public static File getTempDirectory() {
        return mTempDirectory;
    }

    @Override
    public String getEncoding() {
        return mEncoding;
    }

    public void setEncoding(String encoding) throws MessagingException {
        if (mEncoding != null && mEncoding.equalsIgnoreCase(encoding)) {
            return;
        }

        // The encoding changed, so we need to convert the message
        if (!MimeUtil.ENC_8BIT.equalsIgnoreCase(mEncoding)) {
            throw new RuntimeException("Can't convert from encoding: " + mEncoding);
        }

        boolean quoted = MimeUtil.ENC_QUOTED_PRINTABLE.equals(encoding);
        if (!quoted && !MimeUtil.ENC_BASE64.equals(encoding)) {
            throw new RuntimeException("Target encoding not supported: " + encoding);
        }

        // A failed final encoder write must neither delete the original body
        // nor silently publish a truncated replacement.
        File original = mFile;
        try {
            File replacement = File.createTempFile("body", null, mTempDirectory);
            try (InputStream in = new FileInputStream(original);
                 OutputStream out = new FileOutputStream(replacement);
                 OutputStream encoded = quoted ? SignSafeOutputStream.quoted(out, false)
                         : new Base64OutputStream(out)) {
                IOUtils.copy(in, encoded);
            } catch (IOException | RuntimeException | Error failure) {
                if (!replacement.delete()) replacement.deleteOnExit();
                throw failure;
            }
            mFile = replacement;
            mEncoding = encoding;
            if (!original.delete()) original.deleteOnExit();
        } catch (IOException e) {
            throw new MessagingException("Unable to convert body", e);
        }
    }

    public BinaryTempFileBody(String encoding) {
        if (mTempDirectory == null) {
            throw new RuntimeException("setTempDirectory has not been called on BinaryTempFileBody!");
        }

        mEncoding = encoding;
    }

    public OutputStream getOutputStream() throws IOException {
        mFile = File.createTempFile("body", null, mTempDirectory);
        mFile.deleteOnExit();
        return new FileOutputStream(mFile);
    }

    public InputStream getInputStream() throws MessagingException {
        try {
            File file = mFile;
            return new BinaryTempFileBodyInputStream(new FileInputStream(file), file);
        } catch (IOException ioe) {
            throw new MessagingException("Unable to open body", ioe);
        }
    }

    public void writeTo(OutputStream out) throws IOException, MessagingException {
        InputStream in = getInputStream();
        try {
            IOUtils.copy(in, out);
        } finally {
            IOUtils.closeQuietly(in);
        }
    }

    @Override
    public long getSize() {
        return mFile.length();
    }

    public File getFile() {
        return mFile;
    }

    class BinaryTempFileBodyInputStream extends FilterInputStream {
        private final File opened;

        BinaryTempFileBodyInputStream(InputStream in, File opened) {
            super(in);
            this.opened = opened;
        }

        @Override
        public void close() throws IOException {
            try {
                super.close();
            } finally {
                Log.d(TAG, "Deleting temporary binary file: %s", opened.getName());
                boolean fileSuccessfullyDeleted = opened.delete();
                if (!fileSuccessfullyDeleted) {
                    Log.i(TAG, "Failed to delete temporary binary file: %s", opened.getName());
                }
            }
        }

        public void closeWithoutDeleting() throws IOException {
            super.close();
        }
    }
}
