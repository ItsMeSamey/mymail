package app.smallthings.email.legacy.mailstore;


import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

import app.smallthings.email.legacy.mail.Body;
import app.smallthings.email.core.common.exception.MessagingException;
import app.smallthings.email.legacy.mail.internet.RawDataBody;
import app.smallthings.email.legacy.mail.internet.SizeAware;
import org.apache.commons.io.IOUtils;


public class FileBackedBody implements Body, SizeAware, RawDataBody {
    private final File file;
    private final String encoding;

    public FileBackedBody(File file, String encoding) {
        this.file = file;
        this.encoding = encoding;
    }

    public File getFile() {
        return file;
    }

    @Override
    public InputStream getInputStream() throws MessagingException {
        try {
            return new FileInputStream(file);
        } catch (FileNotFoundException e) {
            throw new MessagingException("File not found", e);
        }
    }

    @Override
    public void setEncoding(String encoding) throws MessagingException {
        throw new RuntimeException("not supported");
    }

    @Override
    public void writeTo(OutputStream out) throws IOException, MessagingException {
        InputStream in = getInputStream();
        try {
            IOUtils.copy(in, out);
        } finally {
            in.close();
        }
    }

    @Override
    public long getSize() {
        return file.length();
    }

    @Override
    public String getEncoding() {
        return encoding;
    }
}
