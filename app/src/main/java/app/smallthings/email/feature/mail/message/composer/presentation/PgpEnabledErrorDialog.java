package app.smallthings.email.legacy.activity.compose;

import androidx.annotation.IdRes;
import app.smallthings.email.legacy.ui.compose.NativeCryptoPrompt;

public class PgpEnabledErrorDialog extends NativeCryptoDialogFragment {
    public PgpEnabledErrorDialog() { super(NativeCryptoPrompt.ENABLED_ERROR); }

    public static PgpEnabledErrorDialog newInstance(boolean isGotItDialog, @IdRes int showcaseView) {
        PgpEnabledErrorDialog dialog = new PgpEnabledErrorDialog();
        dialog.setArguments(errorArguments(showcaseView, isGotItDialog));
        return dialog;
    }

    public interface OnOpenPgpDisableListener {
        void onOpenPgpClickDisable();
    }
}
