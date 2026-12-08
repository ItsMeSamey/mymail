package app.smallthings.email.legacy.ui.compose;


import java.util.Map;
import java.util.Objects;

import android.os.Bundle;

import androidx.annotation.NonNull;
import app.smallthings.email.compat.core.android.common.compat.BundleCompat;
import app.smallthings.email.core.android.account.LegacyAccount;
import app.smallthings.email.core.android.account.MessageFormat;
import app.smallthings.email.compat.legacy.di.DI;
import app.smallthings.email.legacy.activity.MessageCompose;
import org.smallthingz.ui.NativeComposer.Mode;
import org.smallthingz.ui.MailComposerForm.QuoteMode;
import app.smallthings.email.core.common.exception.MessagingException;
import app.smallthings.email.legacy.mail.Part;
import app.smallthings.email.legacy.mail.internet.MessageExtractor;
import app.smallthings.email.legacy.mail.internet.MimeUtility;
import app.smallthings.email.legacy.mailstore.MessageViewInfo;
import app.smallthings.email.legacy.message.IdentityField;
import app.smallthings.email.legacy.message.MessageBuilder;
import app.smallthings.email.legacy.message.QuotedTextMode;
import app.smallthings.email.legacy.message.SimpleMessageFormat;
import app.smallthings.email.legacy.message.extractors.BodyTextExtractor;
import app.smallthings.email.legacy.message.html.HtmlConverter;
import app.smallthings.email.legacy.message.quote.HtmlQuoteCreator;
import app.smallthings.email.legacy.message.quote.InsertableHtmlContent;
import app.smallthings.email.legacy.message.quote.TextQuoteCreator;
import app.smallthings.email.legacy.message.signature.HtmlSignatureRemover;
import app.smallthings.email.legacy.message.signature.TextSignatureRemover;
import app.smallthings.email.core.android.account.QuoteStyle;
import app.smallthings.email.legacy.logging.Log;


public class QuotedMessagePresenter {
    private static final String TAG = "QuotedMessagePresenter";

    private static final String STATE_KEY_HTML_QUOTE = "state:htmlQuote";
    private static final String STATE_KEY_QUOTED_TEXT_MODE = "state:quotedTextShown";
    private static final String STATE_KEY_QUOTED_TEXT_FORMAT = "state:quotedTextFormat";
    private static final String STATE_KEY_FORCE_PLAIN_TEXT = "state:forcePlainText";

    private static final int UNKNOWN_LENGTH = 0;

    private final TextQuoteCreator textQuoteCreator = DI.get(TextQuoteCreator.class);
    private final QuotedMessageMvpView view;
    private final MessageCompose messageCompose;

    private QuoteMode quotedTextMode = QuoteMode.NONE;
    private QuoteStyle quoteStyle;
    private boolean forcePlainText;


    private SimpleMessageFormat quotedTextFormat;
    private InsertableHtmlContent quotedHtmlContent;
    private LegacyAccount account;
    private MessageViewInfo generatedQuoteSource;
    private Mode generatedQuoteAction;
    private String generatedQuoteText;
    private boolean generatedQuoteHidesTimeZone;


    public QuotedMessagePresenter(
            MessageCompose messageCompose, QuotedMessageMvpView quotedMessageMvpView, LegacyAccount account) {
        this.messageCompose = messageCompose;
        this.view = quotedMessageMvpView;
        onSwitchAccount(account);

        quoteStyle = account.getQuoteStyle();

        quotedMessageMvpView.setOnClickPresenter(this);
    }

    public void onSwitchAccount(LegacyAccount account) {
        this.account = account;
        refreshGeneratedQuote();
    }

    public void showOrHideQuotedText(QuoteMode mode) {
        quotedTextMode = mode;
        view.showOrHideQuotedText(mode, quotedTextFormat);
    }

