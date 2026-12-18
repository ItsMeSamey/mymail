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
import app.smallthings.email.legacy.mailstore.LocalMessage;

import static app.smallthings.email.legacy.ui.message.ReaderLoad.*;


public class LocalMessageLoader extends AsyncTaskLoader<LocalMessage> {
    private static final String TAG = "LocalMessageLoader";

    private final MessagingController controller;
    private final AccountId accountId;
    private final MessageReference messageReference;
    private final int plan;
    private LocalMessage message;
    private volatile InitialRead initialRead;
    private int flight;
    @Nullable private final ReaderOpenQaTrace.Trace initialTrace;
    private LocalMessage lastRead;
    private long lastReceipt = -1L;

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

    public synchronized long readerReceiptFor(LocalMessage result, @Nullable ReaderOpenQaTrace.Trace trace) {
        if (result == null || result != lastRead || lastReceipt == -1L) return -1L;
        return trace == initialTrace ? lastReceipt : lastReceipt & ~1L;
    }

    private synchronized LocalMessage recordRead(LocalMessage result, long generation, boolean traced) {
        lastRead = result;
        // The low bit is a trace witness, not part of the epoch. An invalid tag never confers cache authority.
        lastReceipt = result == null || generation < 0 || generation > Long.MAX_VALUE >>> 1
                ? -1L : generation << 1 | (traced ? 1L : 0L);
        return result;
    }

    private synchronized int flight(int event, boolean first, boolean second) {
        long next = transition(flight, event, first, second, false);
        flight = (int) (next >>> 8);
        return (int) next & 255;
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
        plan = readPlan(onlyLoadMetaData, loadDraftForEditing, selectedReader);
        this.controller = controller;
        this.accountId = accountId;
        this.messageReference = messageReference;
        this.initialRead = (plan & DRAFT_OWNER) != 0 ? null : initialRead;
        initialTrace = this.initialRead != null ? this.initialRead.trace : null;
    }

    @Override
    protected void onStartLoading() {
        if (message != null) {
            super.deliverResult(message);
        }

        int action = flight(ACTIVATE_LOCAL, takeContentChanged(), message != null);
        if (action == HOLD) return;
        if (action == TRY_INITIAL && deliverCompletedInitialRead()) return;
        forceLoad();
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
        if (flight(FORCE_LOCAL, initialTrace != null, false) == MARK_FORCE) initialTrace.mark("local-loader-force-load");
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
            long folder = messageReference.getFolderId();
            String uid = messageReference.getUid();
            LocalMessage result = switch (plan & QUERY_MASK) {
                case HEADER -> controller.loadMessageMetadata(accountId, folder, uid);
                case DRAFT -> controller.loadDraftForEditing(accountId, folder, uid);
                case READER -> controller.loadSelectedReaderMessage(accountId, folder, uid,
                        () -> !isLoadInBackgroundCanceled());
                case NORMAL -> controller.loadMessage(accountId, folder, uid);
                default -> throw new IllegalStateException("Unknown reader query");
            };
            return recordRead(result, generation, false);
        } catch (Exception e) {
            Throwable cause = e instanceof ExecutionException ? e.getCause() : e;
            if (flight(LOCAL_FAILURE, (plan & SELECTED_OWNER) != 0, cause instanceof CancellationException) == CANCELED) {
                throw new OperationCanceledException();
            }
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
        if (read == null || flight(CANCEL_LOCAL, (plan & SELECTED_OWNER) != 0, false) != CANCELED) return;
        read.cancel(false);
        initialRead = null;
    }

    public boolean isCreatedFor(MessageReference messageReference, boolean draftForEditing) {
        return isCreatedFor(messageReference, draftForEditing, false);
    }

    public boolean isCreatedFor(MessageReference messageReference, boolean draftForEditing, boolean selectedReader) {
        return this.messageReference.equals(messageReference) && ((plan & DRAFT_OWNER) != 0) == draftForEditing &&
                ((plan & SELECTED_OWNER) != 0) == selectedReader;
    }
}
