package app.smallthings.email.core.featureflag.provider

import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import app.smallthings.email.core.featureflag.keys.GeneratedFeatureFlagBaseline
import app.smallthings.email.core.featureflag.keys.GeneratedFeatureFlagKey
import app.smallthings.email.core.featureflag.model.FlagOverrides
import app.smallthings.email.core.featureflag.provider.context.FeatureFlagContext

internal class BundledCatalogFeatureFlagProvider(
    private val baseline: suspend (FeatureFlagContext) -> FlagOverrides = { generatedBaseline(it) },
) : BaseCatalogFeatureFlagProvider(providerName = "bundled_catalog"), BundledFeatureFlagDefaults {
    override suspend fun initialize(initialContext: FeatureFlagContext) {
        try {
            coroutineContext.ensureActive()
            val flags = baseline(initialContext)
            coroutineContext.ensureActive()
            publish(flags)
        } catch (e: CancellationException) {
            publish(emptyMap())
            throw e
        }
    }

    override fun defaults(): FlagOverrides = resolvedFlags()

    override fun toString(): String = "feature-flag provider '${metadata.name}': resolvedFlags = ${defaults()}"
}

private fun generatedBaseline(context: FeatureFlagContext): FlagOverrides {
    val row = GeneratedFeatureFlagBaseline.rowV1(context.app, context.buildType)
    return GeneratedFeatureFlagKey.entries.associate { key -> key.key to (row[key.ordinal] == '1') }
}

/** Variant-resolved flags without runtime debug overrides. */
fun interface BundledFeatureFlagDefaults {
    fun defaults(): FlagOverrides
}
