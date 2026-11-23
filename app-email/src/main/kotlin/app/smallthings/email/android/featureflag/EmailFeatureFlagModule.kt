package app.smallthings.email.android.featureflag

import app.smallthings.email.core.featureflag.inject.featureFlagModule
import app.smallthings.email.core.featureflag.model.AppVariantOverrides
import app.smallthings.email.core.featureflag.model.EmptyAppVariantOverride
import app.smallthings.email.core.featureflag.serialization.FlagRegistryOverrideSerializer
import org.koin.dsl.module

val emailFeatureFlagModule = module {
    includes(featureFlagModule)
    factory<AppVariantOverrides.Factory> { EmailOverrides.Factory }
    factory { FlagRegistryOverrideSerializer(k9Factory = EmptyAppVariantOverride, emailFactory = get()) }
}
