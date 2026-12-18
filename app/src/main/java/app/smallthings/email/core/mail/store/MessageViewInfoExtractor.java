package app.smallthings.email.legacy.mailstore;


import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;

import app.smallthings.email.backend.MailNativeLibrary;

import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import androidx.annotation.WorkerThread;

import app.smallthings.email.legacy.CoreResourceProvider;
import app.smallthings.email.legacy.crypto.MessageCryptoStructureDetector;
import app.smallthings.email.legacy.helper.ListUnsubscribeHelper;
import app.smallthings.email.legacy.helper.UnsubscribeUri;
import app.smallthings.email.legacy.mail.Address;
import app.smallthings.email.core.common.mail.Flag;
import app.smallthings.email.legacy.mail.Message;
import app.smallthings.email.core.common.exception.MessagingException;
import app.smallthings.email.legacy.mail.Part;
import app.smallthings.email.legacy.mail.internet.MessageExtractor;
import app.smallthings.email.legacy.mail.internet.MimeUtility;
import app.smallthings.email.legacy.mail.internet.Viewable;
import app.smallthings.email.legacy.mailstore.CryptoResultAnnotation.CryptoError;
import app.smallthings.email.legacy.message.extractors.AttachmentInfoExtractor;
import app.smallthings.email.legacy.message.html.HtmlConverter;
import app.smallthings.email.compat.html.cleaner.HtmlProcessor;
import app.smallthings.email.compat.html.cleaner.MessageHtmlSource;
import app.smallthings.email.compat.html.cleaner.ReaderEmptyBody;
import app.smallthings.email.compat.html.cleaner.ReaderHtmlCache;
import kotlin.jvm.functions.Function0;
import org.openintents.openpgp.util.OpenPgpUtils;
import app.smallthings.email.legacy.logging.Log;

import static app.smallthings.email.legacy.mail.internet.MimeUtility.getHeaderParameter;
import static app.smallthings.email.legacy.mail.internet.Viewable.Alternative;
import static app.smallthings.email.legacy.mail.internet.Viewable.Html;
import static app.smallthings.email.legacy.mail.internet.Viewable.MessageHeader;
import static app.smallthings.email.legacy.mail.internet.Viewable.Text;
import static app.smallthings.email.legacy.mail.internet.Viewable.Textual;

public class MessageViewInfoExtractor {
    private static final String TAG = "MessageViewInfoExtractor";

    private final AttachmentInfoExtractor attachmentInfoExtractor;
    private final HtmlProcessor htmlProcessor;
    private final CoreResourceProvider resourceProvider;
    private final boolean includePlainText;
    private final boolean cacheReaderDocuments;

    MessageViewInfoExtractor(AttachmentInfoExtractor attachmentInfoExtractor, HtmlProcessor htmlProcessor,
            CoreResourceProvider resourceProvider) {
        this(attachmentInfoExtractor, htmlProcessor, resourceProvider, true, false);
    }

    private MessageViewInfoExtractor(AttachmentInfoExtractor attachmentInfoExtractor, HtmlProcessor htmlProcessor,
            CoreResourceProvider resourceProvider, boolean includePlainText, boolean cacheReaderDocuments) {
        this.cacheReaderDocuments = cacheReaderDocuments;
        this.includePlainText = includePlainText;
        this.attachmentInfoExtractor = attachmentInfoExtractor;
        this.htmlProcessor = htmlProcessor;
        this.resourceProvider = resourceProvider;
    }

    public MessageViewInfoExtractor forHtmlDisplayOnly() {
        return new MessageViewInfoExtractor(attachmentInfoExtractor, htmlProcessor, resourceProvider, false, cacheReaderDocuments);
    }

    public Object readerDisplayPolicy() {
        return htmlProcessor.readerDisplayPolicy();
    }

    public MessageViewInfoExtractor forReader() {
        return new MessageViewInfoExtractor(attachmentInfoExtractor, htmlProcessor, resourceProvider, includePlainText, true);
    }

    @Nullable
    public ReaderHtmlCache.Message beginReaderDocument(LocalMessage message, long sourceGeneration) {
        if (!cacheReaderDocuments) return null;
        return ReaderHtmlCache.shared.messageAtGeneration(sourceGeneration, message.getAccountId().toString(), message.getFolder().getDatabaseId(),
                message.getDatabaseId(), message.getUid());
    }

