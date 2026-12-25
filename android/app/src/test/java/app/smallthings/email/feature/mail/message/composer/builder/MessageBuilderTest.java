package app.smallthings.email.legacy.message;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TimeZone;

import androidx.annotation.NonNull;
import kotlinx.coroutines.flow.Flow;
import app.smallthings.email.core.android.testing.RobolectricPendingWorkRule;
import app.smallthings.email.core.android.testing.RobolectricTest;
import app.smallthings.email.core.android.account.QuoteStyle;
import app.smallthings.email.legacy.CoreResourceProvider;
import app.smallthings.email.core.android.account.Identity;
import app.smallthings.email.legacy.TestCoreResourceProvider;
import app.smallthings.email.legacy.mail.Address;
import app.smallthings.email.legacy.mail.BodyPart;
import app.smallthings.email.legacy.mail.BoundaryGenerator;
import app.smallthings.email.legacy.mail.Message;
import app.smallthings.email.legacy.mail.Message.RecipientType;
import app.smallthings.email.core.common.exception.MessagingException;
import app.smallthings.email.core.common.mail.Flag;
import app.smallthings.email.legacy.mail.internet.MessageIdGenerator;
import app.smallthings.email.legacy.mail.internet.MimeHeader;
import app.smallthings.email.legacy.mail.internet.MimeMessage;
import app.smallthings.email.legacy.mail.internet.MimeMultipart;
import app.smallthings.email.legacy.mail.internet.MimeUtility;
import app.smallthings.email.legacy.mailstore.BinaryMemoryBody;
import app.smallthings.email.legacy.message.MessageBuilder.Callback;
import app.smallthings.email.legacy.message.quote.InsertableHtmlContent;
import app.smallthings.email.legacy.logging.Log;
import net.thunderbird.components.core.logging.testing.TestLogger;
import app.smallthings.email.core.preference.GeneralSettings;
import app.smallthings.email.core.preference.GeneralSettingsManager;
import app.smallthings.email.core.preference.debugging.DebuggingSettings;
import app.smallthings.email.core.preference.display.DisplaySettings;
import app.smallthings.email.core.preference.interaction.InteractionSettings;
import app.smallthings.email.core.preference.network.NetworkSettings;
import app.smallthings.email.core.preference.notification.NotificationPreference;
import app.smallthings.email.core.preference.privacy.PrivacySettings;
import org.jetbrains.annotations.NotNull;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.mockito.ArgumentCaptor;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;


public class MessageBuilderTest extends RobolectricTest {
    @Rule
    public final RobolectricPendingWorkRule pendingWork = new RobolectricPendingWorkRule();

    private static final String TEST_MESSAGE_TEXT = "soviet message\r\ntext ☭";
    private static final String TEST_ATTACHMENT_TEXT = "text data in attachment";
    private static final String TEST_SUBJECT = "test_subject";
    private static final Address TEST_IDENTITY_ADDRESS = new Address("test@example.org", "tester");
    private static final Address[] TEST_REPLY_TO = new Address[] {
            new Address("reply-to1@example.org", "reply 1"),
            new Address("reply-to2@example.org", "reply 2")
    };
    private static final Address[] TEST_TO = new Address[] {
            new Address("to1@example.org", "recip 1"),
            new Address("to2@example.org", "recip 2")
    };
    private static final Address[] TEST_CC = new Address[] {
            new Address("cc@example.org", "cc recip") };
    private static final Address[] TEST_BCC = new Address[] {
            new Address("bcc@example.org", "bcc recip") };
    private static final String TEST_MESSAGE_ID = "<00000000-0000-007B-0000-0000000000EA@example.org>";
    private static final Date SENT_DATE = new Date(10000000000L);

    private static final String BOUNDARY_1 = "----boundary1";
    private static final String BOUNDARY_2 = "----boundary2";
    private static final String BOUNDARY_3 = "----boundary3";

