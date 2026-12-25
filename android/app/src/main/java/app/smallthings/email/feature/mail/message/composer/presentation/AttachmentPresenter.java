package app.smallthings.email.legacy.activity.compose;


import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import android.app.Activity;
import android.content.ClipData;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;

import androidx.core.os.BundleCompat;
import androidx.loader.app.LoaderManager;
import androidx.loader.content.Loader;
import app.smallthings.email.backend.ComposerNavigation;
import app.smallthings.email.backend.MailNativeLibrary;
import app.smallthings.email.legacy.activity.compose.ComposeCryptoStatus.AttachErrorState;
import app.smallthings.email.legacy.activity.loader.AttachmentContentLoader;
import app.smallthings.email.legacy.activity.loader.AttachmentInfoLoader;
import app.smallthings.email.legacy.activity.misc.Attachment;
import app.smallthings.email.legacy.activity.misc.InlineAttachment;
import app.smallthings.email.compat.legacy.message.controller.MessageReference;
import app.smallthings.email.core.common.exception.MessagingException;
import app.smallthings.email.legacy.mailstore.AttachmentViewInfo;
import app.smallthings.email.legacy.mailstore.LocalMessage;
import app.smallthings.email.legacy.mailstore.MessageViewInfo;
import app.smallthings.email.legacy.message.Attachment.LoadingState;
import app.smallthings.email.legacy.provider.RawMessageProvider;


public class AttachmentPresenter {
    static { MailNativeLibrary.INSTANCE.load(); }
    // Wire tags only; the Bundle still uses the original enum names.
    private static final WaitingAction[] WAITING = WaitingAction.values();
    private static final CompleteMessageDownload[] DOWNLOADS = CompleteMessageDownload.values();
    private static final int PARTS = 4, DOWNLOAD_FAILED = 5, CANCEL = 6, HANDLER_TICK = 7;
    private static final int SNAPSHOT = 8, RESTORE = 9, INLINE_STATE = 10, RESTORE_DONE = 11, ACTIVITY_RESUME = 12;
    private static final int ARM_HANDLER = 13, POST_REJECTED = 14, DIALOG_CANCEL = 15, REMOVED = 16;
    private static final int STATE_MASK = 0x180f;
    private static final int READY = 16, SHOW = 32, DISMISS = 64, WARN = 128;
    private static final int DOWNLOAD = 256, POST = 512, START_HANDLER = 8192, LOAD_FAILED = 16384;
    private static native int transitionV2(int state, int event, int value, boolean loading,
            boolean failed, boolean available, boolean incomplete);

    private static final String STATE_KEY_ATTACHMENTS = "app.smallthings.email.legacy.activity.MessageCompose.attachments";
    private static final String STATE_KEY_INLINE_ATTACHMENTS = "inlineAttachments";
    private static final String STATE_KEY_INLINE_CONTENT_ID = "inlineContentId";
    private static final String STATE_KEY_WAITING_FOR_ATTACHMENTS = "waitingForAttachments";
    private static final String STATE_KEY_NEXT_LOADER_ID = "nextLoaderId";
    private static final String STATE_KEY_COMPLETE_MESSAGE_DOWNLOAD = "completeMessageDownload";

    private static final String LOADER_ARG_ATTACHMENT = "attachment";
    // Native returns only closed loader plans. Keep URI, object identity, callbacks
    // and the persisted Android offset in this adapter.
    private static final int NO_LOADER = 0, METADATA_LOADER = 1;
    private static final int IGNORE_RESULT = 0, FAIL_RESULT = 1;
    private static native long loaderStep(int offset, int firstId);
    private static native boolean loaderRestorable(int id);
    private static native int loaderRoute(int stage, boolean restoringInline);
    private static native int loaderResult(boolean metadata, int currentStage, int resultStage);
    public static final int REQUEST_CODE_ATTACHMENT_URI = 1;


    // injected state
    private final Context context;
    private final AttachmentMvpView attachmentMvpView;
    private final LoaderManager loaderManager;
    private final AttachmentsChangedListener listener;

    // persistent state
    private final LinkedHashMap<Uri, Attachment> attachments;
    private final LinkedHashMap<Uri, InlineAttachment> inlineAttachments;
    private int nextLoaderId = 0;
    private int transferState;
    private final HashSet<Uri> failedAttachmentUris = new HashSet<>();


