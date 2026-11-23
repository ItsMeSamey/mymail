package app.smallthings.email.core.featureflag.data

import kotlinx.coroutines.CoroutineDispatcher
import app.smallthings.email.core.featureflag.serialization.FeatureFlagCatalogJsonParser

internal class LocalFeatureFlagCatalogDataSourceTest : BaseLocalFeatureFlagCatalogDataSourceTest() {
    override fun createDataSource(
        jsonParser: FeatureFlagCatalogJsonParser,
        ioDispatcher: CoroutineDispatcher,
    ): LocalFeatureFlagCatalogDataSource = LocalFeatureFlagCatalogDataSource(
        jsonParser = jsonParser,
        ioDispatcher = ioDispatcher,
    )
}
