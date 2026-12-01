package app.smallthings.email.legacy.provider;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.AsyncTask;
import android.os.SystemClock;
import androidx.core.content.ContextCompat;
import app.smallthings.email.legacy.logging.Log;

import java.io.File;
import java.io.IOException;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.SecureDirectoryStream;
import java.nio.file.attribute.BasicFileAttributeView;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Predicate;

/** Owns the screen-off subscription for one app-private temporary-file directory. */
final class TemporaryFileCleanup {
    static final long MINIMUM_AGE_MS = 3 * 60_000L;
    private static final long SWEEP_BUDGET_MS = 5_000L;

    private final String tag;
    private final String directory;
    private final Predicate<String> inUse;
    private final Executor executor;
    private BroadcastReceiver receiver;
    private long generation;
    private boolean running;
    private boolean warnedAboutUnsupportedFileSystem;

    TemporaryFileCleanup(String tag, String directory, Predicate<String> inUse) {
        this(tag, directory, inUse, AsyncTask.THREAD_POOL_EXECUTOR);
    }

    TemporaryFileCleanup(String tag, String directory, Predicate<String> inUse, Executor executor) {
        this.tag = tag;
        this.directory = directory;
        this.inUse = inUse;
        this.executor = executor;
    }

    synchronized void fileCreated(Context context) {
        generation++;
        if (receiver != null) return;
        BroadcastReceiver next = new BroadcastReceiver() {
            @Override public void onReceive(Context sender, Intent intent) {
                if (Intent.ACTION_SCREEN_OFF.equals(intent.getAction())) {
                    schedule(context, goAsync());
                }
            }
        };
        ContextCompat.registerReceiver(context, next, new IntentFilter(Intent.ACTION_SCREEN_OFF),
                ContextCompat.RECEIVER_NOT_EXPORTED);
        receiver = next;
    }

    void schedule(Context context, BroadcastReceiver.PendingResult pending) {
        final long ticket;
        synchronized (this) {
            if (running) {
                if (pending != null) pending.finish();
                return;
            }
            running = true;
            ticket = generation;
        }

        long deadline = SystemClock.elapsedRealtime() + SWEEP_BUDGET_MS;
        try {
            executor.execute(() -> {
                try {
                    boolean empty = sweep(context, deadline);
                    synchronized (this) {
                        if (empty && ticket == generation && receiver != null) {
                            context.unregisterReceiver(receiver);
                            receiver = null;
                        }
                    }
                } finally {
                    finish(pending);
                }
            });
        } catch (RejectedExecutionException e) {
            finish(pending);
            Log.w(tag, "Temporary-file cleanup will retry on a later event");
        }
    }

    private void finish(BroadcastReceiver.PendingResult pending) {
        synchronized (this) { running = false; }
        if (pending != null) pending.finish();
    }

    boolean sweep(Context context) {
        return sweep(context, Long.MAX_VALUE);
    }

    private boolean sweep(Context context, long deadline) {
        long threshold = System.currentTimeMillis() - MINIMUM_AGE_MS;
        return withChildren(context.getCacheDir(), true, false, children -> deleteExpired(children, threshold, deadline));
    }

    interface DirectoryAction<T> {
        T apply(SecureDirectoryStream<Path> children) throws IOException;
    }

    <T> T withChildren(File cacheDirectory, T absent, T unavailable, DirectoryAction<T> action) {
        if (cacheDirectory == null) return unavailable;
        Path cache = cacheDirectory.toPath();
        Path data = cache.getParent();
        if (data == null || cache.getFileName() == null) return unavailable;
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(data)) {
            // Android supplies the application's data parent. Anchor both cache and the provider
            // subdirectory without following replacements of either final component.
            if (!(stream instanceof SecureDirectoryStream)) {
                warnAboutUnsupportedFileSystem();
                return unavailable;
            }
            SecureDirectoryStream<Path> dataHandle = (SecureDirectoryStream<Path>) stream;
            Path cacheName = cache.getFileName();
            if (!attributes(dataHandle, cacheName).isDirectory()) return unavailable;
            try (SecureDirectoryStream<Path> cacheHandle = dataHandle.newDirectoryStream(cacheName, LinkOption.NOFOLLOW_LINKS)) {
                Path name = cache.getFileSystem().getPath(directory);
                if (!attributes(cacheHandle, name).isDirectory()) return absent;
                try (SecureDirectoryStream<Path> children = cacheHandle.newDirectoryStream(name, LinkOption.NOFOLLOW_LINKS)) {
                    return action.apply(children);
                }
            }
        } catch (NoSuchFileException ignored) {
            return absent;
        } catch (IOException | DirectoryIteratorException | SecurityException e) {
            Log.w(tag, "Could not complete temporary-file cleanup");
            return unavailable;
        }
    }

    private boolean deleteExpired(SecureDirectoryStream<Path> children, long threshold, long deadline) throws IOException {
        boolean empty = true;
        for (Path entry : children) {
            if (SystemClock.elapsedRealtime() >= deadline) return false;
            Path leaf = entry.getFileName();
            try {
                BasicFileAttributes status = attributes(children, leaf);
                if (!status.isRegularFile()) continue;
                if (status.lastModifiedTime().toMillis() < threshold && !inUse.test(leaf.toString())) {
                    children.deleteFile(leaf);
                } else {
                    empty = false;
                }
            } catch (NoSuchFileException ignored) {
                // The consumer already removed this entry.
            }
        }
        return empty;
    }

    private synchronized void warnAboutUnsupportedFileSystem() {
        if (!warnedAboutUnsupportedFileSystem) {
            warnedAboutUnsupportedFileSystem = true;
            Log.w(tag, "Temporary-file cleanup deferred: filesystem lacks directory-relative deletion");
        }
    }

    static BasicFileAttributes attributes(SecureDirectoryStream<Path> parent, Path name) throws IOException {
        return parent.getFileAttributeView(name, BasicFileAttributeView.class, LinkOption.NOFOLLOW_LINKS)
                .readAttributes();
    }
}
