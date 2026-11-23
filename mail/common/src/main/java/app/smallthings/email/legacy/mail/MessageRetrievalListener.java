
package app.smallthings.email.legacy.mail;


public interface MessageRetrievalListener<T extends Message> {
    void messageFinished(T message);
}
