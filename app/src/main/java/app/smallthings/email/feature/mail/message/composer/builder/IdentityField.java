package app.smallthings.email.legacy.message;


// FYI, there's nothing in the code that requires these variables to one letter. They're one
// letter simply to save space.  This name sucks.  It's too similar to Account.Identity.
public enum IdentityField {
    LENGTH("l"),
    OFFSET("o"),
    FOOTER_OFFSET("fo"),
    PLAIN_LENGTH("pl"),
    PLAIN_OFFSET("po"),
    MESSAGE_FORMAT("f"),
    MESSAGE_READ_RECEIPT("r"),
    SIGNATURE("s"),
    SIGNATURE_IS_HTML("sh"),
    NAME("n"),
    EMAIL("e"),
    // TODO - store a reference to the message being replied so we can mark it at the time of send.
    ORIGINAL_MESSAGE("m"),
    CURSOR_POSITION("p"),   // Where in the message your cursor was when you saved.
    QUOTED_TEXT_MODE("q"),
    QUOTE_STYLE("qs");

    private final String value;

    IdentityField(String value) {
        this.value = value;
    }

    public String value() {
        return value;
    }
}
