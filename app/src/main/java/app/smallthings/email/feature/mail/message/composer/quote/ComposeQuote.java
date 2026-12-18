package app.smallthings.email.legacy.message.quote;

import java.util.regex.Pattern;

import app.smallthings.email.backend.MailNativeLibrary;
import app.smallthings.email.core.android.account.QuoteStyle;
import app.smallthings.email.legacy.CoreResourceProvider;
import app.smallthings.email.legacy.mail.Address;
import app.smallthings.email.legacy.mail.Message;

public final class ComposeQuote {
    private final QuoteDateFormatter dates;
    private final CoreResourceProvider labels;

    public ComposeQuote(QuoteDateFormatter dates, CoreResourceProvider labels) {
        this.dates = dates;
        this.labels = labels;
    }

    public static String stripSignature(String content) {
        return content.substring(0, replyEnd(content));
    }

    public String quoteOriginalTextMessage(Message original, String text, QuoteStyle style, String prefix,
            boolean hideTimeZone) {
        return prepare(original, style, hideTimeZone).plain(text, prefix, false);
    }

    // Prepare localized metadata once for the HTML and text MIME alternatives.
    public interface Prepared {
        String render(String body, String prefix, int rules, int[] anchors);

        default String plain(String body, String prefix, boolean stripSignature) {
            return render(body == null ? "" : body, prefix, LINE_RULES | (stripSignature ? 8 : 0), null);
        }

        default InsertableHtmlContent html(String body) {
            int[] anchors = new int[2];
            String quoted = render(body == null ? "" : body, "", LINE_RULES, anchors);
            return new InsertableHtmlContent(quoted, anchors[0], anchors[1]);
        }
    }

    public Prepared prepare(Message original, QuoteStyle style, boolean hideTimeZone) {
        String date = dates.format(original.getSentDate(), hideTimeZone);
        String sender = Address.toString(original.getFrom());
        if (style == QuoteStyle.PREFIX) {
            String attribution = date.isEmpty() ? labels.replyHeader(sender) : labels.replyHeader(sender, date);
            return (body, prefix, rules, anchors) -> prefixQuote(attribution, body, prefix, rules, anchors);
        }
        if (style != QuoteStyle.HEADER) throw new IllegalArgumentException("Unsupported quote style");
        Address[] to = original.getRecipients(Message.RecipientType.TO);
        Address[] cc = original.getRecipients(Message.RecipientType.CC);
        String toText = to == null || to.length == 0 ? null : Address.toString(to);
        String ccText = cc == null || cc.length == 0 ? null : Address.toString(cc);
        String subject = original.getSubject();
        return (body, prefix, rules, anchors) -> headerQuote(anchors == null ? labels.messageHeaderSeparator() : "",
                labels.messageHeaderFrom(), sender, labels.messageHeaderDate(), date,
                labels.messageHeaderTo(), toText, labels.messageHeaderCc(), ccText,
                labels.messageHeaderSubject(), subject, body, rules, anchors);
    }

    static {
        MailNativeLibrary.INSTANCE.load();
    }

    // Android ICU and desktop Java Pattern differ on the empty input and VT/FF.
    private static final Pattern LINE_START = Pattern.compile("(?m)^");
    private static final int LINE_RULES = (LINE_START.matcher("").find() ? 1 : 0) |
            (LINE_START.matcher("x\u000by").find(2) ? 2 : 0) | (Pattern.matches("\\s", "\u2003") ? 4 : 0);

    // Only an HTML quote needs anchors. Both formats are assembled exclusively in Rust.
    private static native String prefixQuote(String attribution, String body, String prefix, int rules, int[] anchors);
    private static native int replyEnd(String text);
    private static native String headerQuote(String separator, String fromLabel, String from, String dateLabel, String date,
            String toLabel, String to, String ccLabel, String cc, String subjectLabel, String subject, String body,
            int rules, int[] anchors);
}