    private static final String MESSAGE_HEADERS = "" +
            "Date: Sun, 26 Apr 1970 17:46:40 +0000\r\n" +
            "From: tester <test@example.org>\r\n" +
            "To: recip 1 <to1@example.org>, recip 2 <to2@example.org>\r\n" +
            "CC: cc recip <cc@example.org>\r\n" +
            "BCC: bcc recip <bcc@example.org>\r\n" +
            "Subject: test_subject\r\n" +
            "User-Agent: Mail test client\r\n" +
            "Reply-to: reply 1 <reply-to1@example.org>, reply 2 <reply-to2@example.org>\r\n" +
            "In-Reply-To: inreplyto\r\n" +
            "References: references\r\n" +
            "Message-ID: " + TEST_MESSAGE_ID + "\r\n" +
            "MIME-Version: 1.0\r\n";

    private static final String MESSAGE_CONTENT = "" +
            "Content-Type: text/plain;\r\n" +
            " charset=utf-8\r\n" +
            "Content-Transfer-Encoding: quoted-printable\r\n" +
            "\r\n" +
            "soviet message\r\n" +
            "text =E2=98=AD";

    private static final String MESSAGE_CONTENT_WITH_ATTACH = "" +
            "Content-Type: multipart/mixed;\r\n" +
            " boundary=" + BOUNDARY_1 + "\r\n" +
            "Content-Transfer-Encoding: 7bit\r\n" +
            "\r\n" +
            "--" + BOUNDARY_1 + "\r\n" +
            "Content-Type: text/plain;\r\n" +
            " charset=utf-8\r\n" +
            "Content-Transfer-Encoding: quoted-printable\r\n" +
            "\r\n" +
            "soviet message\r\n" +
            "text =E2=98=AD\r\n" +
            "--" + BOUNDARY_1 + "\r\n" +
            "Content-Type: text/plain;\r\n" +
            " name=attach.txt\r\n" +
            "Content-Transfer-Encoding: base64\r\n" +
            "Content-Disposition: attachment;\r\n" +
            " filename=attach.txt;\r\n" +
            " size=23\r\n" +
            "\r\n" +
            "dGV4dCBkYXRhIGluIGF0dGFjaG1lbnQ=\r\n" +
            "\r\n" +
            "--" + BOUNDARY_1 + "--\r\n";

    private static final String MESSAGE_CONTENT_WITH_LONG_FILE_NAME =
            "Content-Type: multipart/mixed;\r\n" +
            " boundary=" + BOUNDARY_1 + "\r\n" +
            "Content-Transfer-Encoding: 7bit\r\n" +
            "\r\n" +
            "--" + BOUNDARY_1 + "\r\n" +
            "Content-Type: text/plain;\r\n" +
            " charset=utf-8\r\n" +
            "Content-Transfer-Encoding: quoted-printable\r\n" +
            "\r\n" +
            "soviet message\r\n" +
            "text =E2=98=AD\r\n" +
            "--" + BOUNDARY_1 + "\r\n" +
            "Content-Type: text/plain;\r\n" +
            " name*0*=UTF-8''~~~~~~~~~1~~~~~~~~~2~~~~~~~~~3~~~~~~~~~4~~~~~~~~~5~~~~~~~~~6~;\r\n" +
            " name*1*=~~~~~~~~7.txt\r\n" +
            "Content-Transfer-Encoding: base64\r\n" +
            "Content-Disposition: attachment;\r\n" +
            " filename*0*=UTF-8''~~~~~~~~~1~~~~~~~~~2~~~~~~~~~3~~~~~~~~~4~~~~~~~~~5~~~~~~~;\r\n" +
            " filename*1*=~~6~~~~~~~~~7.txt;\r\n" +
            " size=23\r\n" +
            "\r\n" +
            "dGV4dCBkYXRhIGluIGF0dGFjaG1lbnQ=\r\n" +
            "\r\n" +
            "--" + BOUNDARY_1 + "--\r\n";

