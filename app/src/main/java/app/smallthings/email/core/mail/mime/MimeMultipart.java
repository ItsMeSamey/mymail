
package app.smallthings.email.legacy.mail.internet;


import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Iterator;
import java.util.List;

import app.smallthings.email.legacy.mail.BodyPart;
import app.smallthings.email.legacy.mail.BoundaryGenerator;
import app.smallthings.email.core.common.exception.MessagingException;
import app.smallthings.email.legacy.mail.Multipart;

public class MimeMultipart extends Multipart {
    private String mimeType;
    private byte[] preamble;
    private byte[] epilogue;
    private final String boundary;


    public static MimeMultipart newInstance() {
        String boundary = BoundaryGenerator.getInstance().generateBoundary();
        return new MimeMultipart(boundary);
    }

    public MimeMultipart(String boundary) {
        this("multipart/mixed", boundary);
    }

    public MimeMultipart(String mimeType, String boundary) {
        if (mimeType == null) {
            throw new IllegalArgumentException("mimeType can't be null");
        }
        if (boundary == null) {
            throw new IllegalArgumentException("boundary can't be null");
        }

        this.mimeType = mimeType;
        this.boundary = boundary;
    }

    @Override
    public String getBoundary() {
        return boundary;
    }

    public byte[] getPreamble() {
        return preamble;
    }

    public void setPreamble(byte[] preamble) {
        this.preamble = preamble;
    }

    public byte[] getEpilogue() {
        return epilogue;
    }

    public void setEpilogue(byte[] epilogue) {
        this.epilogue = epilogue;
    }

    @Override
    public String getMimeType() {
        return mimeType;
    }

    public void setSubType(String subType) {
        mimeType = "multipart/" + subType;
    }

    @Override
    public void writeTo(OutputStream out) throws IOException, MessagingException {
        app.smallthings.email.backend.MailNativeLibrary.INSTANCE.load();
        if (preamble != null) out.write(preamble);
        List<BodyPart> parts = getBodyParts();
        writeFrames(out, parts.iterator(), boundary.getBytes(StandardCharsets.UTF_8), parts.size(), preamble != null);
        if (epilogue != null) out.write(epilogue);
    }

    private static native void writeFrames(OutputStream out, Iterator<BodyPart> parts, byte[] boundary,
            int count, boolean preamble) throws IOException, MessagingException;

    // Synchronous host adapter. Preserve the original iterator's fail-fast
    // behavior and the flush before each child, without buffering any part.
    private static void frame(OutputStream out, Iterator<BodyPart> parts, byte[] bytes, int start,
            int length, boolean child) throws IOException, MessagingException {
        if (parts.hasNext() != child) throw new java.util.ConcurrentModificationException();
        BodyPart part = child ? parts.next() : null;
        out.write(bytes, start, length);
        out.flush();
        if (child) part.writeTo(out);
    }

    @Override
    public InputStream getInputStream() throws MessagingException {
        throw new UnsupportedOperationException();
    }
}
