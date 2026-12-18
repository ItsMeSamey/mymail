package app.smallthings.email.legacy.message;


import java.util.Date;
import java.util.List;
import java.util.Map;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.Intent;
import android.os.AsyncTask;

import app.smallthings.email.backend.ComposerFields;
import app.smallthings.email.legacy.CoreResourceProvider;
import app.smallthings.email.legacy.mail.internet.AddressHeaderBuilder;
import app.smallthings.email.legacy.mail.internet.Headers;
import app.smallthings.email.core.android.account.Identity;
import app.smallthings.email.core.android.account.QuoteStyle;
import app.smallthings.email.feature.mail.message.composer.signature.HtmlSignatureSanitizer;
import app.smallthings.email.legacy.logging.Log;
import app.smallthings.email.legacy.LegacyMail;
import app.smallthings.email.compat.legacy.message.controller.MessageReference;
import app.smallthings.email.legacy.mail.Address;
import app.smallthings.email.legacy.mail.Body;
import app.smallthings.email.legacy.mail.BoundaryGenerator;
import app.smallthings.email.core.common.mail.Flag;
import app.smallthings.email.core.common.exception.MessagingException;
import app.smallthings.email.legacy.mail.internet.MessageIdGenerator;
import app.smallthings.email.legacy.mail.internet.MimeBodyPart;
import app.smallthings.email.legacy.mail.internet.MimeHeader;
import app.smallthings.email.legacy.mail.internet.MimeHeaderEncoder;
import app.smallthings.email.legacy.mail.internet.MimeMessage;
import app.smallthings.email.legacy.mail.internet.MimeMessageHelper;
import app.smallthings.email.legacy.mail.internet.MimeMultipart;
import app.smallthings.email.legacy.mail.internet.MimeUtility;
import app.smallthings.email.legacy.mail.internet.TextBody;
import app.smallthings.email.legacy.mailstore.TempFileBody;
import app.smallthings.email.legacy.message.quote.InsertableHtmlContent;
import app.smallthings.email.core.preference.GeneralSettingsManager;
import org.apache.james.mime4j.util.MimeUtil;


public abstract class MessageBuilder {
    private static final String TAG = "MessageBuilder";

    private final MessageIdGenerator messageIdGenerator;
    private final BoundaryGenerator boundaryGenerator;
    protected final CoreResourceProvider resourceProvider;


    // Capture as one unit. A generated toString must never include header values.
    private static final class ThreadHeaders {
        final String subject, inReplyTo, references;
        final boolean receipt;

        ThreadHeaders(String subject, boolean receipt, String inReplyTo, String references) {
            this.subject = subject;
            this.receipt = receipt;
            this.inReplyTo = inReplyTo;
            this.references = references;
        }
    }

    private static final ThreadHeaders EMPTY_HEADERS = new ThreadHeaders(null, false, null, null);
    private ThreadHeaders headers = EMPTY_HEADERS;
    private Date sentDate;
    private boolean hideTimeZone;
    private String userAgent;
    private Address[] to;
    private Address[] cc;
    private Address[] bcc;
    private Address[] replyTo;
    private Identity identity;
    private SimpleMessageFormat messageFormat;
    private String text;
    private List<Attachment> attachments;
    private Map<String, Attachment> inlineAttachments;
    private String signature;
    private QuoteStyle quoteStyle;
    private QuotedTextMode quotedTextMode;
    private String quotedText;
    private InsertableHtmlContent quotedHtmlContent;
    private boolean isSignatureBeforeQuotedText;
    private boolean identityChanged;
    private boolean signatureChanged;
    private int cursorPosition;
    private MessageReference messageReference;
    private boolean isDraft;
    private boolean isPgpInlineEnabled;

    private final GeneralSettingsManager settingsManager;
    private final HtmlSignatureSanitizer htmlSignatureSanitizer;