    private static final String ATTACHMENT_FILENAME_NON_ASCII = "テスト文書.txt";
    private static final String MESSAGE_CONTENT_WITH_ATTACH_NON_ASCII_FILENAME = "" +
            "Content-Type: multipart/mixed;\r\n" +
            " boundary=" + BOUNDARY_1 + "\r\n" +
            "Content-Transfer-Encoding: 7bit\r\n" +
            "\r\n" +
            "--" + BOUNDARY_1 + "\r\n" +
            "Content-Type: text/plain;\r\n" +
            " charset=utf-8\r\n" +
            "Content-Transfer-Encoding: quoted-printable\r\n" +
            "\r\n" +
            "soviet message\r\n" +
            "text =E2=98=AD\r\n" +
            "--" + BOUNDARY_1 + "\r\n" +
            "Content-Type: text/plain;\r\n" +
            " name*=UTF-8''%E3%83%86%E3%82%B9%E3%83%88%E6%96%87%E6%9B%B8.txt\r\n" +
            "Content-Transfer-Encoding: base64\r\n" +
            "Content-Disposition: attachment;\r\n" +
            " filename*=UTF-8''%E3%83%86%E3%82%B9%E3%83%88%E6%96%87%E6%9B%B8.txt;\r\n" +
            " size=23\r\n" +
            "\r\n" +
            "dGV4dCBkYXRhIGluIGF0dGFjaG1lbnQ=\r\n" +
            "\r\n" +
            "--" + BOUNDARY_1 + "--\r\n";

    private static final String MESSAGE_CONTENT_WITH_MESSAGE_ATTACH = "" +
            "Content-Type: multipart/mixed;\r\n" +
            " boundary=" + BOUNDARY_1 + "\r\n" +
            "Content-Transfer-Encoding: 7bit\r\n" +
            "\r\n" +
            "--" + BOUNDARY_1 + "\r\n" +
            "Content-Type: text/plain;\r\n" +
            " charset=utf-8\r\n" +
            "Content-Transfer-Encoding: quoted-printable\r\n" +
            "\r\n" +
            "soviet message\r\n" +
            "text =E2=98=AD\r\n" +
            "--" + BOUNDARY_1 + "\r\n" +
            "Content-Type: message/rfc822;\r\n" +
            " name=attach.txt\r\n" +
            "Content-Disposition: attachment;\r\n" +
            " filename=attach.txt;\r\n" +
            " size=23\r\n" +
            "\r\n" +
            "text data in attachment" +
            "\r\n" +
            "--" + BOUNDARY_1 + "--\r\n";


    private MessageIdGenerator messageIdGenerator;
    private BoundaryGenerator boundaryGenerator;
    private CoreResourceProvider resourceProvider = new TestCoreResourceProvider();
    private Callback callback;
    private final GeneralSettingsManager fakeSettingsManager = new GeneralSettingsManager() {
        @NonNull
        @Override
        public GeneralSettings getSettings() {
            return  new GeneralSettings(
                mock(),
                new NetworkSettings(),
                new NotificationPreference(),
                new DisplaySettings(),
                new PrivacySettings(),
                new DebuggingSettings(true,false,false),
                new InteractionSettings()
            );
        }

        @NonNull
        @Override
        public Flow<GeneralSettings> getSettingsFlow() {
            throw new UnsupportedOperationException("not implemented");
        }

        @Override
        public @NotNull GeneralSettings getConfig() {
            return getSettings();
        }

        @Override
        public @NotNull Flow<@NotNull GeneralSettings> getConfigFlow() {
            throw new UnsupportedOperationException("not implemented");
        }

        @Override
        public void save(@NotNull GeneralSettings config) {
            throw new UnsupportedOperationException("not implemented");
        }
    };


    @Before
    public void setUp() throws Exception {
        Log.logger = new TestLogger();
        messageIdGenerator = mock(MessageIdGenerator.class);
        when(messageIdGenerator.generateMessageId(any(Message.class))).thenReturn(TEST_MESSAGE_ID);

        boundaryGenerator = mock(BoundaryGenerator.class);
        when(boundaryGenerator.generateBoundary()).thenReturn(BOUNDARY_1, BOUNDARY_2, BOUNDARY_3);

        callback = mock(Callback.class);
    }

