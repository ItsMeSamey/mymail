package app.smallthings.email.legacy.mailstore;


import androidx.annotation.NonNull;
import app.smallthings.email.legacy.mail.internet.MimeMessage;
import app.smallthings.email.feature.account.AccountId;


public class LocalMimeMessage extends MimeMessage implements LocalPart {
    private final AccountId accountId;
    private final LocalMessage message;
    private final long messagePartId;

    public LocalMimeMessage(@NonNull AccountId accountId, LocalMessage message, long messagePartId) {
        super();
        this.accountId = accountId;
        this.message = message;
        this.messagePartId = messagePartId;
    }

    @NonNull
    @Override
    public AccountId getAccountId() {
        return accountId;
    }

    @Override
    public long getPartId() {
        return messagePartId;
    }

    @Override
    public LocalMessage getMessage() {
        return message;
    }
}
