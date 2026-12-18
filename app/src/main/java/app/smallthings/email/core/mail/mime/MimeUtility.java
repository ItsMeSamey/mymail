
package app.smallthings.email.legacy.mail.internet;


import java.io.IOException;
import java.io.InputStream;
import java.util.Locale;
import java.util.regex.Pattern;

import app.smallthings.email.legacy.mail.Body;
import app.smallthings.email.legacy.mail.Message;
import app.smallthings.email.core.common.exception.MessagingException;
import app.smallthings.email.legacy.mail.Part;
import app.smallthings.email.legacy.logging.Log;
import org.apache.james.mime4j.util.MimeUtil;


public class MimeUtility {
    private static final String TAG = "MimeUtility";

    public static String unfold(String s) {
        if (s == null || (s.indexOf('\r') < 0 && s.indexOf('\n') < 0)) {
            return s;
        }
        StringBuilder unfolded = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c != '\r' && c != '\n') {
                unfolded.append(c);
            }
        }
        return unfolded.toString();
    }

    private static String decode(String s, Message message) {
        if (s == null) {
            return null;
        } else {
            return DecoderUtil.decodeEncodedWords(s, message);
        }
    }

    public static String unfoldAndDecode(String s) {
        return unfoldAndDecode(s, null);
    }

    public static String unfoldAndDecode(String s, Message message) {
        return decode(unfold(s), message);
    }

    /**
     * Returns the named parameter of a header field.
     *
     * <p>
     * If name is {@code null} the "value" of the header is returned, i.e. "text/html" in the following example:
     * <br>
     *{@code Content-Type: text/html; charset="utf-8"}
     * </p>
     * <p>
     * Note: Parsing header parameters is not a very cheap operation. Prefer using {@code MimeParameterDecoder}
     * directly over calling this method multiple times for extracting different parameters from the same header.
     * </p>
     *
     * @param headerBody The header body.
     * @param parameterName The parameter name. Might be {@code null}.
     * @return the (parameter) value. if the parameter cannot be found the method returns null.
     */
    public static String getHeaderParameter(String headerBody, String parameterName) {
        if (headerBody == null) {
            return null;
        }

        if (parameterName == null) {
            return MimeParameterDecoder.extractHeaderValue(headerBody);
        } else {
            MimeValue mimeValue = MimeParameterDecoder.decode(headerBody);
            return mimeValue.getParameters().get(parameterName.toLowerCase(Locale.ROOT));
        }
    }

    public static Part findFirstPartByMimeType(Part part, String mimeType) throws MessagingException {
        return MessageExtractor.findLeaf(part, leaf -> isSameMimeType(leaf.getMimeType(), mimeType));
    }

    private static final Pattern TEXT_TYPE = Pattern.compile("text/.*", Pattern.CASE_INSENSITIVE);

    static boolean isTextType(String mimeType) {
        return TEXT_TYPE.matcher(mimeType).matches();
    }

    /**
     * Get decoded contents of a body.
     * <p/>
     * Right now only some classes retain the original encoding of the body contents. Those classes have to implement
     * the {@link RawDataBody} interface in order for this method to decode the data delivered by
     * {@link Body#getInputStream()}.
     * <p/>
     * The ultimate goal is to get to a point where all classes retain the original data and {@code RawDataBody} can be
     * merged into {@link Body}.
     */
    public static InputStream decodeBody(Body body) throws MessagingException {
        InputStream inputStream;
        if (body instanceof RawDataBody) {
            RawDataBody rawDataBody = (RawDataBody) body;
            String encoding = rawDataBody.getEncoding();
            final InputStream rawInputStream = rawDataBody.getInputStream();
            if (MimeUtil.ENC_7BIT.equalsIgnoreCase(encoding) || MimeUtil.ENC_8BIT.equalsIgnoreCase(encoding)
                    || MimeUtil.ENC_BINARY.equalsIgnoreCase(encoding)) {
                inputStream = rawInputStream;
            } else if (MimeUtil.ENC_BASE64.equalsIgnoreCase(encoding)) {
                inputStream = decodeTransfer(rawInputStream, true);
            } else if (MimeUtil.ENC_QUOTED_PRINTABLE.equalsIgnoreCase(encoding)) {
                inputStream = decodeTransfer(rawInputStream, false);
            } else {
                Log.w(TAG, "Unsupported encoding: %s", encoding);
                inputStream = rawInputStream;
            }
        } else {
            inputStream = body.getInputStream();
        }

        return inputStream;
    }

    public static InputStream decodeTransfer(InputStream source, boolean base64) {
        return new InputStream() {
            private static final int PHASE = 1, WRITTEN = 4;
            private final int[] state = new int[5];
            private final byte[] input = new byte[4096];
            private byte[] decoded;
            private int position;
            private boolean closed, failed;

            private boolean fill() throws IOException {
                if (closed || failed) throw new IOException("MIME stream unavailable");
                while (position == state[WRITTEN]) {
                    if (state[PHASE] < 0) return false;
                    failed = true;
                    int n = source.read(input, 0, input.length);
                    if (n == 0 || n < -1 || n > input.length) throw new IOException("Invalid MIME read count");
                    app.smallthings.email.backend.MailNativeLibrary.INSTANCE.load();
                    decoded = MimeMessage.decodeFragmentV2(input, n, base64, state, decoded);
                    position = 0;
                    failed = false;
                }
                return true;
            }

            @Override public int read() throws IOException {
                return fill() ? decoded[position++] & 255 : -1;
            }

            @Override public int read(byte[] bytes, int offset, int length) throws IOException {
                if (offset < 0 || length < 0 || offset > bytes.length - length) throw new IndexOutOfBoundsException();
                if (length == 0) return 0;
                if (!fill()) return -1;
                int count = Math.min(length, state[WRITTEN] - position);
                System.arraycopy(decoded, position, bytes, offset, count);
                position += count;
                return count;
            }

            @Override public void close() throws IOException {
                if (closed) return;
                closed = true;
                closeInputStreamWithoutDeletingTemporaryFiles(source);
            }
        };
    }

    public static void closeInputStreamWithoutDeletingTemporaryFiles(InputStream rawInputStream) throws IOException {
        if (rawInputStream instanceof BinaryTempFileBody.BinaryTempFileBodyInputStream) {
            ((BinaryTempFileBody.BinaryTempFileBodyInputStream) rawInputStream).closeWithoutDeleting();
        } else {
            rawInputStream.close();
        }
    }

    /**
     * Get a default content-transfer-encoding for use with a given content-type
     * when adding an unencoded attachment. It's possible that 8bit encodings
     * may later be converted to 7bit for 7bit transport.
     * <ul>
     * <li>null: base64
     * <li>message/rfc822: 8bit
     * <li>message/*: 7bit
     * <li>multipart/signed: 7bit
     * <li>multipart/*: 8bit
     * <li>*&#47;*: base64
     * </ul>
     *
     * @param type
     *            A String representing a MIME content-type
     * @return A String representing a MIME content-transfer-encoding
     */
    public static String getEncodingforType(String type) {
        if (type == null) {
            return (MimeUtil.ENC_BASE64);
        } else if (MimeUtil.isMessage(type)) {
            return (MimeUtil.ENC_8BIT);
        } else if (isSameMimeType(type, "multipart/signed") || isMessage(type)) {
            return (MimeUtil.ENC_7BIT);
        } else if (isMultipart(type)) {
            return (MimeUtil.ENC_8BIT);
        } else {
            return (MimeUtil.ENC_BASE64);
        }
    }

    public static boolean isMultipart(String mimeType) {
        return mimeType != null && mimeType.toLowerCase(Locale.US).startsWith("multipart/");
    }

    public static boolean isMessage(String mimeType) {
        return isSameMimeType(mimeType, "message/rfc822");
    }

    public static boolean isMessageType(String mimeType) {
        return mimeType != null && mimeType.toLowerCase(Locale.ROOT).startsWith("message/");
    }

    public static boolean isSameMimeType(String mimeType, String otherMimeType) {
        return mimeType != null && mimeType.equalsIgnoreCase(otherMimeType);
    }
}
