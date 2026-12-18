package app.smallthings.email.legacy.message;


import app.smallthings.email.backend.MailNativeLibrary;
import app.smallthings.email.compat.legacy.message.controller.MessageReference;
import app.smallthings.email.legacy.mail.internet.TextBody;
import app.smallthings.email.legacy.message.quote.InsertableHtmlContent;
import app.smallthings.email.core.android.account.Identity;
import app.smallthings.email.core.android.account.QuoteStyle;


public class IdentityHeaderBuilder {
    static { MailNativeLibrary.INSTANCE.load(); }

    /**
     * Build the identity header string. This string contains metadata about a draft message to be
     * used upon loading a draft for composition. This should be generated at the time of saving a
     * draft.<br>
     * <br>
     * This is a URL-encoded key/value pair string.  The list of possible values are in {@link IdentityField}.
     *
     * @return Identity string.
     */
    public String build(TextBody body, TextBody bodyPlain, int cursorPosition,
            Identity identity, boolean identityChanged, String signature, boolean signatureChanged,
            SimpleMessageFormat messageFormat, MessageReference messageReference,
            QuoteStyle quoteStyle, QuotedTextMode quotedTextMode, InsertableHtmlContent quotedHtmlContent) {
        // Transfer only UTF-16 offsets, never copy draft bodies just to count characters.
        boolean composed = hasSpan(body);
        boolean plain = bodyPlain != null && hasSpan(bodyPlain);
        int fallback = composed && (plain || bodyPlain == null) ? 0 : body.getRawText().length();
        return encode(composed ? body.getComposedMessageLength() : fallback,
                composed ? body.getComposedMessageOffset() : 0, bodyPlain != null,
                plain ? bodyPlain.getComposedMessageLength() : fallback,
                plain ? bodyPlain.getComposedMessageOffset() : 0,
                quotedHtmlContent == null ? -1 : quotedHtmlContent.getFooterInsertionPoint(),
                quoteStyle.name(), messageFormat.name(), identity.getSignatureUse(), signatureChanged,
                signature, identity.getSignatureIsHtml(), identityChanged, identity.getName(), identity.getEmail(),
                messageReference == null ? null : messageReference.toIdentityString(),
                cursorPosition, quotedTextMode.name());
    }

    private static boolean hasSpan(TextBody body) {
        return body.getComposedMessageLength() != null && body.getComposedMessageOffset() != null;
    }

    private static native String encode(int length, int offset, boolean hasPlain, int plainLength,
            int plainOffset, int footer, String style, String format, boolean useSignature,
            boolean signatureChanged, String signature, boolean html, boolean identityChanged,
            String name, String email, String reference, int cursor, String mode);
}
