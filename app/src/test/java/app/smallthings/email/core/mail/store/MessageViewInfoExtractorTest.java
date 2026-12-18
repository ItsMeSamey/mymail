package app.smallthings.email.legacy.mailstore;


import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TimeZone;
import java.util.concurrent.atomic.AtomicBoolean;

import android.app.Application;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.net.Uri;
import androidx.annotation.NonNull;

import app.smallthings.email.compat.legacy.di.DI;
import app.smallthings.email.legacy.LegacyMailRobolectricTest;
import app.smallthings.email.legacy.TestCoreResourceProvider;
import app.smallthings.email.legacy.mail.Address;
import app.smallthings.email.legacy.mail.Body;
import app.smallthings.email.legacy.mail.BodyPart;
import app.smallthings.email.legacy.mail.Message;
import app.smallthings.email.core.common.exception.MessagingException;
import app.smallthings.email.legacy.mail.Part;
import app.smallthings.email.legacy.mail.internet.MessageExtractor;
import app.smallthings.email.legacy.mail.internet.MimeBodyPart;
import app.smallthings.email.legacy.mail.internet.MimeHeader;
import app.smallthings.email.legacy.mail.internet.MimeMessage;
import app.smallthings.email.legacy.mail.internet.MimeMessageHelper;
import app.smallthings.email.legacy.mail.internet.MimeMultipart;
import app.smallthings.email.legacy.mail.internet.TextBody;
import app.smallthings.email.legacy.mail.internet.Viewable;
import app.smallthings.email.legacy.mail.internet.Viewable.MessageHeader;
import app.smallthings.email.legacy.mailstore.CryptoResultAnnotation.CryptoError;
import app.smallthings.email.legacy.mailstore.MessageViewInfoExtractor.ViewableExtractedText;
import app.smallthings.email.legacy.message.extractors.AttachmentInfoExtractor;
import app.smallthings.email.compat.html.cleaner.HtmlProcessor;
import app.smallthings.email.compat.html.cleaner.MessageHtmlSource;
import app.smallthings.email.compat.html.cleaner.HtmlHeadPrefixProvider;
import app.smallthings.email.legacy.message.html.HtmlConverter;
import app.smallthings.email.legacy.message.html.MessageHtmlThemeSlot;
import app.smallthings.email.compat.html.cleaner.ReaderHtmlCache;
import app.smallthings.email.legacy.logging.Log;
import net.thunderbird.components.core.logging.testing.TestLogger;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import app.smallthings.email.compat.html.cleaner.ReaderEmptyBody;
import org.junit.rules.TemporaryFolder;
import org.mockito.invocation.InvocationOnMock;
import org.mockito.stubbing.Answer;
import org.openintents.openpgp.OpenPgpDecryptionResult;
import org.robolectric.RuntimeEnvironment;

import static app.smallthings.email.legacy.mail.testing.message.TestMessageConstructionUtils.bodypart;
import static app.smallthings.email.legacy.mail.testing.message.TestMessageConstructionUtils.messageFromBody;
import static app.smallthings.email.legacy.mail.testing.message.TestMessageConstructionUtils.multipart;
import static junit.framework.Assert.assertEquals;
import static junit.framework.Assert.assertFalse;
import static junit.framework.Assert.assertNotSame;
import static junit.framework.Assert.assertNull;
import static junit.framework.Assert.assertSame;
import static junit.framework.Assert.assertTrue;
import static org.apache.james.mime4j.util.MimeUtil.ENC_8BIT;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;


@SuppressWarnings("WeakerAccess")
public class MessageViewInfoExtractorTest extends LegacyMailRobolectricTest {
    public static final String BODY_TEXT = "Email rocks :>";
    public static final String BODY_TEXT_HTML = "<div dir=\"auto\">Email rocks :&gt;</div>";
    public static final String BODY_TEXT_FLOWED = "Email rocks :> \r\nflowed line\r\nnot flowed line";
    public static final String SUBJECT = "sabject";
    public static final String PROTECTED_SUBJECT = "protected subject";


    private MessageViewInfoExtractor messageViewInfoExtractor;
    private Application context;
    private AttachmentInfoExtractor attachmentInfoExtractor;

    @Rule
    public TemporaryFolder temporaryFolder = new TemporaryFolder();


    @Before
    public void setUp() throws Exception {
        Log.logger = new TestLogger();
        context = RuntimeEnvironment.getApplication();

        HtmlProcessor htmlProcessor = createFakeHtmlProcessor();
        attachmentInfoExtractor = spy(DI.get(AttachmentInfoExtractor.class));
        messageViewInfoExtractor = new MessageViewInfoExtractor(attachmentInfoExtractor, htmlProcessor,
                new TestCoreResourceProvider());
    }

    @Test
    public void eligibleReaderLookaheadMatchesNormalMimeDecodeAndSanitizedDisplay() throws Exception {
        String source = "<p>R\u00e9sum\u00e9</p><script>alert(1)</script><img src='https://fixture.invalid/image.png'>";
        LocalMessage message = readerHtmlMessage(new BinaryMemoryBody(source.getBytes(StandardCharsets.UTF_8), ENC_8BIT));
        HtmlProcessor processor = new HtmlProcessor(Set.of("reader"), () -> "");
        MessageViewInfoExtractor extractor = new MessageViewInfoExtractor(attachmentInfoExtractor, processor,
                new TestCoreResourceProvider()).forReader();
        ReaderHtmlCache cache = ReaderHtmlCache.shared;
        cache.clear();
        try {
            ReaderHtmlCache.Message owner = cache.messageAtGeneration(cache.currentGeneration(), "lookahead", 1, 2, "neighbor");
            List<String> phases = new ArrayList<>();
            String uncached = extractor.extractMessageForView(message, null, false).text;
            String prepared = extractor.prepareReaderDocumentHtml(message, owner, () -> true);
            String cached = extractor.extractMessageForView(message, null, false,
                    owner.withQaObserver(phase -> { phases.add(phase); return kotlin.Unit.INSTANCE; })).text;

            assertEquals(uncached, cached);
            assertEquals(cached, prepared);
            assertTrue(app.smallthings.email.legacy.helper.Utility.hasExternalImages(prepared));
            assertNull(extractor.prepareReaderDocumentHtml(message, owner, () -> false));
            assertTrue(cached.contains("R\u00e9sum\u00e9"));
            assertFalse(cached.contains("<script"));
            assertTrue(phases.contains("cache-hit"));
        } finally {
            cache.clear();
        }
    }

    @Test
    public void selectedReaderPassesDecodedAuthoredHtmlDirectlyToProcessor() throws Exception {
        String source = "<p>R\u00e9sum\u00e9</p><p>\u6771\u4eac</p>";
        Message message = messageFromBody(bodypart("text/html", source));
        ReaderHtmlCache.Message owner = readerSourceOwner();
        HtmlProcessor processor = createReaderSourceProcessor(owner);
        MessageViewInfoExtractor extractor = new MessageViewInfoExtractor(attachmentInfoExtractor, processor,
                new TestCoreResourceProvider());

        MessageViewInfo ordinary = extractor.extractMessageForView(message, null, false);
        MessageViewInfo selected = extractor.forReader().extractMessageForView(message, null, false, owner);

        assertEquals(source, ordinary.text);
        assertEquals(ordinary.text, selected.text);
        assertEquals(ordinary.textPlainFormatted, selected.textPlainFormatted);
        // The processor returns its exact argument so we can detect a full-source copy without timing.
        assertSame(source, ordinary.text);
        assertSame(source, selected.text);
        verify(processor).processAuthoredForDisplay(any(MessageHtmlSource.class), eq(owner));
    }

