
package app.smallthings.email.legacy.mail.internet;


import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

import app.smallthings.email.backend.MailNativeLibrary;
import app.smallthings.email.legacy.mail.Body;
import app.smallthings.email.core.common.exception.MessagingException;
import app.smallthings.email.legacy.mail.filter.SignSafeOutputStream;

import org.apache.james.mime4j.Charsets;
import org.apache.james.mime4j.util.MimeUtil;
import org.jetbrains.annotations.Nullable;


public class TextBody implements Body, SizeAware {
    private static final byte[] EMPTY_BYTE_ARRAY = new byte[0];


    private final String text;
    private String encoding;
    // Length of the message composed (as opposed to quoted). I don't like the name of this variable and am open to
    // suggestions as to what it should otherwise be. -achen 20101207
    @Nullable
    private Integer composedMessageLength;
    // Offset from position 0 where the composed message begins.
    @Nullable
    private Integer composedMessageOffset;

    public TextBody(String body) {
        this.text = body;
    }

    @Override
    public void writeTo(OutputStream out) throws IOException, MessagingException {
        if (text != null) {
            byte[] bytes = text.getBytes(Charsets.UTF_8);
            if (MimeUtil.ENC_QUOTED_PRINTABLE.equalsIgnoreCase(encoding)) {
                try (OutputStream encoded = SignSafeOutputStream.quoted(out, true)) {
                    encoded.write(bytes);
                }
            } else if (MimeUtil.ENC_8BIT.equalsIgnoreCase(encoding)) {
                out.write(bytes);
            } else {
                throw new IllegalStateException("Cannot get size for encoding!");
            }
        }
    }

    public String getRawText() {
        return text;
    }

    @Override
    public InputStream getInputStream() throws MessagingException {
        byte[] b;
        if (text != null) {
            b = text.getBytes(Charsets.UTF_8);
        } else {
            b = EMPTY_BYTE_ARRAY;
        }
        return new ByteArrayInputStream(b);
    }

    @Override
    public void setEncoding(String encoding) {
        boolean isSupportedEncoding = MimeUtil.ENC_QUOTED_PRINTABLE.equalsIgnoreCase(encoding) ||
                MimeUtil.ENC_8BIT.equalsIgnoreCase(encoding);
        if (!isSupportedEncoding) {
            throw new IllegalArgumentException("Cannot encode to " + encoding);
        }

        this.encoding = encoding;
    }

    @Nullable
    public Integer getComposedMessageLength() {
        return composedMessageLength;
    }

    public void setComposedMessageLength(@Nullable Integer composedMessageLength) {
        this.composedMessageLength = composedMessageLength;
    }

    @Nullable
    public Integer getComposedMessageOffset() {
        return composedMessageOffset;
    }

    public void setComposedMessageOffset(@Nullable Integer composedMessageOffset) {
        this.composedMessageOffset = composedMessageOffset;
    }

    @Override
    public long getSize() {
        java.util.Objects.requireNonNull(text);
        boolean quote = MimeUtil.ENC_QUOTED_PRINTABLE.equalsIgnoreCase(encoding);
        if (!quote && !MimeUtil.ENC_8BIT.equalsIgnoreCase(encoding)) {
            throw new IllegalStateException("Cannot get size for encoding!");
        }
        MailNativeLibrary.INSTANCE.load();
        return sizeV1(text, quote, Utf8Profile.REPLACEMENT);
    }

    private static native long sizeV1(String text, boolean quote, byte[] replacement);

    private static final class Utf8Profile {
        static final byte[] REPLACEMENT = new String(new char[]{(char) 0xd800}).getBytes(Charsets.UTF_8);
    }

    public String getEncoding() {
        return encoding;
    }
}
