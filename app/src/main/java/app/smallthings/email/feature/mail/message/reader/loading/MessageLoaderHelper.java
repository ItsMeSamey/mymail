package app.smallthings.email.legacy.activity;


import android.content.Context;
import android.content.Intent;
import android.content.IntentSender;
import android.content.IntentSender.SendIntentException;
import android.database.sqlite.SQLiteException;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Parcelable;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.UiThread;
import androidx.fragment.app.FragmentManager;
import androidx.loader.app.LoaderManager;
import androidx.loader.app.LoaderManager.LoaderCallbacks;
import androidx.loader.content.Loader;
import app.smallthings.email.legacy.autocrypt.AutocryptOperations;
import app.smallthings.email.compat.legacy.message.controller.MessageReference;
import app.smallthings.email.legacy.controller.MessagingController;
import app.smallthings.email.compat.legacy.message.controller.MessagingListener;
import app.smallthings.email.compat.legacy.message.controller.SimpleMessagingListener;
import app.smallthings.email.legacy.helper.RetainFragment;
import app.smallthings.email.core.android.account.LegacyAccount;
import app.smallthings.email.core.android.account.LegacyAccountManager;
import app.smallthings.email.core.common.mail.Flag;
import app.smallthings.email.core.common.exception.MessagingException;
import app.smallthings.email.legacy.mail.Message;
import app.smallthings.email.legacy.mailstore.LocalMessage;
import app.smallthings.email.legacy.mailstore.MessageCryptoAnnotations;
import app.smallthings.email.legacy.mailstore.MessageViewInfo;
import app.smallthings.email.legacy.mailstore.MessageViewInfoExtractor;
import app.smallthings.email.legacy.ui.crypto.MessageCryptoCallback;
import app.smallthings.email.legacy.ui.crypto.MessageCryptoHelper;
import app.smallthings.email.legacy.ui.crypto.OpenPgpApiFactory;
import app.smallthings.email.legacy.ui.message.LocalMessageExtractorLoader;
import app.smallthings.email.legacy.ui.message.LocalMessageLoader;
import app.smallthings.email.core.android.common.view.ReaderOpenQaTrace;
import app.smallthings.email.feature.account.AccountId;
import org.openintents.openpgp.OpenPgpDecryptionResult;
import app.smallthings.email.legacy.logging.Log;


import static app.smallthings.email.legacy.ui.message.ReaderLoad.*;

/**
 * Android host of the retained reader and compose-source load pipeline. AndroidX owns the
 * local/decoded objects and RetainFragment owns OpenPGP. Only the current host owns the
 * Rust session word. A synchronous completion can replace it during any effect.
 */
public class MessageLoaderHelper {
    private static final String TAG = "MessageLoaderHelper";
    private static final int LOCAL = 1, DECODER = 2;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final MessageViewInfoExtractor messageViewInfoExtractor;
    private final LegacyAccountManager accountManager;
    private Context context;
    private FragmentManager fragmentManager;
    private LoaderManager loaderManager;
    @Nullable private MessageLoaderCallbacks callback;

    private int state;
    private MessageReference messageReference;
    private LegacyAccount account;
    private LocalMessage localMessage;
    @Nullable private LocalMessageLoader.InitialRead initialReaderRead;
    @Nullable private SelectedReaderBody selectedBody;
    @Nullable private ReaderOpenQaTrace.Trace readerQaTrace;
    private long sourceGeneration = -1L;
    private MessageCryptoAnnotations messageCryptoAnnotations;
    private OpenPgpDecryptionResult cachedDecryptionResult;
    private MessageCryptoHelper messageCryptoHelper;
    private Loader<MessageViewInfo> lastResultLoader;
    private MessageViewInfo lastResult;

    private boolean has(int bit) { return (state & bit) != 0; }

