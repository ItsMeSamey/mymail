package app.smallthings.email.legacy.ui.crypto;


import android.content.IntentSender;
import android.content.IntentSender.SendIntentException;

import app.smallthings.email.legacy.mailstore.MessageCryptoAnnotations;


public interface MessageCryptoCallback {
    void onCryptoHelperProgress(int current, int max);
    void onCryptoOperationsFinished(MessageCryptoAnnotations annotations);
    boolean startPendingIntentForCryptoHelper(IntentSender intentSender, int requestCode) throws SendIntentException;
    void onCryptoInteractionLaunchFailed();
}
