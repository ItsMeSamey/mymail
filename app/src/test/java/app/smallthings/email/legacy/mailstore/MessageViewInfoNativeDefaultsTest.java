package app.smallthings.email.legacy.mailstore;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import app.smallthings.email.compat.html.cleaner.HtmlProcessor;
import app.smallthings.email.compat.html.cleaner.MessageHtmlSource;
import app.smallthings.email.legacy.LegacyMailRobolectricTest;
import app.smallthings.email.legacy.TestCoreResourceProvider;
import app.smallthings.email.legacy.mail.Part;
import app.smallthings.email.legacy.mail.internet.MessageExtractor;
import app.smallthings.email.legacy.mail.internet.Viewable;
import app.smallthings.email.legacy.mail.internet.Viewable.Alternative;
import app.smallthings.email.legacy.mail.internet.Viewable.MessageHeader;
import app.smallthings.email.legacy.mail.internet.Viewable.Text;
import app.smallthings.email.legacy.mailstore.MessageViewInfoExtractor.ViewableExtractedText;
import org.junit.Test;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.ConscryptMode;
import org.robolectric.annotation.GraphicsMode;

import static app.smallthings.email.legacy.mail.testing.message.TestMessageConstructionUtils.bodypart;
import static app.smallthings.email.legacy.mail.testing.message.TestMessageConstructionUtils.messageFromBody;
import static app.smallthings.email.legacy.mail.testing.message.TestMessageConstructionUtils.multipart;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@Config(sdk = 28)
@GraphicsMode(GraphicsMode.Mode.LEGACY)
@ConscryptMode(ConscryptMode.Mode.OFF)
public class MessageViewInfoNativeDefaultsTest extends LegacyMailRobolectricTest {
    private HtmlProcessor processor() {
        HtmlProcessor processor = mock(HtmlProcessor.class);
        when(processor.processAuthoredForDisplay(any(MessageHtmlSource.class), isNull()))
                .thenAnswer(invocation -> ((MessageHtmlSource) invocation.getArguments()[0]).getHtml());
        when(processor.processForDisplay(anyString())).thenAnswer(invocation -> invocation.getArguments()[0]);
        when(processor.processGeneratedContentForDisplay(anyString()))
                .thenAnswer(invocation -> invocation.getArguments()[0]);
        return processor;
    }

    private ViewableExtractedText extract(Part part, HtmlProcessor processor) throws Exception {
        List<Viewable> viewables = new ArrayList<>();
        MessageExtractor.findViewablesAndAttachments(part, viewables, new ArrayList<>());
        return extractor(processor).extractTextFromViewables(viewables);
    }

    private MessageViewInfoExtractor extractor(HtmlProcessor processor) {
        return new MessageViewInfoExtractor(null, processor, new TestCoreResourceProvider());
    }

    @Test
    public void escapedPlainContentOptsInWithoutTreatingLiteralMarkupAsAuthoredHtml() throws Exception {
        String source = "<p style=\"background:white\">Literal plain text</p>";
        HtmlProcessor processor = processor();
        ViewableExtractedText result = extract(bodypart("text/plain", source), processor);
        assertEquals(source, result.text);
        assertTrue(result.html.contains("&lt;p"));
        assertFalse(result.html.contains("<p style=\"background:white\">"));
        verify(processor).processGeneratedContentForDisplay(anyString());
        verify(processor, never()).processForDisplay(anyString());
    }

    @Test
    public void senderBackgroundOnlyHtmlUsesAuthoredProcessor() throws Exception {
        String source = "<html><body style=\"background:white\">" +
                "<div style=\"background:white\">No foreground specified</div></body></html>";
        HtmlProcessor processor = processor();
        ViewableExtractedText result = extract(bodypart("text/html", source), processor);
        assertEquals(source, result.html);
        verify(processor).processAuthoredForDisplay(any(MessageHtmlSource.class), isNull());
        verify(processor, never()).processGeneratedContentForDisplay(anyString());
    }

    @Test
    public void selectedHtmlAlternativeCannotInheritTrustFromPlainAlternative() throws Exception {
        String html = "<div style=\"background:white\">HTML chosen</div>";
        HtmlProcessor processor = processor();
        ViewableExtractedText result = extract(multipart("alternative",
                bodypart("text/plain", "plain retained"), bodypart("text/html", html)), processor);
        assertEquals("plain retained", result.text);
        assertEquals(html, result.html);
        verify(processor).processForDisplay(anyString());
        verify(processor, never()).processGeneratedContentForDisplay(anyString());
    }

    @Test
    public void nestedPlainOnlyAlternativesFollowTheActualSelectedDisplayBranch() throws Exception {
        Text text = new Text(bodypart("text/plain", "plain nested"));
        Alternative inner = new Alternative(Collections.singletonList(text), Collections.emptyList());
        Alternative outer = new Alternative(Collections.singletonList(inner), Collections.emptyList());
        HtmlProcessor processor = processor();
        ViewableExtractedText result = extractor(processor)
                .extractTextFromViewables(Collections.singletonList(outer));
        assertEquals("plain nested", result.text);
        assertTrue(result.html.contains("plain nested"));
        verify(processor).processGeneratedContentForDisplay(anyString());
        verify(processor, never()).processForDisplay(anyString());
    }

    @Test
    public void mixedPlainAndHtmlUsesOriginalPathForWholeDocument() throws Exception {
        HtmlProcessor processor = processor();
        ViewableExtractedText result = extract(multipart("mixed",
                bodypart("text/plain", "plain"), bodypart("text/html", "<div>HTML</div>")), processor);
        assertTrue(result.html.contains("plain"));
        assertTrue(result.html.contains("<div>HTML</div>"));
        verify(processor).processForDisplay(anyString());
        verify(processor, never()).processGeneratedContentForDisplay(anyString());
    }

    @Test
    public void generatedEmbeddedHeaderWithPlainBodyUsesGeneratedAdmission() throws Exception {
        Text text = new Text(bodypart("text/plain", "nested"));
        MessageHeader header = new MessageHeader(bodypart("message/rfc822"),
                messageFromBody(bodypart("text/plain", "header owner")));
        HtmlProcessor processor = processor();
        ViewableExtractedText result = extractor(processor).extractTextFromViewables(Arrays.asList(header, text));
        assertTrue(result.html.contains("Subject:"));
        assertTrue(result.html.contains("nested"));
        verify(processor).processGeneratedContentForDisplay(anyString());
        verify(processor, never()).processForDisplay(anyString());
    }

    @Test
    public void unknownViewableWithPlainBodyUsesOriginalPath() throws Exception {
        Text text = new Text(bodypart("text/plain", "nested"));
        HtmlProcessor processor = processor();
        extractor(processor).extractTextFromViewables(Arrays.asList(new Viewable() { }, text));
        verify(processor).processForDisplay(anyString());
        verify(processor, never()).processGeneratedContentForDisplay(anyString());
    }
}
