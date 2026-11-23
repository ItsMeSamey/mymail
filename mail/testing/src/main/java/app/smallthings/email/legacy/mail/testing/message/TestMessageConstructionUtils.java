package app.smallthings.email.legacy.mail.testing.message;


import app.smallthings.email.legacy.mail.Body;
import app.smallthings.email.legacy.mail.BodyPart;
import app.smallthings.email.core.common.exception.MessagingException;
import app.smallthings.email.legacy.mail.internet.MimeBodyPart;
import app.smallthings.email.legacy.mail.internet.MimeHeader;
import app.smallthings.email.legacy.mail.internet.MimeMessage;
import app.smallthings.email.legacy.mail.internet.MimeMessageHelper;
import app.smallthings.email.legacy.mail.internet.MimeMultipart;
import app.smallthings.email.legacy.mail.internet.TextBody;


public class TestMessageConstructionUtils {
    public static MimeMessage messageFromBody(String subject, BodyPart bodyPart) throws MessagingException {
        MimeMessage message = messageFromBody(bodyPart);
        message.setSubject(subject);
        return message;
    }

    public static MimeMessage messageFromBody(BodyPart bodyPart) throws MessagingException {
        MimeMessage message = new MimeMessage();
        MimeMessageHelper.setBody(message, bodyPart.getBody());
        if (bodyPart.getContentType() != null) {
            message.setHeader("Content-Type", bodyPart.getContentType());
        }
        message.setUid("msguid");
        return message;
    }

    public static MimeBodyPart multipart(String type, BodyPart... subParts) throws MessagingException {
        return multipart(type, null, subParts);
    }

    public static MimeBodyPart multipart(String type, String typeParameters, BodyPart... subParts) throws MessagingException {
        MimeMultipart multiPart = MimeMultipart.newInstance();
        multiPart.setSubType(type);
        for (BodyPart subPart : subParts) {
            multiPart.addBodyPart(subPart);
        }
        MimeBodyPart mimeBodyPart = new MimeBodyPart(multiPart);
        if (typeParameters != null) {
            mimeBodyPart.setHeader(MimeHeader.HEADER_CONTENT_TYPE,
                    mimeBodyPart.getContentType() + "; " + typeParameters);
        }
        return mimeBodyPart;
    }

    public static BodyPart bodypart(String type) throws MessagingException {
        return new MimeBodyPart(null, type);
    }

    public static MimeBodyPart bodypart(String type, String text) throws MessagingException {
        TextBody textBody = new TextBody(text);
        return new MimeBodyPart(textBody, type);
    }

    public static BodyPart bodypart(String type, Body body) throws MessagingException {
        return new MimeBodyPart(body, type);
    }
}
