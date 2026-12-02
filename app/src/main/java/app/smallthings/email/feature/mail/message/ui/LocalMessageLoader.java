package app.smallthings.email.legacy.ui.message;


import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;

import android.content.Context;
import androidx.loader.content.AsyncTaskLoader;
import androidx.core.os.OperationCanceledException;
import androidx.annotation.Nullable;

import app.smallthings.email.compat.html.cleaner.ReaderHtmlCache;
import app.smallthings.email.core.android.common.view.ReaderOpenQaTrace;
import app.smallthings.email.feature.account.AccountId;
import app.smallthings.email.legacy.logging.Log;
import app.smallthings.email.compat.legacy.message.controller.MessageReference;
import app.smallthings.email.legacy.controller.MessagingController;
import app.smallthings.email.core.common.exception.MessagingException;
import app.smallthings.email.legacy.mailstore.LocalMessage;


public class LocalMessageLoader extends AsyncTaskLoader<LocalMessage> {
    private static final String TAG = "LocalMessageLoader";

    private final MessagingController controller;
    private final AccountId accountId;
    private final MessageReference messageReference;
    private final boolean onlyLoadMetadata;
    private final boolean loadDraftForEditing;
    private final boolean selectedReader;
    private LocalMessage message;
    private volatile InitialRead initialRead;
    private boolean backgroundLoadRequested;
    @Nullable private final ReaderOpenQaTrace.Trace initialTrace;
    private boolean tracedEnqueue;
    private boolean lastReadWasTraced;
    private LocalMessage lastRead;
    private long lastGeneration = -1L;

    public static final class InitialRead extends FutureTask<LocalMessage> {
        private final long generation;
        @Nullable private final ReaderOpenQaTrace.Trace trace;
        @Nullable private volatile LocalMessage completedMessage;
        @Nullable public app.smallthings.email.legacy.activity.SelectedReaderBody selectedBody;

        public InitialRead(Callable<LocalMessage> operation) {
            this(ReaderHtmlCache.shared.currentGeneration(), operation);
        }

        public InitialRead(long sourceGeneration, Callable<LocalMessage> operation) {
            this(sourceGeneration, null, operation);
        }

        public InitialRead(long sourceGeneration, @Nullable ReaderOpenQaTrace.Trace trace, Callable<LocalMessage> operation) {
            super(operation);
            generation = sourceGeneration;
            this.trace = trace;
        }

        @Override
        protected void done() {
            if (isCancelled()) return;

            try {
                // FutureTask invokes done() after publishing the terminal state.
                completedMessage = get();
            } catch (ExecutionException ignored) {
                // The worker path retains responsibility for reporting failed reads.
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
        }
    }

    public synchronized long readerGenerationFor(LocalMessage result) {
        return result != null && result == lastRead ? lastGeneration : -1L;
    }

    public synchronized boolean isTracedInitialResult(LocalMessage result, ReaderOpenQaTrace.Trace trace) {
        return trace == initialTrace && lastReadWasTraced && result == lastRead;
    }

    private synchronized LocalMessage recordRead(LocalMessage result, long generation, boolean traced) {
        lastRead = result;
        lastGeneration = generation;
        if (initialTrace != null) lastReadWasTraced = traced;
        return result;
    }

    public LocalMessageLoader(Context context, MessagingController controller, AccountId accountId,
            MessageReference messageReference, boolean onlyLoadMetaData, InitialRead initialRead) {
        this(context, controller, accountId, messageReference, onlyLoadMetaData, initialRead, false);
    }

    public LocalMessageLoader(Context context, MessagingController controller, AccountId accountId,
            MessageReference messageReference, boolean onlyLoadMetaData, InitialRead initialRead, boolean loadDraftForEditing) {
        this(context, controller, accountId, messageReference, onlyLoadMetaData, initialRead, loadDraftForEditing, false);
    }

    public LocalMessageLoader(Context context, MessagingController controller, AccountId accountId,
            MessageReference messageReference, boolean onlyLoadMetaData, InitialRead initialRead,
            boolean loadDraftForEditing, boolean selectedReader) {
        super(context);
        this.selectedReader = selectedReader;
        this.loadDraftForEditing = loadDraftForEditing;
        this.controller = controller;
        this.accountId = accountId;
        this.messageReference = messageReference;
        this.onlyLoadMetadata = onlyLoadMetaData;
        this.initialRead = loadDraftForEditing ? null : initialRead;
        initialTrace = this.initialRead != null ? this.initialRead.trace : null;
    }

