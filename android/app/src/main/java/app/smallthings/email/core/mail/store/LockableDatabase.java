package app.smallthings.email.legacy.mailstore;

import app.smallthings.email.backend.MailNativeLibrary;
import app.smallthings.email.backend.ThreadHeaderBackend;
import app.smallthings.email.feature.search.sql.StoreSql;
import app.smallthings.email.compat.html.cleaner.ReaderHtmlCache;


import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReadWriteLock;
import java.util.concurrent.locks.ReentrantReadWriteLock;

import android.content.ContentValues;
import android.content.Context;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteStatement;
import android.os.Build;

import app.smallthings.email.legacy.LegacyMail;
import app.smallthings.email.legacy.helper.FileHelper;
import app.smallthings.email.core.common.exception.MessagingException;
import app.smallthings.email.legacy.logging.Log;
import app.smallthings.email.core.preference.GeneralSettingsManager;

import static java.lang.System.currentTimeMillis;


public class LockableDatabase {
    private static final String TAG = "LockableDatabase";


    /**
     * Callback interface for DB operations. Concept is similar to Spring
     * HibernateCallback.
     *
     * @param <T>
     *            Return value type for {@link #doDbWork(SQLiteDatabase)}
     */
    public interface DbCallback<T> {
        /**
         * @param db
         *            The locked database on which the work should occur. Never
         *            <code>null</code>.
         * @return Any relevant data. Can be <code>null</code>.
         */
        T doDbWork(SQLiteDatabase db) throws MessagingException;
    }

    public interface SchemaDefinition {
        int getVersion();

        /**
         * @param db Never <code>null</code>.
         */
        void initializeDatabase(SQLiteDatabase db);

        default void ensureCurrentExtensions(SQLiteDatabase db) {
        }
    }

    private SQLiteDatabase mDb;
    /**
     * Reentrant read lock
     */
    private final Lock mReadLock;
    /**
     * Reentrant write lock (if you lock it 2x from the same thread, you have to
     * unlock it 2x to release it)
     */
    private final Lock mWriteLock;

    {
        final ReadWriteLock lock = new ReentrantReadWriteLock(true);
        mReadLock = lock.readLock();
        mWriteLock = lock.writeLock();
    }

    private Context context;
    private final StorageFilesProvider storageFilesProvider;

    /**
     * {@link ThreadLocal} to check whether a DB transaction is occurring in the
     * current {@link Thread}.
     *
     * @see #execute(boolean, DbCallback)
     */
    public boolean isInTransactionOnCurrentThread() {
        return inTransaction.get() != null;
    }

    private static final ThreadHeaderBackend parts = ThreadHeaderBackend.INSTANCE;
    private final ThreadLocal<Boolean> inTransaction = new ThreadLocal<>();
    private final ThreadLocal<PartEffects> partEffects = new ThreadLocal<>();

    // Each native call authenticates this exact receiver in the calling thread's live registry.
    private native long newPartEffectsV4();
    private native long recordPartEffectV4(long token, long id, boolean retire, int callback);
    private native long partPinV4(long token, long replacement);
    private native long[] cleanupPartEffectsV4(long token, boolean committed, long offset, long[] page);
    private native void freePartEffectsV4(long token);

    private final class PartEffects {
        final long handle;
        final ArrayList<Runnable> callbacks = new ArrayList<>();
        // Shadow the Rust observation; repeated inserts need no bridge call.
        long highWater = -1;

        PartEffects() {
            MailNativeLibrary.INSTANCE.load();
            handle = newPartEffectsV4();
        }

        void register(long id, boolean retire, Runnable action) {
            int index = action == null ? -1 : callbacks.size();
            if (index >= 0) callbacks.add(action);
            boolean recorded = false;
            try {
                long result = recordPartEffectV4(handle, id, retire, index);
                if (result != Long.MIN_VALUE) {
                    highWater = result;
                    recorded = true;
                }
            } finally {
                if (!recorded && index >= 0) callbacks.remove(index);
            }
        }
    }

    private SchemaDefinition mSchemaDefinition;
    private GeneralSettingsManager generalSettingsManager;

    public LockableDatabase(Context context, StorageFilesProvider storageFilesProvider,
            SchemaDefinition schemaDefinition, GeneralSettingsManager generalSettingsManager) {
        this.context = context;
        this.storageFilesProvider = storageFilesProvider;
        this.mSchemaDefinition = schemaDefinition;
        this.generalSettingsManager = generalSettingsManager;
    }