    /**
     * Build and populate the UI with the quoted message.
     *
     * @param showQuotedText
     *         {@code true} if the quoted text should be shown, {@code false} otherwise.
     */
    public void populateUIWithQuotedMessage(MessageViewInfo messageViewInfo, boolean showQuotedText, Mode action)
            throws MessagingException {
        MessageFormat origMessageFormat = account.getMessageFormat();

        if (forcePlainText || origMessageFormat == MessageFormat.TEXT) {
            // Use plain text for the quoted message
            quotedTextFormat = SimpleMessageFormat.TEXT;
        } else if (origMessageFormat == MessageFormat.AUTO) {
            // Figure out which message format to use for the quoted text by looking if the source
            // message contains a text/html part. If it does, we use that.
            quotedTextFormat =
                    (MimeUtility.findFirstPartByMimeType(messageViewInfo.rootPart, "text/html") == null) ?
                            SimpleMessageFormat.TEXT : SimpleMessageFormat.HTML;
        } else {
            quotedTextFormat = SimpleMessageFormat.HTML;
        }

        // Handle the original message in the reply
        // If we already have sourceMessageBody, use that.  It's pre-populated if we've got crypto going on.
        String content = BodyTextExtractor.getBodyTextFromMessage(messageViewInfo.rootPart, quotedTextFormat);

        if (quotedTextFormat == SimpleMessageFormat.HTML) {
            // Strip signature.
            // closing tags such as </div>, </span>, </table>, </pre> will be cut off.
            if (account.isStripSignature() && (action == Mode.REPLY || action == Mode.REPLY_ALL)) {
                content = HtmlSignatureRemover.stripSignature(content);
            }

            // Add the HTML reply header to the top of the content.
            quotedHtmlContent = HtmlQuoteCreator.quoteOriginalHtmlMessage(messageViewInfo.message, content, quoteStyle, account.isHideTimeZone());

            // Load the message with the reply header.
            view.setQuotedHtml(quotedHtmlContent.getQuotedContent(), messageViewInfo.attachmentResolver);

            // TODO: Also strip the signature from the text/plain part
            view.setQuotedText(textQuoteCreator.quoteOriginalTextMessage(messageViewInfo.message,
                    BodyTextExtractor.getBodyTextFromMessage(messageViewInfo.rootPart, SimpleMessageFormat.TEXT),
                    quoteStyle, account.getQuotePrefix(), account.isHideTimeZone()));

        } else if (quotedTextFormat == SimpleMessageFormat.TEXT) {
            if (account.isStripSignature() && (action == Mode.REPLY || action == Mode.REPLY_ALL)) {
                content = TextSignatureRemover.stripSignature(content);
            }

            view.setQuotedText(textQuoteCreator.quoteOriginalTextMessage(
                    messageViewInfo.message, content, quoteStyle, account.getQuotePrefix(), account.isHideTimeZone()));
        }

        generatedQuoteSource = messageViewInfo;
        generatedQuoteAction = action;
        generatedQuoteText = view.getQuotedText();
        generatedQuoteHidesTimeZone = account.isHideTimeZone();

        if (showQuotedText) {
            showOrHideQuotedText(QuoteMode.SHOW);
        } else {
            showOrHideQuotedText(QuoteMode.HIDE);
        }
    }

    private boolean refreshGeneratedQuote() {
        if (generatedQuoteSource == null || generatedQuoteHidesTimeZone == account.isHideTimeZone()) {
            return true;
        }
        // Edited or restored quote text belongs to the user and must not be regenerated.
        if (!Objects.equals(generatedQuoteText, view.getQuotedText())) {
            generatedQuoteSource = null;
            return true;
        }
        try {
            populateUIWithQuotedMessage(generatedQuoteSource, quotedTextMode == QuoteMode.SHOW,
                    generatedQuoteAction);
            return true;
        } catch (MessagingException exception) {
            Log.e(TAG, "Unable to refresh the quoted date for the selected account");
            return false;
        }
    }

