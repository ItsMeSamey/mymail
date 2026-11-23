package app.smallthings.email.legacy.mailstore;


import androidx.annotation.NonNull;
import app.smallthings.email.core.common.exception.MessagingException;
import app.smallthings.email.legacy.mail.internet.MimeBodyPart;
import app.smallthings.email.feature.account.AccountId;


public class LocalBodyPart extends MimeBodyPart implements LocalPart {
    private final AccountId accountId;
    private final LocalMessage message;
    private final long messagePartId;
    private final long size;

    public LocalBodyPart(@NonNull AccountId accountId, LocalMessage message, long messagePartId, long size)
            throws MessagingException {
        super();
        this.accountId = accountId;
        this.message = message;
        this.messagePartId = messagePartId;
        this.size = size;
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
    public long getSize() {
        return size;
    }

    @Override
    public LocalMessage getMessage() {
        return message;
    }
}
