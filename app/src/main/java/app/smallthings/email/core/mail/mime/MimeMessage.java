
package app.smallthings.email.legacy.mail.internet;


import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;

import app.smallthings.email.legacy.mail.Address;
import app.smallthings.email.legacy.mail.Body;
import app.smallthings.email.legacy.mail.BodyFactory;
import app.smallthings.email.legacy.mail.DefaultBodyFactory;
import app.smallthings.email.legacy.mail.Header;
import app.smallthings.email.legacy.mail.Message;
import app.smallthings.email.core.common.exception.MessagingException;
import app.smallthings.email.legacy.mail.MimeType;
import app.smallthings.email.legacy.mail.Part;
import org.jetbrains.annotations.NotNull;


/**
 * An implementation of Message that stores all of it's metadata in RFC 822 and
 * RFC 2045 style headers.
 */
public class MimeMessage extends Message {
    private MimeHeader mHeader = new MimeHeader();
    protected Address[] mFrom;
    protected Address[] mSender;
    protected Address[] mTo;
    protected Address[] mCc;
    protected Address[] mBcc;
    protected Address[] mReplyTo;
    protected Address[] xOriginalTo;
    protected Address[] deliveredTo;
    protected Address[] xEnvelopeTo;

    protected String mMessageId;
    private String[] mInReplyTo;

    private Date mSentDate;
    private SimpleDateFormat mDateFormat;

    private Body mBody;
    protected int mSize;
    private String serverExtra;


    public static MimeMessage parseMimeMessage(InputStream in, boolean recurse) throws IOException, MessagingException {
        MimeMessage mimeMessage = new MimeMessage();
        mimeMessage.parse(in, recurse);
        return mimeMessage;
    }

    /** Parse using caller-owned body storage without changing the default parser behavior. */
    public static MimeMessage parseMimeMessage(InputStream in, boolean recurse, BodyFactory bodyFactory)
            throws IOException, MessagingException {
        MimeMessage mimeMessage = new MimeMessage();
        mimeMessage.parse(in, recurse, bodyFactory);
        return mimeMessage;
    }

    /**
     * Creates an instance that will check the header field syntax when adding headers.
     */
    public static MimeMessage create() {
        return new MimeMessage(true);
    }

    public MimeMessage() {
        this(false);
    }

    private MimeMessage(boolean checkHeaders) {
        mHeader.setCheckHeaders(checkHeaders);
    }

    /**
     * Parse with the shared bounded wire parser and existing body factory.
     */
    public final void parse(InputStream in) throws IOException, MessagingException {
        parse(in, false);
    }

    private void parse(InputStream in, boolean recurse) throws IOException, MessagingException {
        parse(in, recurse, new DefaultBodyFactory());
    }

    private void parse(InputStream in, boolean recurse, BodyFactory bodyFactory)
            throws IOException, MessagingException {
        // The former parser defaulted to recursive message/rfc822 even
        // when setRecurse() wasn't called. Keep both public paths equivalent.
        app.smallthings.email.backend.MailNativeLibrary.INSTANCE.load();
        MimeMessage staged = new MimeMessage(mHeader.getCheckHeaders());
        WireBuilder builder = new WireBuilder(staged, bodyFactory);
        boolean adopted = false;
        try {
            if (!parseWire(in, builder, MESSAGE)) {
                throw new MessagingException("Invalid MIME structure or parser budget exceeded");
            }
            adoptMimeContent(staged);
            adopted = true;
        } finally {
            if (!adopted) builder.abort();
        }
    }

    /** Adopts parsed MIME content while retaining this message's UID, flags and mailbox metadata. */
    public final void adoptMimeContent(MimeMessage parsed) {
        mHeader = parsed.mHeader;
        mBody = parsed.mBody;
        clearParsedHeaders();
    }

    private void clearParsedHeaders() {
        mFrom = null;
        mSender = null;
        mTo = null;
        mCc = null;
        mBcc = null;
        mReplyTo = null;
        xOriginalTo = null;
        deliveredTo = null;
        xEnvelopeTo = null;

        mMessageId = null;
        mInReplyTo = null;

        mSentDate = null;
    }

    private static native long dateMillis(String field);

    public static Date parseSentDateHeader(String field) {
        if (field == null) return null;
        app.smallthings.email.backend.MailNativeLibrary.INSTANCE.load();
        long value = dateMillis(field);
        // The protocol has whole seconds, so MIN_VALUE is never valid.
        return value == Long.MIN_VALUE ? null : new Date(value);
    }

    @Override
    public Date getSentDate() {
        if (mSentDate == null) {
            mSentDate = parseSentDateHeader(getFirstHeader("Date"));
        }
        return mSentDate;
    }

