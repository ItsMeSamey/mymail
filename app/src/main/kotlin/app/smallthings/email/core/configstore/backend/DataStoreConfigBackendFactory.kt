package app.smallthings.email.core.configstore.backend

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import app.smallthings.email.core.configstore.Config
import app.smallthings.email.core.configstore.ConfigId
import app.smallthings.email.core.configstore.ConfigKey
import app.smallthings.email.core.configstore.backend.DefaultDataStoreConfigBackend
import kotlinx.coroutines.flow.Flow
import okio.Path.Companion.toPath

internal const val DATA_STORE_FILE_EXTENSION = "preferences_pb"

class DataStoreConfigBackendFactory(
    private val fileManager: ConfigBackendFileManager,
) : ConfigBackendFactory {
    override fun create(id: ConfigId): ConfigBackend {
        val dataStore = PreferenceDataStoreFactory.createWithPath(
            produceFile = {
                fileManager.getFilePath(generateFileName(id)).toPath()
            },
        )

        return DefaultDataStoreConfigBackend(dataStore)
    }

    private fun generateFileName(id: ConfigId): String {
        return "${id.backend}.$DATA_STORE_FILE_EXTENSION"
    }
}

/**
 * Android implementation of [ConfigBackendFileManager] that provides file paths for configuration backends.
 *
 * @param context The Android context used to access application-specific files.
 */
class AndroidConfigBackendFileManager(
    val context: Context,
) : ConfigBackendFileManager {
    override fun getFilePath(backendFileName: String): String {
        return context.filesDir.resolve(backendFileName).absolutePath
    }
}

/**
 * A config backend that is used to store and retrieve configuration data.
 */
interface ConfigBackend {

    /**
     * Reads the stored configuration from the backend.
     *
     * @param keys The list of configuration keys to read.
     * @return A flow that emits the current configuration.
     */
    fun read(keys: List<ConfigKey<*>>): Flow<Config>

    /**
     * Writes the configuration to the backend.
     *
     * @param keys The list of configuration keys to write.
     * @param transform A function that transforms the current configuration into a new configuration.
     */
    suspend fun update(
        keys: List<ConfigKey<*>>,
        transform: (Config) -> Config,
    )

    /**
     * Clears the stored configuration.
     */
    suspend fun clear()

    suspend fun readVersion(versionKey: String): Int
    suspend fun writeVersion(versionKey: String, version: Int)

    suspend fun removeKeys(keys: Set<ConfigKey<*>>)
}

/**
 * Factory interface for creating [ConfigBackend] instances.
 */
interface ConfigBackendFactory {
    /**
     * Creates a [ConfigBackend].
     *
     * @param id The [ConfigId] for used to identify the [ConfigBackend].
     * @return A [ConfigBackend] instance.
     */
    fun create(id: ConfigId): ConfigBackend
}

/**
 * Interface for managing file paths for configuration backends.
 *
 * This interface provides a method to retrieve the file path for a given backend file name.
 */
interface ConfigBackendFileManager {

    /**
     * Retrieves the file path for a given backend file name.
     *
     * @param backendFileName The name of the backend file for which to retrieve the path.
     * @return The file path as a [String].
     */
    fun getFilePath(backendFileName: String): String
}

/**
 * Provider that is responsible for providing a [ConfigBackend] by its [ConfigId].
 */
interface ConfigBackendProvider {

    /**
     * Provides a [ConfigBackend] instance for the given [ConfigId].
     *
     * @param id The id of the [ConfigBackend] to provide.
     */
    fun provide(id: ConfigId): ConfigBackend
}

/**
 * Interface for a data store configuration backend that provides access to configuration data.
 */
interface DataStoreConfigBackend : ConfigBackend

/**
 * Default implementation of [ConfigBackendProvider] that uses a [ConfigBackendFactory]
 * to create and cache [ConfigBackend] instances.
 */
class DefaultConfigBackendProvider(
    private val backendFactory: ConfigBackendFactory,
    private val backends: MutableMap<ConfigId, ConfigBackend> = mutableMapOf(),
) : ConfigBackendProvider {

    override fun provide(id: ConfigId): ConfigBackend {
        return backends[id] ?: createAndCacheBackend(id)
    }

    private fun createAndCacheBackend(id: ConfigId): ConfigBackend {
        val backend = backendFactory.create(id)
        backends[id] = backend
        return backend
    }
}
