package app.smallthings.email.core.featureflag.provider

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import app.smallthings.email.core.featureflag.FeatureFlagKey
import app.smallthings.email.core.featureflag.FeatureFlagProvider
import app.smallthings.email.core.featureflag.FeatureFlagResult
import app.smallthings.email.core.featureflag.model.FlagOverrides
import app.smallthings.email.core.featureflag.provider.CatalogFeatureFlagProvider.State
import app.smallthings.email.core.featureflag.provider.context.FeatureFlagContext

/**
 * Publishes catalog baseline or runtime debug flags, along with readiness and diagnostics.
 */
interface CatalogFeatureFlagProvider : FeatureFlagProvider {
    val state: StateFlow<State>
    val metadata: ProviderMetadata

    override fun toString(): String

    enum class State { Initializing, ResolvingFlags, Resolved }
}

/** Android binding for a published flag snapshot. */
abstract class BaseCatalogFeatureFlagProvider internal constructor(
    providerName: String,
) : CatalogFeatureFlagProvider {
    final override val metadata: ProviderMetadata = CatalogProviderMetadata(providerName)
    protected val logPrefix get() = "[feature-flag][${metadata.name}]"

    final override val state: StateFlow<State>
        field: MutableStateFlow<State> = MutableStateFlow(State.Initializing)

    private val catalogFlags = MutableStateFlow<FlagOverrides>(emptyMap())
    internal open val resolvedFlags: StateFlow<FlagOverrides> get() = catalogFlags

    open suspend fun initialize(initialContext: FeatureFlagContext) = Unit

    override fun provide(key: FeatureFlagKey): FeatureFlagResult = when (resolvedFlags.value[key.key]) {
        null -> FeatureFlagResult.Unavailable
        true -> FeatureFlagResult.Enabled
        false -> FeatureFlagResult.Disabled
    }

    protected fun resolvedFlags(): Map<String, Boolean> = resolvedFlags.value

    protected fun publish(flags: FlagOverrides) {
        updateState { State.ResolvingFlags }
        catalogFlags.value = flags
        updateState { State.Resolved }
    }

    protected fun updateState(function: (State) -> State) {
        state.update(function)
    }
}
