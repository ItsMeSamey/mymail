package app.smallthings.email.legacy.message.quote;

import java.util.regex.Pattern;

import app.smallthings.email.backend.MailNativeLibrary;

final class ComposeQuote {
    private ComposeQuote() {}

    static {
        MailNativeLibrary.INSTANCE.load();
    }

    // Android ICU and desktop Java Pattern differ on the empty input and VT/FF.
    private static final Pattern LINE_START = Pattern.compile("(?m)^");
    private static final int LINE_RULES = (LINE_START.matcher("").find() ? 1 : 0) |
            (LINE_START.matcher("x\u000by").find(2) ? 2 : 0);
    private static final boolean UNICODE_SPACE = Pattern.matches("\\s", "\u2003");

    static String prefix(String attribution, String body, String prefix) {
        return prefixText(attribution, body, prefix, LINE_RULES);
    }

    static int[] insertionPoints(String content) {
        return htmlPoints(content, UNICODE_SPACE);
    }

    private static native String prefixText(String attribution, String body, String prefix, int rules);
    private static native int[] htmlPoints(String content, boolean unicodeSpace);
}
