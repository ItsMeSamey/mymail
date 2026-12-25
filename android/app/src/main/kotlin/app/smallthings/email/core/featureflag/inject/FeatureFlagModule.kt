package app.smallthings.email.core.featureflag.inject

import app.smallthings.email.core.featureflag.inject.qualifier.InjectQualifier
import app.smallthings.email.core.featureflag.provider.BundledCatalogFeatureFlagProvider
import app.smallthings.email.core.featureflag.provider.BundledFeatureFlagDefaults
import app.smallthings.email.core.featureflag.provider.CatalogFeatureFlagProvider
import app.smallthings.email.core.featureflag.provider.evaluator.DefaultMultiFeatureFlagProviderEvaluator
import app.smallthings.email.core.featureflag.provider.evaluator.MultiFeatureFlagProviderEvaluator
import org.koin.core.qualifier.named
import org.koin.dsl.module

val featureFlagModule = module {
    single { BundledCatalogFeatureFlagProvider() }
    single<BundledFeatureFlagDefaults> { get<BundledCatalogFeatureFlagProvider>() }
    single<MultiFeatureFlagProviderEvaluator> {
        DefaultMultiFeatureFlagProviderEvaluator(
            providers = listOfNotNull(
                getOrNull<CatalogFeatureFlagProvider>(named(InjectQualifier.InMemory)),
                get<BundledCatalogFeatureFlagProvider>(),
            ),
            logger = get(),
        )
    }
}
