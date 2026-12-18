package app.smallthings.email.legacy.mail.internet;


import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import app.smallthings.email.legacy.mail.Body;
import app.smallthings.email.legacy.mail.Part;
import app.smallthings.email.core.common.exception.MessagingException;
import app.smallthings.email.legacy.mailstore.BinaryMemoryBody;
import app.smallthings.email.legacy.logging.Log;
import net.thunderbird.components.core.logging.testing.TestLogger;
import org.apache.james.mime4j.util.MimeUtil;
import org.junit.Before;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;


public class MessageExtractorTest {
    private MimeBodyPart part;


    @Before
    public void setUp() throws Exception {
        Log.logger = new TestLogger();
        part = new MimeBodyPart();
    }

    @Test
    public void alternativeGroupsChooseWholeWinningBranchesAndKeepSkippedFiles() throws Exception {
        MimeBodyPart first = new MimeBodyPart(new TextBody("A"), "text/plain");
        MimeBodyPart second = new MimeBodyPart(new TextBody("B"), "text/plain");
        MimeBodyPart rich = new MimeBodyPart(new TextBody("<i>C</i>"), "text/html");
        MimeBodyPart other = new MimeBodyPart(new TextBody("D"), "text/plain");
        MimeMultipart mixed = MimeMultipart.newInstance();
        mixed.addBodyPart(first);
        mixed.addBodyPart(second);
        MimeMultipart tree = new MimeMultipart("multipart/alternative", "synthetic");
        tree.addBodyPart(new MimeBodyPart(mixed, "multipart/mixed"));
        tree.addBodyPart(rich);
        tree.addBodyPart(other);
        MimeBodyPart root = new MimeBodyPart(tree, "multipart/alternative");
        List<Viewable> views = new ArrayList<>();
        List<Part> files = new ArrayList<>();
        MessageExtractor.findViewablesAndAttachments(root, views, files);
        assertEquals(1, views.size());
        Viewable.Alternative chosen = (Viewable.Alternative) views.get(0);
        assertEquals(2, chosen.getText().size());
        assertEquals(1, chosen.getHtml().size());
        assertEquals(List.of(other), files);
        assertEquals(Set.of(first, second, rich), MessageExtractor.getTextParts(root));
    }

    @Test
    public void oversizedMultipartHoldsDraftAndDoesNotPublishPartialOutput() throws Exception {
        MimeMultipart tree = new MimeMultipart("synthetic");
        MimeBodyPart child = new MimeBodyPart(new TextBody("child"), "text/plain");
        for (int i = 0; i < 65_536; i++) tree.addBodyPart(child);
        MimeBodyPart root = new MimeBodyPart(tree, "multipart/mixed");
        org.junit.Assert.assertTrue(MessageExtractor.hasMissingParts(root));
        List<Viewable> views = new ArrayList<>();
        org.junit.Assert.assertThrows(MessagingException.class,
                () -> MessageExtractor.findViewablesAndAttachments(root, views, null));
        org.junit.Assert.assertTrue(views.isEmpty());
    }

    @Test
    public void getTextFromPart_withNoBody_shouldReturnNull() throws Exception {
        part.setBody(null);

        String result = MessageExtractor.getTextFromPart(part);

        assertNull(result);
    }

    @Test
    public void getTextFromPart_withTextBody_shouldReturnText() throws Exception {
        part.setHeader(MimeHeader.HEADER_CONTENT_TYPE, "text/plain; charset=utf-8");
        BinaryMemoryBody body = new BinaryMemoryBody("Sample text body".getBytes(), MimeUtil.ENC_8BIT);
        part.setBody(body);

        String result = MessageExtractor.getTextFromPart(part);

        assertEquals("Sample text body", result);
    }

    @Test
    public void getTextFromPart_withRawDataBodyWithNonText_shouldReturnNull() throws Exception {
        part.setHeader(MimeHeader.HEADER_CONTENT_TYPE, "image/jpeg");
        BinaryMemoryBody body = new BinaryMemoryBody("Sample text body".getBytes(), MimeUtil.ENC_8BIT);
        part.setBody(body);

        String result = MessageExtractor.getTextFromPart(part);

        assertNull(result);
    }

    @Test
    public void getTextFromPart_withExceptionThrownGettingInputStream_shouldReturnNull() throws Exception {
        part.setHeader(MimeHeader.HEADER_CONTENT_TYPE, "text/html");
        Body body = mock(Body.class);
        when(body.getInputStream()).thenThrow(new MessagingException("Test"));
        part.setBody(body);

        String result = MessageExtractor.getTextFromPart(part);

        assertNull(result);
    }

    @Test
    public void getTextFromPart_withUnknownEncoding_shouldReturnUnmodifiedBodyContents() throws Exception {
        part.setHeader(MimeHeader.HEADER_CONTENT_TYPE, "text/plain");
        String bodyText = "Sample text body";
        BinaryMemoryBody body = new BinaryMemoryBody(bodyText.getBytes(), "unknown encoding");
        part.setBody(body);

        String result = MessageExtractor.getTextFromPart(part);

        assertEquals(bodyText, result);
    }

    @Test
    public void getTextFromPart_withPlainTextWithCharsetInContentTypeRawDataBody_shouldReturnText() throws Exception {
        part.setHeader(MimeHeader.HEADER_CONTENT_TYPE, "text/plain; charset=UTF-8");
        BinaryMemoryBody body = new BinaryMemoryBody("Sample text body".getBytes(), MimeUtil.ENC_8BIT);
        part.setBody(body);

        String result = MessageExtractor.getTextFromPart(part);

        assertEquals("Sample text body", result);
    }

    @Test
    public void getTextFromPart_withHtmlWithCharsetInContentTypeRawDataBody_shouldReturnHtmlText() throws Exception {
        part.setHeader(MimeHeader.HEADER_CONTENT_TYPE, "text/html; charset=UTF-8");
        BinaryMemoryBody body = new BinaryMemoryBody(
                "<html><body>Sample text body</body></html>".getBytes(), MimeUtil.ENC_8BIT);
        part.setBody(body);

        String result = MessageExtractor.getTextFromPart(part);

        assertEquals("<html><body>Sample text body</body></html>", result);
    }

    @Test
    public void getTextFromPart_withHtmlWithCharsetInHtmlRawDataBody_shouldReturnHtmlText() throws Exception {
        String bodyText = "<html><head>" +
                "<meta http-equiv=\"Content-Type\" content=\"text/html; charset=UTF-8\">" +
                "</head><body>Sample text body</body></html>";
        BinaryMemoryBody body = new BinaryMemoryBody(bodyText.getBytes(), MimeUtil.ENC_8BIT);
        part.setHeader(MimeHeader.HEADER_CONTENT_TYPE, "text/html");
        part.setBody(body);

        String result = MessageExtractor.getTextFromPart(part);

        assertNotNull(result);
        assertEquals(bodyText, result);
    }
}