    protected MessageBuilder(MessageIdGenerator messageIdGenerator,
            BoundaryGenerator boundaryGenerator,
            CoreResourceProvider resourceProvider,
            GeneralSettingsManager settingsManager,
            HtmlSignatureSanitizer htmlSignatureSanitizer
        ) {
        this.messageIdGenerator = messageIdGenerator;
        this.boundaryGenerator = boundaryGenerator;
        this.resourceProvider = resourceProvider;
        this.settingsManager = settingsManager;
        this.htmlSignatureSanitizer = htmlSignatureSanitizer;
    }

    /**
     * Build the message to be sent (or saved). If there is another message quoted in this one, it will be baked
     * into the message here.
     */
    protected MimeMessage build() throws MessagingException {
        if (messageFormat != SimpleMessageFormat.TEXT && messageFormat != SimpleMessageFormat.HTML) {
            throw new MessagingException("Missing message body format");
        }

        MimeMessage message = MimeMessage.create();

        buildHeader(message);
        buildBody(message);

        return message;
    }

    private void buildHeader(MimeMessage message) throws MessagingException {
        message.addSentDate(sentDate, hideTimeZone);
        Address from = new Address(identity.getEmail(), identity.getName());
        message.setFrom(from);

        setRecipients(message, "To", to);
        setRecipients(message, "CC", cc);
        setRecipients(message, "BCC", bcc);
        ThreadHeaders captured = headers;
        message.setSubject(captured.subject);

        if (captured.receipt) {
            message.setHeader(MimeHeader.HEADER_DISPOSITION_NOTIFICATION_TO, from.toEncodedString());
            message.setHeader(MimeHeader.HEADER_X_CONFIRM_READING_TO, from.toEncodedString());
            message.setHeader(MimeHeader.HEADER_RETURN_RECEIPT_TO, from.toEncodedString());
        }

        if (userAgent != null && !userAgent.isEmpty()) {
            String encodedUserAgent = MimeHeaderEncoder.encode("User-Agent", userAgent);
            message.setHeader("User-Agent", encodedUserAgent);
        }

        message.setReplyTo(replyTo);

        if (captured.inReplyTo != null) message.setInReplyTo(captured.inReplyTo);
        if (captured.references != null) message.setReferences(captured.references);

        String messageId = messageIdGenerator.generateMessageId(message);
        message.setMessageId(messageId);

        if (isDraft && isPgpInlineEnabled) {
            message.setFlag(Flag.X_DRAFT_OPENPGP_INLINE, true);
        }
        if (isDraft) {
            message.setFlag(Flag.DRAFT, true);
        }
    }

    private void setRecipients(MimeMessage message, String headerName, Address[] addresses) {
        if (addresses != null && addresses.length > 0) {
            String headerValue = AddressHeaderBuilder.createHeaderValue(addresses);
            message.setHeader(headerName, headerValue);
        }
    }

    protected MimeMultipart createMimeMultipart() {
        String boundary = boundaryGenerator.generateBoundary();
        return new MimeMultipart(boundary);
    }

    // Four-bit operations after the TextBodyBuilder placement byte. Only Rust
    // chooses or orders operations; this adapter materializes native MIME objects.
    private static final int HTML = 1, OPEN_ALTERNATIVE = 2, ADD_PLAIN = 3, HTML_PART = 4,
            RELATED = 5, ADD_HTML = 6, PLAIN = 7, MIX_PLAIN = 8, MIX_ALTERNATIVE = 9,
            INSTALL = 10, DRAFT_IDENTITY = 11;

