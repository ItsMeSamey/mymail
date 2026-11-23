package app.smallthings.email.core.featureflag.data.configstore

import kotlin.uuid.Uuid
import kotlinx.serialization.Serializable
import app.smallthings.email.core.configstore.ConfigKey
import app.smallthings.email.core.configstore.ConfigStore
import app.smallthings.email.core.featureflag.model.FlagOverrides

/**
 * Data class representing the configuration for feature flags.
 *
 * @property targetingKey An existing stored key retained when debug overrides are edited.
 *  Flag evaluation no longer generates or consumes a per-install targeting key.
 */
@Serializable
@ConsistentCopyVisibility
data class FeatureFlagConfigData internal constructor(
    val targetingKey: Uuid? = null,
    val overrides: FlagOverrides = emptyMap(),
) {
    companion object {
        val DEFAULT = FeatureFlagConfigData()
    }
}

internal object FeatureFlagConfigKeys {
    val TARGETING_KEY = ConfigKey.StringKey("targeting_key")

    /** JSON-encoded [FlagOverrides], since the backend only supports scalar values. */
    val OVERRIDES = ConfigKey.StringKey("overrides")
}

/**
 * Updates the stored configuration by applying the provided transformation function
 *
 * @param transform A function that takes the current configuration, or default if null,
 * and returns a new configuration.
 */
internal suspend fun ConfigStore<FeatureFlagConfigData>.safeUpdate(
    transform: (FeatureFlagConfigData) -> FeatureFlagConfigData,
) = update { nullableConfig ->
    val config = nullableConfig ?: FeatureFlagConfigData.DEFAULT
    transform(config)
}