    // Keep older saved Activities and the draft-message writer on their original wire type.
    static QuotedTextMode savedQuoteMode(QuoteMode mode) {
        return QuotedTextMode.valueOf(mode.name());
    }

    static QuoteMode quoteMode(String storedName) {
        if ("SHOW".equals(storedName)) return QuoteMode.SHOW;
        if ("HIDE".equals(storedName)) return QuoteMode.HIDE;
        return QuoteMode.NONE;
    }

    static QuoteMode restoreQuoteMode(QuotedTextMode saved) {
        return saved == null ? QuoteMode.NONE : QuoteMode.valueOf(saved.name());
    }

    public boolean builderSetProperties(MessageBuilder builder) {
        if (!refreshGeneratedQuote()) {
            return false;
        }
        builder.setQuoteStyle(quoteStyle)
                // TODO avoid using a getter from the view!
                .setQuotedText(view.getQuotedText())
                .setQuotedTextMode(savedQuoteMode(quotedTextMode))
                .setQuotedHtmlContent(quotedHtmlContent)
                .setReplyAfterQuote(false);
        return true;
    }

    public void onSaveInstanceState(Bundle outState) {
        outState.putSerializable(STATE_KEY_QUOTED_TEXT_MODE, savedQuoteMode(quotedTextMode));
        outState.putSerializable(STATE_KEY_HTML_QUOTE, quotedHtmlContent);
        outState.putSerializable(STATE_KEY_QUOTED_TEXT_FORMAT, quotedTextFormat);
        outState.putBoolean(STATE_KEY_FORCE_PLAIN_TEXT, forcePlainText);
    }

    public void onRestoreInstanceState(@NonNull Bundle savedInstanceState) {
        generatedQuoteSource = null;
        quotedHtmlContent = BundleCompat.INSTANCE.getSerializable(
            savedInstanceState,
            STATE_KEY_HTML_QUOTE,
            InsertableHtmlContent.class
        );
        quotedTextFormat = BundleCompat.getSerializable(
            savedInstanceState,
            STATE_KEY_QUOTED_TEXT_FORMAT,
            SimpleMessageFormat.class
        );

        forcePlainText = savedInstanceState.getBoolean(STATE_KEY_FORCE_PLAIN_TEXT);

        showOrHideQuotedText(restoreQuoteMode(BundleCompat.getSerializable(savedInstanceState,
                STATE_KEY_QUOTED_TEXT_MODE, QuotedTextMode.class)));

        if (quotedHtmlContent != null && quotedHtmlContent.getQuotedContent() != null) {
            // we don't have the part here, but inline-displayed images are cached by the webview
            view.setQuotedHtml(quotedHtmlContent.getQuotedContent(), null);
        }
    }

    public void processMessageToForward(MessageViewInfo messageViewInfo) throws MessagingException {
        quoteStyle = QuoteStyle.HEADER;
        populateUIWithQuotedMessage(messageViewInfo, true, Mode.FORWARD);
    }

    public void initFromReplyToMessage(MessageViewInfo messageViewInfo, Mode action)
            throws MessagingException {
        populateUIWithQuotedMessage(messageViewInfo, account.isDefaultQuotedTextShown(), action);
    }

