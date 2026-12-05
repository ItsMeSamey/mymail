package app.smallthings.email.legacy.mailstore;

import app.smallthings.email.compat.html.cleaner.ReaderHtmlCache;


import java.io.File;
import java.util.LinkedHashMap;
import java.util.Map;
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

    private final ThreadLocal<Boolean> inTransaction = new ThreadLocal<>();
    private final ThreadLocal<RetiredMessageParts> retiredMessageParts = new ThreadLocal<>();

    private static final class RetiredMessageParts {
        final Map<Long, Runnable> removals = new LinkedHashMap<>();
        long highestId;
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
                inTransaction.set(Boolean.TRUE);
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
                    mDb.endTransaction();
                    if (successful) cleanupRetiredMessageParts(retiredMessageParts.get());
                    if (debug) {
                        Log.v(TAG, "LockableDatabase: Transaction ended, took %d ms / %s",
                                currentTimeMillis() - begin,
                                new Exception().getStackTrace()[1]);
                    }
                }
            }
        } finally {
            if (doTransaction) {
                retiredMessageParts.remove();
                inTransaction.remove();
            }
            unlockRead();
        }
    }

    /** Retire only a file whose row is being removed in this account's transaction. */
    public void retireMessagePartFile(long partId, Runnable deleteFile) {
        if (inTransaction.get() == null) {
            throw new IllegalStateException("Attachment retirement requires a transaction");
        }
        RetiredMessageParts state = retiredMessageParts.get();
        if (state == null) {
            state = new RetiredMessageParts();
            retiredMessageParts.set(state);
        }
        state.removals.putIfAbsent(partId, deleteFile);
        state.highestId = Math.max(state.highestId, partId);
    }

    /** A nested save must not overwrite bytes still owned by the rollback image. */
    public long insertMessagePart(SQLiteDatabase db, ContentValues values) {
        RetiredMessageParts state = retiredMessageParts.get();
        if (state == null) return db.insertOrThrow("message_parts", null, values);

        try (SQLiteStatement statement = db.compileStatement("SELECT IFNULL(MAX(id), 0) FROM message_parts")) {
            long upperId = Math.max(statement.simpleQueryForLong(), state.highestId);
            values.put("id", Math.incrementExact(upperId));
        }
        return db.insertOrThrow("message_parts", null, values);
    }

    private void cleanupRetiredMessageParts(RetiredMessageParts state) {
        if (state == null) return;
        // Keep the lifecycle lock and serialize with writers. A save may have won the race since
        // the earlier commit, in which case its row owns this numeric filename now.
        try {
            mDb.beginTransaction();
            try (SQLiteStatement inUse = mDb.compileStatement("SELECT COUNT(*) FROM message_parts WHERE id = ?")) {
                for (Map.Entry<Long, Runnable> removal : state.removals.entrySet()) {
                    inUse.bindLong(1, removal.getKey());
                    if (inUse.simpleQueryForLong() == 0) removal.getValue().run();
                }
                mDb.setTransactionSuccessful();
            } finally {
                mDb.endTransaction();
            }
        } catch (RuntimeException ignored) {
            // The SQL deletion is already durable. Leave any remaining unreferenced files alone.
            Log.w(TAG, "Could not clean up retired attachments");
        }
    }

    public void open() {
        lockWrite();
        try {
            openOrCreateDataspace();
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

    private void openOrCreateDataspace() {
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
        delete(false);
    }

    /**
     * @param recreate
     *            <code>true</code> if the DB should be recreated after delete
     */
    private void delete(final boolean recreate) {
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

            if (recreate) {
                openOrCreateDataspace();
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