    private void buildBody(MimeMessage message) throws MessagingException {
        long program = TextBodyBuilder.mimeProgramV1(messageFormat == SimpleMessageFormat.HTML, !attachments.isEmpty(),
                inlineAttachments != null && !inlineAttachments.isEmpty(), isDraft,
                quotedTextMode == QuotedTextMode.SHOW, identity.getSignatureUse(),
                quotedText != null && !quotedText.isEmpty(), quotedHtmlContent != null);
        TextBodyBuilder builder = new TextBodyBuilder(text,
                (program & TextBodyBuilder.PLAIN) != 0 ? quotedText : null,
                (program & TextBodyBuilder.RICH) != 0 ? quotedHtmlContent : null,
                (program & TextBodyBuilder.SIGNATURE) != 0 ? signature : null, identity.getSignatureIsHtml(),
                false, isSignatureBeforeQuotedText, (program & TextBodyBuilder.SEPARATOR) != 0,
                settingsManager, htmlSignatureSanitizer);

        TextBody primary = null, plain = null;
        Body root = null;
        MimeMultipart alternatives = null;
        MimeBodyPart html = null;
        for (program >>>= 8; program != 0; program >>>= 4) {
            int op = (int) program & 15;
            switch (op) {
                case HTML -> primary = builder.buildTextHtml();
                case OPEN_ALTERNATIVE -> {
                    alternatives = createMimeMultipart();
                    alternatives.setSubType("alternative");
                }
                case ADD_PLAIN -> alternatives.addBodyPart(MimeBodyPart.create(plain = builder.buildTextPlain(), "text/plain"));
                case HTML_PART -> html = MimeBodyPart.create(primary, "text/html");
                case RELATED -> {
                    MimeMultipart related = new MimeMultipart("multipart/related", boundaryGenerator.generateBoundary());
                    related.addBodyPart(html);
                    for (Map.Entry<String, Attachment> entry : inlineAttachments.entrySet()) {
                        addFile(related, entry.getValue(), "inline", entry.getKey());
                    }
                    html = MimeBodyPart.create(related);
                }
                case ADD_HTML -> { alternatives.addBodyPart(html); root = alternatives; }
                case PLAIN -> { primary = builder.buildTextPlain(); root = primary; }
                case MIX_PLAIN, MIX_ALTERNATIVE -> {
                    MimeMultipart mixed = createMimeMultipart();
                    mixed.addBodyPart(op == MIX_PLAIN ? MimeBodyPart.create(primary, "text/plain") : MimeBodyPart.create(root));
                    for (Attachment file : attachments) addFile(mixed, file, "attachment", null);
                    root = mixed;
                }
                case INSTALL -> MimeMessageHelper.setBody(message, root);
                case DRAFT_IDENTITY -> message.addHeader(LegacyMail.IDENTITY_HEADER, new IdentityHeaderBuilder().build(
                        primary, plain, cursorPosition, identity, identityChanged, signature, signatureChanged,
                        messageFormat, messageReference, quoteStyle, quotedTextMode, quotedHtmlContent));
                default -> throw new AssertionError("Invalid MIME assembly operation");
            }
        }
    }

    private static void addFile(MimeMultipart parent, Attachment file, String disposition, String cid)
            throws MessagingException {
        if (file.getState() != Attachment.LoadingState.COMPLETE) return;
        MimeBodyPart part = MimeBodyPart.create(new TempFileBody(file.getFileName()));
        String type = file.getContentType();
        String name = file.getName();
        part.addHeader(MimeHeader.HEADER_CONTENT_TYPE, Headers.contentType(type, name));
        if (!MimeUtil.isMessage(type)) part.setEncoding(MimeUtility.getEncodingforType(type));
        part.addHeader(MimeHeader.HEADER_CONTENT_DISPOSITION, Headers.contentDisposition(disposition, name, file.getSize()));
        if ("inline".equals(disposition)) part.addHeader(MimeHeader.HEADER_CONTENT_ID, cid);
        parent.addBodyPart(part);
    }

    public MessageBuilder setThreadHeaders(String subject, boolean receipt, String inReplyTo, String references) {
        headers = new ThreadHeaders(subject, receipt, inReplyTo, references);
        return this;
    }

    public String getSubject() {
        return headers.subject;
    }

    public MessageBuilder setSentDate(Date sentDate) {
        this.sentDate = sentDate;
        return this;
    }