    /** Only the ordinary unprotected local source can authorize a persistent display derivative. */
    public static boolean allowsPersistentReaderPart(Part part) throws MessagingException {
        if (part instanceof Message && (((Message) part).isSet(Flag.X_SUBJECT_DECRYPTED) ||
                ((Message) part).isSet(Flag.X_DRAFT_OPENPGP_INLINE))) return false;
        if (getHeaderParameter(part.getContentType(), "protected-headers") != null) return false;
        String[] sensitivity = part.getHeader("Sensitivity");
        if (sensitivity != null) {
            for (String value : sensitivity) {
                if (!"normal".equalsIgnoreCase(value.trim())) return false;
            }
        }
        return true;
    }

    /** Only the exact two direct inline representations are eligible for a multipart disk record. */
    private static boolean simpleProjectionAlternative(Part root) throws MessagingException {
        if (!root.isMimeType("multipart/alternative") || !(root.getBody() instanceof app.smallthings.email.legacy.mail.Multipart)) return false;
        app.smallthings.email.legacy.mail.Multipart body = (app.smallthings.email.legacy.mail.Multipart) root.getBody();
        if (body.getCount() != 2) return false;
        for (int i = 0; i < 2; i++) {
            Part leaf = body.getBodyPart(i);
            String disposition = leaf.getDisposition();
            if (!leaf.isMimeType(i == 0 ? "text/plain" : "text/html") || leaf.getBody() == null ||
                    disposition != null && !"inline".equalsIgnoreCase(disposition.trim()) ||
                    getHeaderParameter(leaf.getContentType(), "name") != null || !allowsPersistentReaderPart(leaf)) return false;
        }
        return true;
    }

    @WorkerThread
    public void prepareSelectedReaderHtml(String html, ReaderHtmlCache.Message owner,
            Function0<Boolean> isStillEligible) {
        htmlProcessor.prepareReaderHtml(html, owner, isStillEligible);
    }

    /** Prepare the bounded stored HTML body; never decrypt, resolve attachments or start a download. */
    @WorkerThread
    public boolean prepareReaderDocument(Part message, ReaderHtmlCache.Message owner,
            Function0<Boolean> isStillEligible) throws MessagingException {
        return prepareReaderDocumentHtml(message, owner, isStillEligible) != null;
    }

    @Nullable
    @WorkerThread
    public String prepareReaderDocumentHtml(Part message, ReaderHtmlCache.Message owner,
            Function0<Boolean> isStillEligible) throws MessagingException {
        if (!isStillEligible.invoke()) return null;
        Textual part = boundedReaderPart(message);
        if (part == null || !isStillEligible.invoke()) return null;
        String decoded = getTextFromPart(part.getPart());
        if (decoded == null || !isStillEligible.invoke()) return null;
        return htmlProcessor.prepareReaderDocumentForDisplay(asHtml(part, decoded), part instanceof Text, owner, isStillEligible);
    }

    @Nullable
    @WorkerThread
    public String passiveReaderDocumentHtml(Part message, ReaderHtmlCache.Message owner,
            Function0<Boolean> isStillEligible) throws MessagingException {
        if (!isStillEligible.invoke()) return null;
        Textual part = boundedReaderPart(message);
        if (part == null || !isStillEligible.invoke()) return null;
        String decoded = getTextFromPart(part.getPart());
        if (decoded == null || !isStillEligible.invoke()) return null;
        return htmlProcessor.passiveReaderDocumentForDisplay(asHtml(part, decoded), part instanceof Text, owner, isStillEligible);
    }