    // State is published exactly once before any Android callback. Each invocation
    // drains its own ordered effects even if a nested callback changes the session.
    private int advance(int event, boolean a, boolean b, boolean c) {
        long plan = transition(state, event, a, b, c);
        if (plan < 0) throw new IllegalStateException("Invalid reader load transition");
        state = (int) (plan >>> 8) & 255;
        for (long queue = plan >>> 16; queue != 0; queue >>>= 8) {
            switch ((int) queue & 255) {
                case DESTROY_LOCAL -> loaderManager.destroyLoader(LOCAL);
                case DESTROY_DECODER -> loaderManager.destroyLoader(DECODER);
                case CLEAR_CRYPTO -> clearCrypto();
                case CANCEL_CRYPTO -> { if (messageCryptoHelper != null) messageCryptoHelper.cancelIfRunning(); }
                case DETACH_CRYPTO -> { if (messageCryptoHelper != null) messageCryptoHelper.detachCallback(); }
                case FORGET_CRYPTO -> messageCryptoHelper = null;
                case FORGET_ANNOTATIONS -> messageCryptoAnnotations = null;
                case RELEASE -> release();
                case REUSE_LOCAL -> loaderManager.initLoader(LOCAL, null, localMessageLoaderCallback);
                case REPLACE_LOCAL -> loaderManager.restartLoader(LOCAL, null, localMessageLoaderCallback);
                case REUSE_DECODER -> loaderManager.initLoader(DECODER, null, decodeMessageLoaderCallback);
                case REPLACE_DECODER -> loaderManager.restartLoader(DECODER, null, decodeMessageLoaderCallback);
                case RESOLVE -> resolveProvider();
                case REPORT_CRYPTO_FAILURE -> callback.onMessageViewInfoLoadFailed(createErrorStateMessageViewInfo());
                case DESTROY_OWNER -> onDestroy();
                case RELOAD_LOCAL -> startLocal();
                default -> throw new IllegalStateException("Invalid reader lifecycle effect");
            }
        }
        return (int) plan & 255;
    }

    private MessageLoaderCallbacks attached() {
        if (callback == null) throw new IllegalStateException("unexpected call when callback is already detached");
        return callback;
    }

    public MessageLoaderHelper(
        Context context,
        LoaderManager loaderManager,
        FragmentManager fragmentManager,
        @NonNull MessageLoaderCallbacks callback,
        MessageViewInfoExtractor messageViewInfoExtractor,
        LegacyAccountManager accountManager
    ) {
        this.context = context;
        this.loaderManager = loaderManager;
        this.fragmentManager = fragmentManager;
        this.callback = callback;
        this.messageViewInfoExtractor = messageViewInfoExtractor;
        this.accountManager = accountManager;
    }


    @UiThread
    public void startSelectedReader(MessageReference reference, LegacyAccount selectedAccount,
            @Nullable LocalMessageLoader.InitialRead initialRead, @Nullable ReaderOpenQaTrace.Trace trace) {
        if (!reference.getAccountId().equals(selectedAccount.getId())) {
            throw new IllegalArgumentException("Selected reader account does not match reference");
        }
        advance(SELECT, true, false, false);
        initialReaderRead = initialRead;
        selectedBody = initialRead == null ? null : initialRead.selectedBody;
        readerQaTrace = trace;
        try {
            startOrResumeLoadingMessage(reference, null, false, selectedAccount);
        } finally {
            // Reusing an attached loader can leave the eager read unclaimed by onCreateLoader.
            if (initialReaderRead != null) initialReaderRead.cancel(false);
            initialReaderRead = null;
        }
    }


    @UiThread
    public void asyncStartOrResumeLoadingMessage(MessageReference messageReference, Parcelable cachedDecryptionResult) {
        asyncStartOrResumeLoadingMessage(messageReference, cachedDecryptionResult, false);
    }

    @UiThread
    public void asyncStartOrResumeLoadingMessage(MessageReference messageReference, Parcelable cachedDecryptionResult,
            boolean requireCompleteMessage) {
        advance(SELECT, false, false, false);
        LegacyAccount freshAccount = accountManager.findById(messageReference.getAccountId());
        startOrResumeLoadingMessage(messageReference, cachedDecryptionResult, requireCompleteMessage, freshAccount);
    }