    public AttachmentPresenter(Context context, AttachmentMvpView attachmentMvpView, LoaderManager loaderManager,
                               AttachmentsChangedListener listener) {
        this.context = context;
        this.attachmentMvpView = attachmentMvpView;
        this.loaderManager = loaderManager;
        this.listener = listener;

        attachments = new LinkedHashMap<>();
        inlineAttachments = new LinkedHashMap<>();
    }

    public void onSaveInstanceState(Bundle outState) {
        apply(SNAPSHOT, 0, false, false);
        outState.putParcelableArrayList("failedAttachmentUris", new ArrayList<>(failedAttachmentUris));
        outState.putString(STATE_KEY_WAITING_FOR_ATTACHMENTS, WAITING[transferState & 3].name());
        outState.putParcelableArrayList(STATE_KEY_ATTACHMENTS, createAttachmentList());
        ArrayList<Bundle> inlineState = new ArrayList<>();
        for (InlineAttachment inline : inlineAttachments.values()) {
            Bundle entry = new Bundle();
            entry.putString(STATE_KEY_INLINE_CONTENT_ID, inline.getContentId());
            entry.putParcelable(LOADER_ARG_ATTACHMENT, inline.getAttachment());
            inlineState.add(entry);
        }
        outState.putParcelableArrayList(STATE_KEY_INLINE_ATTACHMENTS, inlineState);
        outState.putInt(STATE_KEY_NEXT_LOADER_ID, nextLoaderId);
        outState.putString(STATE_KEY_COMPLETE_MESSAGE_DOWNLOAD, DOWNLOADS[(transferState >>> 2) & 3].name());
    }

    public void onRestoreInstanceState(Bundle savedInstanceState) {
        ArrayList<Uri> failed = savedInstanceState.getParcelableArrayList("failedAttachmentUris");
        if (failed != null) failedAttachmentUris.addAll(failed);
        WaitingAction waiting = WaitingAction.valueOf(
                savedInstanceState.getString(STATE_KEY_WAITING_FOR_ATTACHMENTS));
        nextLoaderId = savedInstanceState.getInt(STATE_KEY_NEXT_LOADER_ID);
        CompleteMessageDownload download = CompleteMessageDownload.valueOf(savedInstanceState.getString(
                STATE_KEY_COMPLETE_MESSAGE_DOWNLOAD, CompleteMessageDownload.NONE.name()));

        apply(RESTORE, waiting.ordinal() | (download.ordinal() << 2), false, false);

        ArrayList<Attachment> attachmentList = savedInstanceState.getParcelableArrayList(STATE_KEY_ATTACHMENTS);
        // noinspection ConstantConditions, we know this is set in onSaveInstanceState
        HashSet<Integer> restored = new HashSet<>();
        for (Attachment saved : attachmentList) {
            Attachment attachment = restoreSlot(saved, restored);
            attachments.put(attachment.uri, attachment);
            attachmentMvpView.addAttachmentView(attachment);
        }

        ArrayList<Bundle> inlineState = savedInstanceState.getParcelableArrayList(STATE_KEY_INLINE_ATTACHMENTS);
        apply(INLINE_STATE, inlineState != null ? 1 : 0, false, false);
        if (inlineState != null) {
            for (Bundle entry : inlineState) {
                Attachment attachment = BundleCompat.getParcelable(entry, LOADER_ARG_ATTACHMENT, Attachment.class);
                String contentId = entry.getString(STATE_KEY_INLINE_CONTENT_ID);
                if (attachment != null && contentId != null) {
                    inlineAttachments.put(attachment.uri, new InlineAttachment(contentId, restoreSlot(attachment, restored)));
                }
            }
        }

        // Publish the remapped rows before any retained loader can redeliver synchronously.
        for (Attachment attachment : new ArrayList<>(attachments.values())) resumeCopy(attachment, false);
        for (InlineAttachment inline : new ArrayList<>(inlineAttachments.values())) resumeCopy(inline.getAttachment(), true);

        apply(RESTORE_DONE, 0, false, false);
    }