    @Test
    public void singleAuthoredPartUsesOriginalTextAndSameDisplayHtmlWithAttachment() throws Exception {
        String source = "<html><head><style>p { color: navy }</style></head><body>" +
                "<p>  Visit <a href='https://example.test/t'>the team</a>&nbsp;today.</p>" +
                "<blockquote>Previous line<br>Second line</blockquote><img src='cid:logo'></body></html>";
        MimeBodyPart file = bodypart("application/pdf", "fixture");
        setupAttachmentInfoForPart(file, mock(AttachmentViewInfo.class));
        Message message = messageFromBody(multipart("mixed", bodypart("text/html", source), file));
        HtmlProcessor processor = new HtmlProcessor(Set.of("reader"), () -> "");
        MessageViewInfoExtractor extractor = new MessageViewInfoExtractor(attachmentInfoExtractor, processor,
                new TestCoreResourceProvider());

        MessageViewInfo compose = extractor.extractMessageForView(message, null, false);
        MessageViewInfo reader = extractor.forReader().forHtmlDisplayOnly().extractMessageForView(
                message, null, false, readerSourceOwner());

        String plain = HtmlConverter.htmlToText(source);
        assertTrue(plain.contains("the team <https://example.test/t> today."));
        assertEquals(HtmlConverter.textToHtml(plain), compose.textPlainFormatted);
        assertEquals(processor.processForDisplay(source), compose.text);
        assertEquals(compose.text, reader.text);
        assertFalse(reader.hasExternalImages);
        assertEquals(ReaderEmptyBody.UNKNOWN, reader.emptyBodyEvidence);
    }

    @Test
    public void selectedReaderSharesGeneratedHtmlSourceWithFormattedPlainText() throws Exception {
        Message message = messageFromBody(bodypart("text/plain", "Cell < A & B\n\u00e9"));
        ReaderHtmlCache.Message owner = readerSourceOwner();
        HtmlProcessor processor = createReaderSourceProcessor(owner);
        MessageViewInfoExtractor extractor = new MessageViewInfoExtractor(attachmentInfoExtractor, processor,
                new TestCoreResourceProvider());
        MessageViewInfo ordinary = extractor.extractMessageForView(message, null, false);
        MessageViewInfo selected = extractor.forReader().forHtmlDisplayOnly()
                .extractMessageForView(message, null, false, owner);

        assertEquals(ordinary.text, selected.text);
        assertEquals(ordinary.textPlainFormatted, selected.textPlainFormatted);
        assertEquals(ReaderEmptyBody.VISIBLE_PLAIN_TEXT, ordinary.emptyBodyEvidence);
        assertEquals(ReaderEmptyBody.VISIBLE_PLAIN_TEXT, selected.emptyBodyEvidence);
        assertTrue(selected.text.contains("Cell &lt; A &amp; B"));
        assertNotSame(ordinary.textPlainFormatted, ordinary.text);
        assertSame(selected.textPlainFormatted, selected.text);
        verify(processor).processForDisplay(eq(ordinary.text), eq(true), eq(owner));
    }

    @Test
    public void selectedReaderPreservesMissingAndEmptyTextWithAttachments() throws Exception {
        ReaderHtmlCache.Message owner = readerSourceOwner();
        MessageViewInfoExtractor reader = new MessageViewInfoExtractor(attachmentInfoExtractor,
                createReaderSourceProcessor(owner), new TestCoreResourceProvider()).forReader();
        for (String mime : List.of("text/plain", "text/html")) {
            for (String body : new String[] { null, "" }) {
                BodyPart file = bodypart("application/pdf", "fixture");
                AttachmentViewInfo attachment = mock(AttachmentViewInfo.class);
                setupAttachmentInfoForPart(file, attachment);
                BodyPart text = body == null ? bodypart(mime) : bodypart(mime, body);
                Message message = messageFromBody(multipart("mixed", text, file));

                MessageViewInfo ordinary = messageViewInfoExtractor.extractMessageForView(message, null, false);
                MessageViewInfo selected = reader.extractMessageForView(message, null, false, owner);

                assertEquals(ordinary.text, selected.text);
                assertEquals(ordinary.textPlainFormatted, selected.textPlainFormatted);
                assertFalse(selected.hasNoViewableBodyParts);
                assertEquals(ordinary.isMessageIncomplete, selected.isMessageIncomplete);
                ReaderEmptyBody expected = body == null ? ReaderEmptyBody.UNKNOWN :
                        "text/plain".equals(mime) ? ReaderEmptyBody.EMPTY_PLAIN : ReaderEmptyBody.EMPTY_HTML;
                assertEquals(expected, selected.emptyBodyEvidence);
                assertSame(attachment, selected.attachments.get(0));
            }
        }
    }

    @Test
    public void selectedReaderPreservesCidResolutionForSingleHtmlViewable() throws Exception {
        String source = "<p>Inline image</p><img src='cid:fixture'>";
        MimeBodyPart image = bodypart("image/png", "fixture bytes");
        image.setHeader(MimeHeader.HEADER_CONTENT_ID, "<fixture>");
        image.setHeader(MimeHeader.HEADER_CONTENT_DISPOSITION, "inline; filename=fixture.png");
        Uri uri = Uri.parse("content://test/fixture");
        AttachmentViewInfo attachment = new AttachmentViewInfo(
                "image/png", "fixture.png", 13, uri, true, image, true);
        setupAttachmentInfoForPart(image, attachment);
        Message message = messageFromBody(multipart("related", bodypart("text/html", source), image));
        ReaderHtmlCache.Message owner = readerSourceOwner();
        MessageViewInfoExtractor reader = new MessageViewInfoExtractor(attachmentInfoExtractor,
                createReaderSourceProcessor(owner), new TestCoreResourceProvider()).forReader();

        MessageViewInfo selected = reader.extractMessageForView(message, null, false, owner);

        assertEquals(source, selected.text);
        assertSame(source, selected.text);
        assertEquals(List.of(attachment), selected.attachments);
        assertEquals(uri, selected.attachmentResolver.getAttachmentUriForContentId("fixture"));
        assertFalse(selected.hasNoViewableBodyParts);
        assertFalse(selected.hasExternalImages);
    }

    private ReaderHtmlCache.Message readerSourceOwner() {
        ReaderHtmlCache cache = ReaderHtmlCache.shared;
        return cache.messageAtGeneration(cache.currentGeneration(), "reader-source", 1, 2, "selected");
    }

    private HtmlProcessor createReaderSourceProcessor(ReaderHtmlCache.Message owner) {
        HtmlProcessor processor = createFakeHtmlProcessor();
        when(processor.processForDisplay(anyString(), anyBoolean(), eq(owner))).thenAnswer(
                invocation -> (String) invocation.getArguments()[0]);
        return processor;
    }

    @Test
    public void alternativeLookaheadDeclinesInlineEncryptedPlainSibling() throws Exception {
        Message message = messageFromBody(multipart("alternative",
                bodypart("text/plain", "-----BEGIN PGP MESSAGE-----\r\nsynthetic ciphertext"),
                bodypart("text/html", "<p>Untrusted alternative</p>")));
        ReaderHtmlCache cache = ReaderHtmlCache.shared;
        ReaderHtmlCache.Message owner = cache.messageAtGeneration(cache.currentGeneration(), "lookahead", 1, 2, "crypto");
        assertNull(messageViewInfoExtractor.prepareReaderDocumentHtml(message, owner, () -> true));
    }

    @Test
    public void passiveAlternativeRejectsSignedAndEncryptedPlainSiblings() throws Exception {
        ReaderHtmlCache cache = ReaderHtmlCache.shared;
        ReaderHtmlCache.Message owner = cache.messageAtGeneration(cache.currentGeneration(), "swipe", 1, 2, "crypto");
        for (String marker : List.of("-----BEGIN PGP SIGNED MESSAGE-----", "-----BEGIN PGP MESSAGE-----")) {
            Message message = messageFromBody(multipart("alternative",
                    bodypart("text/plain", marker + "\r\nSynthetic protected body"),
                    bodypart("text/html", "<p>Alternative</p>")));
            assertNull(messageViewInfoExtractor.passiveReaderDocumentHtml(message, owner, () -> true));
        }
    }

