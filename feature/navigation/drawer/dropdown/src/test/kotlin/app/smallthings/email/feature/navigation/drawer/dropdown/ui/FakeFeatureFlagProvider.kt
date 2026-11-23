package app.smallthings.email.feature.navigation.drawer.dropdown.ui

import app.smallthings.email.core.featureflag.FeatureFlagKey
import app.smallthings.email.core.featureflag.FeatureFlagProvider
import app.smallthings.email.core.featureflag.FeatureFlagResult

class FakeFeatureFlagProvider(
    private val isEnabled: Boolean = false,
) : FeatureFlagProvider {
    override fun provide(key: FeatureFlagKey): FeatureFlagResult {
        return if (isEnabled) {
            FeatureFlagResult.Enabled
        } else {
            FeatureFlagResult.Disabled
        }
    }
}
