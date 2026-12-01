package app.smallthings.email.legacy.mail.filter;


import java.io.IOException;

import okio.Buffer;
import okio.ByteString;
import org.junit.Before;
import org.junit.Test;

import static junit.framework.Assert.assertEquals;


public class SmtpDataStuffingTest {
    private Buffer buffer;
    private SmtpDataStuffing smtpDataStuffing;

    @Before
    public void setUp() throws Exception {
        buffer = new Buffer();
        smtpDataStuffing = new SmtpDataStuffing(buffer.outputStream());
    }

    @Test
    public void dotAtStartOfLine() throws IOException {
        smtpDataStuffing.write(bytesFor("Hello dot\r\n."));

        assertEquals("Hello dot\r\n..", buffer.readUtf8());
    }

    @Test
    public void dotAtStartOfStream() throws IOException {
        smtpDataStuffing.write(bytesFor(".Hello dots"));

        assertEquals("..Hello dots", buffer.readUtf8());
    }

    @Test
    public void linesNotStartingWithDot() throws IOException {
        smtpDataStuffing.write(bytesFor("Hello\r\nworld\r\n"));

        assertEquals("Hello\r\nworld\r\n", buffer.readUtf8());
    }

    @Test
    public void dotsThatNeedStuffingMixedWithOnesThatDoNot() throws IOException {
        smtpDataStuffing.write(bytesFor("\r\n.Hello . dots.\r\n..\r\n.\r\n..."));

        assertEquals("\r\n..Hello . dots.\r\n...\r\n..\r\n....", buffer.readUtf8());
    }

    @Test
    public void bulkWritesRespectSlicesAndSplitLineEndings() throws IOException {
        byte[] first = bytesFor("x..start\rx");
        smtpDataStuffing.write(first, 1, first.length - 2);
        smtpDataStuffing.flush();
        smtpDataStuffing.write('\n');
        byte[] second = bytesFor("x.end.\n.x");
        smtpDataStuffing.write(second, 1, second.length - 2);
        smtpDataStuffing.write(second, second.length, 0);

        assertEquals("...start\r\n..end.\n.", buffer.readUtf8());
    }

    @Test
    public void forwardOpaqueBytesWithoutChangingTheirValues() throws IOException {
        byte[] input = new byte[] { '\r', '\n', '.', (byte) 0x80, '.', (byte) 0xff };
        smtpDataStuffing.write(input);
        assertEquals("0d0a2e2e802eff", buffer.readByteString().hex());
    }

    private byte[] bytesFor(String input) {
        return ByteString.encodeUtf8(input).toByteArray();
    }
}
