package app.smallthings.email.legacy.preferences;


import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.IntUnaryOperator;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteDatabaseCorruptException;
import android.database.sqlite.SQLiteStatement;
import android.os.SystemClock;

import androidx.annotation.NonNull;
import app.smallthings.email.backend.MailNativeLibrary;
import app.smallthings.email.legacy.helper.Utility;
import net.thunderbird.components.core.logging.Logger;
import app.smallthings.email.core.preference.storage.InMemoryStorage;
import app.smallthings.email.core.preference.storage.Storage;
import app.smallthings.email.core.preference.storage.StorageEditor;
import app.smallthings.email.core.preference.storage.StoragePersister;
import app.smallthings.email.core.preference.storage.StorageUpdater;

public class LegacyMailStoragePersister implements StoragePersister {
    private static final String TAG = "PreferencesStorage";
    private static native String[] preferenceFormatV1();
    private static native boolean preferenceEditsV1(IntUnaryOperator executor);

    private static final class Format {
        private static final String[] WORDS = load();
        static final int VERSION = Integer.parseInt(WORDS[0]);
        static final String FILE = WORDS[1], NONEMPTY = WORDS[2], CREATE = WORDS[3];
        static final String PUT = WORDS[4], DELETE = WORDS[5], READ = WORDS[6];

        private static String[] load() {
            MailNativeLibrary.INSTANCE.load();
            return preferenceFormatV1();
        }
    }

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
        SQLiteDatabase db = context.openOrCreateDatabase(Format.FILE, Context.MODE_PRIVATE, null, database -> {
            throw new SQLiteDatabaseCorruptException("Preferences database is corrupt");
        });
        try {
            if (db.getVersion() == Format.VERSION) {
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
                } else if (version != Format.VERSION) {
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
        try (Cursor cursor = db.rawQuery(Format.NONEMPTY, null)) {
            return !cursor.moveToFirst();
        }
    }

    private void createStorageDatabase(SQLiteDatabase db) {
        logger.info(TAG, null, () -> "Creating Storage database");

        db.execSQL(Format.CREATE);
        db.setVersion(Format.VERSION);
    }

    Map<String, String> applyEdits(
            Map<String, String> old, List<String> removals, Map<String, String> changes
    ) {
        return doInTransaction(old, ops -> {
            MailNativeLibrary.INSTANCE.load();
            boolean applied = preferenceEditsV1(new IntUnaryOperator() {
                private Iterator<Map.Entry<String, String>> puts;
                private String key;
                private String value;

                @Override public int applyAsInt(int effect) {
                    return switch (effect) {
                        case 0 -> {
                            for (String removed : removals) ops.remove(removed);
                            yield 1;
                        }
                        case 1 -> {
                            if (puts == null) puts = changes.entrySet().iterator();
                            if (!puts.hasNext()) yield 0;
                            var entry = puts.next();
                            key = entry.getKey();
                            value = entry.getValue();
                            String prior = old.get(key);
                            boolean removed = removals.contains(key);
                            boolean unchanged = !removed && value.equals(prior);
                            yield 1 | (removed ? 2 : 0) | (unchanged ? 4 : 0);
                        }
                        case 2 -> { ops.put(key, value); yield 1; }
                        default -> throw new IllegalStateException("Unknown preference effect");
                    };
                }
            });
            if (!applied) throw new IllegalStateException("Preference edit plan was not completed");
        });
    }

    Map<String, String> doInTransaction(Map<String, String> prior, Consumer<StoragePersistOperations> persist) {
        HashMap<String, String> workingStorage = new HashMap<>();
        SQLiteDatabase workingDb = openDB();

        try {
            workingStorage.putAll(prior);

            StoragePersistOperations storagePersistOperations = new StoragePersistOperations(workingStorage, workingDb);
            workingDb.beginTransaction();
            try {
                persist.accept(storagePersistOperations);
                workingDb.setTransactionSuccessful();
            } finally {
                storagePersistOperations.close();
                workingDb.endTransaction();
            }
        } finally {
            workingDb.close();
        }

        // Publish a detached snapshot only after SQLite commit and close return.
        Map<String, String> published = new HashMap<>();
        published.putAll(workingStorage);
        return published;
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

            insertStatement = database.compileStatement(Format.PUT);
            deleteStatement = database.compileStatement(Format.DELETE);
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
            cursor = database.rawQuery(Format.READ, null);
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