    public boolean checkOkForSendingOrDraftSaving(WaitingAction waitingAction) {
        return dispatch(waitingAction.ordinal(), false, false);
    }

    public boolean deferImplicitSaveIfNeeded() {
        return checkOkForSendingOrDraftSaving(WaitingAction.IMPLICIT_SAVE);
    }

    private boolean dispatch(int event, boolean available, boolean incomplete) {
        return apply(event, 0, available, incomplete);
    }

    private boolean apply(int event, int value, boolean available, boolean incomplete) {
        int plan = transitionV2(transferState, event, value,
                (event < PARTS || event == HANDLER_TICK) && hasLoadingAttachments(),
                !failedAttachmentUris.isEmpty(), available, incomplete);
        if (plan < 0) throw new IllegalStateException("Invalid attachment event");
        // Effects can synchronously reenter; publish this receipt first.
        transferState = plan & STATE_MASK;
        if ((plan & DISMISS) != 0) attachmentMvpView.dismissWaitingForAttachmentDialog();
        if ((plan & LOAD_FAILED) != 0) attachmentMvpView.showAttachmentLoadFailure();
        if ((plan & WARN) != 0) attachmentMvpView.showMissingAttachmentsPartialMessageWarning();
        if ((plan & START_HANDLER) != 0 && !main.post(this::performStalledAction)) {
            apply(POST_REJECTED, 0, false, false);
        }
        if ((plan & DOWNLOAD) != 0) attachmentMvpView.downloadCompleteMessage();
        if ((plan & SHOW) != 0 && (transferState & 3) == (plan & 3)) {
            attachmentMvpView.showWaitingForAttachmentDialog(WAITING[plan & 3]);
        }
        if ((plan & POST) != 0) postPerformStalledAction();
        switch (WAITING[(plan >>> 16) & 3]) {
            case SEND -> attachmentMvpView.performSendAfterChecks();
            case SAVE -> attachmentMvpView.performSaveAfterChecks(true);
            case IMPLICIT_SAVE -> attachmentMvpView.performSaveAfterChecks(false);
            case NONE -> {}
        }
        return (plan & READY) == 0;
    }

    private boolean hasLoadingAttachments() {
        for (Attachment attachment : attachments.values()) {
            if (attachment.getState() != LoadingState.COMPLETE) return true;
        }
        for (InlineAttachment inline : inlineAttachments.values()) {
            if (inline.getAttachment().getState() != LoadingState.COMPLETE) return true;
        }
        return false;
    }

    /** Same non-inline collection as createAttachmentList(), without a snapshot allocation. */
    public boolean hasVisibleAttachments() {
        return !attachments.isEmpty();
    }

    public ArrayList<Attachment> createAttachmentList() {
        return new ArrayList<>(attachments.values());
    }

    public List<app.smallthings.email.legacy.message.Attachment> getAttachments() {
        return new ArrayList<>(attachments.values());
    }

    public Map<String, app.smallthings.email.legacy.message.Attachment> getInlineAttachments() {
        Map<String, app.smallthings.email.legacy.message.Attachment> result = new LinkedHashMap<>();
        for (InlineAttachment attachment : inlineAttachments.values()) {
            result.put(attachment.getContentId(), attachment.getAttachment());
        }
        return result;
    }

    public void onClickAddAttachment(RecipientPresenter recipientPresenter) {
        ComposeCryptoStatus currentCachedCryptoStatus = recipientPresenter.getCurrentCachedCryptoStatus();
        if (currentCachedCryptoStatus == null) {
            return;
        }

        AttachErrorState maybeAttachErrorState = currentCachedCryptoStatus.getAttachErrorStateOrNull();
        if (maybeAttachErrorState != null) {
            recipientPresenter.showPgpAttachError(maybeAttachErrorState);
            return;
        }

        attachmentMvpView.showPickAttachmentDialog(REQUEST_CODE_ATTACHMENT_URI);
    }

    private void addExternalAttachment(Uri uri) {
        addExternalAttachment(uri, null);
    }

    public void addExternalAttachment(Uri uri, String contentType) {
        addAttachment(uri, contentType, false, false);
    }

