package app.smallthings.email.legacy.mail.store.pop3;


import java.io.IOException;
import java.io.InputStream;

import app.smallthings.email.legacy.mail.filter.PeekableInputStream;

/** Adapts one POP3 reply to the existing MIME InputStream reader. */
final class Pop3ResponseInputStream extends InputStream {
    private final PeekableInputStream source;
    private final byte[] block = new byte[Pop3Wire.BODY_WINDOW];
    private int next, limit, state;
    private IOException failure;

    Pop3ResponseInputStream(PeekableInputStream source) {
        this.source = source;
    }

    @Override
    public int read() throws IOException {
        return ready() ? block[next++] & 255 : -1;
    }

    @Override
    public int read(byte[] out, int off, int len) throws IOException {
        if (off < 0 || len < 0 || off > out.length - len) throw new IndexOutOfBoundsException();
        if (len == 0) return 0;
        if (!ready()) return -1;
        int take = Math.min(len, limit - next);
        System.arraycopy(block, next, out, off, take);
        next += take;
        return take;
    }

    void drain() throws IOException {
        while (ready()) next = limit;
    }

    private boolean ready() throws IOException {
        if (failure != null) throw failure;
        try {
            while (next == limit) {
                if (state == Pop3Wire.BODY_DONE) return false;
                int progress = Pop3Wire.readBody(source, block, state);
                state = Pop3Wire.state(progress);
                limit = Pop3Wire.written(progress);
                next = 0;
            }
            return true;
        } catch (IOException e) {
            failure = e;
            throw e;
        }
    }
}