    @Nullable
    private Textual boundedReaderPart(Part message) throws MessagingException {
        List<Part> extra = new ArrayList<>();
        if (MessageCryptoStructureDetector.findPrimaryEncryptedOrSignedPart(message, extra) != null) return null;
        List<Viewable> viewables = new ArrayList<>();
        List<Part> attachments = new ArrayList<>();
        MessageExtractor.findViewablesAndAttachments(message, viewables, attachments);
        if (!attachments.isEmpty() || viewables.size() != 1) return null;
        Viewable selected = viewables.get(0);
        if (selected instanceof Alternative) {
            Alternative alternative = (Alternative) selected;
            if (alternative.getText().size() != 1 || !(alternative.getText().get(0) instanceof Text) ||
                    alternative.getHtml().size() != 1) return null;
            selected = alternative.getHtml().get(0);
        }
        if (selected instanceof Html) return (Html) selected;
        if (selected instanceof Text && message.isMimeType("text/plain") && ((Text) selected).getPart() == message) {
            return (Text) selected;
        }
        return null;
    }

    @WorkerThread
    public MessageViewInfo extractMessageForView(Message message, @Nullable MessageCryptoAnnotations cryptoAnnotations,
            boolean openPgpProviderConfigured) throws MessagingException {
        return extractMessageForView(message, cryptoAnnotations, openPgpProviderConfigured, null);
    }

    @WorkerThread
    public MessageViewInfo extractMessageForView(Message message, @Nullable MessageCryptoAnnotations cryptoAnnotations,
            boolean openPgpProviderConfigured, @Nullable ReaderHtmlCache.Message owner) throws MessagingException {
        ArrayList<Part> extraParts = new ArrayList<>();
        Part cryptoContentPart = MessageCryptoStructureDetector.findPrimaryEncryptedOrSignedPart(message, extraParts);

        if (cryptoContentPart == null) {
            if (cryptoAnnotations != null && !cryptoAnnotations.isEmpty()) {
                Log.e(TAG, "Got crypto message cryptoContentAnnotations but no crypto root part!");
            }
            boolean ordinary = owner != null && (cryptoAnnotations == null || cryptoAnnotations.isEmpty()) &&
                    allowsPersistentReaderPart(message);
            boolean simpleAlternative = ordinary && !openPgpProviderConfigured && simpleProjectionAlternative(message);
            ReaderHtmlCache.Message displayOwner = ordinary ? owner : null;
            if (ordinary && !openPgpProviderConfigured && message instanceof LocalMessage &&
                    message.isSet(Flag.X_DOWNLOADED_FULL) && !message.isSet(Flag.DELETED) && !message.isSet(Flag.DRAFT) &&
                    (message.isMimeType("text/html") || simpleAlternative) && !MessageExtractor.hasMissingParts(message)) {
                displayOwner = owner.authorizeCanonicalRoot(((LocalMessage) message).getMessagePartId());
            }
            MessageViewInfo messageViewInfo = extractSimpleMessageForView(message, message, displayOwner);
            MessageViewInfo result = messageViewInfo.withSubject(message.getSubject(), false, messageViewInfo.hasDecodedDraftAttachmentList);
            if (simpleAlternative) result.allowReaderAlternativeProjection();
            return result;
        }

        boolean multipartEncrypted = MessageCryptoStructureDetector.isPartMultipartEncrypted(cryptoContentPart);
        boolean inlineEncrypted = MessageCryptoStructureDetector.isPartPgpInlineEncrypted(cryptoContentPart);
        boolean isOpenPgpEncrypted = inlineEncrypted || (multipartEncrypted &&
                MessageCryptoStructureDetector.isMultipartEncryptedOpenPgpProtocol(cryptoContentPart));
        if (!openPgpProviderConfigured && isOpenPgpEncrypted) {
            CryptoResultAnnotation noProviderAnnotation = CryptoResultAnnotation.createErrorAnnotation(
                    CryptoError.OPENPGP_ENCRYPTED_NO_PROVIDER, null);
            return MessageViewInfo.createWithErrorState(message, false)
                    .withCryptoData(noProviderAnnotation, null, null);
        }

        MessageViewInfo messageViewInfo = getMessageContent(message, cryptoAnnotations, extraParts, cryptoContentPart);
        CryptoResultAnnotation result = messageViewInfo.cryptoResultAnnotation;
        boolean decrypted = result != null && result.isEncrypted() && result.hasReplacementData();
        boolean encrypted = multipartEncrypted || inlineEncrypted;
        boolean usableAttachments = messageViewInfo.attachments != null && (!encrypted || decrypted);
        return extractSubject(messageViewInfo, usableAttachments);
    }

