package app.smallthings.email.legacy.activity.compose;

import androidx.annotation.IdRes;
import app.smallthings.email.legacy.ui.compose.NativeCryptoPrompt;

public class PgpSignOnlyDialog extends NativeCryptoDialogFragment {
    public static final String ARG_FIRST_TIME = "first_time";

    public PgpSignOnlyDialog() { super(NativeCryptoPrompt.SIGN_ONLY); }

    public static PgpSignOnlyDialog newInstance(boolean firstTime, @IdRes int showcaseView) {
        PgpSignOnlyDialog dialog = new PgpSignOnlyDialog();
        dialog.setArguments(specialArguments(showcaseView, firstTime));
        return dialog;
    }

    public interface OnOpenPgpSignOnlyChangeListener {
        void onOpenPgpSignOnlyChange(boolean enabled);
    }
}
