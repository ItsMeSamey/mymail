package app.smallthings.email.core.featureflag.provider

import androidx.annotation.CallSuper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import net.thunderbird.components.core.logging.Logger
import app.smallthings.email.core.featureflag.FeatureFlagKey
import app.smallthings.email.core.featureflag.FeatureFlagProvider
import app.smallthings.email.core.featureflag.FeatureFlagResult
import app.smallthings.email.core.featureflag.data.FeatureFlagCatalogDataSource
import app.smallthings.email.core.featureflag.model.FeatureFlagCatalog
import app.smallthings.email.core.featureflag.model.FlagOverrides
import app.smallthings.email.core.featureflag.provider.CatalogFeatureFlagProvider.State
import app.smallthings.email.core.featureflag.provider.context.FeatureFlagContext

private const val TAG = "CatalogFeatureFlagProvider"

/**
 * Extended interface for catalog-based feature flag providers.
 *
 * Provides feature flags loaded from a catalog data source while exposing
 * provider metadata for identification and debugging purposes. Implementations
 * include bundled catalogs (offline) and remote catalogs (fetched at runtime).
 */
interface CatalogFeatureFlagProvider : FeatureFlagProvider {
    val state: StateFlow<State>
    val metadata: ProviderMetadata

    override fun toString(): String

    enum class State { Initializing, ResolvingFlags, Resolved }
}

/**
 *
 * Base [FeatureFlagCatalog] for a feature-flag catalog loaded through a [FeatureFlagCatalogDataSource].
 *
 * Effective flag values are the catalog [base defaults][FeatureFlagCatalog.flags] overlaid with the
 * per-build-type overrides for the current build (`app`/`build_type` attributes from the
 * [FeatureFlagContext]; overrides win), resolved against the initialization context. Keys absent from
 * the resolved catalog return [FeatureFlagResult.Unavailable], so a `MultiProvider` using first-match
 * strategy falls through to the next provider.
 *
 * @param providerName The identifying name for this provider instance.
 * @param logger Logger instance for diagnostic and error messages.
 */
abstract class BaseCatalogFeatureFlagProvider internal constructor(
    providerName: String,
    private val logger: Logger,
) : CatalogFeatureFlagProvider {
    final override val metadata: ProviderMetadata = CatalogProviderMetadata(providerName)
    protected val logPrefix get() = "[feature-flag][${metadata.name}]"

    final override val state: StateFlow<State>
        field: MutableStateFlow<State> = MutableStateFlow(State.Initializing)

    internal open val resolvedFlags: StateFlow<FlagOverrides>
        get() = catalogFlags

    private val catalogFlags = MutableStateFlow<FlagOverrides>(emptyMap())

    protected var context: FeatureFlagContext? = null

    /**
     * Initializes the feature flag provider with the given context and loads the catalog.
     *
     * @param initialContext The evaluation context containing targeting key and attributes for flag resolution.
     */
    @CallSuper
    open suspend fun initialize(initialContext: FeatureFlagContext) {
        context = initialContext
    }

    override fun provide(key: FeatureFlagKey): FeatureFlagResult = when (resolvedFlags.value[key.key]) {
        null -> FeatureFlagResult.Unavailable
        true -> FeatureFlagResult.Enabled
        false -> FeatureFlagResult.Disabled
    }

    /** The variant-resolved baseline values, for surfaces that enumerate all flags. */
    protected fun resolvedFlags(): Map<String, Boolean> = resolvedFlags.value

    protected fun resolve(context: FeatureFlagContext?, catalog: FeatureFlagCatalog?) {
        updateState { State.ResolvingFlags }
        val flags = catalog?.let { resolveCatalogFlags(context, it) }.orEmpty()
        catalogFlags.value = flags
        updateState { State.Resolved }
    }

    private fun resolveCatalogFlags(context: FeatureFlagContext?, catalog: FeatureFlagCatalog): FlagOverrides {
        val base = catalog.flags.associate { it.key to it.default }
        logger.verbose(TAG) { "$logPrefix base flags: $base" }

        val app = context?.get(key = "app")?.asString()
        val buildType = context?.get(key = "build_type")?.asString()
        logger.verbose(TAG) { "$logPrefix fetching overrides for '$app/$buildType'" }
        val overrides = if (app != null && buildType != null) {
            catalog.overrides[app]?.get(buildType).orEmpty()
        } else {
            emptyMap()
        }
        val resolvedFlags = base + overrides
        logger.verbose(TAG) { "$logPrefix resolved flags: $resolvedFlags" }
        return resolvedFlags
    }

    protected fun updateState(function: (State) -> State) {
        state.update(function)
    }
}
