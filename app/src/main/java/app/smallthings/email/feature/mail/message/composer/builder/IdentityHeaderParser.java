package app.smallthings.email.legacy.message;


import java.util.EnumMap;
import java.util.Map;

import app.smallthings.email.backend.MailNativeLibrary;
import app.smallthings.email.core.common.exception.MessagingException;


public class IdentityHeaderParser {
    static { MailNativeLibrary.INSTANCE.load(); }
    private static final IdentityField[] FIELDS = IdentityField.values();
    private static native String[] decode(String input);

    public static final int BODY = 3, PLAIN = 1, HTML = 2, BOTH = 3, RECOVERY = 4, HIDE = 8, SHOW = 16;
    public static native int draftQuote(String format, String mode, String style, String[] single,
            boolean offset, boolean length, boolean alternative);
    public static native int quoteControlV1(int state, int event, int value);

    public interface DraftInput {
        String readPart(int kind) throws MessagingException;
        long footer();
    }

    public static native int stageEditorV1(int plan, boolean prefix, String offset, String length,
            String plainOffset, String plainLength, String[] parts, int[] anchors, DraftInput input)
            throws MessagingException;

    // A plain alternative needs just the quoted range, never a second editable body.
    // Use [quote] for that request, [editable, quote] for the primary body.
    public static native int restore(String source, boolean html, String offset, String length, String[] parts);
    // Strict thaw never falls back to treating an out-of-range HTML body as a quote.
    public static native int restoreExact(String source, boolean html, int offset, int length, String[] parts);

    // -1 means absent integer evidence; other negative values are malformed.
    // Results 0..3 stage editor/quote/alternative and optional rich anchors.
    public static native int stageStrictV1(boolean marked, boolean prefix, String format, String plain, String html,
            int offset, int length, int footer, int altOffset, int altLength, String[] parts, int[] anchors);

    /**
     * Parse an identity string.  Handles both legacy and new (!) style identities.
     *
     * @param identityString
     *         The encoded identity string that was saved in a drafts header.
     *
     * @return A map containing the value for each {@link IdentityField} in the identity string.
     */
    public static Map<IdentityField, String> parse(final String identityString) {
        Map<IdentityField, String> identity = new EnumMap<>(IdentityField.class);
        if (identityString == null || identityString.isEmpty()) return identity;
        String[] values = decode(identityString);
        if (values.length != FIELDS.length) throw new IllegalStateException("Draft field count mismatch");
        for (int i = 0; i < FIELDS.length; i++) {
            if (values[i] != null) identity.put(FIELDS[i], values[i]);
        }
        return identity;
    }
}
