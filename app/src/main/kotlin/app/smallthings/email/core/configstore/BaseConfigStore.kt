package app.smallthings.email.core.configstore

import app.smallthings.email.core.configstore.backend.ConfigBackend
import app.smallthings.email.core.configstore.backend.ConfigBackendProvider
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart

/**
 * Base class for configuration stores that provides common functionality for managing configuration data.
 *
 * @param T The type of configuration data.
 * @param provider The [ConfigBackendProvider] that provides or creates the [ConfigBackend] for storing config data.
 * @param definition The definition that describes how to map the configuration data to and from the backend.
 */
abstract class BaseConfigStore<T>(
    private val provider: ConfigBackendProvider,
    private val definition: ConfigDefinition<T>,
) : ConfigStore<T> {

    private var migrationPerformed = false

    private val backend: ConfigBackend by lazy {
        provider.provide(definition.id)
    }

    override val config: Flow<T> = backend.read(definition.keys)
        .onStart { ensureMigration() }
        .map { definition.mapper.fromConfig(it) ?: definition.defaultValue }
        .distinctUntilChanged()

    override suspend fun update(transform: (T?) -> T) {
        backend.update(definition.keys) { config ->
            val current = definition.mapper.fromConfig(config) ?: definition.defaultValue
            definition.mapper.toConfig(transform(current))
        }
    }

    override suspend fun clear() = backend.clear()

    private fun getVersionKey(): String {
        val id = definition.id
        return "_version_${id.backend}_${id.feature}"
    }

    private suspend fun ensureMigration() {
        if (migrationPerformed) return
        val versionKey = getVersionKey()
        val currentVersion = backend.readVersion(versionKey)

        if (currentVersion < definition.version) {
            val currentConfig = backend.read(definition.keys).first()
            val result = definition.migration.migrate(currentVersion, definition.version, currentConfig)
            when (result) {
                is ConfigMigrationResult.Migrated -> {
                    backend.update(definition.keys) { result.updated }
                    backend.removeKeys(result.keysToRemove)
                }

                ConfigMigrationResult.NoOp -> {
                    // No migration needed, just ensure the version is updated
                }
            }

            // Write the new version to the backend
            backend.writeVersion(versionKey, definition.version)

            migrationPerformed = true
        }
    }
}

/**
 * Represents a unique identifier for a configuration.
 *
 * @property backend The backend identifier for the configuration.
 * @property feature The feature identifier for the configuration.
 * @throws IllegalArgumentException if the values are blank or contain invalid characters.
 */
data class ConfigId(
    val backend: String,
    val feature: String,
) {
    init {
        require(backend.matches(Regex("^[a-zA-Z0-9_]+$"))) { "Invalid backend name: $backend" }
        require(feature.matches(Regex("^[a-zA-Z0-9_]+$"))) { "Invalid feature name: $feature" }
    }
}

/**
 * Represents a key for a configuration value.
 *
 * This sealed class defines different types of configuration keys that can be used
 * to store and retrieve values in a configuration store.
 *
 * @param T The type of the value associated with this key.
 * @property name The name of the configuration key.
 */
sealed class ConfigKey<T>(val name: String) {
    class BooleanKey(name: String) : ConfigKey<Boolean>(name)
    class IntKey(name: String) : ConfigKey<Int>(name)
    class StringKey(name: String) : ConfigKey<String>(name)
    class LongKey(name: String) : ConfigKey<Long>(name)
    class FloatKey(name: String) : ConfigKey<Float>(name)
    class DoubleKey(name: String) : ConfigKey<Double>(name)

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other == null || this::class != other::class) return false
        other as ConfigKey<*>
        return name == other.name
    }

    override fun hashCode(): Int {
        return name.hashCode() + 31 * this::class.hashCode()
    }

    override fun toString(): String {
        return "${this::class.simpleName}(name='$name')"
    }
}

interface ConfigMigration {

    /**
     * Migrate the configuration to a new version.
     *
     * @param currentVersion The current version of the configuration.
     * @param newVersion The new version to migrate to.
     * @param current The current configuration to be migrated.
     * @return A [ConfigMigrationResult] containing the updated configuration and any keys that should be removed.
     */
    suspend fun migrate(currentVersion: Int, newVersion: Int, current: Config): ConfigMigrationResult
}

sealed interface ConfigMigrationResult {
    /**
     * Result of a configuration migration, indicating the updated configuration and any keys that should be removed.
     *
     * @param updated The updated configuration after migration.
     * @param keysToRemove A set of configuration keys that should be removed after migration.
     */
    data class Migrated(
        val updated: Config,
        val keysToRemove: Set<ConfigKey<*>> = emptySet(),
    ) : ConfigMigrationResult

    /**
     * A no-op migration that does not change the configuration.
     */
    object NoOp : ConfigMigrationResult
}

/**
 * A generic interface for a configuration store that manages a configuration of type [T].
 *
 * @param T The type of the configuration stored in the config store.
 */
interface ConfigStore<T> {

    /**
     * The configuration stored in the config store, represented as a Flow.
     *
     * @param T The type of the configuration.
     */
    val config: Flow<T>

    /**
     * Updates the stored configuration by applying the provided transformation function
     *
     * @param transform A function that takes the current configuration and returns a new configuration.
     */
    suspend fun update(transform: (T?) -> T)

    /**
     * Clears the stored configuration.
     */
    suspend fun clear()
}
