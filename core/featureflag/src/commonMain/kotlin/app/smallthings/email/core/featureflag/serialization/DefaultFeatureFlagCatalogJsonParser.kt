package app.smallthings.email.core.featureflag.serialization

import kotlinx.serialization.json.Json
import app.smallthings.email.core.featureflag.model.FeatureFlagCatalog

/**
 * [FeatureFlagCatalogJsonParser] backed by kotlinx.serialization.
 */
internal class DefaultFeatureFlagCatalogJsonParser(
    private val json: Json,
) : FeatureFlagCatalogJsonParser {
    override fun decodeFromString(rawJson: String): FeatureFlagCatalog = json.decodeFromString(rawJson)
}
