package app.smallthings.email.core.featureflag

/**
 * Represents a unique identifier for a feature flag with an optional description.
 *
 * Typically implemented as an enum or sealed class to provide a type-safe catalog
 * of all available feature flags in the application.
 */
interface FeatureFlagKey {
    /**
     * The unique identifier or name associated with this instance.
     */
    val key: String

    /**
     * Returns a human-readable description of this element, or null if no description is available.
     */
    val description: String? get() = null
}

fun interface FeatureFlagProvider {
    fun provide(key: FeatureFlagKey): FeatureFlagResult
}

sealed interface FeatureFlagResult {
    data object Enabled : FeatureFlagResult
    data object Disabled : FeatureFlagResult
    data object Unavailable : FeatureFlagResult

    fun <T> whenEnabledOrNot(
        onEnabled: () -> T,
        onDisabledOrUnavailable: () -> T,
    ): T = when (this) {
        is Enabled -> onEnabled()
        is Disabled, Unavailable -> onDisabledOrUnavailable()
    }

    fun onEnabled(action: () -> Unit): FeatureFlagResult {
        if (this is Enabled) {
            action()
        }

        return this
    }

    fun onDisabled(action: () -> Unit): FeatureFlagResult {
        if (this is Disabled) {
            action()
        }

        return this
    }

    fun onUnavailable(action: () -> Unit): FeatureFlagResult {
        if (this is Unavailable) {
            action()
        }

        return this
    }

    fun onDisabledOrUnavailable(action: () -> Unit): FeatureFlagResult {
        if (this is Disabled || this is Unavailable) {
            action()
        }

        return this
    }

    fun isEnabled(): Boolean = this is Enabled
    fun isDisabled(): Boolean = this is Disabled
    fun isUnavailable(): Boolean = this is Unavailable
    fun isDisabledOrUnavailable(): Boolean = this is Disabled || this is Unavailable
}