    @Test
    public void build_shouldSucceed() throws Exception {
        MessageBuilder messageBuilder = createSimpleMessageBuilder();

        messageBuilder.buildAsync(callback);
        pendingWork.runAllTasks();

        MimeMessage message = getMessageFromCallback();
        assertEquals("text/plain", message.getMimeType());
        assertEquals(TEST_SUBJECT, message.getSubject());
        assertEquals(TEST_IDENTITY_ADDRESS, message.getFrom()[0]);
        assertArrayEquals(TEST_REPLY_TO, message.getReplyTo());
        assertArrayEquals(TEST_TO, message.getRecipients(RecipientType.TO));
        assertArrayEquals(TEST_CC, message.getRecipients(RecipientType.CC));
        assertArrayEquals(TEST_BCC, message.getRecipients(RecipientType.BCC));
        assertFalse(message.isSet(Flag.SEEN));
        assertFalse(message.isSet(Flag.FLAGGED));
        assertFalse(message.isSet(Flag.DRAFT));

        String wire = getMessageContents(message);
        assertEquals(MESSAGE_HEADERS + MESSAGE_CONTENT, wire);
        MimeMessage parsed = parseWrittenMessage(wire);
        assertEquals(SENT_DATE, parsed.getSentDate());
        assertArrayEquals(message.getFrom(), parsed.getFrom());
        assertEquals(0, parsed.getSender().length);
        assertArrayEquals(TEST_REPLY_TO, parsed.getReplyTo());
        assertArrayEquals(TEST_TO, parsed.getRecipients(RecipientType.TO));
        assertEquals(TEST_MESSAGE_ID, parsed.getMessageId());
        assertArrayEquals(new String[] {"inreplyto"}, parsed.getHeader("In-Reply-To"));
        assertArrayEquals(new String[] {"references"}, parsed.getHeader("References"));
    }

    @Test
    public void build_withAttachment_shouldSucceed() throws Exception {
        MessageBuilder messageBuilder = createSimpleMessageBuilder();
        Attachment attachment = createAttachmentWithContent(
                "text/plain", "attach.txt", TEST_ATTACHMENT_TEXT);
        messageBuilder.setAttachments(Collections.singletonList(attachment));

        messageBuilder.buildAsync(callback);
        pendingWork.runAllTasks();

        MimeMessage message = getMessageFromCallback();
        String wire = getMessageContents(message);
        assertEquals(MESSAGE_HEADERS + MESSAGE_CONTENT_WITH_ATTACH, wire);
        MimeMessage parsed = parseWrittenMessage(wire);
        BodyPart part = ((MimeMultipart) parsed.getBody()).getBodyPart(1);
        assertEquals("text/plain", part.getMimeType());
        assertEquals("attachment", MimeUtility.getHeaderParameter(part.getDisposition(), null));
        assertEquals("attach.txt", MimeUtility.getHeaderParameter(part.getContentType(), "name"));
        assertEquals("attach.txt", MimeUtility.getHeaderParameter(part.getDisposition(), "filename"));
        assertEquals("23", MimeUtility.getHeaderParameter(part.getDisposition(), "size"));
        assertNull(part.getContentId());
        try (InputStream data = MimeUtility.decodeBody(part.getBody())) {
            assertArrayEquals(TEST_ATTACHMENT_TEXT.getBytes(StandardCharsets.US_ASCII), data.readAllBytes());
        }
    }