    /**
     * Lock the storage for shared operations (concurrent threads are allowed to
     * run simultaneously).
     *
     * <p>
     * You <strong>have to</strong> invoke {@link #unlockRead()} when you're
     * done with the storage.
     * </p>
     */
    protected void lockRead() {
        mReadLock.lock();
    }

    protected void unlockRead() {
        mReadLock.unlock();
    }

    /**
     * Lock the storage for exclusive access (other threads aren't allowed to
     * run simultaneously)
     *
     * <p>
     * You <strong>have to</strong> invoke {@link #unlockWrite()} when you're
     * done with the storage.
     * </p>
     */
    private void lockWrite() {
        mWriteLock.lock();
    }

    private void unlockWrite() {
        mWriteLock.unlock();
    }

    /**
     * Execute a DB callback in a shared context (doesn't prevent concurrent
     * shared executions), taking care of locking the DB storage.
     *
     * <p>
     * Can be instructed to start a transaction if none is currently active in
     * the current thread. Callback will participate in any active transaction (no
     * inner transaction created).
     * </p>
     *
     * @param transactional
     *            <code>true</code> the callback must be executed in a
     *            transactional context.
     * @param callback
     *            Never <code>null</code>.
     * @return Whatever {@link DbCallback#doDbWork(SQLiteDatabase)} returns.
     */
    public <T> T execute(final boolean transactional, final DbCallback<T> callback) throws MessagingException {
        return execute(transactional, false, callback);
    }

    /** Keep related reads in one snapshot without taking the writer slot where SQLite supports it. */
    public <T> T executeReadSnapshot(final boolean transactional, final DbCallback<T> callback)
            throws MessagingException {
        return execute(transactional, true, callback);
    }

    private <T> T execute(final boolean transactional, final boolean readOnly, final DbCallback<T> callback)
            throws MessagingException {
        lockRead();
        final boolean doTransaction = transactional && inTransaction.get() == null;
        try {
            final boolean debug = generalSettingsManager.getConfig().getDebugging().isDebugLoggingEnabled();
            if (doTransaction) {
                // Null means outside managed SQL. Non-null still joins this scope;
                // only TRUE owns a fresh writer and can publish a downloaded file.
                inTransaction.set(!readOnly && !mDb.inTransaction());
                if (readOnly && Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
                    mDb.beginTransactionReadOnly();
                } else {
                    mDb.beginTransaction();
                }
            }
            boolean successful = false;
            try {
                final T result = callback.doDbWork(mDb);
                if (doTransaction) {
                    mDb.setTransactionSuccessful();
                    successful = true;
                }
                return result;
            } finally {
                if (doTransaction) {
                    final long begin;
                    if (debug) {
                        begin = System.currentTimeMillis();
                    } else {
                        begin = 0L;
                    }
                    // not doing endTransaction in the same 'finally' block of unlockRead() because endTransaction() may throw an exception
                    // Only definite aborts may unlink, while the writer still owns
                    // the namespace. Never guess the outcome if endTransaction throws.
                    PartEffects scope = partEffects.get();
                    try {
                        long head = scope == null ? 0 : partPinV4(scope.handle, 0);
                        if (head != 0) {
                            int failed = parts.settlePartsV2(head, !successful, true);
                            for (int i = 0; i < failed; ++i) Log.w(TAG, "Could not release downloaded part");
                        }
                    } finally {
                        mDb.endTransaction();
                    }
                    if (scope != null) {
                        // The first drain seals the selected lane after endTransaction returned.
                        cleanupPartFiles(scope, successful);
                    }
                    if (debug) {
                        Log.v(TAG, "LockableDatabase: Transaction ended, took %d ms / %s",
                                currentTimeMillis() - begin,
                                new Exception().getStackTrace()[1]);
                    }
                }
            }
        } finally {
            try {
                if (doTransaction) {
                    PartEffects scope = partEffects.get();
                    partEffects.remove();
                    inTransaction.remove();
                    if (scope != null) freePartEffectsV4(scope.handle);
                }
            } finally {
                unlockRead();
            }
        }
    }

    /** Retire only a file whose row is being removed in this account's transaction. */
    public void retireMessagePartFile(long partId, Runnable deleteFile) {
        requireScope("Attachment retirement requires a transaction").register(partId, true, deleteFile);
    }