    /**
     * Sets the sent date object member as well as *adds* the 'Date' header
     * instead of setting it (for performance reasons).
     *
     * @see #mSentDate
     * @param sentDate
     * @throws app.smallthings.email.core.common.exception.MessagingException
     */
    public void addSentDate(Date sentDate, boolean hideTimeZone) {
        if (mDateFormat == null) {
            mDateFormat = new SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss Z", Locale.US);
        }

        if (hideTimeZone) {
            mDateFormat.setTimeZone(TimeZone.getTimeZone("UTC"));
        }

        addHeader("Date", mDateFormat.format(sentDate));
        setInternalSentDate(sentDate);
    }

    @Override
    public void setSentDate(Date sentDate, boolean hideTimeZone) {
        removeHeader("Date");
        addSentDate(sentDate, hideTimeZone);
    }

    public void setInternalSentDate(Date sentDate) {
        this.mSentDate = sentDate;
    }

    @Override
    public String getContentType() {
        String contentType = getFirstHeader(MimeHeader.HEADER_CONTENT_TYPE);
        return (contentType == null) ? DEFAULT_MIME_TYPE : contentType;
    }

    @Override
    public String getDisposition() {
        return getFirstHeader(MimeHeader.HEADER_CONTENT_DISPOSITION);
    }

    @Override
    public String getContentId() {
        return null;
    }

    @Override
    public String getMimeType() {
        String mimeTypeFromHeader = MimeUtility.getHeaderParameter(getContentType(), null);
        MimeType mimeType = MimeType.parseOrNull(mimeTypeFromHeader);
        return mimeType != null ? mimeType.toString() : DEFAULT_MIME_TYPE;
    }

    @Override
    public boolean isMimeType(String mimeType) {
        return getMimeType().equalsIgnoreCase(mimeType);
    }

    @Override
    public long getSize() {
        return mSize;
    }

    /**
     * Returns a list of the given recipient type from this message. If no addresses are
     * found the method returns an empty array.
     */
    @Override
    public Address[] getRecipients(RecipientType type) {
        switch (type) {
            case TO: {
                if (mTo == null) {
                    mTo = Address.parse(MimeUtility.unfold(getFirstHeader("To")));
                }
                return mTo;
            }
            case CC: {
                if (mCc == null) {
                    mCc = Address.parse(MimeUtility.unfold(getFirstHeader("CC")));
                }
                return mCc;
            }
            case BCC: {
                if (mBcc == null) {
                    mBcc = Address.parse(MimeUtility.unfold(getFirstHeader("BCC")));
                }
                return mBcc;
            }
            case X_ORIGINAL_TO: {
                if (xOriginalTo == null) {
                    xOriginalTo = Address.parse(MimeUtility.unfold(getFirstHeader("X-Original-To")));
                }
                return xOriginalTo;
            }
            case DELIVERED_TO: {
                if (deliveredTo == null) {
                    deliveredTo = Address.parse(MimeUtility.unfold(getFirstHeader("Delivered-To")));
                }
                return deliveredTo;
            }
            case X_ENVELOPE_TO: {
                if (xEnvelopeTo == null) {
                    xEnvelopeTo = Address.parse(MimeUtility.unfold(getFirstHeader("X-Envelope-To")));
                }
                return xEnvelopeTo;
            }
        }

        throw new IllegalArgumentException("Unrecognized recipient type.");
    }

    /**
     * Returns the unfolded, decoded value of the Subject header.
     */
    @Override
    public String getSubject() {
        return MimeUtility.unfoldAndDecode(getFirstHeader(MimeHeader.SUBJECT), this);
    }

    @Override
    public void setSubject(String subject) {
        String encodedSubject = MimeHeaderEncoder.encode(MimeHeader.SUBJECT, subject);
        setHeader(MimeHeader.SUBJECT, encodedSubject);
    }

    @Override
    public Address[] getFrom() {
        if (mFrom == null) {
            String list = MimeUtility.unfold(getFirstHeader("From"));
            if (list == null || list.length() == 0) {
                list = MimeUtility.unfold(getFirstHeader("Sender"));
            }
            mFrom = Address.parse(list);
        }
        return mFrom;
    }

    @Override
    public void setFrom(Address from) {
        if (from != null) {
            setHeader("From", from.toEncodedString());
            this.mFrom = new Address[] {
                from
            };
        } else {
            this.mFrom = null;
        }
    }

    @Override
    public Address[] getSender() {
        return Address.parse(MimeUtility.unfold(getFirstHeader("Sender")));
    }

    @Override
    public void setSender(Address sender) {
        if (sender != null) {
            setHeader("Sender", sender.toEncodedString());
            this.mSender = new Address[] {
                    sender
            };
        } else {
            this.mSender = null;
        }
    }

