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

import java.lang.ref.WeakReference;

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
import app.smallthings.email.legacy.view.ReaderWorkerProjection;
import app.smallthings.email.legacy.ui.message.LocalMessageLoader;
import app.smallthings.email.core.android.common.view.ReaderHandlerQaTiming;
import app.smallthings.email.core.android.common.view.ReaderOpenQaTrace;
import app.smallthings.email.feature.account.AccountId;
import org.openintents.openpgp.OpenPgpDecryptionResult;
import app.smallthings.email.legacy.logging.Log;


/**
 * This class is responsible for loading a message start to finish, and retaining or reloading the loading state on
 * configuration changes.
 * <p>
 * In particular, it takes care of the following: - load raw message data from the database, using LocalMessageLoader -
 * download partial message content if it is missing using MessagingController - apply crypto operations if applicable,
 * using MessageCryptoHelper - extract MessageViewInfo from the message and crypto data using DecodeMessageLoader -
 * download complete message content for partially downloaded messages if requested
 * <p>
 * No state is retained in this object itself. Instead, state is stored in the message loaders and the
 * MessageCryptoHelper which is stored in a RetainFragment. The public interface is intended for use by an Activity or
 * Fragment, which should construct a new instance of this class in onCreate, then call asyncStartOrResumeLoadingMessage
 * to start or resume loading the message, receiving callbacks when it is loaded.
 * <p>
 * When the Activity or Fragment is ultimately destroyed, it should call onDestroy, which stops loading and deletes all
 * state kept in loaders and fragments by this object. If it is only destroyed for a configuration change, it should
 * call onDestroyChangingConfigurations, which cancels any further callbacks from this object but retains the loading
 * state to resume from at the next call to asyncStartOrResumeLoadingMessage.
 * <p>
 * If the message is already loaded, a call to asyncStartOrResumeLoadingMessage will typically load by starting the
 * decode message loader, retrieving the already cached LocalMessage. This message will be passed to the retained
 * CryptoMessageHelper instance, returning the already cached MessageCryptoAnnotations. These two objects will be
 * checked against the retained DecodeMessageLoader, returning the final result. At each intermediate step, the input of
 * the respective loaders will be checked for consistency, reloading if there is a mismatch.
 *
 */
public class MessageLoaderHelper {
    private static final String TAG = "MessageLoaderHelper";

    private static final int LOCAL_MESSAGE_LOADER_ID = 1;
    private static final int DECODE_MESSAGE_LOADER_ID = 2;


    // injected state - all of this may be cleared to avoid data leakage!
    private Context context;
    private FragmentManager fragmentManager;
    private LoaderManager loaderManager;
    @Nullable // make this explicitly nullable, make sure to cancel/ignore any operation if this is null
    private MessageLoaderCallbacks callback;
    private final MessageViewInfoExtractor messageViewInfoExtractor;
    private Handler handler = new Handler(Looper.getMainLooper());

    // transient state
    private boolean onlyLoadMetadata;
    private boolean selectedReader;
    private boolean includePlainText = true;
    private boolean requireCompleteMessage;
    private boolean completeMessageDownloadRequested;
    private boolean completeMessageDownloadFinished;
    private MessageReference messageReference;
    private LegacyAccount account;

    private LocalMessage localMessage;
    @Nullable private LocalMessageLoader.InitialRead initialReaderRead;
    @Nullable private ReaderOpenQaTrace.Trace readerQaTrace;
    private long sourceGeneration = -1L;
    @Nullable private ReaderWorkerProjection readerProjection;
    private MessageCryptoAnnotations messageCryptoAnnotations;
    private OpenPgpDecryptionResult cachedDecryptionResult;

    private MessageCryptoHelper messageCryptoHelper;