    private MessageViewInfo extractSubject(MessageViewInfo messageViewInfo, boolean usableAttachments) {
        if (messageViewInfo.cryptoResultAnnotation != null && messageViewInfo.cryptoResultAnnotation.isEncrypted()) {
            String protectedSubject = extractProtectedSubject(messageViewInfo);
            if (protectedSubject != null) {
                return messageViewInfo.withSubject(protectedSubject, true, usableAttachments);
            }
        }

        return messageViewInfo.withSubject(messageViewInfo.message.getSubject(), false, usableAttachments);
    }

    @Nullable
    private String extractProtectedSubject(MessageViewInfo messageViewInfo) {
        String protectedHeadersParam = MimeUtility.getHeaderParameter(
                messageViewInfo.rootPart.getContentType(), "protected-headers");
        String[] protectedSubjectHeader = messageViewInfo.rootPart.getHeader("Subject");

        boolean hasProtectedSubject = "v1".equalsIgnoreCase(protectedHeadersParam) && protectedSubjectHeader.length > 0;
        if (hasProtectedSubject) {
            return MimeUtility.unfoldAndDecode(protectedSubjectHeader[0]);
        }

        return null;
    }

    private MessageViewInfo getMessageContent(Message message, @Nullable MessageCryptoAnnotations cryptoAnnotations,
            ArrayList<Part> extraParts, Part cryptoContentPart) throws MessagingException {
        CryptoResultAnnotation cryptoContentPartAnnotation =
                cryptoAnnotations != null ? cryptoAnnotations.get(cryptoContentPart) : null;
        if (cryptoContentPartAnnotation != null) {
            return extractCryptoMessageForView(message, extraParts, cryptoContentPart, cryptoContentPartAnnotation);
        }

        return extractSimpleMessageForView(message, message, null);
    }

    private MessageViewInfo extractCryptoMessageForView(Message message,
            ArrayList<Part> extraParts, Part cryptoContentPart, CryptoResultAnnotation cryptoContentPartAnnotation)
            throws MessagingException {
        if (cryptoContentPartAnnotation != null && cryptoContentPartAnnotation.hasReplacementData()) {
            cryptoContentPart = cryptoContentPartAnnotation.getReplacementData();
        }

        List<AttachmentViewInfo> extraAttachmentInfos = new ArrayList<>();
        ViewableExtractedText extraViewable = extractViewableAndAttachments(extraParts, extraAttachmentInfos, true, null);

        MessageViewInfo messageViewInfo = extractSimpleMessageForView(message, cryptoContentPart, null);
        return messageViewInfo.withCryptoData(cryptoContentPartAnnotation, extraViewable.text, extraAttachmentInfos);
    }

    private MessageViewInfo extractSimpleMessageForView(Message message, Part contentPart,
            @Nullable ReaderHtmlCache.Message owner) throws MessagingException {
        List<AttachmentViewInfo> attachmentInfos = new ArrayList<>();
        ViewableExtractedText viewable = extractViewableAndAttachments(
                Collections.singletonList(contentPart), attachmentInfos, includePlainText, owner);
        AttachmentResolver attachmentResolver = AttachmentResolver.createFromPart(
                attachmentInfoExtractor, contentPart, attachmentInfos);
        boolean isMessageIncomplete =
                !message.isSet(Flag.X_DOWNLOADED_FULL) || MessageExtractor.hasMissingParts(message);

        UnsubscribeUri preferredUnsubscribeUri = ListUnsubscribeHelper.INSTANCE.getPreferredListUnsubscribeUri(message);

        String plainFormat = includePlainText ? viewable.getFormattedPlainText() : viewable.formattedPlainText;
        return MessageViewInfo.createWithExtractedContent(
                message, contentPart, isMessageIncomplete, viewable.html, plainFormat,
                attachmentInfos, attachmentResolver, preferredUnsubscribeUri, viewable.hasNoViewableBodyParts, viewable.emptyBodyEvidence, viewable.formattedPlainText != null);
    }