    public void processDraftMessage(MessageViewInfo messageViewInfo, Map<IdentityField, String> k9identity)
            throws MessagingException {
        generatedQuoteSource = null;
        quoteStyle = k9identity.get(IdentityField.QUOTE_STYLE) != null
                ? QuoteStyle.valueOf(k9identity.get(IdentityField.QUOTE_STYLE))
                : account.getQuoteStyle();

        int cursorPosition = 0;
        if (k9identity.containsKey(IdentityField.CURSOR_POSITION)) {
            try {
                cursorPosition = Integer.parseInt(k9identity.get(IdentityField.CURSOR_POSITION));
            } catch (Exception e) {
                Log.e(TAG, e, "Could not parse cursor position for MessageCompose; continuing.");
            }
        }

        QuoteMode quotedMode = quoteMode(k9identity.get(IdentityField.QUOTED_TEXT_MODE));

        int bodyLength = k9identity.get(IdentityField.LENGTH) != null ?
                Integer.valueOf(k9identity.get(IdentityField.LENGTH)) : UNKNOWN_LENGTH;
        int bodyOffset = k9identity.get(IdentityField.OFFSET) != null ?
                Integer.valueOf(k9identity.get(IdentityField.OFFSET)) : UNKNOWN_LENGTH;
        Integer bodyFooterOffset = k9identity.get(IdentityField.FOOTER_OFFSET) != null ?
                Integer.valueOf(k9identity.get(IdentityField.FOOTER_OFFSET)) : null;
        Integer bodyPlainLength = k9identity.get(IdentityField.PLAIN_LENGTH) != null ?
                Integer.valueOf(k9identity.get(IdentityField.PLAIN_LENGTH)) : null;
        Integer bodyPlainOffset = k9identity.get(IdentityField.PLAIN_OFFSET) != null ?
                Integer.valueOf(k9identity.get(IdentityField.PLAIN_OFFSET)) : null;

        // Always respect the user's current composition format preference, even if the
        // draft was saved in a different format.
        // TODO - The current implementation doesn't allow a user in HTML mode to edit a draft that wasn't saved with K9mail.
        String messageFormatString = k9identity.get(IdentityField.MESSAGE_FORMAT);

        MessageFormat messageFormat = null;
        if (messageFormatString != null) {
            try {
                messageFormat = MessageFormat.valueOf(messageFormatString);
            } catch (Exception e) { /* do nothing */ }
        }

        if (messageFormat == null) {
            // This message probably wasn't created by us. The exception is legacy
            // drafts created before the advent of HTML composition. In those cases,
            // we'll display the whole message (including the quoted part) in the
            // composition window. If that's the case, try and convert it to text to
            // match the behavior in text mode.
            view.setMessageContentCharacters(
                    BodyTextExtractor.getBodyTextFromMessage(messageViewInfo.rootPart, SimpleMessageFormat.TEXT));
            forcePlainText = true;

            showOrHideQuotedText(quotedMode);
            return;
        }

        if (messageFormat == MessageFormat.HTML) {
            Part part = MimeUtility.findFirstPartByMimeType(messageViewInfo.rootPart, "text/html");
            String text = part != null ? MessageExtractor.getTextFromPart(part) : null;
            if (text == null) {
                throw new MessagingException("Unable to read the HTML draft body");
            }
            quotedTextFormat = SimpleMessageFormat.HTML;
            if (bodyOffset < 0 || bodyLength < 0 || bodyOffset > Integer.MAX_VALUE - bodyLength) {
                throw new MessagingException("Invalid HTML draft body range");
            }
            if (bodyOffset + bodyLength > text.length()) {
                // The draft may have been edited outside the app. Retain its entire body as before.
                bodyOffset = 0;
                bodyLength = 0;
            }
            String bodyText = text.substring(bodyOffset, bodyOffset + bodyLength);
            view.setMessageContentCharacters(HtmlConverter.htmlToText(bodyText));

            String quoted = text.substring(0, bodyOffset) + text.substring(bodyOffset + bodyLength);
            if (!quoted.isEmpty()) {
                quotedHtmlContent = HtmlQuoteCreator.restoreDraftQuote(quoted, bodyOffset, bodyFooterOffset, quoteStyle);
                view.setQuotedHtml(quoted, messageViewInfo.attachmentResolver);
            }
            if (bodyPlainOffset != null && bodyPlainLength != null) {
                processSourceMessageText(messageViewInfo.rootPart, bodyPlainOffset, bodyPlainLength, false);
            }
        } else if (messageFormat == MessageFormat.TEXT) {
            quotedTextFormat = SimpleMessageFormat.TEXT;
            Integer plainLength = k9identity.containsKey(IdentityField.LENGTH) ? bodyLength : null;
            processSourceMessageText(messageViewInfo.rootPart, bodyOffset, plainLength, true);
        } else {
            Log.e(TAG, "Unhandled message format.");
        }

        // Set the cursor position if we have it.
        try {
            view.setMessageContentCursorPosition(cursorPosition);
        } catch (Exception e) {
            Log.e(TAG, e, "Could not set cursor position in MessageCompose; ignoring.");
        }

        showOrHideQuotedText(quotedMode);
    }