    @Override
    public Address[] getReplyTo() {
        if (mReplyTo == null) {
            mReplyTo = Address.parse(MimeUtility.unfold(getFirstHeader("Reply-to")));
        }
        return mReplyTo;
    }

    @Override
    public void setReplyTo(Address[] replyTo) {
        if (replyTo == null || replyTo.length == 0) {
            removeHeader("Reply-to");
            mReplyTo = null;
        } else {
            setHeader("Reply-to", AddressHeaderBuilder.createHeaderValue(replyTo));
            mReplyTo = replyTo;
        }
    }

    @Override
    public String getMessageId() {
        if (mMessageId == null) {
            mMessageId = getFirstHeader("Message-ID");
        }
        return mMessageId;
    }

    public void setMessageId(String messageId) {
        setHeader("Message-ID", messageId);
        mMessageId = messageId;
    }

    @Override
    public void setInReplyTo(String inReplyTo) {
        setHeader("In-Reply-To", inReplyTo);
    }

    @Override
    public String[] getReferences() {
        return getHeader("References");
    }

    @Override
    public void setReferences(String references) {
        // Preserve this runtime's whitespace class (Android ICU vs desktop Pattern).
        String normalized = references.replaceAll("\\s+", " ");
        app.smallthings.email.backend.MailNativeLibrary.INSTANCE.load();
        String field = compactReferences(normalized);
        if (field == null) removeHeader("References");
        else setHeader("References", field);
    }

    private static native String compactReferences(String normalized);

    @Override
    public Body getBody() {
        return mBody;
    }

    @Override
    public void setBody(Body body) {
        this.mBody = body;
    }

    private String getFirstHeader(String name) {
        return mHeader.getFirstHeader(name);
    }

    @Override
    public void addHeader(String name, String value) {
        mHeader.addHeader(name, value);
    }

    @Override
    public void addRawHeader(String name, String raw) {
        mHeader.addRawHeader(name, raw);
    }

    @Override
    public void setHeader(String name, String value) {
        mHeader.setHeader(name, value);
    }

    @NotNull
    @Override
    public String[] getHeader(String name) {
        return mHeader.getHeader(name);
    }

    @Override
    public void removeHeader(String name) {
        mHeader.removeHeader(name);
    }

    @Override
    public List<Header> getHeaders() {
        return mHeader.getHeaders();
    }

    @Override
    public void writeTo(OutputStream out) throws IOException, MessagingException {
        mHeader.writeTo(out, true);
        if (mBody != null) {
            mBody.writeTo(out);
        }
    }

    @Override
    public void writeHeaderTo(OutputStream out) throws IOException, MessagingException {
        mHeader.writeTo(out);
    }

    @Override
    public InputStream getInputStream() throws MessagingException {
        throw new UnsupportedOperationException();
    }

    @Override
    public void setEncoding(String encoding) throws MessagingException {
        if (mBody != null) {
            mBody.setEncoding(encoding);
        }
        setHeader(MimeHeader.HEADER_CONTENT_TRANSFER_ENCODING, encoding);
    }

    // Stored encodings are already normalized. Never reinterpret an unknown
    // token, or use a declared size in place of the actual unencoded length.
    public static long storedBodySize(byte[] bytes, String encoding) {
        if (!encoded(encoding)) return bytes.length;
        return countStoredBody(new ByteArrayInputStream(bytes), encoding, bytes.length);
    }

    public static long storedBodySize(File file, String encoding, long fallback) throws IOException {
        try (FileInputStream source = new FileInputStream(file)) {
            if (encoded(encoding)) return countStoredBody(source, encoding, fallback);
            try {
                return source.getChannel().size();
            } catch (IOException e) {
                return fallback;
            }
        }
    }

    private static boolean encoded(String encoding) {
        return "base64".equals(encoding) || "quoted-printable".equals(encoding);
    }

    private static long countStoredBody(InputStream source, String encoding, long fallback) {
        try {
            return copyStoredBody(source, encoding, null);
        } catch (IOException e) {
            return fallback;
        }
    }

    // Caller owns both streams. Null output means count only.
    public static long copyStoredBody(InputStream source, String encoding, OutputStream output) throws IOException {
        if (!encoded(encoding)) {
            return output == null ? org.apache.commons.io.IOUtils.consume(source) :
                    org.apache.commons.io.IOUtils.copyLarge(source, output);
        }
        app.smallthings.email.backend.MailNativeLibrary.INSTANCE.load();
        return decodeStored(source, output, "base64".equals(encoding));
    }

    private static native long decodeStored(InputStream source, OutputStream output, boolean base64)
            throws IOException;
    // state[1] < 0 marks EOF after the visible prefix state[4] has drained.
    static native byte[] decodeFragmentV2(byte[] input, int count, boolean base64, int[] state, byte[] previous)
            throws IOException;