    @Test
    public void buildAttachmentWithoutKnownSizeDoesNotWriteASizeParameter() throws Exception {
        Attachment attachment = createAttachmentWithContent("application/pdf", "document.pdf", "ABC", false);
        MimeMessage message = createSimpleMessageBuilder()
                .setAttachments(Collections.singletonList(attachment))
                .build();

        BodyPart part = ((MimeMultipart) message.getBody()).getBodyPart(1);
        assertEquals("document.pdf", MimeUtility.getHeaderParameter(part.getDisposition(), "filename"));
        assertNull(MimeUtility.getHeaderParameter(part.getDisposition(), "size"));
    }

    @Test
    public void buildDraftDoesNotReadAnAttachmentWithOnlyMetadata() throws Exception {
        Attachment attachment = mock(Attachment.class);
        when(attachment.getState()).thenReturn(Attachment.LoadingState.METADATA);
        MimeMessage message = createSimpleMessageBuilder()
                .setAttachments(Collections.singletonList(attachment))
                .setDraft(true)
                .build();

        assertTrue(message.isSet(Flag.DRAFT));
        assertEquals(1, ((MimeMultipart) message.getBody()).getCount());
        verify(attachment).getState();
        verifyNoMoreInteractions(attachment);
    }

    @Test
    public void build_withAttachment_longFileName() throws Exception {
        MessageBuilder messageBuilder = createSimpleMessageBuilder();
        Attachment attachment = createAttachmentWithContent(
                "text/plain",
                "~~~~~~~~~1~~~~~~~~~2~~~~~~~~~3~~~~~~~~~4~~~~~~~~~5~~~~~~~~~6~~~~~~~~~7.txt",
                TEST_ATTACHMENT_TEXT);
        messageBuilder.setAttachments(Collections.singletonList(attachment));

        messageBuilder.buildAsync(callback);
        pendingWork.runAllTasks();

        MimeMessage message = getMessageFromCallback();
        assertEquals(MESSAGE_HEADERS + MESSAGE_CONTENT_WITH_LONG_FILE_NAME,
                getMessageContents(message));
    }

    @Test
    public void build_withAttachment_nonAscii_shouldSucceed() throws Exception {
        MessageBuilder messageBuilder = createSimpleMessageBuilder();
        Attachment attachment = createAttachmentWithContent(
                "text/plain", ATTACHMENT_FILENAME_NON_ASCII, TEST_ATTACHMENT_TEXT);
        messageBuilder.setAttachments(Collections.singletonList(attachment));

        messageBuilder.buildAsync(callback);
        pendingWork.runAllTasks();

        MimeMessage message = getMessageFromCallback();
        assertEquals(MESSAGE_HEADERS + MESSAGE_CONTENT_WITH_ATTACH_NON_ASCII_FILENAME,
                getMessageContents(message));
    }

    @Test
    public void build_usingHtmlFormat_shouldUseMultipartAlternativeInCorrectOrder() {
        MessageBuilder messageBuilder = createHtmlMessageBuilder();

        messageBuilder.buildAsync(callback);
        pendingWork.runAllTasks();

        MimeMessage message = getMessageFromCallback();
        assertEquals(MimeMultipart.class, message.getBody().getClass());
        assertEquals("multipart/alternative", ((MimeMultipart) message.getBody()).getMimeType());
        List<BodyPart> parts =  ((MimeMultipart) message.getBody()).getBodyParts();
        //RFC 2046 - 5.1.4. - Best type is last displayable
        assertEquals("text/plain", parts.get(0).getMimeType());
        assertEquals("text/html", parts.get(1).getMimeType());
    }

