package app.smallthings.email.legacy.mail.filter;


import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.OutputStream;

import app.smallthings.email.backend.MailNativeLibrary;

/**
 * Further encode a quoted-printable stream into a safer format for signed email.
 *
 * @see <a href="http://tools.ietf.org/html/rfc2015">RFC-2015</a>
 */
public class SignSafeOutputStream extends FilterOutputStream {
    private final boolean quote, safe;
    private final int[] state = new int[3];
    private final byte[] output = new byte[2048 * 4 + 16];
    private byte[] single;
    private int buffered;
    private boolean closed;

    public SignSafeOutputStream(OutputStream out) {
        this(out, false, true);
    }

    private SignSafeOutputStream(OutputStream out, boolean quote, boolean safe) {
        super(out);
        this.quote = quote;
        this.safe = safe;
        MailNativeLibrary.INSTANCE.load();
    }

    public static SignSafeOutputStream quoted(OutputStream out, boolean safe) {
        return new SignSafeOutputStream(out, true, safe);
    }

    public static long quotedSize(byte[] bytes) throws IOException {
        MailNativeLibrary.INSTANCE.load();
        return convert(bytes, 0, bytes.length, null, null, true, true, true);
    }

    private static native long convert(byte[] bytes, int off, int len, byte[] output,
            int[] state, boolean quote, boolean safe, boolean finish) throws IOException;

    private void emit(byte[] bytes, int off, int len, boolean finish) throws IOException {
        int n = (int) convert(bytes, off, len, output, state, quote, safe, finish);
        if (n != 0) out.write(output, 0, n);
    }

    private void drain(boolean finish) throws IOException {
        int n = buffered;
        buffered = 0;
        if (n != 0 || finish) emit(single, 0, n, finish);
    }

    @Override public void write(int b) throws IOException {
        if (closed) throw new IOException("Stream has been closed");
        if (single == null) single = new byte[2048];
        single[buffered++] = (byte) b;
        if (buffered == single.length) drain(false);
    }

    @Override public void write(byte[] bytes, int off, int len) throws IOException {
        if (closed) throw new IOException("Stream has been closed");
        if (off < 0 || len < 0 || off > bytes.length - len) throw new IndexOutOfBoundsException();
        drain(false);
        while (len > 0) {
            int n = Math.min(len, 2048);
            emit(bytes, off, n, false);
            off += n;
            len -= n;
        }
    }

    @Override public void flush() throws IOException {
        drain(false);
        if (safe) out.flush();
    }

    @Override public void close() throws IOException {
        if (closed) return;
        closed = true;
        drain(true);
        if (safe) out.flush(); // Never close the caller-owned MIME sink.
    }
}
