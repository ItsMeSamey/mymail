package app.smallthings.email.legacy.message;


import app.smallthings.email.feature.mail.message.composer.signature.HtmlSignatureSanitizer;
import app.smallthings.email.legacy.logging.Log;

import app.smallthings.email.legacy.mail.internet.TextBody;
import app.smallthings.email.legacy.message.quote.InsertableHtmlContent;
import app.smallthings.email.core.preference.GeneralSettingsManager;


final class TextBodyBuilder {
    static { app.smallthings.email.backend.MailNativeLibrary.INSTANCE.load(); }
    static final int PLAIN = 8, RICH = 16, SIGNATURE = 32, SEPARATOR = 64;
    static final String HTML_AND_BODY_START = "<!DOCTYPE html><html><body>";
    static final String HTML_AND_BODY_END = "</body></html>";

    static native long mimeProgramV1(boolean html, boolean attachments, boolean inline, boolean draft,
            boolean shown, boolean useSignature, boolean plain, boolean rich);
    private static native String assemble(String content, String signature, String quote,
            int header, int footer, boolean html, boolean signatureHtml, boolean replyAfter,
            boolean signatureBefore, boolean separator, int[] span);

    private final String content, plainQuote, signature;
    private final InsertableHtmlContent richQuote;
    private final boolean signatureHtml, replyAfter, signatureBefore, separator;
    private final GeneralSettingsManager settings;
    private final HtmlSignatureSanitizer sanitizer;

    TextBodyBuilder(String content, String plainQuote, InsertableHtmlContent richQuote,
            String signature, boolean signatureHtml, boolean replyAfter, boolean signatureBefore,
            boolean separator, GeneralSettingsManager settings, HtmlSignatureSanitizer sanitizer) {
        this.content = content;
        this.plainQuote = plainQuote;
        this.richQuote = richQuote;
        this.signature = signature == null || signature.isEmpty() ? null : signature;
        this.signatureHtml = signatureHtml;
        this.replyAfter = replyAfter;
        this.signatureBefore = signatureBefore;
        this.separator = separator;
        this.settings = settings;
        this.sanitizer = sanitizer;
    }

    TextBody buildTextHtml() {
        if (richQuote == null) return build(true, null, 0, 0);
        if (settings.getConfig().getDebugging().isDebugLoggingEnabled()) {
            Log.d("TextBodyBuilder", "Building message body with quoted HTML");
        }
        return build(true, richQuote.getQuotedContent(), richQuote.getHeaderInsertionPoint(),
                richQuote.getFooterInsertionPoint());
    }

    TextBody buildTextPlain() {
        return build(false, plainQuote, 0, 0);
    }

    private TextBody build(boolean html, String quote, int header, int footer) {
        String prepared = html && signatureHtml && signature != null ? sanitizer.sanitize(signature) : signature;
        int[] span = new int[2];
        TextBody body = new TextBody(assemble(content, prepared, quote, header, footer, html,
                signatureHtml, replyAfter, signatureBefore, separator, span));
        body.setComposedMessageOffset(span[0]);
        body.setComposedMessageLength(span[1]);
        return body;
    }
}