    private void startOrResumeLoadingMessage(MessageReference messageReference, Parcelable cachedDecryptionResult,
            boolean requireCompleteMessage, @Nullable LegacyAccount resolvedAccount) {
        this.messageReference = messageReference;
        account = resolvedAccount;
        if (advance(BEGIN, requireCompleteMessage, account != null, false) != LOAD) {
            callback.onMessageDataLoadFailed();
            return;
        }
        this.cachedDecryptionResult = null;
        if (cachedDecryptionResult instanceof OpenPgpDecryptionResult result) {
            this.cachedDecryptionResult = result;
        } else if (cachedDecryptionResult != null) {
            Log.e(TAG, "Got decryption result of unknown type - ignoring");
        }
        startLocal();
    }

    @UiThread
    public void asyncStartOrResumeLoadingMessageMetadata(MessageReference reference) {
        advance(BEGIN_METADATA, false, false, false);
        messageReference = reference;
        account = accountManager.findById(reference.getAccountId());
        startLocal();
    }

    @UiThread
    public void setIncludePlainText(boolean includePlainText) {
        if (advance(FORMAT, includePlainText, localMessage != null, false) == PROBE_DECODER &&
                loaderManager.getLoader(DECODER) != null) startDecode();
    }

    @UiThread
    public boolean isReaderSourceUnavailableFor(Message expectedMessage) {
        return localMessage == null || localMessage != expectedMessage;
    }

    @UiThread
    public boolean retryFailedPlainTextExtraction(Message expectedMessage) {
        if (advance(RETRY_SOURCE, !isReaderSourceUnavailableFor(expectedMessage), false, false) != PROBE_DECODER) {
            return false;
        }
        LocalMessageExtractorLoader loader = decoder();
        return advance(RETRY_DECODER,
                loader != null && loader.isCreatedFor(localMessage, messageCryptoAnnotations, true),
                loader == lastResultLoader && lastResult == null, false) == RETRY;
    }

    @UiThread
    public void asyncReloadMessage() { startLocal(); }

    @UiThread
    public void retryReaderLoad(@Nullable LegacyAccount refreshedAccount) {
        int effect = advance(REFRESH, refreshedAccount != null, false, false);
        localMessage = null;
        account = refreshedAccount;
        if (effect == RETRY) loaderManager.restartLoader(LOCAL, null, localMessageLoaderCallback);
        else attached().onMessageDataLoadFailed();
    }

    public void resumeCryptoOperationIfNecessary() {
        if (messageCryptoHelper != null) messageCryptoHelper.resumeCryptoOperationIfNecessary();
    }

    @UiThread public void asyncRestartMessageCryptoProcessing() { advance(CRYPTO_RESTART, false, false, false); }
    @UiThread public void retireFailedComposeSource() { advance(RETIRE, false, false, false); }
    @UiThread public void onDestroy() { advance(DESTROY, false, false, false); }
    @UiThread public void onDestroyChangingConfigurations() { advance(CONFIG_CHANGE, false, false, false); }

    private void release() {
        selectedBody = null;
        callback = null;
        context = null;
        fragmentManager = null;
        loaderManager = null;
    }

    @UiThread
    public void downloadCompleteMessage() { download(true); }

    @UiThread
    public void onActivityResult(int requestCode, int resultCode, Intent data) {
        if (messageCryptoHelper != null) messageCryptoHelper.onActivityResult(requestCode, resultCode, data);
    }

    private void startLocal() {
        LocalMessageLoader loader = (LocalMessageLoader) loaderManager.<LocalMessage>getLoader(LOCAL);
        boolean reuse = loader != null && loader.isCreatedFor(messageReference, has(COMPLETE), has(SELECTED));
        Log.d(TAG, reuse ? "Reusing local message loader" : "Creating new local message loader");
        advance(LOCAL_START, reuse, false, false);
    }

    private abstract class Callbacks<T> implements LoaderCallbacks<T> {
        private final int expected;
        Callbacks(int expected) { this.expected = expected; }

