package app.smallthings.email.core.featureflag.inject

import app.smallthings.email.core.featureflag.data.FeatureFlagCatalogDataSource
import app.smallthings.email.core.featureflag.data.LocalFeatureFlagCatalogDataSource
import app.smallthings.email.core.featureflag.inject.qualifier.InjectQualifier
import org.koin.android.ext.koin.androidApplication
import org.koin.core.module.Module
import org.koin.core.qualifier.qualifier
import org.koin.dsl.module

actual val platformFeatureFlagModule: Module = module {
    single<FeatureFlagCatalogDataSource>(qualifier(InjectQualifier.Local)) {
        LocalFeatureFlagCatalogDataSource(
            applicationContext = androidApplication(),
            jsonParser = get(),
        )
    }
}
