package app.smallthings.email.legacy.mail.internet;


import app.smallthings.email.legacy.mail.Body;


/**
 * See {@link MimeUtility#decodeBody(Body)}
 */
public interface RawDataBody extends Body {
    String getEncoding();
}