    @Test
    public void readerLookaheadCannotEvictSelectedDocumentWithDifferentDisplayPolicy() throws Exception {
        String selectedHtml = "<p>Selected message</p>";
        String neighborHtml = "<p>Adjacent message</p>";
        LocalMessage neighbor = readerHtmlMessage(new BinaryMemoryBody(neighborHtml.getBytes(StandardCharsets.UTF_8), ENC_8BIT));
        HtmlProcessor selectedProcessor = new HtmlProcessor(Set.of("selected"), () -> "");
        HtmlProcessor lookaheadProcessor = new HtmlProcessor(Set.of("lookahead"), () -> "");
        MessageViewInfoExtractor lookahead = new MessageViewInfoExtractor(attachmentInfoExtractor, lookaheadProcessor,
                new TestCoreResourceProvider()).forReader();
        ReaderHtmlCache cache = ReaderHtmlCache.shared;
        cache.clear();
        try {
            long generation = cache.currentGeneration();
            ReaderHtmlCache.Message selected = cache.messageAtGeneration(generation, "lookahead", 1, 2, "selected");
            ReaderHtmlCache.Message adjacent = cache.messageAtGeneration(generation, "lookahead", 1, 3, "neighbor");
            String initial = selectedProcessor.processForDisplay(selectedHtml, false, selected);

            assertFalse(lookahead.prepareReaderDocument(neighbor, adjacent, () -> true));

            assertSame(initial, selectedProcessor.processForDisplay(selectedHtml, false, selected));
        } finally {
            cache.clear();
        }
    }

    @Test
    public void readerLookaheadRetiredDuringMimeDecodeDoesNotPopulateCache() throws Exception {
        AtomicBoolean eligible = new AtomicBoolean(true);
        String source = "<p>Adjacent message</p>";
        BinaryMemoryBody body = new BinaryMemoryBody(source.getBytes(StandardCharsets.UTF_8), ENC_8BIT) {
            @Override
            public InputStream getInputStream() throws MessagingException {
                eligible.set(false);
                return super.getInputStream();
            }
        };
        LocalMessage message = readerHtmlMessage(body);
        HtmlProcessor processor = new HtmlProcessor(Set.of("reader"), () -> "");
        MessageViewInfoExtractor extractor = new MessageViewInfoExtractor(attachmentInfoExtractor, processor,
                new TestCoreResourceProvider()).forReader();
        ReaderHtmlCache cache = ReaderHtmlCache.shared;
        cache.clear();
        try {
            ReaderHtmlCache.Message owner = cache.messageAtGeneration(cache.currentGeneration(), "lookahead", 1, 2, "neighbor");
            List<String> phases = new ArrayList<>();
            assertFalse(extractor.prepareReaderDocument(message, owner, eligible::get));
            assertFalse(eligible.get());

            String selected = extractor.extractMessageForView(message, null, false,
                    owner.withQaObserver(phase -> { phases.add(phase); return kotlin.Unit.INSTANCE; })).text;
            assertTrue(selected.contains("Adjacent message"));
            assertTrue(phases.contains("cache-new-preparation"));
            assertFalse(phases.contains("cache-hit"));
        } finally {
            cache.clear();
        }
    }

    private LocalMessage readerHtmlMessage(BinaryMemoryBody body) {
        LocalMessage message = new LocalMessage(null, "neighbor", null, null, null) {
            @Override
            public String getMimeType() {
                return "text/html";
            }
        };
        message.setHeader(MimeHeader.HEADER_CONTENT_TYPE, "text/html; charset=utf-8");
        message.setBody(body);
        return message;
    }

    @Test
    public void extractDecryptedMultipartKeepsReadableBodyAndOtherAttachmentWhenExportFails() throws Exception {
        DeferredFileBody unavailableBody = mock(DeferredFileBody.class);
        when(unavailableBody.getEncoding()).thenReturn(ENC_8BIT);
        when(unavailableBody.getSize()).thenReturn(17L);
        when(unavailableBody.getFile()).thenThrow(new IOException("Attachment export unavailable"));
        MimeBodyPart unavailableAttachment = new MimeBodyPart(unavailableBody, "image/png");
        unavailableAttachment.setHeader(MimeHeader.HEADER_CONTENT_ID, "<unavailable-image>");
        unavailableAttachment.setHeader(MimeHeader.HEADER_CONTENT_DISPOSITION, "inline; filename=image.png");
        BodyPart availableAttachment = bodypart("application/octet-stream");
        AttachmentViewInfo availableAttachmentInfo = new AttachmentViewInfo(
                "application/octet-stream", "available.bin", 3, Uri.parse("content://test/attachment"),
                false, availableAttachment, true);
        setupAttachmentInfoForPart(availableAttachment, availableAttachmentInfo);
        String html = "<p>Readable decrypted text</p><img src=\"cid:unavailable-image\">";
        MimeBodyPart decryptedPayload = multipart("mixed",
                bodypart("text/html", html), unavailableAttachment, availableAttachment);
        Message message = messageFromBody(multipart("encrypted", "protocol=\"application/pgp-encrypted\"",
                bodypart("application/pgp-encrypted"), bodypart("application/octet-stream")));
        CryptoResultAnnotation annotation = CryptoResultAnnotation.createOpenPgpResultAnnotation(
                new OpenPgpDecryptionResult(OpenPgpDecryptionResult.RESULT_ENCRYPTED),
                null, null, null, decryptedPayload, false);

        MessageViewInfo result = messageViewInfoExtractor.extractMessageForView(
                message, createAnnotations(message, annotation), true);

        assertEquals(html, result.text);
        assertSame(annotation, result.cryptoResultAnnotation);
        assertEquals(2, result.attachments.size());
        AttachmentViewInfo unavailable = result.attachments.get(0);
        assertTrue(unavailable.isUnavailable());
        assertSame(unavailableAttachment, unavailable.part);
        assertEquals("image.png", unavailable.displayName);
        assertEquals(17L, unavailable.size);
        assertEquals(Uri.EMPTY, unavailable.internalUri);
        assertFalse(unavailable.isContentAvailable());
        assertFalse(unavailable.inlineAttachment);
        assertSame(availableAttachmentInfo, result.attachments.get(1));
        assertFalse(availableAttachmentInfo.isUnavailable());
        assertNull(result.attachmentResolver.getAttachmentUriForContentId("unavailable-image"));
        verify(unavailableBody).getFile();
    }

    @Test
    public void extractDecryptedAttachmentOnlyKeepsSubjectAndCryptoStateWhenExportFails() throws Exception {
        DeferredFileBody unavailableBody = mock(DeferredFileBody.class);
        when(unavailableBody.getEncoding()).thenReturn(ENC_8BIT);
        when(unavailableBody.getFile()).thenThrow(new IOException("Attachment export unavailable"));
        MimeBodyPart decryptedPayload = new MimeBodyPart(unavailableBody, "application/octet-stream");
        decryptedPayload.setHeader(MimeHeader.HEADER_CONTENT_DISPOSITION, "attachment; filename=file.bin");
        Message message = messageFromBody(multipart("encrypted", "protocol=\"application/pgp-encrypted\"",
                bodypart("application/pgp-encrypted"), bodypart("application/octet-stream")));
        message.setSubject(SUBJECT);
        CryptoResultAnnotation annotation = CryptoResultAnnotation.createOpenPgpResultAnnotation(
                new OpenPgpDecryptionResult(OpenPgpDecryptionResult.RESULT_ENCRYPTED),
                null, null, null, decryptedPayload, false);

        MessageViewInfo result = messageViewInfoExtractor.extractMessageForView(
                message, createAnnotations(message, annotation), true);

        assertEquals(SUBJECT, result.subject);
        assertSame(annotation, result.cryptoResultAnnotation);
        assertEquals("", result.text);
        assertEquals(1, result.attachments.size());
        AttachmentViewInfo attachment = result.attachments.get(0);
        assertTrue(attachment.isUnavailable());
        assertEquals("file.bin", attachment.displayName);
        assertEquals(Uri.EMPTY, attachment.internalUri);
        assertFalse(attachment.isContentAvailable());
    }

