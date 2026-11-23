package app.smallthings.email.legacy.mailstore;


import androidx.annotation.NonNull;
import app.smallthings.email.feature.account.AccountId;


public interface LocalPart {
    @NonNull
    AccountId getAccountId();
    long getPartId();
    long getSize();
    LocalMessage getMessage();
}
