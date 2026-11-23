package app.smallthings.email.legacy.mailstore;


import java.util.Stack;

import app.smallthings.email.legacy.mail.Body;
import app.smallthings.email.legacy.mail.BodyPart;
import app.smallthings.email.core.common.exception.MessagingException;
import app.smallthings.email.legacy.mail.Multipart;
import app.smallthings.email.legacy.mail.Part;
import app.smallthings.email.legacy.mail.internet.MimeBodyPart;


public class MessageHelper {

    public static boolean isCompletePartAvailable(Part part) {
        Stack<Part> partsToCheck = new Stack<>();
        partsToCheck.push(part);

        while (!partsToCheck.isEmpty()) {
            Part currentPart = partsToCheck.pop();
            Body body = currentPart.getBody();

            boolean isBodyMissing = body == null;
            if (isBodyMissing) {
                return false;
            }

            if (body instanceof Multipart) {
                Multipart multipart = (Multipart) body;
                for (BodyPart bodyPart : multipart.getBodyParts()) {
                    partsToCheck.push(bodyPart);
                }
            }
        }

        return true;
    }

    public static MimeBodyPart createEmptyPart() {
        try {
            return new MimeBodyPart(null);
        } catch (MessagingException e) {
            throw new RuntimeException(e);
        }
    }
}