    private ViewableExtractedText extractViewableAndAttachments(List<Part> parts,
            List<AttachmentViewInfo> attachmentInfos, boolean needPlainText, @Nullable ReaderHtmlCache.Message owner)
            throws MessagingException {
        ArrayList<Viewable> viewableParts = new ArrayList<>();
        ArrayList<Part> attachments = new ArrayList<>();

        for (Part part : parts) {
            MessageExtractor.findViewablesAndAttachments(part, viewableParts, attachments);
        }

        attachmentInfos.addAll(attachmentInfoExtractor.extractAttachmentInfoForView(attachments));
        return extractTextFromViewables(viewableParts, needPlainText, owner, !attachmentInfos.isEmpty());
    }

    /**
     * Extract the viewable textual parts of a message and return the rest as attachments.
     *
     * @return A {@link ViewableExtractedText} instance containing the textual parts of the message as
     *         plain text and HTML, and a list of message parts considered attachments.
     *
     * @throws app.smallthings.email.core.common.exception.MessagingException
     *          In case of an error.
     */
    @VisibleForTesting
    ViewableExtractedText extractTextFromViewables(List<Viewable> viewables)
            throws MessagingException {
        return extractTextFromViewables(viewables, includePlainText, null, false);
    }

    private ViewableExtractedText extractTextFromViewables(List<Viewable> viewables, boolean needPlainText,
            @Nullable ReaderHtmlCache.Message owner, boolean hasFiles)
            throws MessagingException {
        try {
            Viewable only = viewables.size() == 1 ? viewables.get(0) : null;
            if (only instanceof Text || only instanceof Html) {
                return extractLeaf((Textual) only, only instanceof Html, needPlainText, owner, hasFiles);
            }

            MailNativeLibrary.INSTANCE.load();
            if (viewables.size() > 65_536) throw new MessagingException("Reader parts exceed projection limit");
            List<Viewable> nodes = new ArrayList<>(viewables);
            int[] plan = readerPlan(nodes.size(), needPlainText, index -> describe(nodes, index));
            if (plan == null || plan.length == 0 || (plan[0] & ~(needPlainText ? 7 : 5)) != 0) {
                throw new MessagingException("Invalid reader projection");
            }
            boolean direct = (plan[0] & 4) != 0;
            if (direct) {
                if (viewables.size() != 1 || !(nodes.get(0) instanceof Alternative) ||
                        (plan.length != 2 && !(needPlainText && plan.length == 3)) ||
                        (plan.length == 3 && (plan[1] >>> 3) == (plan[2] >>> 3))) {
                    throw new MessagingException("Invalid direct reader projection");
                }
                // Check both channels before touching the first body. ORIGINAL comes from
                // Rust's root descriptor; don't re-read a potentially mutable getText() list.
                for (int i = 1; i < plan.length; i++) {
                    Viewable view = nodes.get(plan[i] >>> 3);
                    int expected = plan.length == 2 ? (needPlainText ? 3 : 1) : (i == 1 ? 2 : 1);
                    if (!(view instanceof Text || view instanceof Html) || (plan[i] & 7) != expected ||
                            ((expected & 1) != 0 && (plan[0] & 1) != 0 && !(view instanceof Text))) {
                        throw new MessagingException("Invalid unframed reader channel");
                    }
                }
            }
            String directText = "", directHtml = "";
            StringBuilder text = needPlainText && !direct ? new StringBuilder() : null;
            StringBuilder html = direct ? null : new StringBuilder();
            for (int i = 1; i < plan.length; i++) {
                int operation = plan[i];
                Viewable view = nodes.get(operation >>> 3);
                if (direct) {
                    // String.valueOf preserves StringBuilder.append(String)'s null convention.
                    String decoded = getTextFromPart(((Textual) view).getPart());
                    if ((operation & 2) != 0) directText = String.valueOf(asPlainText(view, decoded));
                    if ((operation & 1) != 0) directHtml = String.valueOf(asHtml(view, decoded));
                    continue;
                }
                StringBuilder rich = (operation & 1) != 0 ? html : null;
                StringBuilder plain = (operation & 2) != 0 ? text : null;
                boolean divider = (operation & 4) != 0;
                if (view instanceof MessageHeader header) {
                    appendFrame(rich, plain, header.getContainerPart(), divider, headerRows(header.getMessage()));
                } else {
                    Part part = ((Textual) view).getPart();
                    appendFrame(rich, plain, part, divider, null);
                    String decoded = getTextFromPart(part);
                    if (plain != null) plain.append(asPlainText(view, decoded));
                    if (rich != null) rich.append(asHtml(view, decoded));
                }
            }
            String plain = text != null ? text.toString() : directText;
            String formatted = (plan[0] & 2) != 0 ? HtmlConverter.textToHtml(plain) : null;
            boolean generated = (plan[0] & 1) != 0;
            String source = html != null ? html.toString() : directHtml;
            String sanitizedHtml;
            if (owner != null) {
                sanitizedHtml = htmlProcessor.processForDisplay(source, generated, owner);
            } else if (generated) {
                sanitizedHtml = htmlProcessor.processGeneratedContentForDisplay(source);
            } else {
                sanitizedHtml = htmlProcessor.processForDisplay(source);
            }

            return new ViewableExtractedText(plain, sanitizedHtml, formatted, viewables.isEmpty(), ReaderEmptyBody.UNKNOWN);
        } catch (java.util.concurrent.CancellationException cancelled) {
            throw cancelled;
        } catch (Exception e) {
            throw new MessagingException("Couldn't extract viewable parts", e);
        }
    }

