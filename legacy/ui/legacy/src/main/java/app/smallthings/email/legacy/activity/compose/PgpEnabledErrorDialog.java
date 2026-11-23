package app.smallthings.email.legacy.activity.compose;


import android.app.Activity;
import android.app.Dialog;
import android.os.Bundle;

import androidx.annotation.IdRes;
import app.smallthings.email.legacy.ui.R;
import app.smallthings.email.legacy.ui.compose.NativeCryptoPrompt;


public class PgpEnabledErrorDialog extends NativeCryptoDialogFragment {
    private static final String ARG_IS_GOTIT = "is_gotit";

    public static PgpEnabledErrorDialog newInstance(boolean isGotItDialog, @IdRes int showcaseView) {
        PgpEnabledErrorDialog dialog = new PgpEnabledErrorDialog();

        Bundle args = new Bundle();
        args.putInt(ARG_HIGHLIGHT_VIEW, showcaseView);
        args.putBoolean(ARG_IS_GOTIT, isGotItDialog);
        dialog.setArguments(args);

        return dialog;
    }

    @Override
    public Dialog onCreateDialog(Bundle savedInstanceState) {
        boolean isGotItDialog = getArguments().getBoolean(ARG_IS_GOTIT);
        return createNativeCryptoDialog(NativeCryptoPrompt.ENABLED_ERROR,
                R.string.openpgp_enabled_error_disable, (dialog, which) -> {
                    Activity activity = getActivity();
                    if (activity == null) return;
                    ((OnOpenPgpDisableListener) activity).onOpenPgpClickDisable();
                    dialog.dismiss();
                },
                isGotItDialog ? R.string.openpgp_enabled_error_gotit : R.string.openpgp_enabled_error_back,
                (dialog, which) -> dialog.dismiss());
    }

    public interface OnOpenPgpDisableListener {
        void onOpenPgpClickDisable();
    }
}
