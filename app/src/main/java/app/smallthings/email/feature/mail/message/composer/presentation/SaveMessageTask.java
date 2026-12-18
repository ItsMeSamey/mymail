package app.smallthings.email.legacy.activity.compose;

import android.os.AsyncTask;
import app.smallthings.email.backend.ComposerNavigation;
import app.smallthings.email.feature.account.AccountId;
import app.smallthings.email.legacy.controller.MessagingController;
import app.smallthings.email.legacy.logging.Log;
import app.smallthings.email.legacy.mail.Message;

public class SaveMessageTask extends AsyncTask<Void, Void, Long> {
    public interface Callback {
        boolean ownsWrite(SaveMessageTask ticket);
        boolean editedSinceBuild();
        void onDraftSaved(SaveMessageTask ticket, Long messageId, int effect);
    }

    private final MessagingController messagingController;
    private final AccountId accountId;
    private final Message message;
    private final Long existingDraftId;
    private final String plaintextSubject;
    private final String revision = java.util.UUID.randomUUID().toString();
    public String getRevision() { return revision; }
    private Callback owner;
    private int writeState;
    private Long result;

    public SaveMessageTask(MessagingController messagingController, AccountId accountId, Message message,
            Long existingDraftId, String plaintextSubject) {
        this.messagingController = messagingController;
        this.accountId = accountId;
        this.message = message;
        this.existingDraftId = existingDraftId;
        this.plaintextSubject = plaintextSubject;
    }

    public void attach(Callback callback) {
        owner = callback;
        advance(ComposerNavigation.WRITE_ATTACH, result);
    }

    public void start(Callback callback, boolean close) {
        int next = ComposerNavigation.draftWriteV2(writeState, ComposerNavigation.WRITE_START,
                callback.ownsWrite(this), close, false);
        if (next < 0) return;
        writeState = next;
        owner = callback;
        execute();
    }

    private void advance(int event, Long savedId) {
        Callback target = owner;
        boolean active = target != null && target.ownsWrite(this);
        int next = ComposerNavigation.draftWriteV2(writeState, event, active, savedId != null,
                active && target.editedSinceBuild());
        if (next < 0) return;
        writeState = next;
        if ((next & ComposerNavigation.WRITE_PHASE_MASK) == ComposerNavigation.WRITE_QUEUED) {
            result = savedId;
        } else {
            owner = null;
            result = null;
            target.onDraftSaved(this, savedId, next);
        }
    }

    public void detach(Callback callback) {
        if (owner == callback) owner = null;
    }

    @Override
    protected Long doInBackground(Void... params) {
        try {
            return messagingController.saveComposerDraft(accountId, message, existingDraftId, plaintextSubject, revision);
        } catch (Exception e) {
            Log.e("SaveMessageTask", e, "Unable to save draft");
            return null;
        }
    }

    @Override
    protected void onPostExecute(Long messageId) {
        advance(ComposerNavigation.WRITE_COMPLETE, messageId);
    }

    @Override
    protected void onCancelled(Long acceptedId) {
        advance(ComposerNavigation.WRITE_COMPLETE, acceptedId);
    }
}