    private static native int[] readerPlan(int count, boolean both, java.util.function.IntToLongFunction inspect);

    // The adapter exposes shape only, never decoded or protected content.
    private static long describe(List<Viewable> nodes, int index) {
        Viewable view = nodes.get(index);
        if (view instanceof Text) return -1;
        if (view instanceof Html) return -2;
        if (view instanceof MessageHeader) return -3;
        if (!(view instanceof Alternative choice)) return -4;
        List<Viewable> plain = choice.getText();
        List<Viewable> rich = choice.getHtml();
        int extra = plain == rich ? 0 : rich.size();
        if ((long) nodes.size() + plain.size() + extra > 65_536) return -4;
        nodes.addAll(plain);
        if (extra != 0) nodes.addAll(rich);
        return ((long) plain.size() << 32) | extra;
    }

    private static native int[] readerLeafPlansV1();
    private static final class LeafPlans {
        static final int AUTHORED = 1, PLAIN_OUTPUT = 2, ORIGINAL = 4, CLASSIFY = 8, VISIBLE_PREFIX = 16;
        static final int[] TABLE;
        static {
            MailNativeLibrary.INSTANCE.load();
            TABLE = readerLeafPlansV1();
        }
    }

    private ViewableExtractedText extractLeaf(Textual view, boolean htmlPart, boolean needPlainText,
            @Nullable ReaderHtmlCache.Message owner, boolean hasFiles) {
        String decoded = getTextFromPart(view.getPart());
        int index = (htmlPart ? 1 : 0) | (needPlainText ? 2 : 0) | (decoded != null ? 4 : 0) | (hasFiles ? 8 : 0);
        int plan = LeafPlans.TABLE[index];
        MessageHtmlSource authored = (plan & LeafPlans.AUTHORED) != 0
                ? new MessageHtmlSource(decoded != null ? decoded : "") : null;

        ReaderEmptyBody evidence = ReaderEmptyBody.UNKNOWN;
        if ((plan & LeafPlans.CLASSIFY) != 0) {
            evidence = authored != null ? ReaderEmptyBody.classify(authored) : ReaderEmptyBody.classify(decoded, true);
        } else if ((plan & LeafPlans.VISIBLE_PREFIX) != 0 && !decoded.isEmpty() &&
                Character.isLetterOrDigit(decoded.codePointAt(0))) {
            evidence = ReaderEmptyBody.VISIBLE_PLAIN_TEXT;
        }

        String text = (plan & LeafPlans.PLAIN_OUTPUT) == 0 ? "" : authored == null ? decoded : HtmlConverter.htmlToText(authored);
        if (authored != null) {
            return new ViewableExtractedText(text, htmlProcessor.processAuthoredForDisplay(authored, owner), null, false, evidence);
        }
        boolean original = (plan & LeafPlans.ORIGINAL) != 0;
        String source = original ? HtmlConverter.textToHtml(decoded) : "";
        String html = owner != null ? htmlProcessor.processForDisplay(source, true, owner)
                : htmlProcessor.processGeneratedContentForDisplay(source);
        return new ViewableExtractedText(text, html, original ? source : null, false, evidence);
    }

