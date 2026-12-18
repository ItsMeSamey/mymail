package org.smallthingz.blitz;

import android.os.Handler;
import android.os.Looper;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** One replaceable task per view, sharing a bounded execution queue with the other reader views. */
final class MailRenderWork {
    private static final ThreadPoolExecutor PICTURES = pool();
    private static final ThreadPoolExecutor DOCUMENTS = pool();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private final ThreadPoolExecutor workers;

    MailRenderWork() { this(PICTURES); }

    private MailRenderWork(ThreadPoolExecutor workers) { this.workers = workers; }

    static MailRenderWork forDocuments() { return new MailRenderWork(DOCUMENTS); }

    private static ThreadPoolExecutor pool() {
        ThreadPoolExecutor executor = new ThreadPoolExecutor(2, 2, 30, TimeUnit.SECONDS,
                new ArrayBlockingQueue<Runnable>(16));
        executor.allowCoreThreadTimeOut(true);
        return executor;
    }

    static void onMain(Runnable action) { MAIN.post(action); }
    private Future<?> pending;
    private Runnable retry;

    // Submission and cancellation belong to the main thread. No admission path runs image work on it.
    void submit(Runnable task) {
        if (ViewTree.Library.SchedulerGate.ready()) submitNative(task);
        else submitFallback(task);
    }

    private void submitFallback(Runnable task) {
        cancelFallback();
        try {
            pending = workers.submit(task);
        } catch (RejectedExecutionException full) {
            retry = retryCallback(task);
            MAIN.postDelayed(retry, 100);
        }
    }

    // Stock Handler requires a Java Runnable until the shared scheduler is available.
    private Runnable retryCallback(Runnable task) {
        return () -> {
            if (ViewTree.Library.SchedulerGate.ready()) {
                retryNative(task);
            } else {
                retry = null;
                submitFallback(task);
            }
        };
    }

    void cancel() {
        if (ViewTree.Library.SchedulerGate.ready()) cancelNative();
        else cancelFallback();
    }

    private native void retryNative(Runnable task);
    private native void submitNative(Runnable task);
    private native void cancelNative();

    private void cancelFallback() {
        if (retry != null) {
            MAIN.removeCallbacks(retry);
            retry = null;
        }
        if (pending != null) {
            pending.cancel(true);
            workers.remove((Runnable) pending);
            pending = null;
        }
    }
}
