package app.smallthings.email.legacy.mail.internet;


import java.io.IOException;

import app.smallthings.email.core.common.exception.MessagingException;
import okio.Buffer;
import org.apache.james.mime4j.util.MimeUtil;
import org.junit.Test;

import static org.junit.Assert.assertEquals;


public class TextBodyTest {
    @Test
    public void getSize_withSignUnsafeData_shouldReturnCorrectValue() throws Exception {
        TextBody textBody = new TextBody("From Bernd");
        textBody.setEncoding(MimeUtil.ENC_QUOTED_PRINTABLE);

        long result = textBody.getSize();
        
        int outputSize = getSizeOfSerializedBody(textBody);
        assertEquals(outputSize, result);
    }

    @Test
    public void sizeUsesLegacyUtf8ForSplitPairsAndMalformedUnits() throws Exception {
        String input = "a".repeat(511) + new String(new char[] {
                '\ud83d', '\ude00', '\ud800', 'A', '\udc00', '\u00e9', '\r', '\n'
        }) + "From . \r\n";
        String malformed = new String(new String(new char[]{(char) 0xd800})
                .getBytes(java.nio.charset.StandardCharsets.UTF_8), java.nio.charset.StandardCharsets.UTF_8);
        String legacyProjection = "a".repeat(511) + new String(Character.toChars(0x1F600)) +
                malformed + "A" + malformed + "é\r\nFrom . \r\n";
        assertEquals(legacyProjection.getBytes(java.nio.charset.StandardCharsets.UTF_8).length,
                input.getBytes(java.nio.charset.StandardCharsets.UTF_8).length);
        for (String mode : new String[]{MimeUtil.ENC_8BIT, MimeUtil.ENC_QUOTED_PRINTABLE}) {
            TextBody original = new TextBody(input);
            original.setEncoding(mode);
            TextBody explicit = new TextBody(legacyProjection);
            explicit.setEncoding(mode);
            assertEquals(getSizeOfSerializedBody(explicit), original.getSize());
            assertEquals(getSizeOfSerializedBody(original), original.getSize());
        }
    }

    private int getSizeOfSerializedBody(TextBody textBody) throws IOException, MessagingException {
        Buffer buffer = new Buffer();
        textBody.writeTo(buffer.outputStream());
        return buffer.readByteString().size();
    }
}
