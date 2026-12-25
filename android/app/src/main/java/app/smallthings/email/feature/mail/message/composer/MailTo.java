package app.smallthings.email.legacy.helper;

import android.net.Uri;

import app.smallthings.email.backend.MailNativeLibrary;
import app.smallthings.email.legacy.mail.Address;

public final class MailTo {
    static { MailNativeLibrary.INSTANCE.load(); }
    private static native String[] decode(String link);
    private static native String path(String link);
    private static native String post(String header);
    private static final String MAILTO_SCHEME = "mailto";
    private static final Address[] EMPTY_ADDRESS_LIST = new Address[0];


    private final Address[] toAddresses;
    private final Address[] ccAddresses;
    private final Address[] bccAddresses;
    private final String inReplyToMessageId;
    private final String subject;
    private final String body;


    public static boolean isMailTo(Uri uri) {
        return uri != null && MAILTO_SCHEME.equals(uri.getScheme());
    }

    /** Decode only the path addressee, not query recipients or message content. */
    public static String primaryRecipient(Uri uri) {
        return path(uri.toString());
    }

    static Address listPost(String header) {
        if (header == null) return null;
        Address[] to = addresses(post(header));
        return to.length == 0 ? null : to[0];
    }

    /** A malformed compose link contributes no fields, not a partial draft. */
    public static MailTo parse(Uri uri) throws NullPointerException, IllegalArgumentException {
        if (uri == null || uri.toString() == null) {
            throw new NullPointerException("Argument 'uri' must not be null");
        }

        if (!isMailTo(uri)) {
            throw new IllegalArgumentException("Not a mailto scheme");
        }

        String[] fields = decode(uri.toString());
        return fields == null ? null : new MailTo(addresses(fields[0]), addresses(fields[1]),
                addresses(fields[2]), fields[3], fields[4], fields[5]);
    }

    private static Address[] addresses(String value) {
        return value == null || value.isEmpty() ? EMPTY_ADDRESS_LIST : Address.parse(value);
    }

    private MailTo(Address[] toAddresses, Address[] ccAddresses, Address[] bccAddresses, String inReplyToMessageId,
            String subject, String body) {
        this.toAddresses = toAddresses;
        this.ccAddresses = ccAddresses;
        this.bccAddresses = bccAddresses;
        this.inReplyToMessageId = inReplyToMessageId;
        this.subject = subject;
        this.body = body;
    }

    public Address[] getTo() {
        return toAddresses;
    }

    public Address[] getCc() {
        return ccAddresses;
    }

    public Address[] getBcc() {
        return bccAddresses;
    }

    public String getSubject() {
        return subject;
    }

    public String getBody() {
        return body;
    }

    public String getInReplyTo() { return inReplyToMessageId; }
}