    private void addAvailablePart(AttachmentViewInfo part) {
        Attachment attachment = Attachment.createAttachment(part.internalUri, getNextFreeLoaderId(),
                part.mimeType, true, true).deriveWithMetadataLoaded(part.mimeType, part.displayName, part.size);
        if (part.inlineAttachment) {
            inlineAttachments.put(attachment.uri, new InlineAttachment(part.part.getContentId(), attachment));
            initPart(attachment, true);
        } else {
            addAttachmentAndStartLoader(attachment);
        }
    }

    // A legacy bundle can name a source/recipient slot. Never attach to, or
    // later remove, an unrelated loader just because its integer ID matches.
    private Attachment restoreSlot(Attachment saved, HashSet<Integer> restored) {
        int id = saved.loaderId;
        if (loaderRestorable(id) && !restored.contains(id)) {
            Loader<?> active = loaderManager.getLoader(id);
            if (active == null || owns(active, saved)) {
                restored.add(id);
                return saved;
            }
        }
        int replacement = getNextFreeLoaderId();
        restored.add(replacement);
        return saved.withLoaderId(replacement);
    }

    private static boolean owns(Loader<?> loader, Attachment attachment) {
        return (loader instanceof AttachmentInfoLoader info && info.matches(attachment)) ||
                (loader instanceof AttachmentContentLoader content && content.matches(attachment));
    }

    private void addInternalAttachment(Uri uri, String contentType, boolean allowMessageType) {
        addAttachment(uri, contentType, allowMessageType, true);
    }

    private void addAttachment(Uri uri, String contentType, boolean allowMessageType, boolean internalAttachment) {
        if (attachments.containsKey(uri)) {
            return;
        }

        int loaderId = getNextFreeLoaderId();
        Attachment attachment = Attachment.createAttachment(uri, loaderId, contentType, allowMessageType, internalAttachment);

        addAttachmentAndStartLoader(attachment);
    }

    public boolean loadAllAvailableAttachments(MessageViewInfo messageViewInfo) {
        boolean allPartsAvailable = true;

        for (AttachmentViewInfo attachmentViewInfo : messageViewInfo.attachments) {
            if (!attachmentViewInfo.isContentAvailable()) {
                allPartsAvailable = false;
                continue;
            }

            if (!isAlreadyAdded(attachmentViewInfo)) addAvailablePart(attachmentViewInfo);
        }

        return allPartsAvailable;
    }

    private boolean isAlreadyAdded(AttachmentViewInfo attachmentViewInfo) {
        return attachments.containsKey(attachmentViewInfo.internalUri) ||
                inlineAttachments.containsKey(attachmentViewInfo.internalUri);
    }

    /**
     * Loads the attachments of a draft that is being edited.
     *
     * <p>Unlike a message that is only displayed, an edited draft is written back to the server. Attachments whose
     * content was not downloaded are therefore not just missing from the screen, they are lost on the next save. So
     * the complete message is fetched once, mirroring what the message view offers through its download button.</p>
     */
    public void processDraftMessage(MessageViewInfo messageViewInfo) {
        boolean allPartsAvailable = loadAllAvailableAttachments(messageViewInfo);
        dispatch(PARTS, allPartsAvailable, messageViewInfo.isMessageIncomplete);
    }

    /**
     * Called when fetching the complete message of a draft failed, for example without a network connection.
     *
     * <p>Sending or saving now would drop the missing parts, so a waiting send or save is cancelled. The next attempt
     * to send or save tries the download again.</p>
     */
    public void onCompleteMessageDownloadFailed() {
        dispatch(DOWNLOAD_FAILED, false, false);
    }

    /**
     * Whether the draft being edited still lacks parts that were not downloaded. Saving it in this state would remove
     * those parts from the server.
     */
    public boolean hasMissingDraftParts() {
        return (transferState & 12) != 0;
    }

    public void processMessageToForward(MessageViewInfo messageViewInfo) {
        boolean isMissingParts = !loadAllAvailableAttachments(messageViewInfo);
        if (isMissingParts) {
            attachmentMvpView.showMissingAttachmentsPartialMessageWarning();
        }
    }

