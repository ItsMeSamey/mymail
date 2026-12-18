package app.smallthings.email.legacy.message.signature;


import org.junit.Test;

import static org.junit.Assert.assertEquals;


public class TextSignatureRemoverTest {
    @Test
    public void shouldStripSignature() throws Exception {
        String text = "This is the body text\r\n" +
                "\r\n" +
                "-- \r\n" +
                "Sent from my Android device with Email. Please excuse my brevity.";

        String withoutSignature = app.smallthings.email.legacy.message.quote.ComposeQuote.stripSignature(text);

        assertEquals("This is the body text\r\n\r\n", withoutSignature);
    }
}
