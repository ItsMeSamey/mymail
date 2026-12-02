package app.smallthings.email.legacy.fragment;


import android.app.Activity;
import android.app.Dialog;
import android.content.DialogInterface;
import android.os.Bundle;
import androidx.fragment.app.DialogFragment;

import app.smallthings.email.legacy.controller.MessagingController;
import app.smallthings.email.compat.legacy.message.controller.MessagingListener;
import app.smallthings.email.compat.legacy.message.controller.SimpleMessagingListener;


public class AttachmentDownloadDialogFragment extends DialogFragment {
    private static final String ARG_SIZE = "size";
    private static final String ARG_MESSAGE = "message";


    private MessagingListener messagingListener;
    private MessagingController messagingController;
    private NativeLegacyDialogSheet nativeSheet;
    private boolean viewDestroyed;
    private boolean cancelDelivered;


    public static AttachmentDownloadDialogFragment newInstance(long size, String message) {
        AttachmentDownloadDialogFragment fragment = new AttachmentDownloadDialogFragment();

        Bundle args = new Bundle();
        args.putLong(ARG_SIZE, size);
        args.putString(ARG_MESSAGE, message);
        fragment.setArguments(args);

        return fragment;
    }

    @Override
    public Dialog onCreateDialog(Bundle savedInstanceState) {
        Bundle args = getArguments();
        long size = args.getLong(ARG_SIZE);
        String message = args.getString(ARG_MESSAGE);

        final SizeUnit sizeUnit = SizeUnit.getAppropriateFor(size);

        viewDestroyed = false;
        cancelDelivered = false;
        final NativeLegacyDialogSheet sheet = NativeLegacyDialogSheet.progress(
                requireActivity().getWindow().getDecorView(), message,
                sizeUnit.valueInSizeUnit(size), sizeUnit.shortName,
                () -> {
                    Dialog dialog = nativeSheet.getDialog();
                    onCancel(dialog);
                    dialog.dismiss();
                });
        nativeSheet = sheet;

        messagingListener = new SimpleMessagingListener() {
            @Override
            public void updateProgress(int progress) {
                sheet.setProgress(sizeUnit.valueInSizeUnit(progress));
            }
        };

        messagingController = MessagingController.getInstance();
        messagingController.addListener(messagingListener);

        return sheet.getDialog();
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
        if (messagingController != null && messagingListener != null) {
            messagingController.removeListener(messagingListener);
        }
        messagingListener = null;
        messagingController = null;
        super.onDestroyView();
    }

    @Override
    public void onCancel(DialogInterface dialog) {
        if (viewDestroyed || cancelDelivered) return;
        cancelDelivered = true;
        Activity activity = getActivity();
        if (activity != null && activity instanceof AttachmentDownloadCancelListener) {
            AttachmentDownloadCancelListener listener = (AttachmentDownloadCancelListener) activity;
            listener.onProgressCancel(this);
        }

        super.onCancel(dialog);
    }


    private enum SizeUnit {
        BYTE("B", 1L),
        KIBIBYTE("KiB", 1024L),
        MEBIBYTE("MiB", 1024L * 1024L),
        GIBIBYTE("GiB", 1024L * 1024L * 1024L),
        TEBIBYTE("TiB", 1024L * 1024L * 1024L * 1024L),
        PEBIBYTE("PiB", 1024L * 1024L * 1024L * 1024L * 1024L);

        public final String shortName;
        public final long size;


        static SizeUnit getAppropriateFor(long value) {
            for (SizeUnit sizeUnit : values()) {
                if (value < 1024L * 10L * sizeUnit.size) {
                    return sizeUnit;
                }
            }
            return SizeUnit.BYTE;
        }


        SizeUnit(String shortName, long size) {
            this.shortName = shortName;
            this.size = size;
        }

        int valueInSizeUnit(long value) {
            return (int) (value / size);
        }
    }

    public interface AttachmentDownloadCancelListener {
        void onProgressCancel(AttachmentDownloadDialogFragment fragment);
    }
}