    @Test
    public void missingPreviouslyExportedFileHasNoUsableUriAndKeepsItsSize() throws Exception {
        File backingFile = temporaryFolder.newFile();
        DeferredFileBody body = new DeferredFileBody(() -> backingFile, "8bit");
        try (OutputStream output = body.getOutputStream()) {
            output.write(new byte[] { 1, 2, 3, 4 });
        }
        assertSame(backingFile, body.getFile());
        Files.delete(backingFile.toPath());

        AttachmentViewInfo attachment = attachmentInfoExtractor.extractAttachmentInfo(
                new MimeBodyPart(body, "application/octet-stream"));

        assertTrue(attachment.isUnavailable());
        assertFalse(attachment.isContentAvailable());
        assertEquals(Uri.EMPTY, attachment.internalUri);
        assertEquals(4L, attachment.size);
    }

    @Test
    public void testShouldSanitizeOutputHtml() throws MessagingException {
        // Create text/plain body
        TextBody body = new TextBody(BODY_TEXT);

        // Create message
        MimeMessage message = new MimeMessage();
        MimeMessageHelper.setBody(message, body);
        message.setHeader(MimeHeader.HEADER_CONTENT_TYPE, "text/plain; format=flowed");

        // Prepare fixture
        HtmlProcessor htmlProcessor = mock(HtmlProcessor.class);
        MessageViewInfoExtractor messageViewInfoExtractor =
                new MessageViewInfoExtractor(null, htmlProcessor,
                        new TestCoreResourceProvider());
        String value = "--sanitized html--";
        when(htmlProcessor.processGeneratedContentForDisplay(anyString())).thenReturn(value);

        // Extract text
        List<Part> outputNonViewableParts = new ArrayList<>();
        ArrayList<Viewable> outputViewableParts = new ArrayList<>();
        MessageExtractor.findViewablesAndAttachments(message, outputViewableParts, outputNonViewableParts);
        ViewableExtractedText viewableExtractedText =
                messageViewInfoExtractor.extractTextFromViewables(outputViewableParts);

        assertSame(value, viewableExtractedText.html);
    }

    @Test
    public void testSimplePlainTextMessage() throws MessagingException {
        // Create text/plain body
        TextBody body = new TextBody(BODY_TEXT);

        // Create message
        MimeMessage message = new MimeMessage();
        message.setHeader(MimeHeader.HEADER_CONTENT_TYPE, "text/plain");
        MimeMessageHelper.setBody(message, body);

        // Extract text
        List<Part> outputNonViewableParts = new ArrayList<>();
        ArrayList<Viewable> outputViewableParts = new ArrayList<>();
        MessageExtractor.findViewablesAndAttachments(message, outputViewableParts, outputNonViewableParts);
        ViewableExtractedText container = messageViewInfoExtractor.extractTextFromViewables(outputViewableParts);

        String expectedHtml =
                "<pre class=\"k9mail\">" +
                BODY_TEXT_HTML +
                "</pre>";

        assertEquals(BODY_TEXT, container.text);
        assertEquals(expectedHtml, container.html);
    }

    @Test
    public void testTextPlainFormatFlowed() throws MessagingException {
        // Create text/plain body
        Body body = spy(new BinaryMemoryBody(BODY_TEXT_FLOWED.getBytes(StandardCharsets.UTF_8), "utf-8"));

        // Create message
        MimeMessage message = new MimeMessage();
        MimeMessageHelper.setBody(message, body);
        message.setHeader(MimeHeader.HEADER_CONTENT_TYPE, "text/plain; format=flowed");

        // Extract text
        List<Part> outputNonViewableParts = new ArrayList<>();
        ArrayList<Viewable> outputViewableParts = new ArrayList<>();
        MessageExtractor.findViewablesAndAttachments(message, outputViewableParts, outputNonViewableParts);
        ViewableExtractedText container = messageViewInfoExtractor.extractTextFromViewables(outputViewableParts);

        String expectedText = "Email rocks :> flowed line\r\n" +
                "not flowed line";
        String expectedHtml =
                "<pre class=\"k9mail\">" +
                        "<div dir=\"auto\">" +
                        "Email rocks :&gt; flowed line<br>not flowed line" +
                        "</div>" +
                        "</pre>";

        assertEquals(expectedText, container.text);
        assertEquals(expectedHtml, container.html);
        assertEquals(expectedHtml, container.getFormattedPlainText());
        verify(body).getInputStream();
    }

    @Test
    public void testSimpleHtmlMessage() throws MessagingException {
        String bodyText = "<strong>Email</strong> rocks :&gt;";

        // Create text/plain body
        TextBody body = new TextBody(bodyText);

        // Create message
        MimeMessage message = new MimeMessage();
        message.setHeader(MimeHeader.HEADER_CONTENT_TYPE, "text/html");
        MimeMessageHelper.setBody(message, body);

        // Extract text
        ArrayList<Viewable> outputViewableParts = new ArrayList<>();
        MessageExtractor.findViewablesAndAttachments(message, outputViewableParts, null);
        assertEquals(outputViewableParts.size(), 1);
        ViewableExtractedText container = messageViewInfoExtractor.extractTextFromViewables(outputViewableParts);

        assertEquals(BODY_TEXT, container.text);
        assertEquals(bodyText, container.html);
    }

    @Test
    public void htmlReaderCanLoadPlainAlternativeOnDemand() throws Exception {
        String html = "<img src='https://fixture.invalid/banner'><p>HTML version</p>";
        Message message = messageFromBody(multipart("alternative",
                bodypart("text/plain", "Plain version"), bodypart("text/html", html)));

        MessageViewInfo first = messageViewInfoExtractor.forHtmlDisplayOnly().extractMessageForView(message, null, false);
        MessageViewInfo both = messageViewInfoExtractor.extractMessageForView(message, null, false);

        assertEquals(html, first.text);
        assertTrue(first.hasExternalImages);
        assertNull(first.textPlainFormatted);
        assertEquals(first.text, both.text);
        assertTrue(both.textPlainFormatted.contains("Plain version"));
    }

    @Test
    public void nestedReaderAlternativesKeepIndependentPlainAndAuthoredBranches() throws Exception {
        Viewable plain = new Viewable.Text(new MimeBodyPart(new TextBody("Only plain"), "text/plain"));
        Viewable rich = new Viewable.Html(new MimeBodyPart(new TextBody("<p>Only rich</p>"), "text/html"));
        Viewable nested = new Viewable.Alternative(List.of(plain), List.of(rich));
        List<Viewable> views = List.of(new Viewable.Alternative(List.of(nested), List.of()));
        ViewableExtractedText both = messageViewInfoExtractor.extractTextFromViewables(views);
        assertEquals("Only plain", both.text);
        assertEquals("<p>Only rich</p>", both.html);
        ViewableExtractedText display = messageViewInfoExtractor.forHtmlDisplayOnly().extractTextFromViewables(views);
        assertEquals("", display.text);
        assertEquals(both.html, display.html);
    }

    @Test
    public void unframedAlternativesPassOriginalStringsToTheSameDisplayProcessorInOrder() throws Exception {
        String text = "plain\u0000source";
        String html = "<p>authored \uD800 source</p>";
        List<String> reads = new ArrayList<>();
        TextBody plain = new TextBody(text) {
            @Override public String getRawText() { reads.add("plain"); return super.getRawText(); }
        };
        TextBody rich = new TextBody(html) {
            @Override public String getRawText() { reads.add("rich"); return super.getRawText(); }
        };
        List<Viewable> views = List.of(new Viewable.Alternative(
                List.of(new Viewable.Text(new MimeBodyPart(plain, "text/plain"))),
                List.of(new Viewable.Html(new MimeBodyPart(rich, "text/html")))));
        ViewableExtractedText both = messageViewInfoExtractor.extractTextFromViewables(views);
        assertEquals(List.of("plain", "rich"), reads);
        assertSame(text, both.text);
        assertSame(html, both.html); // Fake processor echoes its exact input.
        assertSame(ReaderEmptyBody.UNKNOWN, both.emptyBodyEvidence);
        reads.clear();
        ViewableExtractedText display = messageViewInfoExtractor.forHtmlDisplayOnly().extractTextFromViewables(views);
        assertEquals(List.of("rich"), reads);
        assertEquals("", display.text);
        assertSame(html, display.html);
    }