    public MessageBuilder setHideTimeZone(boolean hideTimeZone) {
        this.hideTimeZone = hideTimeZone;
        return this;
    }

    /** Capture the selected account identity before asynchronous message construction. */
    public MessageBuilder setUserAgent(String userAgent) {
        this.userAgent = userAgent;
        return this;
    }

    public MessageBuilder setTo(List<Address> to) {
        this.to = to.toArray(new Address[to.size()]);
        return this;
    }

    public MessageBuilder setCc(List<Address> cc) {
        this.cc = cc.toArray(new Address[cc.size()]);
        return this;
    }

    public MessageBuilder setBcc(List<Address> bcc) {
        this.bcc = bcc.toArray(new Address[bcc.size()]);
        return this;
    }

    public MessageBuilder setReplyTo(Address[] replyTo) {
        this.replyTo = replyTo;
        return this;
    }

    public MessageBuilder setIdentity(Identity identity) {
        this.identity = identity;
        return this;
    }

    public MessageBuilder setMessageFormat(SimpleMessageFormat messageFormat) {
        this.messageFormat = messageFormat;
        return this;
    }

    public MessageBuilder setText(String text) {
        this.text = text;
        return this;
    }

    public MessageBuilder setAttachments(List<Attachment> attachments) {
        this.attachments = attachments;
        return this;
    }

    public MessageBuilder setInlineAttachments(Map<String, Attachment> attachments) {
        this.inlineAttachments = attachments;
        return this;
    }

    public MessageBuilder setSignature(String signature) {
        this.signature = signature;
        return this;
    }

    public MessageBuilder setQuoteStyle(QuoteStyle quoteStyle) {
        this.quoteStyle = quoteStyle;
        return this;
    }

    public MessageBuilder setQuotedTextMode(QuotedTextMode quotedTextMode) {
        this.quotedTextMode = quotedTextMode;
        return this;
    }

    public MessageBuilder setQuotedText(String quotedText) {
        this.quotedText = quotedText;
        return this;
    }

    public MessageBuilder setQuotedHtmlContent(InsertableHtmlContent quotedHtmlContent) {
        this.quotedHtmlContent = quotedHtmlContent;
        return this;
    }

    public MessageBuilder setSignatureBeforeQuotedText(boolean isSignatureBeforeQuotedText) {
        this.isSignatureBeforeQuotedText = isSignatureBeforeQuotedText;
        return this;
    }

    public MessageBuilder setIdentityChanged(boolean identityChanged) {
        this.identityChanged = identityChanged;
        return this;
    }

    public MessageBuilder setSignatureChanged(boolean signatureChanged) {
        this.signatureChanged = signatureChanged;
        return this;
    }

    public MessageBuilder setCursorPosition(int cursorPosition) {
        this.cursorPosition = cursorPosition;
        return this;
    }

    public MessageBuilder setMessageReference(MessageReference messageReference) {
        this.messageReference = messageReference;
        return this;
    }

    public MessageBuilder setDraft(boolean isDraft) {
        this.isDraft = isDraft;
        return this;
    }

    public MessageBuilder setIsPgpInlineEnabled(boolean isPgpInlineEnabled) {
        this.isPgpInlineEnabled = isPgpInlineEnabled;
        return this;
    }

    public boolean isDraft() {
        return isDraft;
    }

    private Callback asyncCallback;
    private final Object callbackLock = new Object();

    // Postponed results, to be delivered upon reattachment of callback. There should only ever be one of these!
    private MimeMessage queuedMimeMessage;
    private MessagingException queuedException;
    private PendingIntent queuedPendingIntent;
    private int queuedRequestCode;

    /** This method builds the message asynchronously, calling *exactly one* of the methods
     * on the callback on the UI thread after it finishes. The callback may thread-safely
     * be detached and reattached intermittently. */
    final public void buildAsync(Callback callback) {
        start(callback, false, 0, null);
    }

