package app.smallthings.email.core.featureflag.data.configstore.mapper

import kotlin.uuid.Uuid
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import app.smallthings.email.core.configstore.Config
import app.smallthings.email.core.configstore.ConfigMapper
import app.smallthings.email.core.featureflag.data.configstore.FeatureFlagConfigData
import app.smallthings.email.core.featureflag.data.configstore.FeatureFlagConfigKeys
import app.smallthings.email.core.featureflag.model.FlagOverrides

internal class FeatureFlagConfigDefinitionMapper(private val json: Json) : ConfigMapper<FeatureFlagConfigData> {
    override fun toConfig(obj: FeatureFlagConfigData): Config = Config().apply {
        if (obj.targetingKey != null) {
            this[FeatureFlagConfigKeys.TARGETING_KEY] = obj.targetingKey.toString()
        }

        // Written even when empty: the backend only overwrites the keys it is handed, so omitting
        // this would leave the previously persisted overrides in place.
        this[FeatureFlagConfigKeys.OVERRIDES] = json.encodeToString(obj.overrides)
    }

    override fun fromConfig(config: Config): FeatureFlagConfigData = FeatureFlagConfigData(
        targetingKey = config.decodeTargetingKey(),
        overrides = config.decodeOverrides(),
    )

    private fun Config.decodeTargetingKey(): Uuid? = this[FeatureFlagConfigKeys.TARGETING_KEY]?.let(Uuid::parse)

    /** Overrides are debug-only state, so unreadable data is dropped instead of failing the store. */
    private fun Config.decodeOverrides(): FlagOverrides =
        this[FeatureFlagConfigKeys.OVERRIDES]?.let { rawJson ->
            try {
                json.decodeFromString<FlagOverrides>(rawJson)
            } catch (_: SerializationException) {
                emptyMap()
            }
        }.orEmpty()
}
