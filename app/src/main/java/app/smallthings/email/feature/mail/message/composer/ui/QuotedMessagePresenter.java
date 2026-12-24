package app.smallthings.email.legacy.ui.compose;

import static app.smallthings.email.core.android.account.AccountDefaultsProvider.DEFAULT_QUOTED_TEXT_SHOWN;
import static app.smallthings.email.core.android.account.AccountDefaultsProvider.DEFAULT_QUOTE_PREFIX;
import static app.smallthings.email.core.android.account.AccountDefaultsProvider.DEFAULT_STRIP_SIGNATURE;

import java.util.Map;
import java.util.Objects;

import android.os.Bundle;

import androidx.annotation.NonNull;
import androidx.core.os.BundleCompat;

import app.smallthings.email.core.android.account.LegacyAccount;
import app.smallthings.email.legacy.mail.Multipart;
import app.smallthings.email.compat.legacy.di.DI;
import app.smallthings.email.legacy.activity.MessageCompose;
import app.smallthings.email.legacy.ui.compose.ComposerControls.Mode;
import app.smallthings.email.legacy.ui.compose.MailComposerForm.QuoteMode;
import app.smallthings.email.core.common.exception.MessagingException;
import app.smallthings.email.legacy.mail.Part;
import app.smallthings.email.legacy.mail.internet.MessageExtractor;
import app.smallthings.email.legacy.mail.internet.MimeUtility;
import app.smallthings.email.legacy.mailstore.MessageViewInfo;
import app.smallthings.email.legacy.message.IdentityField;
import app.smallthings.email.legacy.message.IdentityHeaderParser;
import app.smallthings.email.legacy.message.MessageBuilder;
import app.smallthings.email.legacy.message.QuotedTextMode;
import app.smallthings.email.legacy.message.SimpleMessageFormat;
import app.smallthings.email.legacy.message.html.HtmlConverter;
import app.smallthings.email.legacy.message.quote.InsertableHtmlContent;
import app.smallthings.email.legacy.message.quote.ComposeQuote;
import app.smallthings.email.legacy.message.signature.HtmlSignatureRemover;
import app.smallthings.email.core.android.account.QuoteStyle;
import app.smallthings.email.legacy.logging.Log;


public class QuotedMessagePresenter {
    private static final String TAG = "QuotedMessagePresenter";

    private static final String STATE_KEY_HTML_QUOTE = "state:htmlQuote";
    private static final String STATE_KEY_QUOTED_TEXT_MODE = "state:quotedTextShown";
    private static final String STATE_KEY_QUOTED_TEXT_FORMAT = "state:quotedTextFormat";
    private static final String STATE_KEY_FORCE_PLAIN_TEXT = "state:forcePlainText";

    private final ComposeQuote textQuoteCreator = DI.get(ComposeQuote.class);
    private final QuotedMessageMvpView view;
    private final MessageCompose messageCompose;

    private static final QuoteMode[] MODES = {QuoteMode.NONE, QuoteMode.HIDE, QuoteMode.SHOW};
    private static final SimpleMessageFormat[] FORMATS = {null, SimpleMessageFormat.TEXT, SimpleMessageFormat.HTML};
    private static final int MODE = 1, FORMAT = 2, FORCE_TEXT = 3, RETIRE = 4, GENERATED = 5, REFRESH_DATE = 6, RESTORE = 7;
    private int quoteState;
    private QuoteStyle quoteStyle;
    private InsertableHtmlContent quotedHtmlContent;
    private LegacyAccount account;
    private MessageViewInfo generatedQuoteSource;
    private Mode generatedQuoteAction;
    private String generatedQuoteText;