    private PartEffects requireScope(String reason) {
        if (!isInTransactionOnCurrentThread()) throw new IllegalStateException(reason);
        PartEffects scope = partEffects.get();
        if (scope == null) {
            scope = new PartEffects();
            try {
                partEffects.set(scope);
            } catch (RuntimeException | Error failure) {
                freePartEffectsV4(scope.handle);
                throw failure;
            }
        }
        return scope;
    }

    /** A refetch reuses the row, so checking whether the row exists is not rollback evidence. */
    public void replaceDownloadedPart(SQLiteDatabase db, long id, ContentValues values, File source)
            throws IOException, MessagingException {
        if (db != mDb || !Boolean.TRUE.equals(inTransaction.get()) || !db.inTransaction() || id <= 0) {
            throw new IllegalStateException("Download outside owning transaction");
        }
        // Allocate before any installation. A failed install never publishes its pin.
        long journal = requireScope("Download outside owning transaction").handle;
        long head = partPinV4(journal, 0);
        long ticket = parts.installPartV2(source.getAbsolutePath(),
                storageFilesProvider.getAttachmentDirectory().getAbsolutePath(), id, head);
        if (ticket <= 0) throw new IOException("Downloaded part unavailable");
        boolean retained = false;
        try {
            if (db.update("message_parts", values, "id = ?", new String[] { Long.toString(id) }) != 1) {
                throw new MessagingException("Attachment changed before storage completed");
            }
            partPinV4(journal, ticket);
            retained = true;
        } finally {
            if (!retained && parts.settlePartsV2(ticket, true, false) != 0) {
                Log.w(TAG, "Could not roll back downloaded part");
            }
        }
    }

    /** Keep a rollback-only cleanup for new external files, including nested transfers. */
    public void onCopiedPartRollback(long id, Runnable deleteFile) {
        requireScope("Copy outside transaction").register(id, false, deleteFile);
    }

    /** Both ordinary saves and copied trees must avoid the outer rollback image. */
    public long nextMessagePartId(SQLiteDatabase db) {
        if (!isInTransactionOnCurrentThread()) throw new IllegalStateException("Copy outside transaction");
        return nextMessagePartId(db, Math.max(0, highWater()));
    }

    private long nextMessagePartId(SQLiteDatabase db, long highWater) {
        try (SQLiteStatement statement = db.compileStatement(StoreSql.NEXT_PART_ID.getSql())) {
            statement.bindLong(1, highWater);
            long next = statement.simpleQueryForLong();
            if (next == 0L) throw new ArithmeticException("long overflow");
            return next;
        }
    }

    public long insertMessagePart(SQLiteDatabase db, ContentValues values) {
        long highWater = highWater();
        if (highWater >= 0) values.put("id", nextMessagePartId(db, highWater));
        return db.insertOrThrow("message_parts", null, values);
    }

    private long highWater() {
        PartEffects scope = partEffects.get();
        return scope == null ? -1 : scope.highWater;
    }

    private void cleanupPartFiles(PartEffects scope, boolean committed) {
        // Keep the lifecycle lock and serialize with writers. A save may have won the race since
        // the earlier commit, in which case its row owns this numeric filename now.
        try {
            long[] page = cleanupPartEffectsV4(scope.handle, committed, 0, null);
            if (page == null) return;
            mDb.beginTransaction();
            try (SQLiteStatement inUse = mDb.compileStatement(StoreSql.PART_ID_IN_USE.getSql())) {
                long offset = 0;
                while (true) {
                    int count = (int) Math.abs(page[0]);
                    for (int i = 1; i <= 2 * count; i += 2) {
                        inUse.bindLong(1, page[i]);
                        if (inUse.simpleQueryForLong() == 0) {
                            int index = (int) page[i + 1];
                            // A null adapter callback still fails optional cleanup.
                            if (index < 0) throw new NullPointerException("Missing attachment cleanup");
                            scope.callbacks.get(index).run();
                        }
                    }
                    if (page[0] >= 0) break;
                    offset += count;
                    page = cleanupPartEffectsV4(scope.handle, committed, offset, page);
                    if (page == null) throw new IllegalStateException("Attachment cleanup window missing");
                }
                mDb.setTransactionSuccessful();
            } finally {
                mDb.endTransaction();
            }
        } catch (RuntimeException ignored) {
            // Cleanup is optional after the SQL transaction has ended.
            Log.w(TAG, "Could not clean up unreferenced attachments");
        }
    }