    private LegacyAccountManager accountManager;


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
        selectedReader = true;
        initialReaderRead = initialRead;
        readerQaTrace = trace;
        try {
            startOrResumeLoadingMessage(reference, null, false, selectedAccount);
        } finally {
            initialReaderRead = null;
        }
    }

    @UiThread
    public void setReaderProjection(@Nullable ReaderWorkerProjection projection) {
        if (readerProjection != null) readerProjection.retire();
        readerProjection = projection;
    }

    @Nullable
    @UiThread
    public ReaderWorkerProjection.Prepared takeReaderProjection(MessageViewInfo result) {
        if (readerProjection == null || result.message != localMessage ||
                decodeMessageLoaderCallback.messageViewInfo != result ||
                !(decodeMessageLoaderCallback.lastResultLoader instanceof LocalMessageExtractorLoader)) return null;
        LocalMessageExtractorLoader loader = (LocalMessageExtractorLoader) decodeMessageLoaderCallback.lastResultLoader;
        return loader.takeProjection(readerProjection, sourceGeneration, result);
    }

    // public interface

    @UiThread
    public void asyncStartOrResumeLoadingMessage(MessageReference messageReference, Parcelable cachedDecryptionResult) {
        asyncStartOrResumeLoadingMessage(messageReference, cachedDecryptionResult, false);
    }

    @UiThread
    public void asyncStartOrResumeLoadingMessage(MessageReference messageReference, Parcelable cachedDecryptionResult,
            boolean requireCompleteMessage) {
        LegacyAccount freshAccount = accountManager.findById(messageReference.getAccountId());
        startOrResumeLoadingMessage(messageReference, cachedDecryptionResult, requireCompleteMessage, freshAccount);
    }

    private void startOrResumeLoadingMessage(MessageReference messageReference, Parcelable cachedDecryptionResult,
            boolean requireCompleteMessage, @Nullable LegacyAccount resolvedAccount) {
        onlyLoadMetadata = false;
        this.requireCompleteMessage = requireCompleteMessage;
        completeMessageDownloadRequested = false;
        completeMessageDownloadFinished = false;
        this.messageReference = messageReference;
        this.account = resolvedAccount;

        if (requireCompleteMessage && account == null) {
            callback.onMessageDataLoadFailed();
            return;
        }

        if (cachedDecryptionResult != null) {
            if (cachedDecryptionResult instanceof OpenPgpDecryptionResult) {
                this.cachedDecryptionResult = (OpenPgpDecryptionResult) cachedDecryptionResult;
            } else {
                Log.e(TAG, "Got decryption result of unknown type - ignoring");
            }
        }

        startOrResumeLocalMessageLoader();
    }

    @UiThread
    public void asyncStartOrResumeLoadingMessageMetadata(MessageReference messageReference) {
        onlyLoadMetadata = true;
        requireCompleteMessage = false;
        completeMessageDownloadRequested = false;
        completeMessageDownloadFinished = false;
        this.messageReference = messageReference;
        this.account = accountManager.findById(messageReference.getAccountId());

        startOrResumeLocalMessageLoader();
    }

    @UiThread
    public void setIncludePlainText(boolean includePlainText) {
        if (this.includePlainText == includePlainText) return;
        this.includePlainText = includePlainText;
        // A format change only needs the retained MIME/crypto result. If decoding has not
        // started yet, its loader will use the latest selection when the result arrives.
        if (localMessage != null && loaderManager.getLoader(DECODE_MESSAGE_LOADER_ID) != null) {
            startOrResumeDecodeMessage();
        }
    }

    @UiThread
    public boolean isReaderSourceUnavailableFor(Message expectedMessage) {
        return localMessage == null || localMessage != expectedMessage;
    }

    @UiThread
    public boolean retryFailedPlainTextExtraction(Message expectedMessage) {
        if (!includePlainText || localMessage == null || localMessage != expectedMessage) return false;
        LocalMessageExtractorLoader loader =
                (LocalMessageExtractorLoader) loaderManager.<MessageViewInfo>getLoader(DECODE_MESSAGE_LOADER_ID);
        if (loader == null || !loader.isCreatedFor(localMessage, messageCryptoAnnotations, true) ||
                !decodeMessageLoaderCallback.failedFor(loader)) {
            return false;
        }
        loaderManager.restartLoader(DECODE_MESSAGE_LOADER_ID, null, decodeMessageLoaderCallback);
        return true;
    }

    @UiThread
    public void asyncReloadMessage() {
        startOrResumeLocalMessageLoader();
    }

    /** An explicit reader retry must query storage again, even after a cached null or incomplete result. */
    @UiThread
    public void retryReaderLoad(@Nullable LegacyAccount refreshedAccount) {
        cancelAndClearLocalMessageLoader();
        cancelAndClearDecodeLoader();
        cancelAndClearCryptoOperation();
        localMessage = null;
        account = refreshedAccount;
        if (account == null) {
            onLoadMessageFromDatabaseFailed();
            return;
        }
        loaderManager.restartLoader(LOCAL_MESSAGE_LOADER_ID, null, localMessageLoaderCallback);
    }

    public void resumeCryptoOperationIfNecessary() {
        if (messageCryptoHelper != null) {
            messageCryptoHelper.resumeCryptoOperationIfNecessary();
        }
    }

    @UiThread
    public void asyncRestartMessageCryptoProcessing() {
        cancelAndClearCryptoOperation();
        cancelAndClearDecodeLoader();

        String openPgpProvider = account.getOpenPgpProvider();
        if (openPgpProvider != null) {
            startOrResumeCryptoOperation(openPgpProvider);
        } else {
            startOrResumeDecodeMessage();
        }
    }

    private boolean retiredComposeSource;

    /** Remove cached load results before the composer retries or explicitly drops this source. */
    @UiThread
    public void retireFailedComposeSource() {
        retiredComposeSource = true;
        cancelAndClearLocalMessageLoader();
        cancelAndClearDecodeLoader();
        cancelAndClearCryptoOperation();
        onDestroy();
    }

    /** Cancels all loading processes and releases the owner. */
    @UiThread
    public void onDestroy() {
        setReaderProjection(null);
        if (messageCryptoHelper != null) {
            messageCryptoHelper.cancelIfRunning();
        }

        callback = null;
        context = null;
        fragmentManager = null;
        loaderManager = null;
    }

    /**
     * Prevents future callbacks, but retains loading state to pick up from in a call to
     * asyncStartOrResumeLoadingMessage in a new instance of this class.
     */
    @UiThread
    public void onDestroyChangingConfigurations() {
        setReaderProjection(null);
        cancelAndClearDecodeLoader();

        if (messageCryptoHelper != null) {
            messageCryptoHelper.detachCallback();
        }

        callback = null;
        context = null;
        fragmentManager = null;
        loaderManager = null;
    }

    @UiThread
    public void downloadCompleteMessage() {
        startDownloadingMessageBody(true);
    }

    @UiThread
    public void onActivityResult(int requestCode, int resultCode, Intent data) {
        if (messageCryptoHelper != null) {
            messageCryptoHelper.onActivityResult(requestCode, resultCode, data);
        }
    }


    // load from database

    private void startOrResumeLocalMessageLoader() {
        LocalMessageLoader loader =
            (LocalMessageLoader) loaderManager.<LocalMessage>getLoader(LOCAL_MESSAGE_LOADER_ID);
        boolean isLoaderStale = (loader == null) || !loader.isCreatedFor(messageReference, requireCompleteMessage);

        if (isLoaderStale) {
            Log.d(TAG, "Creating new local message loader");
            cancelAndClearCryptoOperation();
            cancelAndClearDecodeLoader();
            loaderManager.restartLoader(LOCAL_MESSAGE_LOADER_ID, null, localMessageLoaderCallback);
        } else {
            Log.d(TAG, "Reusing local message loader");
            loaderManager.initLoader(LOCAL_MESSAGE_LOADER_ID, null, localMessageLoaderCallback);
        }
    }

    @UiThread
    private void onLoadMessageFromDatabaseFinished() {
        if (callback == null) {
            throw new IllegalStateException("unexpected call when callback is already detached");
        }

        LocalMessage deliveredMessage = localMessage;
        callback.onMessageDataLoadFinished(deliveredMessage);
        if (callback == null || retiredComposeSource || localMessage != deliveredMessage) return;

        boolean downloadedCompletely = localMessage.isSet(Flag.X_DOWNLOADED_FULL);
        if (requireCompleteMessage && !downloadedCompletely) {
            if (completeMessageDownloadFinished) {
                // A completed fetch must not expose the same partial body or retry forever.
                onLoadMessageFromDatabaseFailed();
            } else if (!completeMessageDownloadRequested) {
                completeMessageDownloadRequested = true;
                startDownloadingMessageBody(true);
            }
            return;
        }

        boolean downloadedPartially = localMessage.isSet(Flag.X_DOWNLOADED_PARTIAL);
        boolean messageIncomplete = !downloadedCompletely && !downloadedPartially;
        if (messageIncomplete) {
            startDownloadingMessageBody(false);
            return;
        }

        if (onlyLoadMetadata) {
            MessageViewInfo messageViewInfo =
                MessageViewInfo.createForMetadataOnly(localMessage, !downloadedCompletely);
            onDecodeMessageFinished(messageViewInfo);
            return;
        }

        String openPgpProvider = account.getOpenPgpProvider();
        if (openPgpProvider != null) {
            startOrResumeCryptoOperation(openPgpProvider);
            return;
        }

        startOrResumeDecodeMessage();
    }

    private ReaderHandlerQaTiming handlerTimingForQa() {
        return readerQaTrace == null ? null : readerQaTrace.getHandlerTiming();
    }

    private void invalidateHandlerSourceForQa() {
        ReaderHandlerQaTiming timing = handlerTimingForQa();
        if (timing != null) timing.invalidate(ReaderHandlerQaTiming.Reason.SOURCE_REPLACED);
    }

    private boolean ownsHandlerSourceForQa(LocalMessageExtractorLoader source, long generation) {
        MessageViewInfo result = decodeMessageLoaderCallback.messageViewInfo;
        return sourceGeneration == generation && result != null && result.message == localMessage &&
                loaderManager.<LocalMessage>getLoader(LOCAL_MESSAGE_LOADER_ID) instanceof LocalMessageLoader localSource &&
                localSource.readerGenerationFor(localMessage) == generation &&
                decodeMessageLoaderCallback.lastResultLoader == source &&
                loaderManager.<MessageViewInfo>getLoader(DECODE_MESSAGE_LOADER_ID) == source &&
                source.sourceGenerationForHandlerQa(result) == generation;
    }

    private void onLoadMessageFromDatabaseFailed() {
        invalidateHandlerSourceForQa();
        if (callback == null) {
            throw new IllegalStateException("unexpected call when callback is already detached");
        }
        callback.onMessageDataLoadFailed();
    }

    private void cancelAndClearLocalMessageLoader() {
        loaderManager.destroyLoader(LOCAL_MESSAGE_LOADER_ID);
    }

    private LoaderCallbacks<LocalMessage> localMessageLoaderCallback = new LoaderCallbacks<LocalMessage>() {
        @Override
        public Loader<LocalMessage> onCreateLoader(int id, Bundle args) {
            if (id != LOCAL_MESSAGE_LOADER_ID) {
                throw new IllegalStateException("loader id must be message loader id");
            }

            LocalMessageLoader.InitialRead selectedRead = initialReaderRead;
            initialReaderRead = null;
            MessagingController messagingController = MessagingController.getInstance();
            return new LocalMessageLoader(context, messagingController, account.getId(), messageReference,
                    onlyLoadMetadata, selectedRead, requireCompleteMessage);
        }

        @Override
        public void onLoadFinished(Loader<LocalMessage> loader, LocalMessage message) {
            if (retiredComposeSource) return;
            if (loader.getId() != LOCAL_MESSAGE_LOADER_ID) {
                throw new IllegalStateException("loader id must be message loader id");
            }

            if (message == null || (selectedReader && message.isSet(Flag.DELETED))) {
                localMessage = null;
                onLoadMessageFromDatabaseFailed();
                return;
            }
            if (message == localMessage) {
                return;
            }

            if (localMessage != null) invalidateHandlerSourceForQa();
            sourceGeneration = loader instanceof LocalMessageLoader ?
                    ((LocalMessageLoader) loader).readerGenerationFor(message) : -1L;
            if (readerQaTrace != null && readerQaTrace.getHasPhaseObserver() && loader instanceof LocalMessageLoader &&
                    ((LocalMessageLoader) loader).isTracedInitialResult(message, readerQaTrace)) {
                readerQaTrace.mark("local-loader-main-result");
            }
            localMessage = message;
            onLoadMessageFromDatabaseFinished();
        }

        @Override
        public void onLoaderReset(Loader<LocalMessage> loader) {
            if (loader.getId() != LOCAL_MESSAGE_LOADER_ID) {
                throw new IllegalStateException("loader id must be message loader id");
            }
            // Do nothing
        }
    };


    // process with crypto helper

    private void startOrResumeCryptoOperation(String openPgpProvider) {
        RetainFragment<MessageCryptoHelper> retainCryptoHelperFragment = getMessageCryptoHelperRetainFragment(true);
        if (retainCryptoHelperFragment.hasData()) {
            messageCryptoHelper = retainCryptoHelperFragment.getData();
        }
        if (messageCryptoHelper == null || !messageCryptoHelper.canProcessWithOpenPgpProvider(openPgpProvider)) {
            messageCryptoHelper = new MessageCryptoHelper(
                context, new OpenPgpApiFactory(), AutocryptOperations.getInstance(), openPgpProvider);
            retainCryptoHelperFragment.setData(messageCryptoHelper);
        }
        messageCryptoHelper.asyncStartOrResumeProcessingMessage(
            localMessage, messageCryptoCallback, cachedDecryptionResult, !account.isOpenPgpHideSignOnly());
    }

    private void cancelAndClearCryptoOperation() {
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

    private MessageCryptoCallback messageCryptoCallback = new MessageCryptoCallback() {
        @Override
        public void onCryptoHelperProgress(int current, int max) {
            if (retiredComposeSource) return;
            if (callback == null) {
                throw new IllegalStateException("unexpected call when callback is already detached");
            }

            callback.setLoadingProgress(current, max);
        }

        @Override
        public void onCryptoOperationsFinished(MessageCryptoAnnotations annotations) {
            if (retiredComposeSource) return;
            if (callback == null) {
                throw new IllegalStateException("unexpected call when callback is already detached");
            }

            messageCryptoAnnotations = annotations;
            startOrResumeDecodeMessage();
        }

        @Override
        public boolean startPendingIntentForCryptoHelper(IntentSender intentSender, int requestCode)
                throws SendIntentException {
            if (retiredComposeSource) return false;
            if (callback == null) {
                throw new IllegalStateException("unexpected call when callback is already detached");
            }

            return callback.startIntentSenderForMessageLoaderHelper(intentSender, requestCode);
        }

        @Override
        public void onCryptoInteractionLaunchFailed() {
            if (retiredComposeSource || callback == null) return;
            cancelAndClearCryptoOperation();
            messageCryptoHelper = null;
            cancelAndClearDecodeLoader();
            messageCryptoAnnotations = null;
            callback.onMessageViewInfoLoadFailed(createErrorStateMessageViewInfo());
        }
    };


    // decode message

    private void startOrResumeDecodeMessage() {
        LocalMessageExtractorLoader loader =
            (LocalMessageExtractorLoader) loaderManager.<MessageViewInfo>getLoader(DECODE_MESSAGE_LOADER_ID);
        boolean isLoaderStale = (loader == null) || !loader.isCreatedFor(localMessage, messageCryptoAnnotations, includePlainText);

        if (isLoaderStale) {
            Log.d(TAG, "Creating new decode message loader");
            loaderManager.restartLoader(DECODE_MESSAGE_LOADER_ID, null, decodeMessageLoaderCallback);
        } else {
            Log.d(TAG, "Reusing decode message loader");
            loaderManager.initLoader(DECODE_MESSAGE_LOADER_ID, null, decodeMessageLoaderCallback);
        }
    }

    private void onDecodeMessageFinished(MessageViewInfo messageViewInfo) {
        if (callback == null) {
            throw new IllegalStateException("unexpected call when callback is already detached");
        }

        if (messageViewInfo == null) {
            messageViewInfo = createErrorStateMessageViewInfo();
            callback.onMessageViewInfoLoadFailed(messageViewInfo);
            return;
        }

        if (messageViewInfo.isSubjectEncrypted && !localMessage.hasCachedDecryptedSubject()) {
            try {
                localMessage.setCachedDecryptedSubject(messageViewInfo.subject);
            } catch (MessagingException | SQLiteException e) {
                Log.w(TAG, "Unable to persist decrypted subject cache");
            }
        }

        callback.onMessageViewInfoLoadFinished(messageViewInfo);
    }

    @NonNull
    private MessageViewInfo createErrorStateMessageViewInfo() {
        boolean isMessageIncomplete = !localMessage.isSet(Flag.X_DOWNLOADED_FULL);
        return MessageViewInfo.createWithErrorState(localMessage, isMessageIncomplete);
    }

    private void cancelAndClearDecodeLoader() {
        loaderManager.destroyLoader(DECODE_MESSAGE_LOADER_ID);
    }

    private final DecodeMessageLoaderCallbacks decodeMessageLoaderCallback = new DecodeMessageLoaderCallbacks();

    private class DecodeMessageLoaderCallbacks implements LoaderCallbacks<MessageViewInfo> {
        private Loader<MessageViewInfo> lastResultLoader;
        private MessageViewInfo messageViewInfo;

        private boolean failedFor(Loader<MessageViewInfo> loader) {
            return loader == lastResultLoader && messageViewInfo == null;
        }

        @Override
        public Loader<MessageViewInfo> onCreateLoader(int id, Bundle args) {
            if (id != DECODE_MESSAGE_LOADER_ID) {
                throw new IllegalStateException("loader id must be message decoder id");
            }
            return new LocalMessageExtractorLoader(
                context,
                accountManager,
                localMessage,
                messageCryptoAnnotations,
                messageViewInfoExtractor,
                includePlainText,
                sourceGeneration,
                readerQaTrace,
                selectedReader ? readerProjection : null
            );
        }

        @Override
        public void onLoadFinished(Loader<MessageViewInfo> loader, MessageViewInfo messageViewInfo) {
            if (retiredComposeSource) return;
            if (loader.getId() != DECODE_MESSAGE_LOADER_ID) {
                throw new IllegalStateException("loader id must be message decoder id");
            }

            // A decoder's first null result is a failure, not a duplicate delivery.
            if (loader == lastResultLoader && messageViewInfo == this.messageViewInfo) {
                return;
            }

            lastResultLoader = loader;
            this.messageViewInfo = messageViewInfo;
            ReaderHandlerQaTiming timing = handlerTimingForQa();
            if (timing != null) {
                if (messageViewInfo != null && messageViewInfo.message == localMessage &&
                        loader instanceof LocalMessageExtractorLoader source) {
                    long generation = source.sourceGenerationForHandlerQa(messageViewInfo);
                    WeakReference<MessageLoaderHelper> helperRef = new WeakReference<>(MessageLoaderHelper.this);
                    WeakReference<LocalMessageExtractorLoader> sourceRef = new WeakReference<>(source);
                    timing.sourceDelivered(messageViewInfo, generation, sourceGeneration, () -> {
                        MessageLoaderHelper helper = helperRef.get();
                        LocalMessageExtractorLoader current = sourceRef.get();
                        return helper != null && current != null && helper.ownsHandlerSourceForQa(current, generation);
                    });
                } else {
                    timing.invalidate(ReaderHandlerQaTiming.Reason.SOURCE_REPLACED);
                }
            }
            onDecodeMessageFinished(messageViewInfo);
        }

        @Override
        public void onLoaderReset(Loader<MessageViewInfo> loader) {
            if (loader.getId() != DECODE_MESSAGE_LOADER_ID) {
                throw new IllegalStateException("loader id must be message decoder id");
            }

            if (lastResultLoader == loader) {
                invalidateHandlerSourceForQa();
                lastResultLoader = null;
                messageViewInfo = null;
            }
        }
    }


    // download missing body

    private void startDownloadingMessageBody(boolean downloadComplete) {
        if (downloadComplete) {
            MessagingController.getInstance().loadMessageRemote(
                account.getId(), messageReference.getFolderId(), messageReference.getUid(), downloadMessageListener);
        } else {
            MessagingController.getInstance().loadMessageRemotePartial(
                account.getId(), messageReference.getFolderId(), messageReference.getUid(), downloadMessageListener);
        }
    }

    private void onMessageDownloadFinished() {
        if (callback == null) {
            return;
        }

        if (requireCompleteMessage) {
            completeMessageDownloadFinished = true;
        }
        cancelAndClearLocalMessageLoader();
        cancelAndClearDecodeLoader();
        cancelAndClearCryptoOperation();

        startOrResumeLocalMessageLoader();
    }

    private void onDownloadMessageFailed(final Throwable t) {
        invalidateHandlerSourceForQa();
        if (callback == null) {
            return;
        }

        if (t instanceof IllegalArgumentException) {
            callback.onDownloadErrorMessageNotFound();
        } else {
            callback.onDownloadErrorNetworkError();
        }
    }

    MessagingListener downloadMessageListener = new SimpleMessagingListener() {
        @Override
        public void loadMessageRemoteFinished(final AccountId accountId, final long folderId, final String uid) {
            handler.post(() -> {
                if (!messageReference.equals(accountId, folderId, uid)) {
                    return;
                }
                onMessageDownloadFinished();
            });
        }

        @Override
        public void loadMessageRemoteFailed(final AccountId accountId, long folderId, String uid, final Throwable t) {
            handler.post(new Runnable() {
                @Override
                public void run() {
                    if (!messageReference.equals(accountId, folderId, uid)) {
                        return;
                    }
                    onDownloadMessageFailed(t);
                }
            });
        }
    };


    // callback interface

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
