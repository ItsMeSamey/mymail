package app.smallthings.email.legacy.mail.store.pop3;


import app.smallthings.email.core.common.exception.MessagingException;


/**
 * Exception that is thrown if the server returns an error response.
 */
class Pop3ErrorResponse extends MessagingException {
    private static final long serialVersionUID = 3672087845857867174L;

    private final String responseText;

    public Pop3ErrorResponse(String responseText) {
        super("Negative POP3 reply", true);
        this.responseText = responseText;
    }

    public String getResponseText() {
        return responseText;
    }
}
