package app.smallthings.email.core.featureflag.data

import kotlinx.coroutines.CoroutineDispatcher
import app.smallthings.email.core.featureflag.serialization.FeatureFlagCatalogJsonParser

internal class ClasspathFeatureFlagCatalogDataSourceTest : BaseLocalFeatureFlagCatalogDataSourceTest() {
    override fun createDataSource(
        jsonParser: FeatureFlagCatalogJsonParser,
        ioDispatcher: CoroutineDispatcher,
    ): FeatureFlagCatalogDataSource = ClasspathFeatureFlagCatalogDataSource(
        jsonParser = jsonParser,
        ioDispatcher = ioDispatcher,
    )
}
