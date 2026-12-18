package app.smallthings.email.legacy.storage;

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteException;

import app.smallthings.email.backend.StorageBackend;
import app.smallthings.email.legacy.mailstore.LockableDatabase.SchemaDefinition;

class StoreSchemaDefinition implements SchemaDefinition {
    // Schema identity is independent of the product version. Preserve databases created by this fork.
    static final int DB_VERSION = 92;

    @Override
    public int getVersion() {
        return DB_VERSION;
    }

    @Override
    public void initializeDatabase(SQLiteDatabase db) {
        install(db, true);
    }

    @Override
    public void ensureCurrentExtensions(SQLiteDatabase db) {
        install(db, false);
    }

    // Initialization and reopen each have one managed transaction. Failures
    // never publish the schema stamp or leave a partial set of extensions.
    private static void install(SQLiteDatabase db, boolean create) {
        db.beginTransaction();
        try {
            int version = db.getVersion();
            int status = StorageBackend.openSchema(version, create, sql -> {
                if (sql.startsWith("SELECT ")) {
                    try (Cursor rows = db.rawQuery(sql, null)) {
                        return rows.moveToFirst();
                    }
                }
                db.execSQL(sql);
                return true;
            });
            if (status == DB_VERSION && version == 0 && create) {
                db.setVersion(DB_VERSION);
            } else if (status == -2) {
                throw new SQLiteException("Cannot initialize a non-empty unversioned mail database");
            } else if (status != 0 || version != DB_VERSION) {
                throw new SQLiteException("Unsupported mail database schema version: " + version);
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }
}
