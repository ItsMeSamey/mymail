package app.smallthings.email.legacy.preferences;


import java.util.HashMap;
import java.util.Map;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteDatabaseCorruptException;
import android.database.sqlite.SQLiteStatement;
import android.os.SystemClock;

import androidx.annotation.NonNull;
import app.smallthings.email.legacy.helper.Utility;
import net.thunderbird.components.core.logging.Logger;
import app.smallthings.email.core.preference.storage.InMemoryStorage;
import app.smallthings.email.core.preference.storage.Storage;
import app.smallthings.email.core.preference.storage.StorageEditor;
import app.smallthings.email.core.preference.storage.StoragePersister;
import app.smallthings.email.core.preference.storage.StorageUpdater;

public class LegacyMailStoragePersister implements StoragePersister {
    private static final String TAG = "PreferencesStorage";
    // Current storage schema of the first Email build; independent of the application version.
    private static final int DB_VERSION = 32;
    private static final String DB_NAME = "preferences_storage";

    private final Context context;
    private final Logger logger;

    public LegacyMailStoragePersister(
        Context context,
        Logger logger
    ) {
        this.context = context;
        this.logger = logger;
    }

    private SQLiteDatabase openDB() {
        // Fail closed on corruption; Android's default handler can delete the database.
        SQLiteDatabase db = context.openOrCreateDatabase(DB_NAME, Context.MODE_PRIVATE, null, database -> {
            throw new SQLiteDatabaseCorruptException("Preferences database is corrupt");
        });
        try {
            if (db.getVersion() == DB_VERSION) {
                return db;
            }

            db.beginTransaction();
            try {
                int version = db.getVersion();
                if (version == 0) {
                    if (!isEmptyDatabase(db)) {
                        throw new IllegalStateException("Unversioned preferences database is not empty");
                    }
                    createStorageDatabase(db);
                } else if (version != DB_VERSION) {
                    throw new IllegalStateException("Unsupported preferences database version: " + version);
                }
                db.setTransactionSuccessful();
            } finally {
                db.endTransaction();
            }
            return db;
        } catch (RuntimeException | Error failure) {
            try {
                db.close();
            } catch (RuntimeException | Error closeFailure) {
                if (closeFailure != failure) {
                    failure.addSuppressed(closeFailure);
                }
            }
            throw failure;
        }
    }

    private boolean isEmptyDatabase(SQLiteDatabase db) {
        try (Cursor cursor = db.rawQuery(
                "SELECT 1 FROM sqlite_master WHERE name != 'android_metadata' " +
                        "AND name NOT GLOB 'sqlite_*' LIMIT 1", null)) {
            return !cursor.moveToFirst();
        }
    }

    private void createStorageDatabase(SQLiteDatabase db) {
        logger.info(TAG, null, () -> "Creating Storage database");

        db.execSQL("CREATE TABLE preferences_storage " +
                "(primkey TEXT PRIMARY KEY ON CONFLICT REPLACE, value TEXT)");
        db.setVersion(DB_VERSION);
    }

    void doInTransaction(StoragePersistOperationCallback operationCallback) {
        HashMap<String, String> workingStorage = new HashMap<>();
        SQLiteDatabase workingDb = openDB();

        try {
            operationCallback.beforePersistTransaction(workingStorage);

            StoragePersistOperations storagePersistOperations = new StoragePersistOperations(workingStorage, workingDb);
            workingDb.beginTransaction();
            try {
                operationCallback.persist(storagePersistOperations);
                workingDb.setTransactionSuccessful();
            } finally {
                storagePersistOperations.close();
                workingDb.endTransaction();
            }
        } finally {
            workingDb.close();
        }

        operationCallback.onPersistTransactionSuccess(workingStorage);
    }

    @NonNull
    @Override
    public StorageEditor createStorageEditor(@NonNull StorageUpdater storageUpdater) {
        return new LegacyMailStorageEditor(storageUpdater, this, logger);
    }

    static class StoragePersistOperations {
        private Map<String, String> workingStorage;
        private final SQLiteStatement deleteStatement;
        private final SQLiteStatement insertStatement;

        private StoragePersistOperations(Map<String, String> workingStorage, SQLiteDatabase database) {
            this.workingStorage = workingStorage;

            insertStatement = database.compileStatement(
                    "INSERT INTO preferences_storage (primkey, value) VALUES (?, ?)");
            deleteStatement = database.compileStatement(
                    "DELETE FROM preferences_storage WHERE primkey = ?");
        }

        void put(String key, String value) {
            insertStatement.bindString(1, key);
            insertStatement.bindString(2, value);
            insertStatement.execute();
            insertStatement.clearBindings();

            workingStorage.put(key, value);
        }

        void remove(String key) {
            deleteStatement.bindString(1, key);
            deleteStatement.executeUpdateDelete();
            deleteStatement.clearBindings();

            workingStorage.remove(key);
        }

        private void close() {
            insertStatement.close();
            deleteStatement.close();
        }
    }

    interface StoragePersistOperationCallback {
        void beforePersistTransaction(Map<String, String> workingStorage);
        void persist(StoragePersistOperations ops);
        void onPersistTransactionSuccess(Map<String, String> workingStorage);
    }

    @NonNull
    @Override
    public Storage loadValues() {
        long startTime = SystemClock.elapsedRealtime();
        logger.info(TAG, null, () -> "Loading preferences from DB into Storage");

        try (SQLiteDatabase database = openDB()) {
            return new InMemoryStorage(readAllValues(database), logger);
        } finally {
            long endTime = SystemClock.elapsedRealtime();
            logger.info(TAG, null, () -> String.format("Preferences load took %d ms", endTime - startTime));
        }
    }

    private Map<String, String> readAllValues(SQLiteDatabase database) {
        HashMap<String, String> loadedValues = new HashMap<>();
        Cursor cursor = null;
        try {
            cursor = database.rawQuery("SELECT primkey, value FROM preferences_storage", null);
            while (cursor.moveToNext()) {
                final String key = cursor.getString(0);
                final String value = cursor.getString(1);
                loadedValues.put(key, value);
            }
        } finally {
            Utility.closeQuietly(cursor);
        }

        return loadedValues;
    }
}