    @Test
    public void sharedUnframedAlternativeDecodesOnceAndMissingBodyIsStillEmpty() throws Exception {
        TextBody body = spy(new TextBody("shared plain"));
        Viewable plain = new Viewable.Text(new MimeBodyPart(body, "text/plain"));
        ViewableExtractedText result = messageViewInfoExtractor.extractTextFromViewables(
                List.of(new Viewable.Alternative(List.of(plain), List.of())));
        verify(body).getRawText();
        assertEquals("shared plain", result.text);
        assertTrue(result.html.contains("shared plain"));
        assertEquals(result.html, result.getFormattedPlainText());

        Viewable missing = new Viewable.Html(new MimeBodyPart(null, "text/html"));
        ViewableExtractedText empty = messageViewInfoExtractor.extractTextFromViewables(
                List.of(new Viewable.Alternative(List.of(), List.of(missing))));
        assertEquals("", empty.text);
        assertEquals("", empty.html);
        assertFalse(empty.hasNoViewableBodyParts);
    }

    @Test
    public void htmlOnlySingleLeafKeepsProvenanceWithoutSynthesizingAnAuthoredPlainChannel() throws Exception {
        MessageViewInfoExtractor display = messageViewInfoExtractor.forHtmlDisplayOnly();
        String supplementaryLetter = new String(Character.toChars(0x10400)) + " body";
        Viewable plain = new Viewable.Text(new MimeBodyPart(new TextBody(supplementaryLetter), "text/plain"));
        ViewableExtractedText generated = display.extractTextFromViewables(List.of(plain));
        assertEquals("", generated.text);
        assertSame(generated.html, generated.getFormattedPlainText());
        assertSame(ReaderEmptyBody.VISIBLE_PLAIN_TEXT, generated.emptyBodyEvidence);
        assertFalse(generated.hasNoViewableBodyParts);

        String html = "<p>just authored</p>";
        Viewable rich = new Viewable.Html(new MimeBodyPart(new TextBody(html), "text/html"));
        ViewableExtractedText authored = display.extractTextFromViewables(List.of(rich));
        assertEquals("", authored.text);
        assertSame(html, authored.html);
        assertEquals(HtmlConverter.textToHtml(""), authored.getFormattedPlainText());
        assertSame(ReaderEmptyBody.UNKNOWN, authored.emptyBodyEvidence);
    }

    @Test
    public void testMultipartPlainTextMessage() throws MessagingException {
        String bodyText1 = "text body 1";
        String bodyText2 = "text body 2";

        // Create text/plain bodies
        TextBody body1 = new TextBody(bodyText1);
        TextBody body2 = new TextBody(bodyText2);

        // Create multipart/mixed part
        MimeMultipart multipart = MimeMultipart.newInstance();
        MimeBodyPart bodyPart1 = new MimeBodyPart(body1, "text/plain");
        MimeBodyPart bodyPart2 = new MimeBodyPart(body2, "text/plain");
        multipart.addBodyPart(bodyPart1);
        multipart.addBodyPart(bodyPart2);

        // Create message
        MimeMessage message = new MimeMessage();
        MimeMessageHelper.setBody(message, multipart);

        // Extract text
        List<Part> outputNonViewableParts = new ArrayList<>();
        ArrayList<Viewable> outputViewableParts = new ArrayList<>();
        MessageExtractor.findViewablesAndAttachments(message, outputViewableParts, outputNonViewableParts);
        ViewableExtractedText container = messageViewInfoExtractor.extractTextFromViewables(outputViewableParts);

        String expectedText =
                bodyText1 + "\r\n\r\n" +
                "------------------------------------------------------------------------\r\n\r\n" +
                bodyText2;
        String expectedHtml =
                "<pre class=\"k9mail\">" +
                "<div dir=\"auto\">" +
                bodyText1 +
                "</div>" +
                "</pre>" +
                "<p style=\"margin-top: 2.5em; margin-bottom: 1em; " +
                        "border-bottom: 1px solid #000\"></p>" +
                "<pre class=\"k9mail\">" +
                "<div dir=\"auto\">" +
                bodyText2 +
                "</div>" +
                "</pre>";


        assertEquals(expectedText, container.text);
        assertEquals(expectedHtml, container.html);
    }

    @Test
    public void testTextPlusRfc822Message() throws MessagingException {
        setLanguage("en");
        Locale.setDefault(Locale.US);
        TimeZone.setDefault(TimeZone.getTimeZone("GMT+01:00"));

        String innerBodyText = "Hey there. I'm inside a message/rfc822 (inline) attachment.";

        // Create text/plain body
        TextBody textBody = new TextBody(BODY_TEXT);

        // Create inner text/plain body
        TextBody innerBody = new TextBody(innerBodyText);

        // Create message/rfc822 body
        MimeMessage innerMessage = new MimeMessage();
        innerMessage.addSentDate(new Date(112, 2, 17), false);
        innerMessage.setHeader("To", "Recipient <to@example.com>");
        innerMessage.setSubject("Subject with characters that need HTML encoding: \"&<>");
        innerMessage.setFrom(new Address("from@example.com", "Display name & email address"));
        MimeMessageHelper.setBody(innerMessage, innerBody);

        // Create multipart/mixed part
        MimeMultipart multipart = MimeMultipart.newInstance();
        MimeBodyPart bodyPart1 = new MimeBodyPart(textBody, "text/plain");
        MimeBodyPart bodyPart2 = new MimeBodyPart(innerMessage, "message/rfc822");
        bodyPart2.setHeader("Content-Disposition", "inline; filename=\"message&special_char.eml\"");
        multipart.addBodyPart(bodyPart1);
        multipart.addBodyPart(bodyPart2);

        // Create message
        MimeMessage message = new MimeMessage();
        MimeMessageHelper.setBody(message, multipart);

        // Extract text
        List<Part> outputNonViewableParts = new ArrayList<>();
        ArrayList<Viewable> outputViewableParts = new ArrayList<>();
        MessageExtractor.findViewablesAndAttachments(message, outputViewableParts, outputNonViewableParts);
        ViewableExtractedText container = messageViewInfoExtractor.extractTextFromViewables(outputViewableParts);

        String expectedText =
                BODY_TEXT +
                "\r\n\r\n" +
                "----- message&special_char.eml -----------------------------------------" +
                "\r\n\r\n" +
                "From: Display name & email address <from@example.com>" + "\r\n" +
                "To: Recipient <to@example.com>" + "\r\n" +
                "Sent: Sat Mar 17 00:00:00 GMT+01:00 2012" + "\r\n" +
                "Subject: Subject with characters that need HTML encoding: \"&<>" + "\r\n" +
                "\r\n" +
                innerBodyText;
        String expectedHtml =
                "<pre class=\"k9mail\">" +
                        BODY_TEXT_HTML +
                "</pre>" +
                "<p style=\"margin-top: 2.5em; margin-bottom: 1em; border-bottom: " +
                        "1px solid #000\">message&amp;special_char.eml</p>" +
                "<table style=\"border: 0\">" +
                "<tr>" +
                "<th style=\"text-align: left; vertical-align: top;\">From:</th>" +
                "<td>Display name &amp; email address &lt;from@example.com&gt;</td>" +
                "</tr><tr>" +
                "<th style=\"text-align: left; vertical-align: top;\">To:</th>" +
                "<td>Recipient &lt;to@example.com&gt;</td>" +
                "</tr><tr>" +
                "<th style=\"text-align: left; vertical-align: top;\">Sent:</th>" +
                "<td>Sat Mar 17 00:00:00 GMT+01:00 2012</td>" +
                "</tr><tr>" +
                "<th style=\"text-align: left; vertical-align: top;\">Subject:</th>" +
                "<td>Subject with characters that need HTML encoding: &quot;&amp;&lt;&gt;</td>" +
                "</tr>" +
                "</table>" +
                "<pre class=\"k9mail\">" +
                "<div dir=\"auto\">" +
                innerBodyText +
                "</div>" +
                "</pre>";

        assertEquals(expectedText, container.text);
        assertEquals(expectedHtml, container.html);

        HtmlHeadPrefixProvider head = new HtmlHeadPrefixProvider() {
            @Override public String getHeadHtml() { return ""; }
            @Override public String getHeadPrefixHtml() { return MessageHtmlThemeSlot.HEAD_PREFIX_HTML; }
        };
        MessageViewInfoExtractor reader = new MessageViewInfoExtractor(attachmentInfoExtractor,
                new HtmlProcessor(Set.of(), head), new TestCoreResourceProvider()).forReader();
        String plain = reader.extractTextFromViewables(outputViewableParts).html;
        assertTrue(MessageHtmlThemeSlot.INSTANCE.isGeneratedReaderDocument(plain));
        assertTrue(plain.contains("Display name &amp; email address"));
        assertTrue(plain.contains(innerBodyText));

        Viewable header = outputViewableParts.stream().filter(MessageHeader.class::isInstance).findFirst().get();
        assertFalse(MessageHtmlThemeSlot.INSTANCE.isGeneratedReaderDocument(
                reader.extractTextFromViewables(List.of(header)).html));
        MimeBodyPart authored = new MimeBodyPart(new TextBody("<p style='padding:30px'>Newsletter</p>"), "text/html");
        Viewable alternative = new Viewable.Alternative(List.of(outputViewableParts.get(0)), List.of(new Viewable.Html(authored)));
        String mixed = reader.extractTextFromViewables(List.of(header, alternative)).html;
        assertFalse(MessageHtmlThemeSlot.INSTANCE.isGeneratedReaderDocument(mixed));
        assertTrue(mixed.contains("padding:30px"));
    }

