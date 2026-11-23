package app.smallthings.email.legacy.activity.compose;


import android.app.Activity;
import android.app.Dialog;
import android.os.Bundle;

import androidx.annotation.IdRes;
import app.smallthings.email.legacy.ui.R;
import app.smallthings.email.legacy.ui.compose.NativeCryptoPrompt;


public class PgpSignOnlyDialog extends NativeCryptoDialogFragment {
    public static final String ARG_FIRST_TIME = "first_time";


    public static PgpSignOnlyDialog newInstance(boolean firstTime, @IdRes int showcaseView) {
        PgpSignOnlyDialog dialog = new PgpSignOnlyDialog();

        Bundle args = new Bundle();
        args.putInt(ARG_FIRST_TIME, firstTime ? 1 : 0);
        args.putInt(ARG_HIGHLIGHT_VIEW, showcaseView);
        dialog.setArguments(args);

        return dialog;
    }

    @Override
    public Dialog onCreateDialog(Bundle savedInstanceState) {
        if (getArguments().getInt(ARG_FIRST_TIME) != 0) {
            return createNativeCryptoDialog(NativeCryptoPrompt.SIGN_ONLY,
                    R.string.openpgp_sign_only_ok, (dialog, which) -> dialog.dismiss(), 0, null);
        }
        return createNativeCryptoDialog(NativeCryptoPrompt.SIGN_ONLY,
                R.string.openpgp_sign_only_disable, (dialog, which) -> {
                    Activity activity = getActivity();
                    if (activity == null) return;
                    ((OnOpenPgpSignOnlyChangeListener) activity).onOpenPgpSignOnlyChange(false);
                    dialog.dismiss();
                }, R.string.openpgp_sign_only_keep_enabled, (dialog, which) -> dialog.dismiss());
    }

    public interface OnOpenPgpSignOnlyChangeListener {
        void onOpenPgpSignOnlyChange(boolean enabled);
    }

}