    @Test
    public void build_usingHtmlFormatWithInlineAttachment_shouldUseMultipartAlternativeInCorrectOrder() throws Exception {
        String contentId = "logo@example.com";
        String attachmentMimeType = "image/png";

        Map<String, Attachment> inlineAttachments = new HashMap<>();
        inlineAttachments.put(contentId, createAttachmentWithContent(attachmentMimeType, "logo.png",
                "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAIAAACQd1PeAAAADElEQVQI12P4//8/AAX+Av7czFnnAAAAAElFTkSuQmCC"));
        MessageBuilder messageBuilder = createHtmlMessageBuilder().setInlineAttachments(inlineAttachments);

        messageBuilder.buildAsync(callback);
        pendingWork.runAllTasks();

        MimeMessage message = parseWrittenMessage(getMessageContents(getMessageFromCallback()));
        assertEquals(MimeMultipart.class, message.getBody().getClass());
        assertEquals("multipart/alternative", ((MimeMultipart) message.getBody()).getMimeType());
        List<BodyPart> parts =  ((MimeMultipart) message.getBody()).getBodyParts();
        //RFC 2046 - 5.1.4. - Best type is last displayable
        assertEquals("text/plain", parts.get(0).getMimeType());
        assertEquals("multipart/related", parts.get(1).getMimeType());
        List<BodyPart> partWithInlineAttachment =  ((MimeMultipart) parts.get(1).getBody()).getBodyParts();
        assertEquals("text/html", partWithInlineAttachment.get(0).getMimeType());
        assertEquals(attachmentMimeType, partWithInlineAttachment.get(1).getMimeType());
        String[] attachmentHeaders = partWithInlineAttachment.get(1).getHeader(MimeHeader.HEADER_CONTENT_ID);
        assertEquals(1, attachmentHeaders.length);
        assertEquals(contentId, attachmentHeaders[0]);
        String disposition = partWithInlineAttachment.get(1).getDisposition();
        assertEquals("inline", MimeUtility.getHeaderParameter(disposition, null));
        assertEquals("logo.png", MimeUtility.getHeaderParameter(disposition, "filename"));
    }

    @Test
    public void mixedHtmlDraftAllocatesAlternativeThenRelatedThenMixed() throws Exception {
        Attachment pending = mock(Attachment.class);
        when(pending.getState()).thenReturn(Attachment.LoadingState.METADATA);
        MimeMessage message = createHtmlMessageBuilder()
                .setAttachments(Collections.singletonList(pending))
                .setInlineAttachments(Collections.singletonMap("fixture@example.org", pending))
                .setDraft(true)
                .build();

        MimeMultipart mixed = (MimeMultipart) message.getBody();
        MimeMultipart alternative = (MimeMultipart) mixed.getBodyPart(0).getBody();
        MimeMultipart related = (MimeMultipart) alternative.getBodyPart(1).getBody();
        assertEquals("multipart/mixed", mixed.getMimeType());
        assertEquals("multipart/alternative", alternative.getMimeType());
        assertEquals("multipart/related", related.getMimeType());
        assertEquals(1, mixed.getCount());
        assertEquals(2, alternative.getCount());
        assertEquals(1, related.getCount());
        assertEquals("text/plain", alternative.getBodyPart(0).getMimeType());
        assertEquals("text/html", related.getBodyPart(0).getMimeType());
        String wire = getMessageContents(message);
        assertTrue(wire.contains("boundary=" + BOUNDARY_1 + "\r\n"));
        assertTrue(wire.contains("boundary=" + BOUNDARY_2 + "\r\n"));
        assertTrue(wire.contains("boundary=" + BOUNDARY_3 + "\r\n"));
        assertTrue(wire.contains("--" + BOUNDARY_3 + "\r\nContent-Type: multipart/alternative"));
        assertTrue(wire.contains("--" + BOUNDARY_1 + "\r\nContent-Type: multipart/related"));
        assertTrue(wire.contains("--" + BOUNDARY_2 + "\r\nContent-Type: text/html"));
        assertTrue(message.isSet(Flag.DRAFT));
    }

    @Test
    public void build_withMessageAttachment_shouldAttachAsMessageRfc822() throws Exception {
        MessageBuilder messageBuilder = createSimpleMessageBuilder();
        Attachment attachment = createAttachmentWithContent(
                "message/rfc822", "attach.txt", TEST_ATTACHMENT_TEXT);
        messageBuilder.setAttachments(Collections.singletonList(attachment));

        messageBuilder.buildAsync(callback);
        pendingWork.runAllTasks();

        MimeMessage message = getMessageFromCallback();
        assertEquals(MESSAGE_HEADERS + MESSAGE_CONTENT_WITH_MESSAGE_ATTACH,
                getMessageContents(message));
    }

