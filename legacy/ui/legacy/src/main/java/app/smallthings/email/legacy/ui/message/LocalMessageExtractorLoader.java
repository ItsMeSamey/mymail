package app.smallthings.email.legacy.ui.message;


import android.content.Context;
import app.smallthings.email.compat.html.cleaner.ReaderHtmlCache;

import androidx.annotation.Nullable;
import app.smallthings.email.legacy.view.ReaderWorkerProjection;
import androidx.annotation.WorkerThread;
import androidx.loader.content.AsyncTaskLoader;
import app.smallthings.email.legacy.mailstore.LocalMessage;
import app.smallthings.email.legacy.mailstore.MessageCryptoAnnotations;
import app.smallthings.email.legacy.mailstore.MessageViewInfo;
import app.smallthings.email.legacy.mailstore.MessageViewInfoExtractor;
import app.smallthings.email.core.android.account.LegacyAccount;
import app.smallthings.email.core.android.account.LegacyAccountManager;
import app.smallthings.email.core.android.common.view.ReaderOpenQaTrace;
import app.smallthings.email.legacy.logging.Log;


public class LocalMessageExtractorLoader extends AsyncTaskLoader<MessageViewInfo> {
    private static final String TAG = "LocalMessageExtractorLoader";

    private final MessageViewInfoExtractor messageViewInfoExtractor;
    private final boolean includesPlainText;
    private final long sourceGeneration;
    @Nullable private final ReaderWorkerProjection.Slot projectionSlot;
    @Nullable private final ReaderOpenQaTrace.Trace readerQaTrace;

    private LegacyAccountManager accountManager;

    private final LocalMessage message;
    private MessageViewInfo messageViewInfo;
    @Nullable
    private MessageCryptoAnnotations annotations;

    public LocalMessageExtractorLoader(
        Context context,
        LegacyAccountManager accountManager,
        LocalMessage message,
        @Nullable MessageCryptoAnnotations annotations,
        MessageViewInfoExtractor messageViewInfoExtractor,
        boolean includePlainText,
        long sourceGeneration,
        @Nullable ReaderOpenQaTrace.Trace readerQaTrace,
        @Nullable ReaderWorkerProjection projection
    ) {
        super(context);
        this.accountManager = accountManager;
        this.message = message;
        this.annotations = annotations;
        this.includesPlainText = includePlainText;
        this.sourceGeneration = sourceGeneration;
        projectionSlot = projection != null && sourceGeneration >= 0 ?
                projection.newSlot(sourceGeneration) : null;
        this.readerQaTrace = readerQaTrace;
        this.messageViewInfoExtractor = includePlainText ?
                messageViewInfoExtractor : messageViewInfoExtractor.forHtmlDisplayOnly();
    }

    @Override
    protected void onStartLoading() {
        if (messageViewInfo != null) {
            super.deliverResult(messageViewInfo);
        }

        if (takeContentChanged() || messageViewInfo == null) {
            forceLoad();
        }
    }

    @Override
    public void deliverResult(MessageViewInfo messageViewInfo) {
        if (readerQaTrace != null) readerQaTrace.mark("extract-main-delivery-start");
        this.messageViewInfo = messageViewInfo;
        super.deliverResult(messageViewInfo);
    }

    @Override
    @WorkerThread
    public MessageViewInfo loadInBackground() {
        try {
            if (readerQaTrace != null) readerQaTrace.mark("extract-worker-start");
            ReaderHtmlCache.Message owner = messageViewInfoExtractor.beginReaderDocument(message, sourceGeneration);
            if (owner != null && readerQaTrace != null && readerQaTrace.getHasPhaseObserver()) {
                owner = owner.withQaObserver(phase -> {
                    readerQaTrace.mark(phase);
                    return kotlin.Unit.INSTANCE;
                });
            }
            LegacyAccount account = accountManager.findById(message.getAccountId());
            boolean isOpenPgpProviderConfigured = account != null && account.isOpenPgpProviderConfigured();
            MessageViewInfo result = messageViewInfoExtractor.extractMessageForView(message, annotations,
                    isOpenPgpProviderConfigured, account == null ? null : owner);
            if (projectionSlot != null && result != null) {
                try {
                    projectionSlot.prepare(result, readerQaTrace);
                } catch (RuntimeException e) {
                    // Best-effort preparation must not change authoritative decode success.
                }
            }
            if (readerQaTrace != null) readerQaTrace.mark("extract-worker-result");
            return result;
        } catch (Exception e) {
            Log.e(TAG, e, "Error while decoding message");
            return null;
        }
    }

    @Nullable
    public ReaderWorkerProjection.Prepared takeProjection(
            ReaderWorkerProjection owner, long generation, MessageViewInfo result) {
        return projectionSlot != null && result.message == message ?
                projectionSlot.take(owner, generation, result) : null;
    }

    @Override
    protected void onReset() {
        if (projectionSlot != null) projectionSlot.retire();
        super.onReset();
    }

    public long sourceGenerationForHandlerQa(MessageViewInfo result) {
        return messageViewInfo == result && result.message == message ? sourceGeneration : -1L;
    }

    public boolean isCreatedFor(LocalMessage localMessage, MessageCryptoAnnotations messageCryptoAnnotations,
            boolean needPlainText) {
        boolean hasRequestedFormat = !needPlainText || includesPlainText ||
                (messageViewInfo != null && messageViewInfo.textPlainFormatted != null);
        return hasRequestedFormat && annotations == messageCryptoAnnotations && message == localMessage;
    }
}