    public void processMessageToForwardAsAttachment(MessageViewInfo messageViewInfo) throws MessagingException {
        if (messageViewInfo.isMessageIncomplete) {
            attachmentMvpView.showMissingAttachmentsPartialMessageForwardWarning();
        } else {
            LocalMessage localMessage = (LocalMessage) messageViewInfo.message;
            MessageReference messageReference = localMessage.makeMessageReference();
            Uri rawMessageUri = RawMessageProvider.getRawMessageUri(messageReference);

            addInternalAttachment(rawMessageUri, "message/rfc822", true);
        }
    }

    private void addAttachmentAndStartLoader(Attachment attachment) {
        attachments.put(attachment.uri, attachment);
        listener.onAttachmentAdded();
        attachmentMvpView.addAttachmentView(attachment);
        initPart(attachment, false);
    }

    private void resumeCopy(Attachment attachment, boolean inline) {
        int route = loaderRoute(attachment.getState().ordinal(), inline);
        if (route != NO_LOADER) initPart(attachment, inline, route);
    }

    private void initPart(Attachment attachment, boolean inline) {
        initPart(attachment, inline, loaderRoute(attachment.getState().ordinal(), false));
    }

    private void initPart(Attachment attachment, boolean inline, int route) {
        InlineAttachment part = inline ? inlineAttachments.get(attachment.uri) : null;
        if (inline ? part == null || part.getAttachment() != attachment : attachments.get(attachment.uri) != attachment) return;
        Loader<?> active = loaderManager.getLoader(attachment.loaderId);
        if (active != null && !owns(active, attachment)) {
            if (inline) inlineAttachments.remove(attachment.uri);
            else attachmentMvpView.removeAttachmentView(attachments.remove(attachment.uri));
            onAttachmentLoadFailed(attachment.uri);
            return;
        }
        if (route == NO_LOADER) throw new IllegalStateException("Attachment must be pending");
        PartLoader callback = route == METADATA_LOADER ? mAttachmentInfoLoaderCallback :
                inline ? mInlineAttachmentContentLoaderCallback : mAttachmentContentLoaderCallback;
        Bundle bundle = new Bundle();
        bundle.putParcelable(LOADER_ARG_ATTACHMENT, attachment.uri);
        loaderManager.initLoader(attachment.loaderId, bundle, callback);
    }

    private int getNextFreeLoaderId() {
        int firstId = 0;
        for (long step; (step = loaderStep(nextLoaderId, firstId)) != -1;) {
            int id = (int) step;
            if (firstId == 0) firstId = id;
            nextLoaderId = (int) (step >>> 32);
            if (loaderManager.getLoader(id) == null && !hasAttachmentLoaderId(id)) return id;
        }
        throw new IllegalStateException("No attachment loader IDs available");
    }

    private boolean hasAttachmentLoaderId(int id) {
        for (Attachment attachment : attachments.values()) {
            if (attachment.loaderId == id) return true;
        }
        for (InlineAttachment inline : inlineAttachments.values()) {
            if (inline.getAttachment().loaderId == id) return true;
        }
        return false;
    }

    private final PartLoader mAttachmentInfoLoaderCallback = new PartLoader(false, true);
    private final PartLoader mAttachmentContentLoaderCallback = new PartLoader(false, false);
    private final PartLoader mInlineAttachmentContentLoaderCallback = new PartLoader(true, false);

    private final class PartLoader implements LoaderManager.LoaderCallbacks<Attachment> {
        private final boolean inline;
        private final boolean metadata;

        PartLoader(boolean inline, boolean metadata) {
            this.inline = inline;
            this.metadata = metadata;
        }

        @Override public Loader<Attachment> onCreateLoader(int id, Bundle args) {
            Uri uri = BundleCompat.getParcelable(args, LOADER_ARG_ATTACHMENT, Uri.class);
            Attachment source = inline ? inlineAttachments.get(uri).getAttachment() : attachments.get(uri);
            return metadata ? new AttachmentInfoLoader(context, source) : new AttachmentContentLoader(context, source);
        }