    @Test
    public void build_detachAndReattach_shouldSucceed() throws MessagingException {
        MessageBuilder messageBuilder = createSimpleMessageBuilder();
        Callback anotherCallback = mock(Callback.class);

        messageBuilder.buildAsync(callback);
        messageBuilder.detachCallback();
        pendingWork.runAllTasks();
        messageBuilder.reattachCallback(anotherCallback);

        verifyNoMoreInteractions(callback);
        verify(anotherCallback).onMessageBuildSuccess(any(MimeMessage.class), eq(false));
        verifyNoMoreInteractions(anotherCallback);
    }

    @Test(expected = MessagingException.class)
    public void missingFormatMustNotCreateAnImplicitPlainBody() throws MessagingException {
        createSimpleMessageBuilder().setMessageFormat(null).build();
    }

    @Test(expected = MessagingException.class)
    public void missingDraftFormatMustNotCreateAnImplicitPlainBody() throws MessagingException {
        createSimpleMessageBuilder().setDraft(true).setMessageFormat(null).build();
    }

    @Test
    public void buildWithException_shouldThrow() throws MessagingException {
        MessageBuilder messageBuilder = new SimpleMessageBuilder(messageIdGenerator, boundaryGenerator, resourceProvider,
                fakeSettingsManager, html -> html) {
            @Override
            protected void buildMessageInternal() {
                queueMessageBuildException(new MessagingException("expected error"));
            }
        };

        messageBuilder.buildAsync(callback);
        pendingWork.runAllTasks();

        verify(callback).onMessageBuildException(any(MessagingException.class));
        verifyNoMoreInteractions(callback);
    }

    @Test
    public void buildWithException_detachAndReattach_shouldThrow() throws MessagingException {
        Callback anotherCallback = mock(Callback.class);
        MessageBuilder messageBuilder = new SimpleMessageBuilder(messageIdGenerator, boundaryGenerator, resourceProvider,
                fakeSettingsManager, html -> html) {
            @Override
            protected void buildMessageInternal() {
                queueMessageBuildException(new MessagingException("expected error"));
            }
        };

        messageBuilder.buildAsync(callback);
        messageBuilder.detachCallback();
        pendingWork.runAllTasks();
        messageBuilder.reattachCallback(anotherCallback);

        verifyNoMoreInteractions(callback);
        verify(anotherCallback).onMessageBuildException(any(MessagingException.class));
        verifyNoMoreInteractions(anotherCallback);
    }

    @Test
    public void capturedAccountIdentitiesRemainIndependent() throws MessagingException {
        MessageBuilder first = createSimpleMessageBuilder().setUserAgent("First client");
        MessageBuilder second = createSimpleMessageBuilder().setUserAgent("Second client");

        assertArrayEquals(new String[] {"First client"}, first.build().getHeader("User-Agent"));
        assertArrayEquals(new String[] {"Second client"}, second.build().getHeader("User-Agent"));
    }

    @Test
    public void hiddenOrEmptyClientIdentityDoesNotUseGlobalFallback() throws MessagingException {
        assertEquals(0, createSimpleMessageBuilder().setUserAgent(null).build().getHeader("User-Agent").length);
        assertEquals(0, createSimpleMessageBuilder().setUserAgent("").build().getHeader("User-Agent").length);
    }

    @Test
    public void capturedAccountTimeZonesRemainIndependent() throws MessagingException {
        TimeZone original = TimeZone.getDefault();
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("GMT+02:00"));
            MessageBuilder hidden = createSimpleMessageBuilder().setHideTimeZone(true);
            MessageBuilder visible = createSimpleMessageBuilder().setHideTimeZone(false);

