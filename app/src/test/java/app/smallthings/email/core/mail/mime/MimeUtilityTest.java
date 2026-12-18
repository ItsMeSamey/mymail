package app.smallthings.email.legacy.mail.internet;


import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;


public class MimeUtilityTest {
    @Test
    public void transfer_lateFlushKeepsOnlyUndecidedTailAcrossRefills() throws Exception {
        byte[] wire = new byte[16386];
        Arrays.fill(wire, (byte) ' ');
        wire[0] = 'X';
        wire[wire.length - 1] = 'Y';
        try (InputStream in = MimeUtility.decodeTransfer(new ByteArrayInputStream(wire), false)) {
            assertEquals('X', in.read());
            byte[] rest = new byte[wire.length - 1];
            for (int i = 0; i < rest.length; ) {
                int n = in.read(rest, i, Math.min(127, rest.length - i));
                assertTrue(n > 0);
                i += n;
            }
            assertArrayEquals(Arrays.copyOfRange(wire, 1, wire.length), rest);
            assertEquals(-1, in.read());
        }
    }

    @Test
    public void transfer_unresolvedSpacesDoNotEscapeAndOverLimitPoisonsStream() throws Exception {
        byte[] blanks = new byte[16385];
        Arrays.fill(blanks, (byte) ' ');
        try (InputStream in = MimeUtility.decodeTransfer(new ByteArrayInputStream(blanks, 0, 16384), false)) {
            assertEquals(-1, in.read());
        }
        try (InputStream in = MimeUtility.decodeTransfer(new ByteArrayInputStream(blanks), false)) {
            for (int attempt = 0; attempt < 2; attempt++) {
                try {
                    in.read();
                    fail("Oversized pending whitespace must not produce a successful prefix");
                } catch (IOException expected) {
                    assertEquals(attempt == 0 ? "Could not decode MIME body" : "MIME stream unavailable",
                            expected.getMessage());
                }
            }
        }
    }

    @Test
    public void transfer_base64PaddedTailSurvivesNoOutputAndFullBlock() throws Exception {
        // First block carries three sextets. The next consumes 4095 more
        // and a padding byte: 1024 complete triples and one final byte.
        byte[] wire = new byte[8192];
        Arrays.fill(wire, (byte) 'A');
        Arrays.fill(wire, 3, 4096, (byte) ' ');
        wire[wire.length - 1] = '=';
        try (InputStream in = MimeUtility.decodeTransfer(new ByteArrayInputStream(wire), true)) {
            byte[] block = new byte[4096];
            assertEquals(3073, in.read(block));
            assertEquals(-1, in.read());
        }
    }

    @Test
    public void isMultipart_withLowerCaseMultipart_shouldReturnTrue() throws Exception {
        assertTrue(MimeUtility.isMultipart("multipart/mixed"));
    }

    @Test
    public void isMultipart_withUpperCaseMultipart_shouldReturnTrue() throws Exception {
        assertTrue(MimeUtility.isMultipart("MULTIPART/ALTERNATIVE"));
    }

    @Test
    public void isMultipart_withMixedCaseMultipart_shouldReturnTrue() throws Exception {
        assertTrue(MimeUtility.isMultipart("Multipart/Alternative"));
    }

    @Test
    public void isMultipart_withoutMultipart_shouldReturnFalse() throws Exception {
        assertFalse(MimeUtility.isMultipart("message/rfc822"));
    }

    @Test
    public void isMultipart_withNullArgument_shouldReturnFalse() throws Exception {
        assertFalse(MimeUtility.isMultipart(null));
    }

    @Test
    public void isMessage_withLowerCaseMessage_shouldReturnTrue() throws Exception {
        assertTrue(MimeUtility.isMessage("message/rfc822"));
    }

    @Test
    public void isMessage_withUpperCaseMessage_shouldReturnTrue() throws Exception {
        assertTrue(MimeUtility.isMessage("MESSAGE/RFC822"));
    }

    @Test
    public void isMessage_withMixedCaseMessage_shouldReturnTrue() throws Exception {
        assertTrue(MimeUtility.isMessage("Message/Rfc822"));
    }

    @Test
    public void isMessage_withoutMessageRfc822_shouldReturnFalse() throws Exception {
        assertFalse(MimeUtility.isMessage("Message/Partial"));
    }

    @Test
    public void isMessage_withoutMessage_shouldReturnFalse() throws Exception {
        assertFalse(MimeUtility.isMessage("multipart/mixed"));
    }

    @Test
    public void isMessage_withNullArgument_shouldReturnFalse() throws Exception {
        assertFalse(MimeUtility.isMessage(null));
    }

    @Test
    public void isSameMimeType_withSameTypeAndCase_shouldReturnTrue() throws Exception {
        assertTrue(MimeUtility.isSameMimeType("text/plain", "text/plain"));
    }

    @Test
    public void isSameMimeType_withSameTypeButMixedCase_shouldReturnTrue() throws Exception {
        assertTrue(MimeUtility.isSameMimeType("text/plain", "Text/Plain"));
    }

    @Test
    public void isSameMimeType_withSameTypeAndLowerAndUpperCase_shouldReturnTrue() throws Exception {
        assertTrue(MimeUtility.isSameMimeType("TEXT/PLAIN", "text/plain"));
    }

    @Test
    public void isSameMimeType_withDifferentType_shouldReturnFalse() throws Exception {
        assertFalse(MimeUtility.isSameMimeType("text/plain", "text/html"));
    }

    @Test
    public void isSameMimeType_withFirstArgumentBeingNull_shouldReturnFalse() throws Exception {
        assertFalse(MimeUtility.isSameMimeType(null, "text/html"));
    }

    @Test
    public void isSameMimeType_withSecondArgumentBeingNull_shouldReturnFalse() throws Exception {
        assertFalse(MimeUtility.isSameMimeType("text/html", null));
    }
}