    /**
     * Pull out the parts of the now loaded source message and apply them to the new message
     * depending on the type of message being composed.
     * @param bodyOffset Insertion point for reply.
     * @param bodyLength Length of reply.
     * @param viewMessageContent Update mMessageContentView or not.
     */
    private void processSourceMessageText(
            Part rootMessagePart, int bodyOffset, Integer bodyLength, boolean viewMessageContent) throws MessagingException {
        Part textPart = MimeUtility.findFirstPartByMimeType(rootMessagePart, "text/plain");
        if (textPart == null) {
            if (viewMessageContent) {
                throw new MessagingException("Missing plain text draft body");
            }
            return;
        }

        String messageText = MessageExtractor.getTextFromPart(textPart);
        if (messageText == null) {
            throw new MessagingException("Unable to read the plain text draft body");
        }

        Log.d(TAG, "Loading message with offset %d, length %d. Text length is %d.",
                bodyOffset, bodyLength, messageText.length());

        // If we had a body length (and it was valid), separate the composition from the quoted text
        // and put them in their respective places in the UI.
        if (bodyLength != null) {
            try {
                // Regenerate the quoted text without our user content in it nor added newlines.
                StringBuilder quotedText = new StringBuilder();
                if (bodyOffset == 0 && messageText.startsWith("\r\n\r\n", bodyLength)) {
                    // top-posting: ignore two newlines at start of quote
                    quotedText.append(messageText.substring(bodyLength + 4));
                } else if (bodyOffset >= 2 && bodyOffset + bodyLength == messageText.length() &&
                        messageText.startsWith("\r\n", bodyOffset - 2)) {
                    // bottom-posting: ignore newline at end of quote
                    quotedText.append(messageText.substring(0, bodyOffset - 2));
                } else {
                    quotedText.append(messageText.substring(0, bodyOffset));   // stuff before the reply
                    quotedText.append(messageText.substring(bodyOffset + bodyLength));
                }

                view.setQuotedText(quotedText.toString());

                messageText = messageText.substring(bodyOffset, bodyOffset + bodyLength);
            } catch (IndexOutOfBoundsException e) {
                // Invalid bodyOffset or bodyLength.  The draft was edited outside of Email?
                Log.d(TAG, "The identity field from the draft contains an invalid bodyOffset/bodyLength");
            }
        }

        if (viewMessageContent) {
            view.setMessageContentCharacters(messageText);
        }
    }

    void onClickShowQuotedText() {
        showOrHideQuotedText(QuoteMode.SHOW);
        messageCompose.updateMessageFormat();
        messageCompose.saveDraftEventually();
    }

    void onClickDeleteQuotedText() {
        showOrHideQuotedText(QuoteMode.HIDE);
        messageCompose.updateMessageFormat();
        messageCompose.saveDraftEventually();
    }

    void onClickEditQuotedText() {
        forcePlainText = true;
        messageCompose.loadQuotedTextForEdit();
    }

    public boolean includeQuotedText() {
        return quotedTextMode == QuoteMode.SHOW;
    }

    public boolean isForcePlainText() {
        return forcePlainText;
    }

    public boolean isQuotedTextText() {
        return quotedTextFormat == SimpleMessageFormat.TEXT;
    }
}