    @Test
    public void testMultipartDigestWithMessages() throws Exception {
        String data = "Content-Type: multipart/digest; boundary=\"bndry\"\r\n" +
                "\r\n" +
                "--bndry\r\n" +
                "\r\n" +
                "Content-Type: text/plain\r\n" +
                "\r\n" +
                "text body of first message\r\n" +
                "\r\n" +
                "--bndry\r\n" +
                "\r\n" +
                "Subject: subject of second message\r\n" +
                "Content-Type: multipart/alternative; boundary=\"bndry2\"\r\n" +
                "\r\n" +
                "--bndry2\r\n" +
                "Content-Type: text/plain\r\n" +
                "\r\n" +
                "text part of second message\r\n" +
                "\r\n" +
                "--bndry2\r\n" +
                "Content-Type: text/html\"\r\n" +
                "\r\n" +
                "html part of second message\r\n" +
                "\r\n" +
                "--bndry2--\r\n" +
                "\r\n" +
                "--bndry--\r\n";
        MimeMessage message = MimeMessage.parseMimeMessage(new ByteArrayInputStream(data.getBytes()), false);

        // Extract text
        List<Part> outputNonViewableParts = new ArrayList<>();
        ArrayList<Viewable> outputViewableParts = new ArrayList<>();
        MessageExtractor.findViewablesAndAttachments(message, outputViewableParts, outputNonViewableParts);

        String expectedExtractedText = "Subject: (No subject)\r\n" +
                "\r\n" +
                "text body of first message\r\n" +
                "\r\n" +
                "\r\n" +
                "------------------------------------------------------------------------\r\n" +
                "\r\n" +
                "Subject: subject of second message\r\n" +
                "\r\n" +
                "text part of second message\r\n";
        String expectedHtmlText = "<table style=\"border: 0\">" +
                "<tr><th style=\"text-align: left; vertical-align: top;\">Subject:</th><td>(No subject)</td></tr>" +
                "</table>" +
                "<pre class=\"k9mail\">" +
                "<div dir=\"auto\">" +
                "text body of first message<br>" +
                "</div>" +
                "</pre>" +
                "<p style=\"margin-top: 2.5em; margin-bottom: 1em; border-bottom: 1px solid #000\"></p>" +
                "<table style=\"border: 0\">" +
                "<tr><th style=\"text-align: left; vertical-align: top;\">Subject:</th><td>subject of second message</td></tr>" +
                "</table>" +
                "<pre class=\"k9mail\">" +
                "<div dir=\"auto\">" +
                "text part of second message<br>" +
                "</div>" +
                "</pre>";


        assertEquals(4, outputViewableParts.size());
        assertEquals("subject of second message", ((MessageHeader) outputViewableParts.get(2)).getMessage().getSubject());

        ViewableExtractedText firstMessageExtractedText =
                messageViewInfoExtractor.extractTextFromViewables(outputViewableParts);
        assertEquals(expectedExtractedText, firstMessageExtractedText.text);
        assertEquals(expectedHtmlText, firstMessageExtractedText.html);
    }

    @Test
    public void extractMessage_withAttachment() throws Exception {
        BodyPart attachmentPart = bodypart("application/octet-stream");
        Message message = messageFromBody(multipart("mixed",
                bodypart("text/plain", "text"),
                attachmentPart
        ));
        message.setSubject(SUBJECT);
        AttachmentViewInfo attachmentViewInfo = mock(AttachmentViewInfo.class);
        setupAttachmentInfoForPart(attachmentPart, attachmentViewInfo);


        MessageViewInfo messageViewInfo = messageViewInfoExtractor.extractMessageForView(message, null,
                false);


        assertEquals("<pre class=\"k9mail\"><div dir=\"auto\">text</div></pre>", messageViewInfo.text);
        assertFalse(messageViewInfo.hasNoViewableBodyParts);
        assertSame(attachmentViewInfo, messageViewInfo.attachments.get(0));
        assertNull(messageViewInfo.cryptoResultAnnotation);
        assertTrue(messageViewInfo.extraAttachments.isEmpty());
        assertEquals(SUBJECT, messageViewInfo.subject);
    }

    @Test
    public void attachmentOnlyProvenanceRequiresNoSelectedMimeViewables() throws Exception {
        BodyPart file = bodypart("application/octet-stream", "fixture");
        AttachmentViewInfo attachment = mock(AttachmentViewInfo.class);
        setupAttachmentInfoForPart(file, attachment);
        Message only = messageFromBody(multipart("mixed", file));
        MessageViewInfo extracted = messageViewInfoExtractor.extractMessageForView(only, null, false);
        assertTrue(extracted.hasNoViewableBodyParts);
        assertSame(attachment, extracted.attachments.get(0));
        assertTrue(extracted.withSubject(SUBJECT, false, true).hasNoViewableBodyParts);
        assertTrue(extracted.withCryptoData(null, "", java.util.Collections.emptyList()).hasNoViewableBodyParts);
        Message authored = messageFromBody(bodypart("text/html", "<html><body></body></html>"));
        assertFalse(messageViewInfoExtractor.extractMessageForView(authored, null, false).hasNoViewableBodyParts);
        assertFalse(MessageViewInfo.createForMetadataOnly(only, false).hasNoViewableBodyParts);
        assertFalse(MessageViewInfo.createWithErrorState(only, false).hasNoViewableBodyParts);
    }

    @Test
    public void noFileWindowEvidenceRequiresProvenPlainText() throws Exception {
        for (String html : List.of("Prose", "<html><body></body></html>", "<img src='https://fixture.invalid/i'>")) {
            Message message = messageFromBody(bodypart("text/html", html));
            MessageViewInfo info = messageViewInfoExtractor.extractMessageForView(message, null, false);
            assertEquals(ReaderEmptyBody.UNKNOWN, info.emptyBodyEvidence);
        }
        for (String plain : List.of("", "   ", "  Leading space", "!Punctuation")) {
            Message message = messageFromBody(bodypart("text/plain", plain));
            MessageViewInfo info = messageViewInfoExtractor.extractMessageForView(message, null, false);
            assertEquals(ReaderEmptyBody.UNKNOWN, info.emptyBodyEvidence);
        }
    }