        private void check(int id) {
            if (id != expected) throw new IllegalStateException(expected == LOCAL ?
                    "loader id must be message loader id" : "loader id must be message decoder id");
        }
        @Override public Loader<T> onCreateLoader(int id, Bundle args) {
            check(id);
            return create();
        }
        @Override public void onLoadFinished(Loader<T> loader, T result) {
            if (has(RETIRED)) return;
            check(loader.getId());
            accept(loader, result);
        }
        @Override public void onLoaderReset(Loader<T> loader) { check(loader.getId()); }

        abstract Loader<T> create();
        abstract void accept(Loader<T> loader, T result);
    }

    private final LoaderCallbacks<LocalMessage> localMessageLoaderCallback = new Callbacks<LocalMessage>(LOCAL) {
        @Override Loader<LocalMessage> create() {
            LocalMessageLoader.InitialRead read = initialReaderRead;
            initialReaderRead = null;
            MessagingController controller = MessagingController.getInstance();
            return new LocalMessageLoader(context, controller, account.getId(),
                    messageReference, has(METADATA), read, has(COMPLETE), has(SELECTED));
        }

        @Override void accept(Loader<LocalMessage> loader, LocalMessage message) {
            int action = advance(LOCAL_RESULT, message != null,
                    message != null && has(SELECTED) && message.isSet(Flag.DELETED), message == localMessage);
            if (action == FAILED) {
                localMessage = null;
                attached().onMessageDataLoadFailed();
                return;
            }
            if (action != DELIVER) return;

            messageCryptoAnnotations = null;
            if (messageCryptoHelper != null && !messageCryptoHelper.ownsSource(message)) {
                messageCryptoHelper.cancelIfRunning();
                messageCryptoHelper = null;
                cachedDecryptionResult = null;
            }
            ReaderOpenQaTrace.Trace trace = readerQaTrace;
            long receipt = loader instanceof LocalMessageLoader local ? local.readerReceiptFor(message, trace) : -1L;
            sourceGeneration = receipt == -1L ? -1L : receipt >>> 1;
            if (trace != null && receipt != -1L && (receipt & 1L) != 0) trace.mark("local-loader-main-result");
            localMessage = message;
            attached().onMessageDataLoadFinished(message);
            if (callback != null && !has(RETIRED) && localMessage == message) readBody();
        }
    };

    private void readBody() {
        boolean full = localMessage.isSet(Flag.X_DOWNLOADED_FULL);
        int action = advance(FULL, full, false, false);
        if (action == PROBE_PARTIAL) {
            action = advance(BODY, full, localMessage.isSet(Flag.X_DOWNLOADED_PARTIAL), false);
        }
        switch (action) {
            case IGNORE -> { }
            case FAILED -> attached().onMessageDataLoadFailed();
            case DOWNLOAD_FULL -> download(true);
            case DOWNLOAD_PARTIAL -> download(false);
            case METADATA_FULL, METADATA_PARTIAL -> decoded(
                    MessageViewInfo.createForMetadataOnly(localMessage, action == METADATA_PARTIAL));
            case RESOLVE_PROVIDER -> resolveProvider();
            default -> throw new IllegalStateException("Invalid reader body effect");
        }
    }

    private void resolveProvider() {
        String provider = account.getOpenPgpProvider();
        switch (advance(PROVIDER, provider != null, false, false)) {
            case PROCESS_CRYPTO -> startCrypto(provider);
            case DECODE -> startDecode();
            default -> throw new IllegalStateException("Invalid reader provider effect");
        }
    }

    private void startCrypto(String openPgpProvider) {
        RetainFragment<MessageCryptoHelper> retainCryptoHelperFragment = getMessageCryptoHelperRetainFragment(true);
        if (retainCryptoHelperFragment.hasData()) {
            messageCryptoHelper = retainCryptoHelperFragment.getData();
        }
        if (messageCryptoHelper == null || !messageCryptoHelper.ownsSource(localMessage) ||
                !messageCryptoHelper.canProcessWithOpenPgpProvider(openPgpProvider)) {
            if (messageCryptoHelper != null) {
                messageCryptoHelper.cancelIfRunning();
                cachedDecryptionResult = null;
            }
            messageCryptoAnnotations = null;
            messageCryptoHelper = new MessageCryptoHelper(
                context, new OpenPgpApiFactory(), AutocryptOperations.getInstance(), openPgpProvider);
            retainCryptoHelperFragment.setData(messageCryptoHelper);
        }
        messageCryptoHelper.asyncStartOrResumeProcessingMessage(
            localMessage, messageCryptoCallback, cachedDecryptionResult, !account.isOpenPgpHideSignOnly());
    }

