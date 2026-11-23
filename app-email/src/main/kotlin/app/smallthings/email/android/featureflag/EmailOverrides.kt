package app.smallthings.email.android.featureflag

import app.smallthings.email.core.featureflag.model.AppVariantOverrides
import app.smallthings.email.core.featureflag.model.BaseAppVariantOverrides
import app.smallthings.email.core.featureflag.model.FlagOverrides

/**
 * Email-specific implementation of application variant overrides for feature flags.
 *
 * Extends the base variant overrides (debug, release) with Email-specific build variants
 * for daily and beta channels. This allows feature flags to be configured differently across
 * all Email build variants.
 *
 * @param wrapper Map of variant names to their corresponding flag override configurations.
 */
class EmailOverrides(wrapper: Map<String, FlagOverrides>) : BaseAppVariantOverrides(wrapper) {
    /** Feature flag overrides for the Email daily build variant. */
    val daily by wrapper

    /** Feature flag overrides for the Email beta build variant. */
    val beta by wrapper

    companion object {
        val Factory = AppVariantOverrides.Factory { wrapper -> EmailOverrides(wrapper) }
    }
}
