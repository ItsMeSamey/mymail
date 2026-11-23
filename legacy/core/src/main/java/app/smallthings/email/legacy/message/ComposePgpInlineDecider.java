package app.smallthings.email.legacy.message;


import java.util.List;

import app.smallthings.email.legacy.crypto.MessageCryptoStructureDetector;
import app.smallthings.email.legacy.mail.Message;
import app.smallthings.email.legacy.mail.Part;


public class ComposePgpInlineDecider {
    public boolean shouldReplyInline(Message localMessage) {
        // TODO more criteria for this? maybe check the User-Agent header?
        return messageHasPgpInlineParts(localMessage);
    }

    private boolean messageHasPgpInlineParts(Message localMessage) {
        List<Part> inlineParts = MessageCryptoStructureDetector.findPgpInlineParts(localMessage);
        return !inlineParts.isEmpty();
    }
}