    private QuoteMode quoteMode() { return MODES[quoteState & 3]; }
    private SimpleMessageFormat quoteFormat() { return FORMATS[(quoteState >>> 2) & 3]; }
    private void state(int event, int value) {
        quoteState = IdentityHeaderParser.quoteControlV1(quoteState, event, value);
    }
    private void retireGeneratedQuote() {
        generatedQuoteSource = null;
        generatedQuoteAction = null;
        generatedQuoteText = null;
        state(RETIRE, 0);
    }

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
        state(MODE, switch (mode) { case NONE -> 0; case HIDE -> 1; case SHOW -> 2; });
        publishVisibility();
    }

    private void publishVisibility() {
        view.showOrHideQuotedText(quoteMode(), quoteFormat());
    }

    public void populateUIWithQuotedMessage(MessageViewInfo source, boolean show, Mode action)
            throws MessagingException {
        boolean hideZone = account.isHideTimeZone();
        boolean plainOnly = isForcePlainText();
        boolean strip = DEFAULT_STRIP_SIGNATURE && (action == Mode.REPLY || action == Mode.REPLY_ALL);
        ComposeQuote.Prepared fields = textQuoteCreator.prepare(source.message, quoteStyle, hideZone);
        InsertableHtmlContent html = null;
        if (!plainOnly) {
            String content = editorText(source.rootPart, true);
            html = fields.html(strip ? HtmlSignatureRemover.stripSignature(content) : content);
        }
        // A text alternative to HTML keeps the original signature. Only a
        // plain reply trims it, directly in Rust's borrowed UTF-16 input.
        String content = editorText(source.rootPart, false);
        String plain = fields.plain(content, DEFAULT_QUOTE_PREFIX, plainOnly && strip);

        // Don't publish half a new quote when extracting its other part failed.
        state(FORMAT, plainOnly ? 1 : 2);
        if (html != null) {
            quotedHtmlContent = html;
            view.setQuotedHtml(html.getQuotedContent(), source.attachmentResolver);
        }
        view.setQuotedText(plain);
        generatedQuoteSource = source;
        generatedQuoteAction = action;
        generatedQuoteText = view.getQuotedText();
        state(GENERATED, (show ? 2 : 1) | (hideZone ? 4 : 0));
        publishVisibility();
    }

    private boolean refreshGeneratedQuote() {
        if (generatedQuoteSource == null || IdentityHeaderParser.quoteControlV1(quoteState, REFRESH_DATE, account.isHideTimeZone() ? 1 : 0) == 0) {
            return true;
        }
        // Edited or restored quote text belongs to the user and must not be regenerated.
        if (!Objects.equals(generatedQuoteText, view.getQuotedText())) {
            retireGeneratedQuote();
            return true;
        }
        try {
            populateUIWithQuotedMessage(generatedQuoteSource, includeQuotedText(),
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
                .setQuotedTextMode(savedQuoteMode(quoteMode()))
                .setQuotedHtmlContent(quotedHtmlContent);
        return true;
    }

    public void onSaveInstanceState(Bundle outState) {
        outState.putSerializable(STATE_KEY_QUOTED_TEXT_MODE, savedQuoteMode(quoteMode()));
        outState.putSerializable(STATE_KEY_HTML_QUOTE, quotedHtmlContent);
        outState.putSerializable(STATE_KEY_QUOTED_TEXT_FORMAT, quoteFormat());
        outState.putBoolean(STATE_KEY_FORCE_PLAIN_TEXT, isForcePlainText());
    }

    public void onRestoreInstanceState(@NonNull Bundle savedInstanceState) {
        generatedQuoteSource = null;
        generatedQuoteAction = null;
        generatedQuoteText = null;
        quotedHtmlContent = BundleCompat.getSerializable(
            savedInstanceState,
            STATE_KEY_HTML_QUOTE,
            InsertableHtmlContent.class
        );
        SimpleMessageFormat format = BundleCompat.getSerializable(
            savedInstanceState,
            STATE_KEY_QUOTED_TEXT_FORMAT,
            SimpleMessageFormat.class
        );

        QuoteMode mode = restoreQuoteMode(BundleCompat.getSerializable(savedInstanceState,
                STATE_KEY_QUOTED_TEXT_MODE, QuotedTextMode.class));
        int visibility = switch (mode) { case NONE -> 0; case HIDE -> 1; case SHOW -> 2; };
        int body = format == null ? 0 : format == SimpleMessageFormat.HTML ? 2 : 1;
        state(RESTORE, visibility | (body << 2) | (savedInstanceState.getBoolean(STATE_KEY_FORCE_PLAIN_TEXT) ? 16 : 0));
        publishVisibility();

        if (quotedHtmlContent != null) {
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
        populateUIWithQuotedMessage(messageViewInfo, DEFAULT_QUOTED_TEXT_SHOWN, action);
    }

    public void processDraftMessage(MessageViewInfo info, Map<IdentityField, String> fields) throws MessagingException {
        processDraftMessage(info, fields, () -> {});
    }

    /** Synchronous. Bind the envelope only once a readable body and both quote ranges are staged. */
    public void processDraftMessage(MessageViewInfo info, Map<IdentityField, String> fields, Runnable bindEnvelope)
            throws MessagingException {
        String style = fields.get(IdentityField.QUOTE_STYLE);
        String format = fields.get(IdentityField.MESSAGE_FORMAT);
        String offset = fields.get(IdentityField.OFFSET), length = fields.get(IdentityField.LENGTH);
        String plainOffset = fields.get(IdentityField.PLAIN_OFFSET), plainLength = fields.get(IdentityField.PLAIN_LENGTH);
        int plan = IdentityHeaderParser.draftQuote(format, fields.get(IdentityField.QUOTED_TEXT_MODE), style,
                "AUTO".equals(format) ? singleBody(info.rootPart) : null,
                offset != null, length != null, plainOffset != null && plainLength != null);
        if (plan < 0) throw new MessagingException("Ambiguous draft metadata");

        QuoteMode mode = (plan & IdentityHeaderParser.SHOW) != 0 ? QuoteMode.SHOW :
                (plan & IdentityHeaderParser.HIDE) != 0 ? QuoteMode.HIDE : QuoteMode.NONE;
        QuoteStyle resolvedStyle = style == null ? account.getQuoteStyle() : QuoteStyle.valueOf(style);
        String[] parts = new String[3]; // editor, quote, optional plain quote
        int[] anchors = new int[2];
        int body = IdentityHeaderParser.stageEditorV1(plan, resolvedStyle == QuoteStyle.PREFIX, offset, length,
                plainOffset, plainLength, parts, anchors, draftInput(info.rootPart, fields));
        switch (body) {
            case -2 -> throw new MessagingException("Unreadable draft body");
            case -3 -> throw new MessagingException("Invalid draft body range");
            case -4 -> throw new MessagingException("Invalid HTML draft footer");
            case 0, 1, 2, 3 -> {}
            default -> throw new MessagingException("Invalid draft staging receipt");
        }
        InsertableHtmlContent rich = body == 3 ? new InsertableHtmlContent(parts[1], anchors[0], anchors[1]) : null;
        bindEnvelope.run();
        retireGeneratedQuote();
        quoteStyle = resolvedStyle;
        if (body == 0) {
            view.setMessageContentCharacters(parts[0]);
            state(FORCE_TEXT, 0);
            showOrHideQuotedText(mode);
            return;
        }
        if (body == 1) {
            state(FORMAT, 1);
            if (parts[1] != null) view.setQuotedText(parts[1]);
            view.setMessageContentCharacters(parts[0]);
        } else {
            state(FORMAT, 2);
            view.setMessageContentCharacters(parts[0]);
            if (rich != null) {
                quotedHtmlContent = rich;
                view.setQuotedHtml(parts[1], info.attachmentResolver);
            }
            if (parts[2] != null) view.setQuotedText(parts[2]);
        }
        int cursor = 0;
        try {
            cursor = Integer.parseInt(fields.getOrDefault(IdentityField.CURSOR_POSITION, "0"));
        } catch (NumberFormatException ignored) { }
        try {
            view.setMessageContentCursorPosition(cursor);
        } catch (RuntimeException ignored) {
            Log.e(TAG, "Ignoring a draft cursor outside the restored editor");
        }
        showOrHideQuotedText(mode);
    }

    private static IdentityHeaderParser.DraftInput draftInput(Part root, Map<IdentityField, String> fields) {
        return new IdentityHeaderParser.DraftInput() {
            @Override public String readPart(int kind) throws MessagingException {
                if (kind == 0) return editorText(root, false);
                Part part = MimeUtility.findFirstPartByMimeType(root, kind == 2 ? "text/html" : "text/plain");
                if (part == null && kind == 3) return null;
                String text = part == null ? null : MessageExtractor.getTextFromPart(part);
                if (text == null) throw new MessagingException("Unreadable draft body");
                return text;
            }

            @Override public long footer() {
                // Keep Java Integer's legacy Unicode digit and overflow semantics.
                String raw = fields.get(IdentityField.FOOTER_OFFSET);
                if (raw == null) return 1L << 32;
                try { return Integer.parseInt(raw); }
                catch (NumberFormatException invalid) { return 2L << 32; }
            }
        };
    }

    private static String editorText(Part root, boolean html) throws MessagingException {
        Part selected = MessageExtractor.preferredText(root, html);
        if (selected == null) return "";
        String text = MessageExtractor.getTextFromPart(selected);
        if (text == null) text = "";
        if (MimeUtility.isSameMimeType(selected.getMimeType(), "text/html") == html) return text;
        return html ? HtmlConverter.textToHtml(text) : HtmlConverter.htmlToText(text);
    }

    private static String[] singleBody(Part part) {
        // Check raw headers at *every* depth, including the root message.
        // Content-ID accessors may ignore the header or parse a malformed value.
        String[] types = new String[9];
        for (int depth = 0; depth < types.length; depth++) {
            if (part == null || part.getHeader("Content-ID").length != 0 ||
                    part.getHeader("Content-Disposition").length != 0) return null;
            String[] type = part.getHeader("Content-Type");
            if (type.length != 1) return null;
            types[depth] = type[0];
            if (part.getBody() == null || part.getBody() instanceof app.smallthings.email.legacy.mail.Message) return null;
            if (!(part.getBody() instanceof Multipart multi)) return java.util.Arrays.copyOf(types, depth + 1);
            if (multi.getCount() != 1) return null;
            part = multi.getBodyPart(0);
        }
        return null;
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
        state(FORCE_TEXT, 0);
        messageCompose.loadQuotedTextForEdit();
    }

    public boolean includeQuotedText() {
        return quoteMode() == QuoteMode.SHOW;
    }

    public boolean isForcePlainText() {
        return (quoteState & 16) != 0;
    }
}
