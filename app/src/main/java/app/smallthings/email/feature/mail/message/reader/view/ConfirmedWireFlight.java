package app.smallthings.email.legacy.view;

import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.function.Predicate;

/** One confirmed destination. Only worker entry points may wait. */
final class ConfirmedWireFlight<T> {
    static final class Ticket<T> {}
    private Ticket<T> current;
    private Ticket<T> running;
    private Ticket<T> claimed;
    private String source;
    private FutureTask<T> work;

    static boolean matchesViewport(int width, int height, float density, float scale, boolean dark,
                                   int actualWidth, int actualHeight, float actualDensity, float actualScale, boolean actualDark) {
        return width > 0 && height > 0 && width == actualWidth && height == actualHeight &&
                density == actualDensity && scale == actualScale && dark == actualDark;
    }

    synchronized Ticket<T> reserve() {
        retire();
        if (running != null) return null;
        current = new Ticket<>();
        return current;
    }

    synchronized void retire() { retire(current); claimed = null; }

    synchronized void retire(Ticket<T> ticket) {
        if (ticket == claimed) claimed = null;
        if (ticket == current) {
            current = null;
            source = null;
            work = null;
        }
    }

    synchronized boolean live(Ticket<T> ticket) { return current == ticket; }

    void startWorker(Ticket<T> ticket, String projected, Predicate<T> retain, Callable<T> build) {
        FutureTask<T> task;
        synchronized (this) {
            if (current != ticket || running != null) return;
            running = ticket;
            source = projected;
            task = new FutureTask<>(build);
            work = task;
        }
        try {
            task.run();
            if (!retain.test(result(task))) {
                synchronized (this) { if (current == ticket) retire(ticket); }
            }
        } finally {
            synchronized (this) { if (running == ticket) running = null; }
        }
    }

    T claimWorker(Ticket<T> ticket, String projected) {
        FutureTask<T> task;
        String expected;
        synchronized (this) {
            if (current != ticket) return null;
            expected = source;
            task = work;
            retire(ticket);
            if (task == null) return null;
            claimed = ticket;
        }
        try {
            if (!expected.equals(projected)) return null;
            task.run();
            T value;
            try {
                value = result(task);
            } catch (java.util.concurrent.CancellationException canceled) {
                throw canceled;
            } catch (RuntimeException | LinkageError failed) {
                // Ordinary selected producer owns retry and its existing fallback/error policy.
                return null;
            }
            synchronized (this) { return claimed == ticket ? value : null; }
        } finally {
            synchronized (this) { if (claimed == ticket) claimed = null; }
        }
    }

    private static <T> T result(FutureTask<T> task) {
        try {
            return task.get();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new java.util.concurrent.CancellationException("Selected layout retired");
        } catch (ExecutionException failure) {
            Throwable cause = failure.getCause();
            if (cause instanceof Error) throw (Error) cause;
            if (cause instanceof RuntimeException) throw (RuntimeException) cause;
            throw new IllegalStateException(cause);
        }
    }
}
