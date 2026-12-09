package app.smallthings.email.legacy.message.extractors;

import app.smallthings.email.compat.legacy.message.extractors.PreviewResult;
import app.smallthings.email.compat.legacy.message.extractors.PreviewResult.PreviewType;
import app.smallthings.email.legacy.logging.Log;
import app.smallthings.email.legacy.mail.Body;
import app.smallthings.email.legacy.mail.internet.MimeMessage;
import app.smallthings.email.legacy.mail.internet.TextBody;
import net.thunderbird.components.core.logging.testing.TestLogger;
import org.junit.Before;
import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class MessagePreviewCreatorTest {
    private final MessagePreviewCreator creator = MessagePreviewCreator.newInstance();

    @Before
    public void setUp() {
        Log.INSTANCE.setLogger(new TestLogger());
    }

    @Test
    public void noTextPartOrMissingBodyHasNoPreview() {
        check(message("image/gif", new TextBody("not a text part")), PreviewType.NONE, null);
        check(message("text/plain", null), PreviewType.NONE, null);
        // The finder accepted the part, but it no longer has a body at extraction time.
        check(new MimeMessage() {
            private boolean found;
            @Override public String getMimeType() { return "text/plain"; }
            @Override public Body getBody() {
                if (found) return null;
                found = true;
                return new TextBody("withdrawn");
            }
        }, PreviewType.NONE, null);
    }

    @Test
    public void unreadableBodyAndUnexpectedFailureAreNotEmptyPreviews() {
        check(message("text/plain", new TextBody(null)), PreviewType.ERROR, null);
        check(message("text/plain", new TextBody("") {
            @Override public String getRawText() { throw new IllegalStateException("fixture read failure"); }
        }), PreviewType.ERROR, null);
    }

    @Test
    public void plainAndHtmlUseTheRealPreviewBackend() {
        check(message("text/plain", new TextBody("")), PreviewType.TEXT, "");
        check(message("text/plain", new TextBody("one  two")), PreviewType.TEXT, "one two");
        check(message("text/html", new TextBody("<b>one</b> two")), PreviewType.TEXT, "one two");
    }

    private static MimeMessage message(String type, Body body) {
        return new MimeMessage() {
            @Override public String getMimeType() { return type; }
            @Override public Body getBody() { return body; }
        };
    }

    private void check(MimeMessage message, PreviewType type, String text) {
        PreviewResult result = creator.createPreview(message);
        assertEquals(type, result.getPreviewType());
        assertEquals(text != null, result.isPreviewTextAvailable());
        if (text != null) assertEquals(text, result.getPreviewText());
    }
}