    private void clearCrypto() {
        messageCryptoAnnotations = null;
        RetainFragment<MessageCryptoHelper> retainCryptoHelperFragment = getMessageCryptoHelperRetainFragment(false);
        if (retainCryptoHelperFragment != null) {
            if (retainCryptoHelperFragment.hasData()) {
                messageCryptoHelper = retainCryptoHelperFragment.getData();
                messageCryptoHelper.cancelIfRunning();
                messageCryptoHelper = null;
            }
            retainCryptoHelperFragment.clearAndRemove(fragmentManager);
        }
    }

    private RetainFragment<MessageCryptoHelper> getMessageCryptoHelperRetainFragment(boolean createIfNotExists) {
        if (createIfNotExists) {
            return RetainFragment.findOrCreate(fragmentManager, "crypto_helper_" + messageReference.hashCode());
        } else {
            return RetainFragment.findOrNull(fragmentManager, "crypto_helper_" + messageReference.hashCode());
        }
    }

    private final MessageCryptoCallback messageCryptoCallback = new MessageCryptoCallback() {
        @Override public void onCryptoHelperProgress(int current, int max) {
            if (!has(RETIRED)) attached().setLoadingProgress(current, max);
        }

        @Override public void onCryptoOperationsFinished(MessageCryptoAnnotations annotations) {
            if (has(RETIRED) || messageCryptoHelper == null ||
                    !messageCryptoHelper.ownsResult(localMessage, annotations)) return;
            attached();
            messageCryptoAnnotations = annotations;
            startDecode();
        }

        @Override public boolean startPendingIntentForCryptoHelper(IntentSender intentSender, int requestCode)
                throws SendIntentException {
            return !has(RETIRED) && attached().startIntentSenderForMessageLoaderHelper(intentSender, requestCode);
        }

        @Override public void onCryptoInteractionLaunchFailed() {
            advance(CRYPTO_FAILURE, callback != null, false, false);
        }
    };

    private LocalMessageExtractorLoader decoder() {
        return (LocalMessageExtractorLoader) loaderManager.<MessageViewInfo>getLoader(DECODER);
    }

    private void startDecode() {
        LocalMessageExtractorLoader loader = decoder();
        boolean reuse = loader != null && loader.isCreatedFor(localMessage, messageCryptoAnnotations, !has(HTML_ONLY));
        Log.d(TAG, reuse ? "Reusing decode message loader" : "Creating new decode message loader");
        advance(DECODER_START, reuse, false, false);
    }

    private void decoded(MessageViewInfo info) {
        attached();
        LocalMessage source = localMessage;
        switch (advance(SUBJECT, info != null, info != null && info.isSubjectEncrypted,
                source != null && info != null && info.message == source)) {
            case IGNORE -> { return; }
            case DECODE_FAILED -> {
                MessageViewInfo error = createErrorStateMessageViewInfo();
                callback.onMessageViewInfoLoadFailed(error);
                return;
            }
            case CACHE_SUBJECT -> {
                if (!source.hasCachedDecryptedSubject()) {
                    try {
                        source.setCachedDecryptedSubject(info.subject);
                    } catch (MessagingException | SQLiteException e) {
                        Log.w(TAG, "Unable to persist decrypted subject cache");
                    }
                }
            }
            case DELIVER -> { }
            default -> throw new IllegalStateException("Invalid reader subject effect");
        }
        if (source == localMessage && callback != null && !has(RETIRED)) callback.onMessageViewInfoLoadFinished(info);
    }

