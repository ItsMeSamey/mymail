package app.smallthings.email.legacy.mailstore;


import java.util.Collections;
import app.smallthings.email.compat.html.cleaner.ReaderEmptyBody;
import java.util.List;

import app.smallthings.email.legacy.helper.UnsubscribeUri;
import app.smallthings.email.legacy.helper.Utility;
import app.smallthings.email.legacy.mail.Body;
import app.smallthings.email.legacy.mail.Message;
import app.smallthings.email.core.common.exception.MessagingException;
import app.smallthings.email.legacy.mail.Part;
import app.smallthings.email.legacy.mail.internet.MimeBodyPart;
import app.smallthings.email.legacy.mail.internet.TextBody;


public class MessageViewInfo {
    // Set by the authoritative MIME worker before publication of this specific view result.
    private boolean readerAlternativeProjection;
    void allowReaderAlternativeProjection() { readerAlternativeProjection = true; }
    public boolean hasReaderAlternativeProjection() { return readerAlternativeProjection; }

    public final Message message;
    public final boolean isMessageIncomplete;
    public final Part rootPart;
    public final String subject;
    public final boolean isSubjectEncrypted;
    public final AttachmentResolver attachmentResolver;
    public final String text;
    public final String textPlainFormatted;
    /** The alternate text came from the selected MIME plain part, rather than conversion of HTML. */
    public final boolean hasOriginalPlainText;
    public final boolean hasExternalImages;
    /** Worker confirmed that the selected MIME tree contained no viewable body parts. */
    public final boolean hasNoViewableBodyParts;
    public final ReaderEmptyBody emptyBodyEvidence;
    /** Attachment metadata came from readable content. Individual parts can still require a download. */
    public final boolean hasDecodedDraftAttachmentList;
    public final CryptoResultAnnotation cryptoResultAnnotation;
    public final List<AttachmentViewInfo> attachments;
    public final String extraText;
    public final List<AttachmentViewInfo> extraAttachments;
    public final UnsubscribeUri preferredUnsubscribeUri;


    public MessageViewInfo(
            Message message, boolean isMessageIncomplete, Part rootPart,
            String subject, boolean isSubjectEncrypted,
            String text, String textPlainFormatted, List<AttachmentViewInfo> attachments,
            CryptoResultAnnotation cryptoResultAnnotation,
            AttachmentResolver attachmentResolver,
            String extraText, List<AttachmentViewInfo> extraAttachments,
            UnsubscribeUri preferredUnsubscribeUri) {
        this(message, isMessageIncomplete, rootPart, subject, isSubjectEncrypted, text, textPlainFormatted,
                attachments, cryptoResultAnnotation, attachmentResolver, extraText, extraAttachments, preferredUnsubscribeUri,
                text != null && Utility.hasExternalImages(text), attachments != null, false, ReaderEmptyBody.UNKNOWN, false);
    }

    private MessageViewInfo(
            Message message, boolean isMessageIncomplete, Part rootPart,
            String subject, boolean isSubjectEncrypted,
            String text, String textPlainFormatted, List<AttachmentViewInfo> attachments,
            CryptoResultAnnotation cryptoResultAnnotation,
            AttachmentResolver attachmentResolver,
            String extraText, List<AttachmentViewInfo> extraAttachments,
            UnsubscribeUri preferredUnsubscribeUri, boolean hasExternalImages, boolean hasDecodedDraftAttachmentList,
            boolean hasNoViewableBodyParts, ReaderEmptyBody emptyBodyEvidence, boolean hasOriginalPlainText) {
        this.message = message;
        this.isMessageIncomplete = isMessageIncomplete;
        this.rootPart = rootPart;
        this.subject = subject;
        this.isSubjectEncrypted = isSubjectEncrypted;
        this.text = text;
        this.emptyBodyEvidence = emptyBodyEvidence;
        this.hasNoViewableBodyParts = hasNoViewableBodyParts;
        this.hasExternalImages = hasExternalImages;
        this.hasDecodedDraftAttachmentList = hasDecodedDraftAttachmentList;
        this.textPlainFormatted = textPlainFormatted;
        this.hasOriginalPlainText = hasOriginalPlainText;
        this.cryptoResultAnnotation = cryptoResultAnnotation;
        this.attachmentResolver = attachmentResolver;
        this.attachments = attachments;
        this.extraText = extraText;
        this.extraAttachments = extraAttachments;
        this.preferredUnsubscribeUri = preferredUnsubscribeUri;
    }

    static MessageViewInfo createWithExtractedContent(Message message, Part rootPart, boolean isMessageIncomplete,
            String text, String textPlainFormatted, List<AttachmentViewInfo> attachments, AttachmentResolver attachmentResolver,
            UnsubscribeUri preferredUnsubscribeUri, boolean hasNoViewableBodyParts, ReaderEmptyBody emptyBodyEvidence, boolean hasOriginalPlainText) {
        return new MessageViewInfo(
                message, isMessageIncomplete, rootPart, null, false, text, textPlainFormatted, attachments, null, attachmentResolver, null,
                Collections.<AttachmentViewInfo>emptyList(), preferredUnsubscribeUri,
                text != null && Utility.hasExternalImages(text), attachments != null, hasNoViewableBodyParts, emptyBodyEvidence, hasOriginalPlainText);
    }

    public static MessageViewInfo createWithErrorState(Message message, boolean isMessageIncomplete) {
        try {
            Body emptyBody = new TextBody("");
            Part emptyPart = new MimeBodyPart(emptyBody, "text/plain");
            String subject = message.getSubject();
            return new MessageViewInfo(message, isMessageIncomplete, emptyPart, subject, false, null, null, null, null, null,
                    null, null, null);
        } catch (MessagingException e) {
            throw new AssertionError(e);
        }
    }

    public static MessageViewInfo createForMetadataOnly(Message message, boolean isMessageIncomplete) {
        String subject = message.getSubject();
        return new MessageViewInfo(message, isMessageIncomplete, null, subject, false, null, null, null, null, null, null, null, null);
    }

    MessageViewInfo withCryptoData(CryptoResultAnnotation rootPartAnnotation, String extraViewableText,
            List<AttachmentViewInfo> extraAttachmentInfos) {
        return new MessageViewInfo(
                message, isMessageIncomplete, rootPart, subject, isSubjectEncrypted, text, textPlainFormatted,
                attachments,
                rootPartAnnotation,
                attachmentResolver,
                extraViewableText, extraAttachmentInfos,
                preferredUnsubscribeUri, hasExternalImages, hasDecodedDraftAttachmentList, hasNoViewableBodyParts, emptyBodyEvidence, hasOriginalPlainText
        );
    }

    MessageViewInfo withSubject(String subject, boolean isSubjectEncrypted, boolean hasDecodedDraftAttachmentList) {
        return new MessageViewInfo(
                message, isMessageIncomplete, rootPart, subject, isSubjectEncrypted, text, textPlainFormatted, attachments,
                cryptoResultAnnotation, attachmentResolver, extraText, extraAttachments, preferredUnsubscribeUri, hasExternalImages, hasDecodedDraftAttachmentList, hasNoViewableBodyParts, emptyBodyEvidence, hasOriginalPlainText
        );
    }
}