    public void open() {
        lockWrite();
        try {
            final File databaseFile = prepareStorage();
            doOpenOrCreateDb(databaseFile);
            try {
                mDb.execSQL("PRAGMA foreign_keys = ON;");

                if (mDb.getVersion() != mSchemaDefinition.getVersion()) {
                    mSchemaDefinition.initializeDatabase(mDb);
                } else {
                    mSchemaDefinition.ensureCurrentExtensions(mDb);
                }
            } catch (RuntimeException | Error failure) {
                try {
                    mDb.close();
                } catch (RuntimeException | Error closeFailure) {
                    if (closeFailure != failure) {
                        failure.addSuppressed(closeFailure);
                    }
                }
                mDb = null;
                throw failure;
            }
        } finally {
            unlockWrite();
        }
    }

    /** Closes this database handle without removing database or attachment files. */
    void close() {
        lockWrite();
        try {
            final SQLiteDatabase database = mDb;
            mDb = null;
            if (database != null) {
                ReaderHtmlCache.shared.invalidateSelectedProjection();
                database.close();
            }
        } finally {
            unlockWrite();
        }
    }

    private void doOpenOrCreateDb(final File databaseFile) {
        if (mDb != null) {
            ReaderHtmlCache.shared.invalidateSelectedProjection();
        }
        mDb = context.openOrCreateDatabase(databaseFile.getName(), Context.MODE_PRIVATE, null, db -> {
            // Leave an unreadable database intact; callers can report the failure without deleting mail.
        });
    }

    protected File prepareStorage() {
        final File databaseFile = storageFilesProvider.getDatabaseFile();
        final File databaseParentDir = databaseFile.getParentFile();
        if (databaseParentDir.isFile()) {
            throw new IllegalStateException("Database storage path is not a directory");
        }
        if (!databaseParentDir.exists()) {
            if (!databaseParentDir.mkdirs()) {
                throw new RuntimeException("Unable to access: " + databaseParentDir);
            }
            FileHelper.touchFile(databaseParentDir, ".nomedia");
        }

        final File attachmentDir = storageFilesProvider.getAttachmentDirectory();
        final File attachmentParentDir = attachmentDir.getParentFile();
        if (!attachmentParentDir.exists()) {
            // noinspection ResultOfMethodCallIgnored, TODO maybe throw UnavailableStorageException?
            attachmentParentDir.mkdirs();
            FileHelper.touchFile(attachmentParentDir, ".nomedia");
        }
        if (!attachmentDir.exists()) {
            // noinspection ResultOfMethodCallIgnored, TODO maybe throw UnavailableStorageException?
            attachmentDir.mkdirs();
        }
        return databaseFile;
    }

    /**
     * Delete the backing database.
     */
    public void delete() {
        lockWrite();
        try {
            ReaderHtmlCache.shared.invalidateSelectedProjection();
            try {
                mDb.close();
            } catch (Exception e) {
                Log.d(TAG, "Exception caught in DB close: %s", e.getMessage());
            }
            try {
                final File attachmentDirectory = storageFilesProvider.getAttachmentDirectory();
                final File[] attachments = attachmentDirectory.listFiles();
                for (File attachment : attachments) {
                    if (attachment.exists()) {
                        boolean attachmentWasDeleted = attachment.delete();
                        if (!attachmentWasDeleted) {
                            Log.d(TAG, "Attachment was not deleted!");
                        }
                    }
                }
                if (attachmentDirectory.exists()) {
                    boolean attachmentDirectoryWasDeleted = attachmentDirectory.delete();
                    if (!attachmentDirectoryWasDeleted) {
                        Log.d(TAG, "Attachment directory was not deleted!");
                    }
                }
            } catch (Exception e) {
                Log.d(TAG, "Exception caught in clearing attachments: %s", e.getMessage());
            }
            try {
                deleteDatabase(storageFilesProvider.getDatabaseFile());
            } catch (Exception e) {
                Log.i(TAG, e, "LockableDatabase: delete(): Unable to delete backing DB file");
            }

        } finally {
            unlockWrite();
        }
    }

    private void deleteDatabase(File database) {
        boolean deleted = SQLiteDatabase.deleteDatabase(database);
        if (!deleted) {
            Log.i(TAG, "LockableDatabase: deleteDatabase(): No files deleted.");
        }
    }
}