    @NonNull
    private MessageViewInfo createErrorStateMessageViewInfo() {
        boolean incomplete = !localMessage.isSet(Flag.X_DOWNLOADED_FULL);
        return MessageViewInfo.createWithErrorState(localMessage, incomplete);
    }

    private final LoaderCallbacks<MessageViewInfo> decodeMessageLoaderCallback = new Callbacks<MessageViewInfo>(DECODER) {
        @Override Loader<MessageViewInfo> create() {
            LocalMessageExtractorLoader loader = new LocalMessageExtractorLoader(context, accountManager, localMessage,
                    messageCryptoAnnotations, messageViewInfoExtractor, !has(HTML_ONLY), sourceGeneration, readerQaTrace);
            SelectedReaderBody prepared = selectedBody;
            selectedBody = null;
            if (advance(PREPARE, prepared != null, messageCryptoAnnotations != null, false) == PREPARED &&
                    account.getOpenPgpProvider() == null) {
                MessageViewInfo info = prepared.take(localMessage, accountManager.tryGetLoadedAccount(account.getId()),
                        messageViewInfoExtractor, !has(HTML_ONLY));
                if (info != null) {
                    loader.setPreparedSelectedResult(info);
                    if (readerQaTrace != null) readerQaTrace.mark("selected-decode-hit");
                }
            }
            return loader;
        }

        @Override void accept(Loader<MessageViewInfo> loader, MessageViewInfo result) {
            boolean current = !(loader instanceof LocalMessageExtractorLoader decoder) ||
                    decoder.isCreatedFor(localMessage, messageCryptoAnnotations, false);
            if (advance(DECODE_RESULT, current, loader == lastResultLoader, result == lastResult) != DELIVER) return;
            lastResultLoader = loader;
            lastResult = result;
            decoded(result);
        }

        @Override public void onLoaderReset(Loader<MessageViewInfo> loader) {
            super.onLoaderReset(loader);
            if (lastResultLoader == loader) {
                lastResultLoader = null;
                lastResult = null;
            }
        }
    };

    private void download(boolean complete) {
        if (complete) {
            MessagingController.getInstance().loadMessageRemote(
                account.getId(), messageReference.getFolderId(), messageReference.getUid(), downloadMessageListener);
        } else {
            MessagingController.getInstance().loadMessageRemotePartial(
                account.getId(), messageReference.getFolderId(), messageReference.getUid(), downloadMessageListener);
        }
    }

    final MessagingListener downloadMessageListener = new SimpleMessagingListener() {
        @Override public void loadMessageRemoteFinished(AccountId accountId, long folderId, String uid) {
            handler.post(() -> downloaded(accountId, folderId, uid, true, null));
        }

        @Override public void loadMessageRemoteFailed(AccountId accountId, long folderId, String uid, Throwable failure) {
            handler.post(() -> downloaded(accountId, folderId, uid, false, failure));
        }
    };

    private void downloaded(AccountId accountId, long folderId, String uid, boolean success, Throwable failure) {
        boolean current = messageReference.equals(accountId, folderId, uid) && callback != null;
        switch (advance(FETCH, current, success, failure instanceof IllegalArgumentException)) {
            case IGNORE, LOAD -> { }
            case NOT_FOUND -> callback.onDownloadErrorMessageNotFound();
            case NETWORK_ERROR -> callback.onDownloadErrorNetworkError();
            default -> throw new IllegalStateException("Invalid reader download effect");
        }
    }

    public interface MessageLoaderCallbacks {
        void onMessageDataLoadFinished(LocalMessage message);

        void onMessageDataLoadFailed();

        void onMessageViewInfoLoadFinished(MessageViewInfo messageViewInfo);

        void onMessageViewInfoLoadFailed(MessageViewInfo messageViewInfo);

        void setLoadingProgress(int current, int max);

        boolean startIntentSenderForMessageLoaderHelper(IntentSender intentSender, int requestCode)
                throws SendIntentException;

        void onDownloadErrorMessageNotFound();

        void onDownloadErrorNetworkError();
    }

}