    @Test
    public void singleDecodedTextPartWithPdfCarriesOnlyConservativeWindowEvidence() throws Exception {
        assertEquals(ReaderEmptyBody.EMPTY_PLAIN, extractFileAndBody("text/plain", "   ").emptyBodyEvidence);
        assertEquals(ReaderEmptyBody.EMPTY_HTML, extractFileAndBody("text/html", "<html><body> </body></html>").emptyBodyEvidence);
        assertEquals(ReaderEmptyBody.UNKNOWN, extractFileAndBody("text/plain", "prose").emptyBodyEvidence);
        BodyPart file = bodypart("application/pdf", "fixture");
        setupAttachmentInfoForPart(file, mock(AttachmentViewInfo.class));
        Message missing = messageFromBody(multipart("mixed", bodypart("text/plain"), file));
        assertEquals(ReaderEmptyBody.UNKNOWN, messageViewInfoExtractor.extractMessageForView(missing, null, false).emptyBodyEvidence);
        String image = "<div><img src='https://fixture.invalid/one' alt=''></div>";
        MessageViewInfo remote = extractFileAndBody("text/html", image);
        assertEquals(ReaderEmptyBody.REMOTE_IMAGES_ONLY, remote.emptyBodyEvidence);
        assertEquals(ReaderEmptyBody.REMOTE_IMAGES_ONLY, remote.withSubject(SUBJECT, false, true).emptyBodyEvidence);
        for (String other : new String[] {
                "<p>visible</p>" + image, "<img src='cid:one'>", "<img src='https://fixture.invalid' alt='text'>",
                "<img src='https://fixture.invalid' width='10'>", "<style>body:before{content:'visible'}</style>" + image,
                "<div class='authored'></div>", "<hr>", "<a href='https://fixture.invalid'>link</a>"
        }) {
            assertEquals(other, ReaderEmptyBody.UNKNOWN, extractFileAndBody("text/html", other).emptyBodyEvidence);
        }
    }

    private MessageViewInfo extractFileAndBody(String mime, String body) throws Exception {
        BodyPart file = bodypart("application/pdf", "fixture");
        setupAttachmentInfoForPart(file, mock(AttachmentViewInfo.class));
        return messageViewInfoExtractor.extractMessageForView(
                messageFromBody(multipart("mixed", bodypart(mime, body), file)), null, false);
    }

    @Test
    public void extractMessage_withCryptoAnnotation() throws Exception {
        Message message = messageFromBody(SUBJECT, multipart("signed", "protocol=\"application/pgp-signature\"",
                bodypart("text/plain", "text"),
                bodypart("application/pgp-signature")
        ));
        CryptoResultAnnotation annotation = CryptoResultAnnotation.createOpenPgpResultAnnotation(
                null, null, null, null, null, false);
        MessageCryptoAnnotations messageCryptoAnnotations = createAnnotations(message, annotation);


        MessageViewInfo messageViewInfo = messageViewInfoExtractor.extractMessageForView(message, messageCryptoAnnotations,
                false);


        assertEquals("<pre class=\"k9mail\"><div dir=\"auto\">text</div></pre>", messageViewInfo.text);
        assertSame(annotation, messageViewInfo.cryptoResultAnnotation);
        assertSame(message, messageViewInfo.message);
        assertSame(message, messageViewInfo.rootPart);
        assertEquals(SUBJECT, messageViewInfo.subject);
        assertTrue(messageViewInfo.attachments.isEmpty());
        assertTrue(messageViewInfo.extraAttachments.isEmpty());
    }

    @Test
    public void extractMessage_withCryptoAnnotation_andReplacementPart() throws Exception {
        Message message = messageFromBody(multipart("signed", "protocol=\"application/pgp-signature\"",
                bodypart("text/plain", "text"),
                bodypart("application/pgp-signature")
        ));
        MimeBodyPart replacementPart = bodypart("text/plain", "replacement text");
        CryptoResultAnnotation annotation = CryptoResultAnnotation.createOpenPgpResultAnnotation(
                null, null, null, null, replacementPart, false);
        MessageCryptoAnnotations messageCryptoAnnotations = createAnnotations(message, annotation);


        ReaderHtmlCache.Message owner = ReaderHtmlCache.shared.messageAtGeneration(
                ReaderHtmlCache.shared.currentGeneration(), "synthetic", 1, 1, "signed");
        MessageViewInfo messageViewInfo = messageViewInfoExtractor.forReader().extractMessageForView(
                message, messageCryptoAnnotations, false, owner);


        assertEquals("<pre class=\"k9mail\"><div dir=\"auto\">replacement text</div></pre>", messageViewInfo.text);
        assertSame(annotation, messageViewInfo.cryptoResultAnnotation);
        assertSame(message, messageViewInfo.message);
        assertSame(replacementPart, messageViewInfo.rootPart);
        assertTrue(messageViewInfo.attachments.isEmpty());
        assertTrue(messageViewInfo.extraAttachments.isEmpty());
    }

    @Test
    public void extractMessage_withCryptoAnnotation_andExtraText() throws Exception {
        MimeBodyPart signedPart = multipart("signed", "protocol=\"application/pgp-signature\"",
                bodypart("text/plain", "text"),
                bodypart("application/pgp-signature")
        );
        BodyPart extraText = bodypart("text/plain", "extra text");
        Message message = messageFromBody(multipart("mixed",
                signedPart,
                extraText
        ));
        CryptoResultAnnotation annotation = CryptoResultAnnotation.createOpenPgpResultAnnotation(
                null, null, null, null, null, false);
        MessageCryptoAnnotations messageCryptoAnnotations = createAnnotations(signedPart, annotation);


        MessageViewInfo messageViewInfo = messageViewInfoExtractor.extractMessageForView(message, messageCryptoAnnotations,
                false);


        assertEquals("<pre class=\"k9mail\"><div dir=\"auto\">text</div></pre>", messageViewInfo.text);
        assertSame(annotation, messageViewInfo.cryptoResultAnnotation);
        assertEquals("extra text", messageViewInfo.extraText);
        MessageViewInfo htmlOnly = messageViewInfoExtractor.forHtmlDisplayOnly()
                .extractMessageForView(message, messageCryptoAnnotations, false);
        assertEquals(messageViewInfo.extraText, htmlOnly.extraText);
        assertTrue(messageViewInfo.attachments.isEmpty());
        assertTrue(messageViewInfo.extraAttachments.isEmpty());
    }

    @Test
    public void extractMessage_withCryptoAnnotation_andExtraAttachment() throws Exception {
        MimeBodyPart signedPart = multipart("signed", "protocol=\"application/pgp-signature\"",
                bodypart("text/plain", "text"),
                bodypart("application/pgp-signature")
        );
        BodyPart extraAttachment = bodypart("application/octet-stream");
        Message message = messageFromBody(multipart("mixed",
                signedPart,
                extraAttachment
        ));
        CryptoResultAnnotation annotation = CryptoResultAnnotation.createOpenPgpResultAnnotation(
                null, null, null, null, null, false);
        MessageCryptoAnnotations messageCryptoAnnotations = createAnnotations(signedPart, annotation);

        AttachmentViewInfo attachmentViewInfo = mock(AttachmentViewInfo.class);
        setupAttachmentInfoForPart(extraAttachment, attachmentViewInfo);


        MessageViewInfo messageViewInfo = messageViewInfoExtractor.extractMessageForView(message, messageCryptoAnnotations,
                false);


        assertEquals("<pre class=\"k9mail\"><div dir=\"auto\">text</div></pre>", messageViewInfo.text);
        assertSame(annotation, messageViewInfo.cryptoResultAnnotation);
        assertSame(attachmentViewInfo, messageViewInfo.extraAttachments.get(0));
        assertTrue(messageViewInfo.attachments.isEmpty());
    }

    @Test
    public void encryptedEnvelopeWithProviderButWithoutDecryptionCannotRefreshDraftAttachments() throws Exception {
        Message message = messageFromBody(bodypart("text/plain", "-----BEGIN PGP MESSAGE-----\nfixture"));
        MessageViewInfo info = messageViewInfoExtractor.extractMessageForView(message, null, true);
        assertFalse(info.hasDecodedDraftAttachmentList);
    }

