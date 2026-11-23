package app.smallthings.email.legacy.activity.compose;


import android.app.Dialog;
import android.os.Bundle;

import androidx.annotation.IdRes;
import app.smallthings.email.legacy.ui.R;
import app.smallthings.email.legacy.ui.compose.NativeCryptoPrompt;


public class PgpEncryptDescriptionDialog extends NativeCryptoDialogFragment {
    public static PgpEncryptDescriptionDialog newInstance(@IdRes int showcaseView) {
        PgpEncryptDescriptionDialog dialog = new PgpEncryptDescriptionDialog();

        Bundle args = new Bundle();
        args.putInt(ARG_HIGHLIGHT_VIEW, showcaseView);
        dialog.setArguments(args);

        return dialog;
    }

    @Override
    public Dialog onCreateDialog(Bundle savedInstanceState) {
        return createNativeCryptoDialog(NativeCryptoPrompt.ENCRYPTION_DESCRIPTION,
                R.string.openpgp_sign_only_ok, (dialog, which) -> dialog.dismiss(), 0, null);
    }
}
