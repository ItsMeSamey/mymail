package app.smallthings.email.core.configstore

/**
 * A configuration holds key-value pairs of [ConfigKey] and their corresponding values.
 *
 * This is used to store and retrieve configuration settings in a type-safe manner.
 */
class Config(
    private val entries: MutableMap<ConfigKey<*>, Any?> = mutableMapOf(),
) {
    /**
     * Returns the value associated with the given [ConfigKey], or null if the key is not present.
     */
    @Suppress("UNCHECKED_CAST")
    operator fun <T> get(key: ConfigKey<T>): T? = entries[key] as? T

    /**
     * Sets the value for the given [ConfigKey]. The value must be of the correct type corresponding to the key.
     */
    operator fun <T> set(key: ConfigKey<T>, value: T) {
        entries[key] = value
    }

    /**
     * Returns a map representation of the configuration.
     */
    fun toMap(): Map<ConfigKey<*>, Any?> = entries.toMap()

    /**
     * Returns a copy of the configuration.
     */
    fun copy(): Config = Config(entries.toMutableMap())
}

/**
 * A definition of how to manage a configuration for specific type.
 *
 * The id of the configuration is used as a unique identifier to distinguish it from other configurations and
 * is used by the [app.smallthings.email.core.configstore.backend.ConfigBackendProvider] to retrieve the correct
 * configuration backend.
 *
 * This allows configurations to selectively share a backend, which can be useful for performance or organizational
 * purposes.
 * It also allows for the creation of multiple configurations that can be managed independently, even if they share
 * the same backend.
 *
 * @param T The type of the configuration object.
 *
 */
interface ConfigDefinition<T> {

    /**
     * The version of the configuration.
     */
    val version: Int

    /**
     * The id of the configuration.
     *
     * It is used by the [app.smallthings.email.core.configstore.backend.ConfigBackendProvider] to retrieve the correct
     * configuration backend.
     */
    val id: ConfigId

    /**
     * The mapper used to convert between the configuration object and its representation in the config store.
     */
    val mapper: ConfigMapper<T>

    /**
     * The default value for the configuration.
     */
    val defaultValue: T

    /**
     * The list of keys that define the configuration.
     *
     * These keys are used to store and retrieve values in the configuration store.
     */
    val keys: List<ConfigKey<*>>

    /**
     * The migration strategy for the configuration.
     */
    val migration: ConfigMigration
}

/**
 * Interface for mapping configuration objects to a [Config] representation and vice versa.
 *
 * @param T The type of the configuration object.
 */
interface ConfigMapper<T> {
    /**
     * Maps a configuration object to a [Config] representation.
     *
     * @param obj The configuration object to map.
     * @return The [Config] representation of the configuration.
     */
    fun toConfig(obj: T): Config

    /**
     * Maps a string representation back to a configuration object.
     *
     * @param config The [Config] to map from.
     * @return The configuration object.
     */
    fun fromConfig(config: Config): T?
}