    // Private synchronous adapter. A LeafStream is valid only during the
    // matching BodyFactory call on this thread; it never owns the source.
    private static final int MESSAGE = 0, ATTACHMENT_PART = 1;

    public static MimeBodyPart parseAttachmentPart(InputStream in, BodyFactory factory)
            throws IOException, MessagingException {
        app.smallthings.email.backend.MailNativeLibrary.INSTANCE.load();
        MimeBodyPart root = new MimeBodyPart();
        if (!parseWire(in, new WireBuilder(root, factory), ATTACHMENT_PART)) {
            throw new MessagingException("Failed to parse decrypted content");
        }
        return root;
    }

    private static native boolean parseWire(InputStream source, WireBuilder builder, int profile)
            throws IOException, MessagingException;
    private static native int readLeaf(InputStream leaf, byte[] target, int offset, int length)
            throws IOException;

    private static final class LeafStream extends InputStream {
        private final byte[] one = new byte[1];

        @Override public int read() throws IOException {
            return read(one, 0, 1) < 0 ? -1 : one[0] & 0xff;
        }

        @Override public int read(byte[] bytes, int offset, int length) throws IOException {
            if (offset < 0 || length < 0 || offset > bytes.length - length) {
                throw new IndexOutOfBoundsException();
            }
            return length == 0 ? 0 : readLeaf(this, bytes, offset, length);
        }
    }

    private static final class WireBuilder {
        private final Part root;
        private final BodyFactory factory;
        private final ArrayList<Body> bodies = new ArrayList<>();
        private final ArrayList<Part> parts = new ArrayList<>();

        WireBuilder(Part root, BodyFactory factory) {
            this.root = root;
            this.factory = factory;
        }

        private InputStream openLeaf() { return new LeafStream(); }

        private void leaf(String encoding, String type, InputStream input) throws IOException {
            // Reserve the slot before asking a factory to create a disk body.
            int index = bodies.size();
            bodies.add(null);
            bodies.set(index, factory.createBody(encoding, type, input));
        }

        private void abort() {
            // A custom factory owns its staging/cleanup (e.g. IMAP tracks
            // unclaimed files). Never infer ownership from a returned path.
            if (factory == null || factory.getClass() != DefaultBodyFactory.class) return;
            for (Body body : bodies) {
                if (body instanceof BinaryTempFileBody) {
                    java.io.File file = ((BinaryTempFileBody) body).getFile();
                    if (file != null && file.exists()) file.delete();
                }
            }
        }

        // The Rust parse tree is in parent-first order. No file handles,
        // stream identities or addresses are encoded into the part indices.
        private void part(int parent, int leaf, String type, String boundary,
                byte[] preamble, byte[] epilogue) throws MessagingException {
            Part part = root;
            if (parent >= 0) {
                Part owner = parts.get(parent);
                if (owner.getBody() instanceof MimeMultipart) {
                    MimeBodyPart child = new MimeBodyPart();
                    ((MimeMultipart) owner.getBody()).addBodyPart(child);
                    part = child;
                } else {
                    MimeMessage nested = new MimeMessage();
                    owner.setBody(nested);
                    part = nested;
                }
            }
            if (boundary != null) {
                MimeMultipart multi = new MimeMultipart(type, boundary);
                multi.setPreamble(preamble);
                multi.setEpilogue(epilogue);
                part.setBody(multi);
            } else if (leaf >= 0) {
                part.setBody(bodies.get(leaf));
            }
            parts.add(part);
        }

        private void header(String name, String text, byte[] raw) {
            String value = text != null ? text : new String(raw, StandardCharsets.UTF_8);
            parts.get(parts.size() - 1).addRawHeader(name, value);
        }
    }

    @Override
    public boolean hasAttachments() {
        return false;
    }

    @Override
    public String getServerExtra() {
        return serverExtra;
    }

    @Override
    public void setServerExtra(String serverExtra) {
        this.serverExtra = serverExtra;
    }

    /**
     * Convert a top level message into a bodypart.
     * Returned body part shouldn't contain inappropriate headers such as smtp
     * headers or MIME-VERSION.
     * Both Message and MimeBodyPart might share structures.
     * @return the body part
     * @throws MessagingException
     */
    public MimeBodyPart toBodyPart() throws MessagingException {
        MimeHeader contentHeaders = new MimeHeader();
        for (String header : mHeader.getHeaderNames()) {
            if (header.toLowerCase(Locale.ROOT).startsWith("content-")) {
                for (String value : mHeader.getHeader(header)) {
                    contentHeaders.addHeader(header, value);
                }
            }
        }
        return new MimeBodyPart(contentHeaders, getBody());
    }
}
