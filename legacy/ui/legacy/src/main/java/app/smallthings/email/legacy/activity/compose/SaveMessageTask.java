package app.smallthings.email.legacy.activity.compose;

import android.os.AsyncTask;
import app.smallthings.email.feature.account.AccountId;
import app.smallthings.email.legacy.controller.MessagingController;
import app.smallthings.email.legacy.logging.Log;
import app.smallthings.email.legacy.mail.Message;

public class SaveMessageTask extends AsyncTask<Void, Void, Long> {
    public interface Callback {
        void onDraftSaved(Long messageId);
    }

    private final MessagingController messagingController;
    private final AccountId accountId;
    private final Message message;
    private final Long existingDraftId;
    private final String plaintextSubject;
    private final String revision = java.util.UUID.randomUUID().toString();
    public String getRevision() { return revision; }
    private Callback owner;
    private boolean completed;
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
        if (completed) callback.onDraftSaved(result);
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
        result = messageId;
        completed = true;
        if (owner != null) owner.onDraftSaved(messageId);
    }
}