    @Test
    public void signedVerificationErrorWithClearReplacementRetainsUsableDraftAttachments() throws Exception {
        BodyPart part = bodypart("application/octet-stream", "part");
        AttachmentViewInfo attachment = mock(AttachmentViewInfo.class);
        setupAttachmentInfoForPart(part, attachment);
        MimeBodyPart clear = multipart("mixed", bodypart("text/plain", "signed content"), part);
        Message signed = messageFromBody(multipart("signed", "protocol=\"application/pgp-signature\"",
                clear, bodypart("application/pgp-signature")));
        CryptoResultAnnotation result = CryptoResultAnnotation.createOpenPgpSignatureErrorAnnotation(null, clear);
        MessageViewInfo info = messageViewInfoExtractor.extractMessageForView(signed, createAnnotations(signed, result), true);
        assertTrue(info.hasDecodedDraftAttachmentList);
        assertSame(clear, info.rootPart);
        assertSame(attachment, info.attachments.get(0));
    }

    @Test
    public void extractMessage_openPgpEncrypted_withoutAnnotations() throws Exception {
        Message message = messageFromBody(
                multipart("encrypted", "protocol=\"application/pgp-encrypted\"",
                        bodypart("application/pgp-encrypted"),
                        bodypart("application/octet-stream")
                )
        );

        MessageViewInfo messageViewInfo = messageViewInfoExtractor.extractMessageForView(message, null,
                false);

        assertEquals(CryptoError.OPENPGP_ENCRYPTED_NO_PROVIDER, messageViewInfo.cryptoResultAnnotation.getErrorType());
        assertNull(messageViewInfo.text);
        assertNull(messageViewInfo.attachments);
        assertNull(messageViewInfo.extraAttachments);
        assertFalse(messageViewInfo.hasDecodedDraftAttachmentList);
    }

    @Test
    public void extractMessage_openPgpEncrypted() throws Exception {
        MimeBodyPart encryptedPayload = bodypart("text/plain", "encrypted text");
        Message message = messageFromBody(multipart("encrypted", "protocol=\"application/pgp-encrypted\"",
                bodypart("application/pgp-encrypted"),
                bodypart("application/octet-stream")
        ));

        MessageCryptoAnnotations cryptoAnnotations = new MessageCryptoAnnotations();
        CryptoResultAnnotation openPgpResultAnnotation = CryptoResultAnnotation.createOpenPgpResultAnnotation(
                null, null, null, null, encryptedPayload, false);
        cryptoAnnotations.put(message, openPgpResultAnnotation);

        MessageViewInfo messageViewInfo = messageViewInfoExtractor.extractMessageForView(message, cryptoAnnotations,
                true);

        assertSame(openPgpResultAnnotation, messageViewInfo.cryptoResultAnnotation);
        assertEquals("<pre class=\"k9mail\"><div dir=\"auto\">encrypted text</div></pre>", messageViewInfo.text);
        assertTrue(messageViewInfo.attachments.isEmpty());
        assertTrue(messageViewInfo.extraAttachments.isEmpty());
    }

    @Test
    public void extractMessage_openPgpEncrypted_withProtectedSubject() throws Exception {
        MimeBodyPart encryptedPayload = bodypart("text/plain", "encrypted text");
        Message message = messageFromBody(multipart("encrypted", "protocol=\"application/pgp-encrypted\"",
                bodypart("application/pgp-encrypted"),
                bodypart("application/octet-stream")
        ));

        encryptedPayload.setHeader("Content-Type",
                encryptedPayload.getHeader("Content-Type")[0] + "; protected-headers=v1");
        encryptedPayload.setHeader("Subject", PROTECTED_SUBJECT);

        MessageCryptoAnnotations cryptoAnnotations = new MessageCryptoAnnotations();
        OpenPgpDecryptionResult decryptionResult = new OpenPgpDecryptionResult(OpenPgpDecryptionResult.RESULT_ENCRYPTED);
        CryptoResultAnnotation openPgpResultAnnotation = CryptoResultAnnotation.createOpenPgpResultAnnotation(
                decryptionResult, null, null, null, encryptedPayload, false);
        cryptoAnnotations.put(message, openPgpResultAnnotation);

        MessageViewInfo messageViewInfo = messageViewInfoExtractor.extractMessageForView(message, cryptoAnnotations,
                true);

        assertSame(openPgpResultAnnotation, messageViewInfo.cryptoResultAnnotation);
        assertEquals("<pre class=\"k9mail\"><div dir=\"auto\">encrypted text</div></pre>", messageViewInfo.text);
        assertEquals(PROTECTED_SUBJECT, messageViewInfo.subject);
        assertTrue(messageViewInfo.hasDecodedDraftAttachmentList);
        assertTrue(messageViewInfo.attachments.isEmpty());
        assertTrue(messageViewInfo.extraAttachments.isEmpty());
    }

    @Test
    public void extractMessage_multipartSigned_UnknownProtocol() throws Exception {
        Message message = messageFromBody(
                multipart("signed", "protocol=\"application/pkcs7-signature\"",
                    bodypart("text/plain", "text"),
                    bodypart("application/pkcs7-signature", "signature")
                )
        );

        MessageViewInfo messageViewInfo = messageViewInfoExtractor.extractMessageForView(message, null,
                false);

        assertEquals("<pre class=\"k9mail\"><div dir=\"auto\">text</div></pre>", messageViewInfo.text);
        assertNull(messageViewInfo.cryptoResultAnnotation);
        assertTrue(messageViewInfo.attachments.isEmpty());
        assertTrue(messageViewInfo.extraAttachments.isEmpty());
    }

    @Test
    public void extractMessage_multipartSigned_UnknownProtocol_withExtraAttachments() throws Exception {
        BodyPart extraAttachment = bodypart("application/octet-stream");
        Message message = messageFromBody(
                multipart("mixed",
                        multipart("signed", "protocol=\"application/pkcs7-signature\"",
                                bodypart("text/plain", "text"),
                                bodypart("application/pkcs7-signature", "signature")
                        ),
                        extraAttachment
                )
        );
        AttachmentViewInfo mock = mock(AttachmentViewInfo.class);
        setupAttachmentInfoForPart(extraAttachment, mock);

        MessageViewInfo messageViewInfo = messageViewInfoExtractor.extractMessageForView(message, null,
                false);

        assertEquals("<pre class=\"k9mail\"><div dir=\"auto\">text</div></pre>", messageViewInfo.text);
        assertNull(messageViewInfo.cryptoResultAnnotation);
        assertSame(mock, messageViewInfo.attachments.get(0));
        assertTrue(messageViewInfo.extraAttachments.isEmpty());
    }

    void setupAttachmentInfoForPart(BodyPart extraAttachment, AttachmentViewInfo attachmentViewInfo)
            throws MessagingException {
        doReturn(attachmentViewInfo).when(attachmentInfoExtractor).extractAttachmentInfo(extraAttachment);
    }

    @NonNull
    MessageCryptoAnnotations createAnnotations(Part part, CryptoResultAnnotation annotation) {
        MessageCryptoAnnotations messageCryptoAnnotations = new MessageCryptoAnnotations();
        messageCryptoAnnotations.put(part, annotation);
        return messageCryptoAnnotations;
    }

    HtmlProcessor createFakeHtmlProcessor() {
        HtmlProcessor htmlProcessor = mock(HtmlProcessor.class);

        when(htmlProcessor.processAuthoredForDisplay(any(MessageHtmlSource.class), nullable(ReaderHtmlCache.Message.class)))
                .thenAnswer(invocation -> ((MessageHtmlSource) invocation.getArguments()[0]).getHtml());
        when(htmlProcessor.processForDisplay(anyString())).thenAnswer(new Answer<String>() {
            @Override
            public String answer(InvocationOnMock invocation) throws Throwable {
                return (String) invocation.getArguments()[0];
            }
        });

        when(htmlProcessor.processGeneratedContentForDisplay(anyString())).thenAnswer(
                invocation -> (String) invocation.getArguments()[0]);

        return htmlProcessor;
    }

    private void setLanguage(String language) {
        Locale locale = new Locale(language);

        Resources resources = context.getResources();
        Configuration config = resources.getConfiguration();
        config.locale = locale;
        resources.updateConfiguration(config, resources.getDisplayMetrics());
    }
}