            assertTrue(hidden.build().getHeader("Date")[0].endsWith("+0000"));
            assertTrue(visible.build().getHeader("Date")[0].endsWith("+0200"));
        } finally {
            TimeZone.setDefault(original);
        }
    }

    private MimeMessage getMessageFromCallback() {
        ArgumentCaptor<MimeMessage> mimeMessageCaptor = ArgumentCaptor.forClass(MimeMessage.class);
        verify(callback).onMessageBuildSuccess(mimeMessageCaptor.capture(), eq(false));
        verifyNoMoreInteractions(callback);

        return mimeMessageCaptor.getValue();
    }

    private String getMessageContents(MimeMessage message) throws IOException, MessagingException {
        ByteArrayOutputStream outputStream = new ByteArrayOutputStream();
        message.writeTo(outputStream);
        return outputStream.toString(StandardCharsets.UTF_8);
    }

    private MimeMessage parseWrittenMessage(String wire) throws IOException, MessagingException {
        return MimeMessage.parseMimeMessage(new ByteArrayInputStream(wire.getBytes(StandardCharsets.UTF_8)), true,
                (encoding, type, input) -> new BinaryMemoryBody(input.readAllBytes(), encoding));
    }

    private Attachment createAttachmentWithContent(final String mimeType, final String filename, String content) throws Exception {
        return createAttachmentWithContent(mimeType, filename, content, true);
    }

    private Attachment createAttachmentWithContent(String mimeType, String filename, String content, boolean sizeKnown)
            throws Exception {
        final byte[] bytes = content.getBytes();
        final File tempFile = File.createTempFile("pre", ".tmp");
        tempFile.deleteOnExit();
        FileOutputStream fileOutputStream = new FileOutputStream(tempFile);
        fileOutputStream.write(bytes);
        fileOutputStream.close();

        return new Attachment() {
            @Override
            public Long getSize() {
                return sizeKnown ? (long) bytes.length : null;
            }

            @Override
            public String getName() {
                return filename;
            }

            @Override
            public String getContentType() {
                return mimeType;
            }

            @Override
            public String getFileName() {
                return tempFile.getAbsolutePath();
            }

            @Override
            public LoadingState getState() {
                return LoadingState.COMPLETE;
            }

            @Override
            public boolean isInternalAttachment() {
                return true;
            }
        };
    }

    private MessageBuilder createSimpleMessageBuilder() {
        Identity identity = createIdentity();
        return new SimpleMessageBuilder(messageIdGenerator, boundaryGenerator, resourceProvider, fakeSettingsManager,
                html -> html)
                .setThreadHeaders(TEST_SUBJECT, false, "inreplyto", "references")
                .setSentDate(SENT_DATE)
                .setHideTimeZone(true)
                .setUserAgent("Mail test client")
                .setReplyTo(TEST_REPLY_TO)
                .setTo(Arrays.asList(TEST_TO))
                .setCc(Arrays.asList(TEST_CC))
                .setBcc(Arrays.asList(TEST_BCC))
                .setIdentity(identity)
                .setMessageFormat(SimpleMessageFormat.TEXT)
                .setText(TEST_MESSAGE_TEXT)
                .setAttachments(new ArrayList<>())
                .setSignature("signature")
                .setQuoteStyle(QuoteStyle.PREFIX)
                .setQuotedTextMode(QuotedTextMode.NONE)
                .setQuotedText("quoted text")
                .setQuotedHtmlContent(new InsertableHtmlContent())
                .setSignatureBeforeQuotedText(false)
                .setIdentityChanged(false)
                .setSignatureChanged(false)
                .setCursorPosition(0)
                .setMessageReference(null)
                .setDraft(false);
    }

    private MessageBuilder createHtmlMessageBuilder() {
        return createSimpleMessageBuilder().setMessageFormat(SimpleMessageFormat.HTML);
    }

    private Identity createIdentity() {
        return new Identity(
                "test identity",
                TEST_IDENTITY_ADDRESS.getPersonal(),
                TEST_IDENTITY_ADDRESS.getAddress(),
                null,
                false,
                false,
                null
        );
    }
}
