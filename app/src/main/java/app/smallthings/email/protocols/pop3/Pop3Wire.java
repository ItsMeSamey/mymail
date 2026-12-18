package app.smallthings.email.legacy.mail.store.pop3;

import java.io.EOFException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

import app.smallthings.email.backend.MailNativeLibrary;
import app.smallthings.email.legacy.mail.filter.PeekableInputStream;

/** Presents one Rust-owned frame at a time without rewinding the socket. */
final class Pop3Wire {
    static { MailNativeLibrary.INSTANCE.load(); }

    static final int BODY_WINDOW = 4096;
    static final int BODY_DONE = 4;
    private static final int CONTROL_WINDOW = 1024;
    private static final int CONTROL = -1;
    private static final int CONTROL_DONE = 5;
    private static final int COUNT_MASK = 8191;

    private Pop3Wire() { }

    // Consumed and produced counts occupy 13 bits each, followed by the state.
    // Control compacts its own consumed bytes in place. Body uses a separate
    // output so pending MIME reads never borrow the transport's next window.
    private static native int decodeV1(byte[] window, int offset, int count, int state, byte[] body);

    private static native long listingFrameV1(byte[] window, int offset, int count, int rows, int room, int line);

    static String readLine(PeekableInputStream source) throws IOException {
        StringBuilder previous = null;
        boolean started = false;
        do {
            int count = source.buffered(CONTROL_WINDOW);
            if (count == 0) {
                throw new IOException(started
                        ? "Incomplete POP3 reply line"
                        : "End of stream reached while trying to read line.");
            }
            started = true;
            byte[] window = source.getWindow();
            int offset = source.getPosition();
            int receipt = decodeV1(window, offset, count, CONTROL, null);
            if (receipt < 0) throw new IOException("Invalid POP3 reply line");
            source.consume(consumed(receipt));
            int length = written(receipt);
            boolean done = state(receipt) == CONTROL_DONE;
            if (done && previous == null) {
                return new String(window, offset, length, StandardCharsets.ISO_8859_1);
            }
            if (length != 0) {
                if (previous == null) previous = new StringBuilder();
                previous.append(new String(window, offset, length, StandardCharsets.ISO_8859_1));
            }
            if (done) return previous.toString();
        } while (true);
    }

    static int readBody(PeekableInputStream source, byte[] body, int state) throws IOException {
        int count = source.buffered();
        if (count == 0) throw new EOFException("Incomplete POP3 message response");
        int receipt = decodeV1(source.getWindow(), source.getPosition(), count, state, body);
        if (receipt < 0) throw new IOException("Invalid POP3 message terminator");
        source.consume(consumed(receipt));
        return receipt;
    }

    /** One opaque Latin-1 packet, stopped at the same complete-row boundary as the old listing. */
    static final class Listing {
        static final int MAX_ROWS = 64;
        private static final int SOFT_BYTES = 8192;
        byte[] packet = new byte[CONTROL_WINDOW];
        boolean done;

        int readPacket(PeekableInputStream source) throws IOException {
            int length = 0, rows = 0, line = 0;
            while (!done) {
                int count = source.buffered(CONTROL_WINDOW);
                if (count == 0) {
                    throw new IOException(line == 0
                            ? "End of stream reached while trying to read line."
                            : "Incomplete POP3 reply line");
                }
                byte[] window = source.getWindow();
                int offset = source.getPosition();
                long receipt = listingFrameV1(window, offset, count, MAX_ROWS - rows,
                        Math.max(0, SOFT_BYTES - length), line);
                if (receipt < 0) throw new IOException("Invalid POP3 reply line");
                source.consume((int) (receipt >>> 13) & COUNT_MASK);
                int written = (int) receipt & COUNT_MASK;
                rows += (int) (receipt >>> 26) & 127;
                line = (int) (receipt >>> 33) & 3;
                done = (receipt & (1L << 35)) != 0;
                if ((receipt & (1L << 36)) != 0) length--; // Dot saved from the prior window.
                if (length > Integer.MAX_VALUE - written) throw new OutOfMemoryError("POP3 listing is too large");
                int needed = length + written;
                if (needed > packet.length) {
                    packet = Arrays.copyOf(packet, Math.max(needed, (int) Math.min(2L * packet.length, Integer.MAX_VALUE)));
                }
                System.arraycopy(window, offset, packet, length, written);
                length = needed;
                if (line == 0 && (rows == MAX_ROWS || length >= SOFT_BYTES)) break;
            }
            return length;
        }
    }

    private static int consumed(int receipt) { return (receipt >>> 13) & COUNT_MASK; }
    static int written(int receipt) { return receipt & COUNT_MASK; }
    static int state(int receipt) { return receipt >>> 26; }
}
