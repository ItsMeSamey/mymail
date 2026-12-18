package app.smallthings.email.legacy.preferences;


import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import android.os.SystemClock;

import androidx.annotation.NonNull;
import net.thunderbird.components.core.logging.Logger;
import app.smallthings.email.core.preference.storage.InMemoryStorage;
import app.smallthings.email.core.preference.storage.Storage;
import app.smallthings.email.core.preference.storage.StorageEditor;
import app.smallthings.email.core.preference.storage.StorageUpdater;

public class LegacyMailStorageEditor implements StorageEditor {
    private static final String TAG = "K9StorageEditor";
    private final StorageUpdater storageUpdater;
    private final LegacyMailStoragePersister storagePersister;
    private final Logger logger;
    private final Map<String, String> changes = new HashMap<>();
    private final List<String> removals = new ArrayList<>();


    public LegacyMailStorageEditor(
        StorageUpdater storageUpdater,
        LegacyMailStoragePersister storagePersister,
        Logger logger
    ) {
        this.storageUpdater = storageUpdater;
        this.storagePersister = storagePersister;
        this.logger = logger;
    }

    @Override
    public boolean commit() {
        try {
            storageUpdater.updateStorage(this::commitChanges);
            return true;
        } catch (Exception e) {
            logger.error(TAG, e, () -> "Failed to save preferences");
            return false;
        }
    }

    private Storage commitChanges(Storage storage) {
        long startTime = SystemClock.elapsedRealtime();
        logger.info(TAG, null, () -> "Committing preference changes");

        Map<String, String> stored = storagePersister.applyEdits(storage.getAll(), removals, changes);
        long elapsed = SystemClock.elapsedRealtime() - startTime;
        logger.info(TAG, null, () -> String.format("Preferences commit took %d ms", elapsed));
        return new InMemoryStorage(stored, logger);
    }

    @NonNull
    @Override
    public StorageEditor putBoolean(String key, boolean value) { return putString(key, Boolean.toString(value)); }

    @NonNull
    @Override
    public StorageEditor putInt(String key, int value) { return putString(key, Integer.toString(value)); }

    @NonNull
    @Override
    public StorageEditor putLong(String key, long value) { return putString(key, Long.toString(value)); }

    @NonNull
    @Override
    public StorageEditor putString(String key, String value) {
        if (value == null) {
            remove(key);
        } else {
            changes.put(key, value);
        }
        return this;
    }

    @NonNull
    @Override
    public StorageEditor remove(String key) {
        removals.add(key);
        return this;
    }
}
