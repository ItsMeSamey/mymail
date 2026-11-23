package app.smallthings.email.legacy.crypto.openpgp;


import androidx.annotation.NonNull;

import app.smallthings.email.legacy.crypto.MessageCryptoStructureDetector;
import app.smallthings.email.legacy.mail.Body;
import app.smallthings.email.legacy.mail.BodyPart;
import app.smallthings.email.legacy.mail.Message;
import app.smallthings.email.legacy.mail.Multipart;
import app.smallthings.email.legacy.mail.Part;
import app.smallthings.email.legacy.message.extractors.TextPartFinder;

import static app.smallthings.email.legacy.mail.internet.MimeUtility.isSameMimeType;


//FIXME: Make this only detect OpenPGP messages. Move support for S/MIME messages to separate module.
public class EncryptionDetector {
    private final TextPartFinder textPartFinder;


    EncryptionDetector(TextPartFinder textPartFinder) {
        this.textPartFinder = textPartFinder;
    }

    public boolean isEncrypted(@NonNull Message message) {
        return isPgpMimeOrSMimeEncrypted(message) || containsInlinePgpEncryptedText(message);
    }

    private boolean isPgpMimeOrSMimeEncrypted(Message message) {
        return containsPartWithMimeType(message, "multipart/encrypted", "application/pkcs7-mime");
    }

    private boolean containsInlinePgpEncryptedText(Message message) {
        Part textPart = textPartFinder.findFirstTextPart(message);
        return MessageCryptoStructureDetector.isPartPgpInlineEncrypted(textPart);
    }

    private boolean containsPartWithMimeType(Part part, String... wantedMimeTypes) {
        String mimeType = part.getMimeType();
        if (isMimeTypeAnyOf(mimeType, wantedMimeTypes)) {
            return true;
        }

        Body body = part.getBody();
        if (body instanceof Multipart) {
            Multipart multipart = (Multipart) body;
            for (BodyPart bodyPart : multipart.getBodyParts()) {
                if (containsPartWithMimeType(bodyPart, wantedMimeTypes)) {
                    return true;
                }
            }
        }

        return false;
    }

    private boolean isMimeTypeAnyOf(String mimeType, String... wantedMimeTypes) {
        for (String wantedMimeType : wantedMimeTypes) {
            if (isSameMimeType(mimeType, wantedMimeType)) {
                return true;
            }
        }

        return false;
    }
}
