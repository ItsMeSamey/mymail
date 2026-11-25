package app.smallthings.email.legacy.mail.store.pop3;


import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;


class Pop3ResponseInputStream extends InputStream {
    private InputStream mIn;
    private boolean mStartOfLine = true;
    private boolean mFinished;
    private IOException failure;

    Pop3ResponseInputStream(InputStream in) {
        mIn = in;
    }

    @Override
    public int read() throws IOException {
        if (failure != null) {
            throw failure;
        }
        if (mFinished) {
            return -1;
        }
        int d = readRequiredByte();
        if (mStartOfLine && d == '.') {
            d = readRequiredByte();
            if (d == '\r') {
                if (readRequiredByte() != '\n') {
                    failure = new IOException("Invalid POP3 message terminator");
                    throw failure;
                }
                mFinished = true;
                return -1;
            }
        }

        mStartOfLine = (d == '\n');

        return d;
    }
    private int readRequiredByte() throws IOException {
        try {
            int value = mIn.read();
            if (value == -1) {
                throw new EOFException("Incomplete POP3 message response");
            }
            return value;
        } catch (IOException exception) {
            failure = exception;
            throw exception;
        }
    }
}