        @Override public void onLoadFinished(Loader<Attachment> loader, Attachment result) {
            Uri uri = result.uri;
            InlineAttachment part = inline ? inlineAttachments.get(uri) : null;
            if (inline && part == null) return;
            Attachment current = inline ? part.getAttachment() : attachments.get(uri);
            // A removed URI can be added again while the old callback is still queued.
            if (current == null || current.loaderId != result.loaderId) return;
            int delivery = loaderResult(metadata, current.getState().ordinal(), result.getState().ordinal());
            if (delivery == IGNORE_RESULT) return;
            Loader<?> active = loaderManager.getLoader(current.loaderId);
            if (active == null || active != loader || !owns(active, current)) return;
            loaderManager.destroyLoader(current.loaderId);
            if (delivery == FAIL_RESULT) {
                if (inline) inlineAttachments.remove(uri);
                else attachmentMvpView.removeAttachmentView(attachments.remove(uri));
                onAttachmentLoadFailed(uri);
                return;
            }
            if (!metadata) failedAttachmentUris.remove(uri);
            if (inline) {
                inlineAttachments.put(uri, new InlineAttachment(part.getContentId(), result));
            } else {
                attachments.put(uri, result);
                attachmentMvpView.updateAttachmentView(result);
            }
            if (metadata) initPart(result, false);
            else postPerformStalledAction();
        }

        @Override public void onLoaderReset(Loader<Attachment> loader) {}
    }

    private void onAttachmentLoadFailed(Uri uri) {
        failedAttachmentUris.add(uri);
        dispatch(CANCEL, false, false);
        attachmentMvpView.showAttachmentLoadFailure();
    }

    private final Handler main = new Handler(android.os.Looper.getMainLooper());

    private void postPerformStalledAction() { apply(ARM_HANDLER, 0, false, false); }

    public void onResume() { apply(ACTIVITY_RESUME, 0, false, false); }

    private void performStalledAction() { dispatch(HANDLER_TICK, false, false); }

    private void addAttachmentsFromResultIntent(Intent data) {
        // TODO draftNeedsSaving = true
        ClipData clipData = data.getClipData();
        if (clipData != null) {
            for (int i = 0, end = clipData.getItemCount(); i < end; i++) {
                Uri uri = clipData.getItemAt(i).getUri();
                if (uri != null) {
                    addExternalAttachment(uri);
                }
            }
            return;
        }

        Uri uri = data.getData();
        if (uri != null) {
            addExternalAttachment(uri);
        }
    }

    public void attachmentProgressDialogCancelled() {
        apply(DIALOG_CANCEL, 0, false, false);
    }

    public void onClickRemoveAttachment(Uri uri) {
        Attachment attachment = attachments.get(uri);
        if (attachment == null) return;
        if (owns(loaderManager.getLoader(attachment.loaderId), attachment)) {
            loaderManager.destroyLoader(attachment.loaderId);
        }

        attachmentMvpView.removeAttachmentView(attachment);
        attachments.remove(uri);
        listener.onAttachmentRemoved();
        apply(REMOVED, 0, false, false);
    }

    public void onActivityResult(int resultCode, int requestCode, Intent data) {
        int route = ComposerNavigation.pickerResultV1(requestCode, true, resultCode == Activity.RESULT_OK && data != null);
        if (route < 0) throw new AssertionError("onActivityResult must only be called for our request code");
        if (route == REQUEST_CODE_ATTACHMENT_URI) addAttachmentsFromResultIntent(data);
    }

    public enum WaitingAction {
        NONE,
        SEND,
        SAVE,
        IMPLICIT_SAVE
    }

    private enum CompleteMessageDownload {
        NONE,
        IN_PROGRESS,
        FAILED
    }

    public interface AttachmentMvpView {
        void showWaitingForAttachmentDialog(WaitingAction waitingAction);
        void dismissWaitingForAttachmentDialog();
        void showPickAttachmentDialog(int requestCode);

        void addAttachmentView(Attachment attachment);
        void removeAttachmentView(Attachment attachment);
        void updateAttachmentView(Attachment attachment);

        // TODO these should not really be here :\
        void performSendAfterChecks();
        void performSaveAfterChecks(boolean explicitSave);

        void showMissingAttachmentsPartialMessageWarning();
        void showAttachmentLoadFailure();
        void showMissingAttachmentsPartialMessageForwardWarning();
        void downloadCompleteMessage();
    }

    public interface AttachmentsChangedListener {
        void onAttachmentAdded();
        void onAttachmentRemoved();
    }
}
