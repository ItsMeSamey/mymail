package app.smallthings.email.legacy.mailstore;


import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;

import android.text.TextUtils;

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

    private static final String TEXT_DIVIDER =
            "------------------------------------------------------------------------";
    private static final int TEXT_DIVIDER_LENGTH = TEXT_DIVIDER.length();
    private static final String FILENAME_PREFIX = "----- ";
    private static final int FILENAME_PREFIX_LENGTH = FILENAME_PREFIX.length();
    private static final String FILENAME_SUFFIX = " ";
    private static final int FILENAME_SUFFIX_LENGTH = FILENAME_SUFFIX.length();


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
            if (viewables.size() == 1 && viewables.get(0) instanceof Html) {
                String decoded = getTextFromPart(((Html) viewables.get(0)).getPart());
                MessageHtmlSource source = new MessageHtmlSource(decoded != null ? decoded : "");
                ReaderEmptyBody evidence = hasFiles && decoded != null ?
                        ReaderEmptyBody.classify(source) : ReaderEmptyBody.UNKNOWN;
                String text = needPlainText && decoded != null ? HtmlConverter.htmlToText(source) : "";
                String html = htmlProcessor.processAuthoredForDisplay(source, owner);
                return new ViewableExtractedText(text, html, null, false, evidence);
            }
            if (owner != null && viewables.size() == 1 && viewables.get(0) instanceof Text) {
                // A single textual viewable contributes no divider or other HTML around the body.
                Text viewable = (Text) viewables.get(0);
                String decoded = getTextFromPart(viewable.getPart());
                ReaderEmptyBody emptyBodyEvidence = singlePartBodyEvidence(decoded, true, hasFiles);
                String text = needPlainText && decoded != null ? decoded : "";
                String source = asHtml(viewable, decoded);
                String html = htmlProcessor.processForDisplay(source, true, owner);
                String formattedPlainText = decoded != null ? source : null;
                return new ViewableExtractedText(text, html, formattedPlainText, false, emptyBodyEvidence);
            }

            // Collect all viewable parts

            /*
             * Convert the tree of viewable parts into text and HTML
             */

            // Used to suppress the divider for the first viewable part
            boolean hideDivider = true;

            StringBuilder text = new StringBuilder();
            StringBuilder html = new StringBuilder();
            String formattedPlainText = null;
            ReaderEmptyBody emptyBodyEvidence = ReaderEmptyBody.UNKNOWN;

            for (Viewable viewable : viewables) {
                if (viewable instanceof Textual) {
                    Part part = ((Textual) viewable).getPart();
                    addHtmlDivider(html, part, !hideDivider);
                    String decoded = getTextFromPart(part);
                    if (viewables.size() == 1) {
                        emptyBodyEvidence = singlePartBodyEvidence(decoded, viewable instanceof Text, hasFiles);
                    }
                    if (needPlainText) {
                        addTextDivider(text, part, !hideDivider);
                        text.append(asPlainText(viewable, decoded));
                    }
                    String htmlPart = asHtml(viewable, decoded);
                    html.append(htmlPart);
                    if (viewables.size() == 1 && viewable instanceof Text && decoded != null) {
                        // Switching to plain display uses the same formatted fragment for this MIME shape.
                        formattedPlainText = htmlPart;
                    }
                    hideDivider = false;
                } else if (viewable instanceof MessageHeader) {
                    MessageHeader header = (MessageHeader) viewable;
                    Part containerPart = header.getContainerPart();
                    Message innerMessage =  header.getMessage();

                    if (needPlainText) {
                        addTextDivider(text, containerPart, !hideDivider);
                        addMessageHeaderText(text, innerMessage);
                    }

                    addHtmlDivider(html, containerPart, !hideDivider);
                    addMessageHeaderHtml(html, innerMessage);

                    hideDivider = true;
                } else if (viewable instanceof Alternative) {
                    // Handle multipart/alternative contents
                    Alternative alternative = (Alternative) viewable;

                    /*
                     * We made sure at least one of text/plain or text/html is present when
                     * creating the Alternative object. If one part is not present we convert the
                     * other one to make sure 'text' and 'html' always contain the same text.
                     */
                    List<Viewable> textAlternative = alternative.getText().isEmpty() ?
                            alternative.getHtml() : alternative.getText();
                    List<Viewable> htmlAlternative = alternative.getHtml().isEmpty() ?
                            alternative.getText() : alternative.getHtml();

                    // Fill the 'text' variable
                    boolean divider = !hideDivider;
                    if (needPlainText) {
                        for (Viewable textViewable : textAlternative) {
                            text.append(buildText(textViewable, divider));
                            divider = true;
                        }
                        if (viewables.size() == 1 && !alternative.getText().isEmpty()) {
                            formattedPlainText = HtmlConverter.textToHtml(text.toString());
                        }
                    }

                    // Fill the 'html' variable
                    divider = !hideDivider;
                    for (Viewable htmlViewable : htmlAlternative) {
                        html.append(buildHtml(htmlViewable, divider));
                        divider = true;
                    }
                    hideDivider = false;
                }
            }

            boolean generated = containsOnlyGeneratedReaderContent(viewables);
            String source = html.toString();
            String sanitizedHtml;
            if (owner != null) {
                sanitizedHtml = htmlProcessor.processForDisplay(source, generated, owner);
            } else if (generated) {
                sanitizedHtml = htmlProcessor.processGeneratedContentForDisplay(source);
            } else {
                sanitizedHtml = htmlProcessor.processForDisplay(source);
            }

            return new ViewableExtractedText(text.toString(), sanitizedHtml, formattedPlainText, viewables.isEmpty(), emptyBodyEvidence);
        } catch (Exception e) {
            throw new MessagingException("Couldn't extract viewable parts", e);
        }
    }

    /**
     * Trust comes from the selected MIME viewables, never from sender markup or CSS class names.
     * The forwarded header table is app markup with escaped labels and values.
     * Any selected sender HTML still owns the layout of the complete document.
     */
    private boolean containsOnlyGeneratedReaderContent(List<Viewable> viewables) {
        boolean hasPlainText = false;
        for (Viewable viewable : viewables) {
            if (viewable instanceof Text) {
                hasPlainText = true;
                continue;
            }
            if (viewable instanceof MessageHeader) {
                continue;
            }
            if (viewable instanceof Alternative) {
                Alternative alternative = (Alternative) viewable;
                List<Viewable> selected = alternative.getHtml().isEmpty() ?
                        alternative.getText() : alternative.getHtml();
                if (containsOnlyGeneratedReaderContent(selected)) {
                    hasPlainText = true;
                    continue;
                }
            }
            return false;
        }
        return hasPlainText;
    }

    private static ReaderEmptyBody singlePartBodyEvidence(@Nullable String decoded, boolean plain, boolean hasFiles) {
        if (decoded == null) return ReaderEmptyBody.UNKNOWN;
        if (hasFiles) return ReaderEmptyBody.classify(decoded, plain);
        // The reader escapes a decoded text/plain letter or digit as visible text.
        if (plain && !decoded.isEmpty() && Character.isLetterOrDigit(decoded.codePointAt(0))) {
            return ReaderEmptyBody.VISIBLE_PLAIN_TEXT;
        }
        return ReaderEmptyBody.UNKNOWN;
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

    /**
     * Use the contents of a {@link app.smallthings.email.legacy.mail.internet.Viewable} to create the HTML to be displayed.
     *
     * <p>
     * This will use {@link HtmlConverter#textToHtml(String)} to convert plain text parts
     * to HTML if necessary.
     * </p>
     *
     * @param viewable
     *         The viewable part to build the HTML from.
     * @param prependDivider
     *         {@code true}, if the HTML divider should be inserted as first element.
     *         {@code false}, otherwise.
     *
     * @return The contents of the supplied viewable instance as HTML.
     */
    private StringBuilder buildHtml(Viewable viewable, boolean prependDivider) {
        StringBuilder html = new StringBuilder();
        if (viewable instanceof Textual) {
            Part part = ((Textual)viewable).getPart();
            addHtmlDivider(html, part, prependDivider);

            html.append(asHtml(viewable, getTextFromPart(part)));
        } else if (viewable instanceof Alternative) {
            // That's odd - an Alternative as child of an Alternative; go ahead and try to use the
            // text/html child; fall-back to the text/plain part.
            Alternative alternative = (Alternative) viewable;

            List<Viewable> htmlAlternative = alternative.getHtml().isEmpty() ?
                    alternative.getText() : alternative.getHtml();

            boolean divider = prependDivider;
            for (Viewable htmlViewable : htmlAlternative) {
                html.append(buildHtml(htmlViewable, divider));
                divider = true;
            }
        }

        return html;
    }

    private StringBuilder buildText(Viewable viewable, boolean prependDivider) {
        StringBuilder text = new StringBuilder();
        if (viewable instanceof Textual) {
            Part part = ((Textual)viewable).getPart();
            addTextDivider(text, part, prependDivider);

            text.append(asPlainText(viewable, getTextFromPart(part)));
        } else if (viewable instanceof Alternative) {
            // That's odd - an Alternative as child of an Alternative; go ahead and try to use the
            // text/plain child; fall-back to the text/html part.
            Alternative alternative = (Alternative) viewable;

            List<Viewable> textAlternative = alternative.getText().isEmpty() ?
                    alternative.getHtml() : alternative.getText();

            boolean divider = prependDivider;
            for (Viewable textViewable : textAlternative) {
                text.append(buildText(textViewable, divider));
                divider = true;
            }
        }

        return text;
    }

    /**
     * Add an HTML divider between two HTML message parts.
     *
     * @param html
     *         The {@link StringBuilder} to append the divider to.
     * @param part
     *         The message part that will follow after the divider. This is used to extract the
     *         part's name.
     * @param prependDivider
     *         {@code true}, if the divider should be appended. {@code false}, otherwise.
     */
    private void addHtmlDivider(StringBuilder html, Part part, boolean prependDivider) {
        if (prependDivider) {
            String filename = getPartName(part);

            html.append("<p style=\"margin-top: 2.5em; margin-bottom: 1em; border-bottom: 1px solid #000\">");
            html.append(TextUtils.htmlEncode(filename));
            html.append("</p>");
        }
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

    /**
     * Add a plain text divider between two plain text message parts.
     *
     * @param text
     *         The {@link StringBuilder} to append the divider to.
     * @param part
     *         The message part that will follow after the divider. This is used to extract the
     *         part's name.
     * @param prependDivider
     *         {@code true}, if the divider should be appended. {@code false}, otherwise.
     */
    private void addTextDivider(StringBuilder text, Part part, boolean prependDivider) {
        if (prependDivider) {
            String filename = getPartName(part);

            text.append("\r\n\r\n");
            int len = filename.length();
            if (len > 0) {
                if (len > TEXT_DIVIDER_LENGTH - FILENAME_PREFIX_LENGTH - FILENAME_SUFFIX_LENGTH) {
                    filename = filename.substring(0, TEXT_DIVIDER_LENGTH - FILENAME_PREFIX_LENGTH -
                            FILENAME_SUFFIX_LENGTH - 3) + "...";
                }
                text.append(FILENAME_PREFIX);
                text.append(filename);
                text.append(FILENAME_SUFFIX);
                text.append(TEXT_DIVIDER.substring(0, TEXT_DIVIDER_LENGTH -
                        FILENAME_PREFIX_LENGTH - filename.length() - FILENAME_SUFFIX_LENGTH));
            } else {
                text.append(TEXT_DIVIDER);
            }
            text.append("\r\n\r\n");
        }
    }

    /**
     * Extract important header values from a message to display inline (plain text version).
     *
     * @param text
     *         The {@link StringBuilder} that will receive the (plain text) output.
     * @param message
     *         The message to extract the header values from.
     *
     * @throws app.smallthings.email.core.common.exception.MessagingException
     *          In case of an error.
     */
    private void addMessageHeaderText(StringBuilder text, Message message)
            throws MessagingException {
        // From: <sender>
        Address[] from = message.getFrom();
        if (from != null && from.length > 0) {
            text.append(resourceProvider.messageHeaderFrom());
            text.append(' ');
            text.append(Address.toString(from));
            text.append("\r\n");
        }

        // To: <recipients>
        Address[] to = message.getRecipients(Message.RecipientType.TO);
        if (to != null && to.length > 0) {
            text.append(resourceProvider.messageHeaderTo());
            text.append(' ');
            text.append(Address.toString(to));
            text.append("\r\n");
        }

        // Cc: <recipients>
        Address[] cc = message.getRecipients(Message.RecipientType.CC);
        if (cc != null && cc.length > 0) {
            text.append(resourceProvider.messageHeaderCc());
            text.append(' ');
            text.append(Address.toString(cc));
            text.append("\r\n");
        }

        // Date: <date>
        Date date = message.getSentDate();
        if (date != null) {
            text.append(resourceProvider.messageHeaderDate());
            text.append(' ');
            text.append(date.toString());
            text.append("\r\n");
        }

        // Subject: <subject>
        String subject = message.getSubject();
        text.append(resourceProvider.messageHeaderSubject());
        text.append(' ');
        if (subject == null) {
            text.append(resourceProvider.noSubject());
        } else {
            text.append(subject);
        }
        text.append("\r\n\r\n");
    }

    /**
     * Extract important header values from a message to display inline (HTML version).
     *
     * @param html
     *         The {@link StringBuilder} that will receive the (HTML) output.
     * @param message
     *         The message to extract the header values from.
     *
     * @throws app.smallthings.email.core.common.exception.MessagingException
     *          In case of an error.
     */
    private void addMessageHeaderHtml(StringBuilder html, Message message)
            throws MessagingException {

        html.append("<table style=\"border: 0\">");

        // From: <sender>
        Address[] from = message.getFrom();
        if (from != null && from.length > 0) {
            addTableRow(html, resourceProvider.messageHeaderFrom(),
                    Address.toString(from));
        }

        // To: <recipients>
        Address[] to = message.getRecipients(Message.RecipientType.TO);
        if (to != null && to.length > 0) {
            addTableRow(html, resourceProvider.messageHeaderTo(),
                    Address.toString(to));
        }

        // Cc: <recipients>
        Address[] cc = message.getRecipients(Message.RecipientType.CC);
        if (cc != null && cc.length > 0) {
            addTableRow(html, resourceProvider.messageHeaderCc(),
                    Address.toString(cc));
        }

        // Date: <date>
        Date date = message.getSentDate();
        if (date != null) {
            addTableRow(html, resourceProvider.messageHeaderDate(),
                    date.toString());
        }

        // Subject: <subject>
        String subject = message.getSubject();
        addTableRow(html, resourceProvider.messageHeaderSubject(),
                (subject == null) ? resourceProvider.noSubject() : subject);

        html.append("</table>");
    }

    /**
     * Output an HTML table two column row with some hardcoded style.
     *
     * @param html
     *         The {@link StringBuilder} that will receive the output.
     * @param header
     *         The string to be put in the {@code TH} element.
     * @param value
     *         The string to be put in the {@code TD} element.
     */
    private static void addTableRow(StringBuilder html, String header, String value) {
        html.append("<tr><th style=\"text-align: left; vertical-align: top;\">");
        html.append(TextUtils.htmlEncode(header));
        html.append("</th>");
        html.append("<td>");
        html.append(TextUtils.htmlEncode(value));
        html.append("</td></tr>");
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