    private String asHtml(Viewable viewable, @Nullable String decoded) {
        if (decoded == null) return "";
        if (viewable instanceof Text) return HtmlConverter.textToHtml(decoded);
        if (viewable instanceof Html) return decoded;
        throw new IllegalStateException("unhandled textual viewable");
    }

    private String asPlainText(Viewable viewable, @Nullable String decoded) {
        if (decoded == null) return "";
        if (viewable instanceof Html) return HtmlConverter.htmlToText(decoded);
        if (viewable instanceof Text) return decoded;
        throw new IllegalStateException("unhandled textual viewable");
    }

    private static native String[] readerFrame(@Nullable String filename, @Nullable String[] rows,
            boolean html, boolean text);

    private static void appendFrame(@Nullable StringBuilder html, @Nullable StringBuilder text,
            Part part, boolean divider, @Nullable String[] rows) {
        if (!divider && rows == null) return;
        MailNativeLibrary.INSTANCE.load();
        String[] frame = readerFrame(divider ? getPartName(part) : null, rows, html != null, text != null);
        if (html != null) html.append(frame[0]);
        if (text != null) text.append(frame[1]);
    }

    private String getTextFromPart(Part part) {
        String textFromPart = MessageExtractor.getTextFromPart(part);

        String extractedClearsignedMessage = OpenPgpUtils.extractClearsignedMessage(textFromPart);
        if (extractedClearsignedMessage != null) {
            textFromPart = extractedClearsignedMessage;
        }

        return textFromPart;
    }

    /**
     * Get the name of the message part.
     *
     * @param part
     *         The part to get the name for.
     *
     * @return The (file)name of the part if available. An empty string, otherwise.
     */
    private static String getPartName(Part part) {
        String disposition = part.getDisposition();
        if (disposition != null) {
            String name = getHeaderParameter(disposition, "filename");
            return (name == null) ? "" : name;
        }

        return "";
    }

    // The platform supplies localized captions, address and date formatting.
    // Keep blind recipients and unselected envelope fields outside the frame.
    private String[] headerRows(Message message) throws MessagingException {
        String[] fields = new String[10];
        Address[] from = message.getFrom();
        if (from != null && from.length > 0) {
            fields[0] = resourceProvider.messageHeaderFrom();
            fields[1] = Address.toString(from);
        }
        Address[] to = message.getRecipients(Message.RecipientType.TO);
        if (to != null && to.length > 0) {
            fields[2] = resourceProvider.messageHeaderTo();
            fields[3] = Address.toString(to);
        }
        Address[] cc = message.getRecipients(Message.RecipientType.CC);
        if (cc != null && cc.length > 0) {
            fields[4] = resourceProvider.messageHeaderCc();
            fields[5] = Address.toString(cc);
        }
        Date date = message.getSentDate();
        if (date != null) {
            fields[6] = resourceProvider.messageHeaderDate();
            fields[7] = date.toString();
        }
        String subject = message.getSubject();
        fields[8] = resourceProvider.messageHeaderSubject();
        fields[9] = subject == null ? resourceProvider.noSubject() : subject;
        return fields;
    }

    @VisibleForTesting
    static class ViewableExtractedText {
        public final String text;
        public final String html;
        final boolean hasNoViewableBodyParts;
        final ReaderEmptyBody emptyBodyEvidence;

        @Nullable private final String formattedPlainText;

        ViewableExtractedText(String text, String html, @Nullable String formattedPlainText, boolean hasNoViewableBodyParts,
                ReaderEmptyBody emptyBodyEvidence) {
            this.emptyBodyEvidence = emptyBodyEvidence;
            this.hasNoViewableBodyParts = hasNoViewableBodyParts;
            this.text = text;
            this.html = html;
            this.formattedPlainText = formattedPlainText;
        }

        String getFormattedPlainText() {
            return formattedPlainText != null ? formattedPlainText : HtmlConverter.textToHtml(text);
        }
    }
}
