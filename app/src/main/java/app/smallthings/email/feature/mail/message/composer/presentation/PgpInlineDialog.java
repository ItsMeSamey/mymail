package app.smallthings.email.legacy.activity.compose;

import androidx.annotation.IdRes;
import app.smallthings.email.legacy.ui.compose.NativeCryptoPrompt;

public class PgpInlineDialog extends NativeCryptoDialogFragment {
    public static final String ARG_FIRST_TIME = "first_time";

    public PgpInlineDialog() { super(NativeCryptoPrompt.INLINE); }

    public static PgpInlineDialog newInstance(boolean firstTime, @IdRes int showcaseView) {
        PgpInlineDialog dialog = new PgpInlineDialog();
        dialog.setArguments(specialArguments(showcaseView, firstTime));
        return dialog;
    }

    public interface OnOpenPgpInlineChangeListener {
        void onOpenPgpInlineChange(boolean enabled);
    }
}