    final public void onActivityResult(int requestCode, int resultCode, Intent data, Callback callback) {
        if (resultCode == Activity.RESULT_OK) {
            start(callback, true, requestCode, data);
        } else {
            synchronized (callbackLock) {
                asyncCallback = callback;
                dispatchLocked(true);
            }
        }
    }

    private void start(Callback callback, boolean resume, int requestCode, Intent data) {
        synchronized (callbackLock) {
            clearLocked();
            asyncCallback = callback;
        }
        new AsyncTask<Void, Void, Void>() {
            @Override
            protected Void doInBackground(Void... params) {
                if (resume) buildMessageOnActivityResult(requestCode, data);
                else buildMessageInternal();
                return null;
            }

            @Override
            protected void onPostExecute(Void aVoid) {
                deliverResult();
            }
        }.execute();
    }

    /** This method is called in a worker thread, and should build the actual message. To deliver
     * its computation result, it must call *exactly one* of the queueMessageBuild* methods before
     * it finishes. */
    abstract protected void buildMessageInternal();

    abstract protected void buildMessageOnActivityResult(int requestCode, Intent data);

    /** This method may be used to temporarily detach the callback. If a result is delivered
     * while the callback is detached, it will be delivered upon reattachment. */
    final public void detachCallback() {
        synchronized (callbackLock) {
            asyncCallback = null;
        }
    }

    /** This method attaches a new callback, and must only be called after a previous one was
     * detached. If the computation finished while the callback was detached, it will be
     * delivered immediately upon reattachment. */
    final public void reattachCallback(Callback callback) {
        synchronized (callbackLock) {
            if (asyncCallback != null) {
                throw new IllegalStateException("need to detach callback before new one can be attached!");
            }
            asyncCallback = callback;
            dispatchLocked(false);
        }
    }

    final protected void queueMessageBuildSuccess(MimeMessage message) {
        synchronized (callbackLock) {
            queuedMimeMessage = message;
        }
    }

    final protected void queueMessageBuildException(MessagingException exception) {
        synchronized (callbackLock) {
            queuedException = exception;
        }
    }

    final protected void queueMessageBuildPendingIntent(PendingIntent pendingIntent, int requestCode) {
        synchronized (callbackLock) {
            queuedPendingIntent = pendingIntent;
            queuedRequestCode = requestCode;
        }
    }

    final protected void deliverResult() {
        synchronized (callbackLock) {
            dispatchLocked(false);
        }
    }

    private void clearLocked() {
        asyncCallback = null;
        queuedMimeMessage = null;
        queuedException = null;
        queuedPendingIntent = null;
        queuedRequestCode = 0;
    }

    private void dispatchLocked(boolean cancelled) {
        Callback owner = asyncCallback;
        MimeMessage message = queuedMimeMessage;
        MessagingException error = queuedException;
        PendingIntent prompt = queuedPendingIntent;
        int code = queuedRequestCode;
        int action = ComposerFields.buildReceiptV1(owner != null, cancelled, message != null, error != null, prompt != null);
        if (action == 0) {
            if (owner == null) Log.d(TAG, "Keeping message builder result in queue for later delivery");
            return;
        }
        // The monitor is reentrant. Retire this result *before* any callback can
        // attach a successor, resume a prompt, or throw. Never clear on unwind.
        clearLocked();
        switch (action) {
            case 1: owner.onMessageBuildSuccess(message, isDraft); break;
            case 2: owner.onMessageBuildException(error); break;
            case 3: owner.onMessageBuildReturnPendingIntent(prompt, code); break;
            case 4: owner.onMessageBuildCancel(); break;
            default: throw new AssertionError("Invalid builder receipt");
        }
    }

    public interface Callback {
        void onMessageBuildSuccess(MimeMessage message, boolean isDraft);
        void onMessageBuildCancel();
        void onMessageBuildException(MessagingException exception);
        void onMessageBuildReturnPendingIntent(PendingIntent pendingIntent, int requestCode);
    }

}
