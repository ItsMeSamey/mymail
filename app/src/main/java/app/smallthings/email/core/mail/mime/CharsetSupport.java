package app.smallthings.email.legacy.mail.internet;

import app.smallthings.email.backend.MailNativeLibrary;
import app.smallthings.email.core.common.exception.MessagingException;
import app.smallthings.email.legacy.logging.Log;
import app.smallthings.email.legacy.mail.Address;
import app.smallthings.email.legacy.mail.Message;
import org.apache.commons.io.IOUtils;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.nio.charset.IllegalCharsetNameException;
import java.util.Locale;

/** Android charset and stream effects for the Rust MIME label policy. */
public class CharsetSupport {
    private static final String[] POLICY;
    static {
        MailNativeLibrary.INSTANCE.load();
        POLICY = descriptorV2();
    }

    static String fixupCharset(String charset, Message message) throws MessagingException {
        String lower = charset == null ? POLICY[0] : charset.toLowerCase(Locale.US);
        if (POLICY[1].equals(lower)) lower = POLICY[0];
        if (POLICY[2].equals(lower)) lower = POLICY[3];
        return message != null && (POLICY[3].equals(lower) || POLICY[4].equals(lower))
                ? carrierV2(lower, message) : lower;
    }

    static String readToString(InputStream source, String charset) throws IOException {
        return decode(source, null, charset);
    }

    static String decodeWordBytes(byte[] bytes, String charset) throws IOException {
        return decode(null, bytes, charset);
    }

    private static String decode(InputStream source, byte[] bytes, String charset) throws IOException {
        int length = charset.length();
        boolean variant = length > POLICY[5].length() + POLICY[7].length() && charset.startsWith(POLICY[5]) &&
                ((length > POLICY[5].length() + POLICY[6].length() && charset.endsWith(POLICY[6])) ||
                        charset.endsWith(POLICY[7]));
        if (!variant && supports(charset, false)) return read(source, bytes, charset);
        return exceptionalV2(source, bytes, charset, !variant);
    }

    private static native String[] descriptorV2();
    private static native String carrierV2(String lower, Message message) throws MessagingException;
    private static native String exceptionalV2(InputStream source, byte[] bytes, String charset, boolean checkedUnsupported)
            throws IOException;

    private static String firstAuthor(Message message) throws MessagingException {
        Address[] from = message.getFrom();
        return from == null || from.length == 0 ? null : from[0].getAddress();
    }

    private static String firstMailer(Message message) throws MessagingException {
        String[] mailers = message.getHeader("X-Mailer");
        return mailers.length == 0 ? null : mailers[0];
    }

    private static boolean supports(String charset, boolean strict) {
        if (strict) return Charset.isSupported(charset);
        try {
            return Charset.isSupported(charset);
        } catch (IllegalCharsetNameException invalid) {
            return false;
        }
    }

    private static boolean numberedIso(String charset) {
        return charset.matches("iso-2022-jp-[\\d]+");
    }

    private static void fallback(String old, String next) {
        Log.e("CharsetSupport", "I don't know how to deal with the charset %s. Falling back to %s", old, next);
    }

    private static InputStream isoStream(InputStream source, byte[] bytes) {
        return new CarrierStream(bytes == null ? source : new ByteArrayInputStream(bytes), bytes == null ? 4096 : bytes.length);
    }

    private static String read(InputStream source, byte[] bytes, String charset) throws IOException {
        return bytes != null ? new String(bytes, charset) : IOUtils.toString(source, charset);
    }

    private static native boolean shiftBlock(byte[] bytes, int length, int[] state);

    // Only the InputStream and platform charset decoder remain JVM-owned.
    // One conversion per block, never one native transition per character.
    private static final class CarrierStream extends InputStream {
        private final InputStream source;
        private final byte[] block;
        private final int[] state = new int[3]; // mode, consumed, produced
        private int offset, remaining;
        private boolean malformed, resume;

        CarrierStream(InputStream source, int capacity) {
            this.source = source;
            block = new byte[Math.max(3, Math.min(4096, capacity))];
            MailNativeLibrary.INSTANCE.load();
        }

        @Override public int read() throws IOException {
            while (offset == state[2]) {
                if (malformed) {
                    malformed = false;
                    resume = remaining > 0;
                    throw new java.nio.charset.MalformedInputException(0);
                }
                if (remaining > 0) {
                    System.arraycopy(block, state[1], block, 0, remaining);
                    state[1] = 0;
                }
                if (!resume) {
                    int n = source.read(block, remaining, block.length - remaining);
                    if (n == 0) {
                        int single = source.read();
                        if (single >= 0) { block[remaining] = (byte) single; n = 1; }
                        else n = -1;
                    }
                    if (n < 0) {
                        if (remaining == 0) return -1;
                        remaining = 0;
                        throw new java.nio.charset.MalformedInputException(0);
                    }
                    remaining += n;
                }
                resume = false;
                malformed = shiftBlock(block, remaining, state);
                remaining -= state[1];
                offset = 0;
            }
            return block[offset++] & 0xff;
        }
    }
}
