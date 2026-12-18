package app.smallthings.email.legacy.activity.compose;

import androidx.annotation.IdRes;
import app.smallthings.email.legacy.ui.compose.NativeCryptoPrompt;

public class PgpEncryptDescriptionDialog extends NativeCryptoDialogFragment {
    public PgpEncryptDescriptionDialog() { super(NativeCryptoPrompt.ENCRYPTION_DESCRIPTION); }

    public static PgpEncryptDescriptionDialog newInstance(@IdRes int showcaseView) {
        PgpEncryptDescriptionDialog dialog = new PgpEncryptDescriptionDialog();
        dialog.setArguments(highlightArguments(showcaseView));
        return dialog;
    }
}
