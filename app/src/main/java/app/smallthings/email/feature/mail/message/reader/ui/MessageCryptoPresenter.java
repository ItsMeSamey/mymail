package app.smallthings.email.legacy.ui.messageview;


import android.app.Activity;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.IntentSender;
import android.content.pm.PackageManager.NameNotFoundException;
import android.graphics.drawable.Drawable;
import android.os.Parcelable;
import androidx.annotation.Nullable;
import android.text.TextUtils;
import app.smallthings.email.legacy.mailstore.CryptoResultAnnotation;
import app.smallthings.email.legacy.mailstore.MessageViewInfo;
import app.smallthings.email.legacy.view.MessageCryptoDisplayStatus;
import app.smallthings.email.legacy.view.ReaderSecurity;
import app.smallthings.email.core.android.account.LegacyAccount;
import app.smallthings.email.legacy.logging.Log;


@SuppressWarnings("WeakerAccess")
public class MessageCryptoPresenter {
    private static final String TAG = "MessageCryptoPresenter";

    public static final int REQUEST_CODE_UNKNOWN_KEY = 123;
    public static final int REQUEST_CODE_SECURITY_WARNING = 124;


    // injected state
    private final MessageCryptoMvpView messageCryptoMvpView;


    // transient state
    private CryptoResultAnnotation cryptoResultAnnotation;
    private boolean reloadOnResumeWithoutRecreateFlag;


    public MessageCryptoPresenter(MessageCryptoMvpView messageCryptoMvpView) {
        this.messageCryptoMvpView = messageCryptoMvpView;
    }

    public CryptoResultAnnotation getCryptoResultAnnotation() {
        return cryptoResultAnnotation;
    }

    public void onResume() {
        if (reloadOnResumeWithoutRecreateFlag) dispatch(0, false);
    }

    public boolean maybeHandleShowMessage(MessageTopView messageView, LegacyAccount account, MessageViewInfo messageViewInfo) {
        this.cryptoResultAnnotation = messageViewInfo.cryptoResultAnnotation;

        MessageCryptoDisplayStatus displayStatus =
                MessageCryptoDisplayStatus.fromResultAnnotation(messageViewInfo.cryptoResultAnnotation);
        if (displayStatus == MessageCryptoDisplayStatus.DISABLED) {
            return false;
        }

        messageView.getMessageHeaderView().setCryptoStatus(displayStatus);

        MessageCryptoDisplayStatus.Panel panel = displayStatus.getPanel();
        switch (panel) {
            case MESSAGE -> messageView.showMessage(account, messageViewInfo);
            case MISSING_PROVIDER -> messageView.showCryptoProviderNotConfigured(messageViewInfo);
            case CANCELLED, INCOMPLETE, ERROR -> messageView.showCryptoPanel(messageViewInfo, panel,
                    getOpenPgpApiProviderIcon(messageView.getContext(), account.getOpenPgpProvider()));
            case LOADING -> throw new IllegalStateException("Displaying message while in loading state!");
            default -> throw new AssertionError(panel);
        }

        return true;
    }

    @SuppressWarnings("UnusedParameters") // for consistency with Activity.onActivityResult
    public void onActivityResult(int requestCode, int resultCode, Intent data) {
        int event = switch (requestCode) {
            case REQUEST_CODE_UNKNOWN_KEY -> 2;
            case REQUEST_CODE_SECURITY_WARNING -> 3;
            default -> throw new IllegalStateException("got an activity result that wasn't meant for us. this is a bug!");
        };
        dispatch(event, resultCode == Activity.RESULT_OK);
    }

    private void dispatch(int event, boolean success) {
        int plan = ReaderSecurity.INSTANCE.interaction(reloadOnResumeWithoutRecreateFlag, event, success);
        if (plan < 0) throw new AssertionError(event);
        reloadOnResumeWithoutRecreateFlag = (plan & 0x100) != 0;
        switch (plan & 0xff) {
            case 0 -> { }
            case 1 -> messageCryptoMvpView.restartMessageCryptoProcessing();
            case 2 -> messageCryptoMvpView.redisplayMessage();
            case 3 -> messageCryptoMvpView.showCryptoConfigDialog();
            default -> throw new AssertionError(plan);
        }
    }

    void onClickSearchKey() {
        launch(cryptoResultAnnotation.getOpenPgpSigningKeyIntentIfAny(), REQUEST_CODE_UNKNOWN_KEY);
    }

    public void onClickRetryCryptoOperation() {
        messageCryptoMvpView.restartMessageCryptoProcessing();
    }

    public void onClickShowCryptoWarningDetails() {
        launch(cryptoResultAnnotation.getOpenPgpInsecureWarningPendingIntent(), REQUEST_CODE_SECURITY_WARNING);
    }

    private void launch(@Nullable PendingIntent intent, int requestCode) {
        if (intent == null) return;
        try {
            messageCryptoMvpView.startPendingIntentForCryptoPresenter(intent.getIntentSender(), requestCode);
        } catch (IntentSender.SendIntentException e) {
            Log.e(TAG, e, "SendIntentException");
        }
    }

    public Parcelable getDecryptionResultForReply() {
        if (cryptoResultAnnotation != null && cryptoResultAnnotation.isOpenPgpResult()) {
            return cryptoResultAnnotation.getOpenPgpDecryptionResult();
        }
        return null;
    }

    @Nullable
    private static Drawable getOpenPgpApiProviderIcon(Context context, String openPgpProvider) {
        try {
            if (TextUtils.isEmpty(openPgpProvider)) {
                return null;
            }
            return context.getPackageManager().getApplicationIcon(openPgpProvider);
        } catch (NameNotFoundException e) {
            return null;
        }
    }

    public void onClickConfigureProvider() {
        dispatch(1, false);
    }

    public interface MessageCryptoMvpView {
        void redisplayMessage();
        void restartMessageCryptoProcessing();

        void startPendingIntentForCryptoPresenter(IntentSender intentSender, Integer requestCode)
            throws IntentSender.SendIntentException;

        void showCryptoConfigDialog();
    }
}
