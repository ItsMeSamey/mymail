package app.smallthings.email.legacy.storage;

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;

/** The optional parent index is installed on an empty store or by account maintenance. */
public final class ReaderPartIndex {
    private static final String NAME = "message_parts_child_parent";
    private static final String EXISTS = "EXISTS (SELECT 1 FROM sqlite_master WHERE type = 'index' AND name = '" + NAME + "')";
    // Historical populated stores can still prove a leaf with a small, bounded scan.
    public static final String CAN_CHECK_PARENTS = EXISTS + " OR NOT EXISTS " +
            "(SELECT 1 FROM message_parts INDEXED BY message_parts_root LIMIT 1 OFFSET 256)";

    private ReaderPartIndex() {}

    static void installIfEmpty(SQLiteDatabase db) {
        try (Cursor cursor = db.rawQuery("SELECT 1 WHERE NOT " + EXISTS +
                " AND NOT EXISTS (SELECT 1 FROM message_parts LIMIT 1)", null)) {
            if (!cursor.moveToFirst()) return;
        }
        install(db);
    }

    public static void install(SQLiteDatabase db) {
        db.execSQL("CREATE INDEX IF NOT EXISTS " + NAME + " ON message_parts(parent) WHERE parent > 0");
    }
}