    @Override
    protected void onStartLoading() {
        if (message != null) {
            super.deliverResult(message);
        }

        boolean contentChanged = takeContentChanged();
        if (!contentChanged && message == null && !backgroundLoadRequested && deliverCompletedInitialRead()) {
            return;
        }

        if (contentChanged || message == null) {
            forceLoad();
        }
    }

    private boolean deliverCompletedInitialRead() {
        InitialRead selectedRead = initialRead;
        LocalMessage result = selectedRead != null ? selectedRead.completedMessage : null;
        if (result == null) return false;

        initialRead = null;
        recordRead(result, selectedRead.generation, selectedRead.trace != null);
        if (selectedRead.trace != null) selectedRead.trace.mark("local-loader-completed-read");
        deliverResult(result);
        return true;
    }

    @Override
    protected void onForceLoad() {
        backgroundLoadRequested = true;
        if (initialTrace != null && !tracedEnqueue) {
            tracedEnqueue = true;
            initialTrace.mark("local-loader-force-load");
        }
        super.onForceLoad();
    }

    @Override
    public void deliverResult(LocalMessage message) {
        this.message = message;
        super.deliverResult(message);
    }

    @Override
    public LocalMessage loadInBackground() {
        try {
            InitialRead selectedRead = initialRead;
            if (selectedRead != null) {
                // If IO did not pick it up yet, run here. FutureTask executes its callable only once.
                if (selectedRead.trace != null) selectedRead.trace.mark("local-loader-claim");
                try {
                    selectedRead.run();
                    LocalMessage result = recordRead(selectedRead.get(), selectedRead.generation, selectedRead.trace != null);
                    if (selectedRead.trace != null) selectedRead.trace.mark("local-loader-result");
                    return result;
                } finally {
                    initialRead = null;
                }
            }
            long generation = ReaderHtmlCache.shared.currentGeneration();
            LocalMessage result = onlyLoadMetadata ? loadMessageMetadataFromDatabase() : loadMessageFromDatabase();
            return recordRead(result, generation, false);
        } catch (Exception e) {
            Throwable cause = e instanceof ExecutionException ? e.getCause() : e;
            if (selectedReader && cause instanceof CancellationException) throw new OperationCanceledException();
            Log.e(TAG, e, "Error while loading message from database");
            return null;
        }
    }

    @Override
    public void cancelLoadInBackground() {
        super.cancelLoadInBackground();
        cancelSelectedInitialRead();
    }

    @Override
    protected void onReset() {
        super.onReset();
        cancelSelectedInitialRead();
    }

    private void cancelSelectedInitialRead() {
        InitialRead read = initialRead;
        if (selectedReader && read != null) {
            read.cancel(false);
            initialRead = null;
        }
    }

    private LocalMessage loadMessageMetadataFromDatabase() throws MessagingException {
        return controller.loadMessageMetadata(accountId, messageReference.getFolderId(), messageReference.getUid());
    }

    private LocalMessage loadMessageFromDatabase() throws MessagingException {
        if (loadDraftForEditing) {
            return controller.loadDraftForEditing(accountId, messageReference.getFolderId(), messageReference.getUid());
        }
        if (selectedReader) {
            return controller.loadSelectedReaderMessage(accountId, messageReference.getFolderId(), messageReference.getUid(),
                    () -> !isLoadInBackgroundCanceled());
        }
        return controller.loadMessage(accountId, messageReference.getFolderId(), messageReference.getUid());
    }

    public boolean isCreatedFor(MessageReference messageReference, boolean draftForEditing) {
        return isCreatedFor(messageReference, draftForEditing, false);
    }

    public boolean isCreatedFor(MessageReference messageReference, boolean draftForEditing, boolean selectedReader) {
        return this.messageReference.equals(messageReference) && loadDraftForEditing == draftForEditing &&
                this.selectedReader == selectedReader;
    }
}
