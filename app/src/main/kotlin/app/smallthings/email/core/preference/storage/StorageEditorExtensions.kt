package app.smallthings.email.core.preference.storage

import androidx.annotation.GuardedBy

/**
 * Extension functions for the [StorageEditor] interface to simplify putting enum values.
 *
 * @param T The type of the enum.
 * @param key The key under which the enum value will be stored.
 * @param value The enum value to be stored.
 */
inline fun <reified T : Enum<T>> StorageEditor.putEnum(key: String, value: T) {
    putString(key, value.name)
}

class DefaultStorageProvider(
    private val storagePersister: StoragePersister,
) : StorageProvider {

    private val storageLock = Any()

    @GuardedBy("storageLock")
    private var currentStorage: Storage? = null

    override val storage: Storage
        get() = synchronized(storageLock) {
            currentStorage ?: storagePersister.loadValues().also { newStorage ->
                currentStorage = newStorage
            }
        }

    override fun createStorageEditor(): StorageEditor {
        return storagePersister.createStorageEditor { updater ->
            synchronized(storageLock) {
                currentStorage = updater(storage)
            }
        }
    }
}

/**
 * Interface for editing the storage.
 *
 * This interface provides methods to put various types of values into the storage,
 * remove values, and commit the changes.
 */
interface StorageEditor {

    /**
     * Puts a boolean value into the storage.
     *
     * @param key The key for the value.
     * @param value The boolean value to put.
     * @return The StorageEditor instance for chaining.
     */
    fun putBoolean(key: String, value: Boolean): StorageEditor

    /**
     * Puts an integer value into the storage.
     *
     * @param key The key for the value.
     * @param value The integer value to put.
     * @return The StorageEditor instance for chaining.
     */
    fun putInt(key: String, value: Int): StorageEditor

    /**
     * Puts a long value into the storage.
     *
     * @param key The key for the value.
     * @param value The long value to put.
     * @return The StorageEditor instance for chaining.
     */
    fun putLong(key: String, value: Long): StorageEditor

    /**
     * Puts a string value into the storage.
     *
     * @param key The key for the value.
     * @param value The string value to put. If null, the key will be removed.
     * @return The StorageEditor instance for chaining.
     */
    fun putString(key: String, value: String?): StorageEditor

    /**
     * Removes a value from the storage.
     *
     * @param key The key for the value to remove.
     * @return The StorageEditor instance for chaining.
     */
    fun remove(key: String): StorageEditor

    /**
     * Commits the changes made to the storage.
     *
     * @return true if the commit was successful, false otherwise.
     */
    fun commit(): Boolean
}

/**
 * Represents a mechanism for persisting storage data.
 *
 * This interface provides methods to:
 * - Load the current storage values.
 * - Create a storage editor for applying updates to the storage.
 */
interface StoragePersister {

    /**
     * Loads the storage values.
     *
     * @return The loaded storage.
     */
    fun loadValues(): Storage

    /**
     * Creates a storage editor for updating the storage.
     *
     * @param storageUpdater The updater to apply changes to the storage.
     * @return A new instance of [StorageEditor].
     */
    fun createStorageEditor(storageUpdater: StorageUpdater): StorageEditor
}

/**
 * Provides access to [Storage] and creates [StorageEditor] instances for updating preferences.
 */
interface StorageProvider {

    /**
     * The current [Storage] snapshot.
     *
     * It is loaded from disk once and updated whenever an editor created by [createStorageEditor] commits.
     */
    val storage: Storage

    /**
     * Creates a [StorageEditor] for updating preferences in storage.
     *
     * @return A new instance of [StorageEditor].
     */
    fun createStorageEditor(): StorageEditor
}

/**
 * Interface for updating the storage.
 */
fun interface StorageUpdater {

    /**
     * Updates the storage using the provided updater function.
     *
     * @param updater A function that takes the current storage and returns the updated storage.
     */
    fun updateStorage(updater: (currentStorage: Storage) -> Storage)
}
