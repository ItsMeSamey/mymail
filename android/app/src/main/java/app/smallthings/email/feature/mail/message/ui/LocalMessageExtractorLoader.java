package app.smallthings.email.legacy.ui.message;


import android.content.Context;
import app.smallthings.email.compat.html.cleaner.ReaderHtmlCache;

import androidx.annotation.Nullable;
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
        @Nullable ReaderOpenQaTrace.Trace readerQaTrace
    ) {
        super(context);
        this.accountManager = accountManager;
        this.message = message;
        this.annotations = annotations;
        this.includesPlainText = includePlainText;
        this.sourceGeneration = sourceGeneration;
        this.readerQaTrace = readerQaTrace;
        this.messageViewInfoExtractor = includePlainText ?
                messageViewInfoExtractor : messageViewInfoExtractor.forHtmlDisplayOnly();
    }

    /** The selected read already completed the same extractor on this exact in-memory message. */
    public void setPreparedSelectedResult(MessageViewInfo info) {
        if (info.message != message) throw new IllegalArgumentException("Wrong selected message");
        messageViewInfo = info;
    }

    @Override
    protected void onStartLoading() {
        if (messageViewInfo != null) {
            super.deliverResult(messageViewInfo);
        }

        if (ReaderLoad.start(takeContentChanged(), messageViewInfo != null, true) == ReaderLoad.FORCE) {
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
            if (owner != null && readerQaTrace != null) {
                owner = owner.withQaObserver(phase -> {
                    readerQaTrace.mark(phase);
                    return kotlin.Unit.INSTANCE;
                });
            }
            LegacyAccount account = accountManager.findById(message.getAccountId());
            boolean isOpenPgpProviderConfigured = account != null && account.isOpenPgpProviderConfigured();
            MessageViewInfo result = messageViewInfoExtractor.extractMessageForView(message, annotations,
                    isOpenPgpProviderConfigured, account == null ? null : owner);
            if (readerQaTrace != null) readerQaTrace.mark("extract-worker-result");
            return result;
        } catch (Exception e) {
            Log.e(TAG, e, "Error while decoding message");
            return null;
        }
    }

    public boolean isCreatedFor(LocalMessage localMessage, MessageCryptoAnnotations messageCryptoAnnotations,
            boolean needPlainText) {
        return ReaderLoad.decoderMatches(message == localMessage, annotations == messageCryptoAnnotations,
                needPlainText, includesPlainText, messageViewInfo != null && messageViewInfo.textPlainFormatted != null);
    }
}
