package app.smallthings.email.legacy.fragment;


import android.app.Activity;
import android.app.Dialog;
import android.content.DialogInterface;
import android.content.DialogInterface.OnCancelListener;
import android.content.DialogInterface.OnClickListener;
import android.os.Bundle;

import androidx.fragment.app.DialogFragment;
import app.smallthings.email.core.ui.dialog.NativeSheetEdge;
import app.smallthings.email.legacy.logging.Log;

public class ConfirmationDialogFragment extends DialogFragment implements OnClickListener,
        OnCancelListener {
    private ConfirmationDialogFragmentListener mListener;
    private NativeLegacyDialogSheet nativeSheet;
    private boolean viewDestroyed;
    private boolean decisionDelivered;

    private static final String ARG_DIALOG_ID = "dialog_id";
    private static final String ARG_ENTRY_EDGE = "entry_edge";
    private static final String ARG_TITLE = "title";
    private static final String ARG_MESSAGE = "message";
    private static final String ARG_DESTRUCTIVE = "destructive";
    private static final String ARG_CONFIRM_TEXT = "confirm";
    private static final String ARG_CANCEL_TEXT = "cancel";
    private static final String TAG = "ConfirmationDialogFragment";


    public static ConfirmationDialogFragment newInstance(int dialogId, String title, String message,
            String confirmText, String cancelText) {
        ConfirmationDialogFragment fragment = new ConfirmationDialogFragment();

        Bundle args = new Bundle();
        args.putInt(ARG_DIALOG_ID, dialogId);
        args.putString(ARG_TITLE, title);
        args.putString(ARG_MESSAGE, message);
        args.putString(ARG_CONFIRM_TEXT, confirmText);
        args.putString(ARG_CANCEL_TEXT, cancelText);
        fragment.setArguments(args);

        return fragment;
    }

    public static ConfirmationDialogFragment newDestructiveInstance(int dialogId, String title, String message,
            String confirmText, String cancelText) {
        ConfirmationDialogFragment fragment = newInstance(dialogId, title, message, confirmText, cancelText);
        fragment.requireArguments().putBoolean(ARG_DESTRUCTIVE, true);
        return fragment;
    }

    public static ConfirmationDialogFragment newInstance(int dialogId, String title, String message,
            String cancelText) {
        return newInstance(dialogId, title, message, null, cancelText);
    }


    public void setEntryEdge(NativeSheetEdge edge) {
        requireArguments().putString(ARG_ENTRY_EDGE, edge.name());
    }

    private NativeSheetEdge entryEdge() {
        String value = requireArguments().getString(ARG_ENTRY_EDGE);
        if (value != null) {
            try { return NativeSheetEdge.valueOf(value); } catch (IllegalArgumentException ignored) { }
        }
        return NativeSheetEdge.BOTTOM;
    }

    public interface ConfirmationDialogFragmentListener {

        void doPositiveClick(int dialogId);

        default void doPositiveClick(int dialogId, Bundle arguments) {
            doPositiveClick(dialogId);
        }
        void doNegativeClick(int dialogId);

        default void doNegativeClick(int dialogId, Bundle arguments) {
            doNegativeClick(dialogId);
        }

        void dialogCancelled(int dialogId);

        default void dialogCancelled(int dialogId, Bundle arguments) {
            dialogCancelled(dialogId);
        }
    }


    @Override
    public Dialog onCreateDialog(Bundle savedInstanceState) {
        Bundle args = getArguments();
        String title = args.getString(ARG_TITLE);
        String message = args.getString(ARG_MESSAGE);
        String confirmText = args.getString(ARG_CONFIRM_TEXT);
        String cancelText = args.getString(ARG_CANCEL_TEXT);

        if (cancelText == null) {
            throw new RuntimeException("Set at least cancelText!");
        }
        viewDestroyed = false;
        decisionDelivered = false;
        nativeSheet = NativeLegacyDialogSheet.confirmation(
                requireActivity(), title, message, confirmText, cancelText, args.getBoolean(ARG_DESTRUCTIVE),
                which -> {
                    Dialog dialog = nativeSheet.getDialog();
                    onClick(dialog, which);
                    dialog.dismiss();
                },
                () -> {
                    Dialog dialog = nativeSheet.getDialog();
                    onCancel(dialog);
                    dialog.dismiss();
                }, entryEdge());
        return nativeSheet.getDialog();
    }

    @Override
    public void onStart() {
        super.onStart();
        if (nativeSheet != null) nativeSheet.rebindEnvironment();
    }

    @Override
    public void onResume() {
        super.onResume();
        if (nativeSheet != null) nativeSheet.setOwnerResumed(true);
    }

    @Override
    public void onPause() {
        if (nativeSheet != null) nativeSheet.setOwnerResumed(false);
        super.onPause();
    }

    @Override
    public void onDestroyView() {
        viewDestroyed = true;
        if (nativeSheet != null) {
            nativeSheet.close();
            nativeSheet = null;
        }
        super.onDestroyView();
    }

    @Override
    public void onClick(DialogInterface dialog, int which) {
        if (viewDestroyed || decisionDelivered) return;
        if (which != DialogInterface.BUTTON_POSITIVE && which != DialogInterface.BUTTON_NEGATIVE &&
                which != DialogInterface.BUTTON_NEUTRAL) return;
        decisionDelivered = true;
        switch (which) {
            case DialogInterface.BUTTON_POSITIVE: {
                getListener().doPositiveClick(getDialogId(), requireArguments());
                break;
            }
            case DialogInterface.BUTTON_NEGATIVE: {
                getListener().doNegativeClick(getDialogId(), requireArguments());
                break;
            }
            case DialogInterface.BUTTON_NEUTRAL: {
                getListener().doNegativeClick(getDialogId(), requireArguments());
                break;
            }
        }
    }

    @Override
    public void onCancel(DialogInterface dialog) {
        if (viewDestroyed || decisionDelivered) return;
        decisionDelivered = true;
        super.onCancel(dialog);
        getListener().dialogCancelled(getDialogId(), requireArguments());
    }

    private int getDialogId() {
        return getArguments().getInt(ARG_DIALOG_ID);
    }

    @Override
    public void onAttach(Activity activity) {
        super.onAttach(activity);
        try {
            mListener = (ConfirmationDialogFragmentListener) activity;
        } catch (ClassCastException e) {
            Log.d(TAG, "%s did not implement ConfirmationDialogFragmentListener", activity);
        }
    }

    private ConfirmationDialogFragmentListener getListener() {
        if (mListener != null) {
            return mListener;
        }

        // fallback to getTargetFragment...
        try {
            return (ConfirmationDialogFragmentListener) getTargetFragment();
        } catch (ClassCastException e) {
            throw new ClassCastException(getTargetFragment().getClass() +
                    " must implement ConfirmationDialogFragmentListener");
        }
    }
}
