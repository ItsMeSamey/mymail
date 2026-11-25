package app.smallthings.email.legacy.mailstore;


import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;

import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import app.smallthings.email.legacy.logging.Log;

import app.smallthings.email.core.common.exception.MessagingException;
import app.smallthings.email.legacy.mail.internet.RawDataBody;
import app.smallthings.email.legacy.mail.internet.SizeAware;
import app.smallthings.email.legacy.mailstore.util.DeferredFileOutputStream;
import app.smallthings.email.legacy.mailstore.util.FileFactory;
import org.apache.commons.io.IOUtils;


/** This is a body where the data is memory-backed at first and switches to file-backed if it gets larger.
 * @see FileFactory
 */
public class DeferredFileBody implements RawDataBody, SizeAware {
    private static final String TAG = "DeferredFileBody";

    public static final int DEFAULT_MEMORY_BACKED_THRESHOLD = 1024 * 8;


    private final FileFactory fileFactory;
    private final String encoding;
    private final int memoryBackedThreshold;

    @Nullable
    private byte[] data;
    private File file;
    private long fileSize;


    public DeferredFileBody(FileFactory fileFactory, String transferEncoding) {
        this(DEFAULT_MEMORY_BACKED_THRESHOLD, fileFactory, transferEncoding);
    }

    @VisibleForTesting
    DeferredFileBody(int memoryBackedThreshold, FileFactory fileFactory,
            String transferEncoding) {
        this.fileFactory = fileFactory;
        this.memoryBackedThreshold = memoryBackedThreshold;
        this.encoding = transferEncoding;
    }

    public OutputStream getOutputStream() throws IOException {
        return new DeferredFileOutputStream(memoryBackedThreshold, fileFactory) {
            private boolean closed;

            @Override
            public void close() throws IOException {
                if (closed) {
                    return;
                }
                super.close();

                synchronized (DeferredFileBody.this) {
                    if (isThresholdExceeded()) {
                        file = getFile();
                        fileSize = file.length();
                        data = null;
                    } else {
                        data = getData();
                        file = null;
                    }
                }
                closed = true;
            }
        };
    }

    @Override
    public synchronized InputStream getInputStream() throws MessagingException {
        try {
            if (file != null) {
                Log.d(TAG, "Decrypted data is file-backed.");
                return new BufferedInputStream(new FileInputStream(file));
            }
            if (data != null) {
                Log.d(TAG, "Decrypted data is memory-backed.");
                return new ByteArrayInputStream(data);
            }

            throw new IllegalStateException("Data must be fully written before it can be read!");
        } catch (IOException ioe) {
            throw new MessagingException("Unable to open body", ioe);
        }
    }

    @Override
    public synchronized long getSize() {
        if (file != null) {
            return fileSize;
        }
        if (data != null) {
            return data.length;
        }

        throw new IllegalStateException("Data must be fully written before it can be read!");
    }

    public synchronized File getFile() throws IOException {
        if (file == null) {
            writeMemoryToFile();
        }
        return file;
    }

    private void writeMemoryToFile() throws IOException {
        if (file != null) {
            throw new IllegalStateException("Body is already file-backed!");
        }
        if (data == null) {
            throw new IllegalStateException("Data must be fully written before it can be read!");
        }

        Log.d(TAG, "Writing body to file for attachment access");

        File candidate = fileFactory.createFile();
        Path path = candidate.toPath();
        try {
            BasicFileAttributes attributes = Files.readAttributes(path, BasicFileAttributes.class,
                    LinkOption.NOFOLLOW_LINKS);
            if (!attributes.isRegularFile() || attributes.size() != 0) {
                throw new IOException("Body file must be new and empty");
            }
        } catch (NoSuchFileException missing) {
            Files.createFile(path);
        }

        try (OutputStream out = Files.newOutputStream(path, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)) {
            out.write(data);
        } catch (IOException failure) {
            try {
                Files.deleteIfExists(path);
            } catch (IOException cleanupFailure) {
                failure.addSuppressed(cleanupFailure);
            }
            throw failure;
        }

        fileSize = data.length;
        file = candidate;
        data = null;
    }

    @Override
    public void setEncoding(String encoding) throws MessagingException {
        throw new UnsupportedOperationException("Cannot re-encode a DecryptedTempFileBody!");
    }

    @Override
    public void writeTo(OutputStream out) throws IOException, MessagingException {
        try (InputStream inputStream = getInputStream()) {
            IOUtils.copy(inputStream, out);
        }
    }

    @Override
    public String getEncoding() {
        return encoding;
    }
}
