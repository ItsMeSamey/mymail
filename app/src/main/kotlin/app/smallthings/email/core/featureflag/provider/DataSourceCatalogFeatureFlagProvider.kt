package app.smallthings.email.core.featureflag.provider

import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.SerializationException
import net.thunderbird.components.core.logging.Logger
import app.smallthings.email.core.featureflag.data.FeatureFlagCatalogDataSource
import app.smallthings.email.core.featureflag.model.FeatureFlagCatalog
import app.smallthings.email.core.featureflag.provider.context.FeatureFlagContext

private const val TAG = "DataSourceCatalogFeatureFlagProvider"

/**
 * Base implementation of a catalog-based feature flag provider that loads flag
 * definitions from a data source.
 *
 * @param dataSource The data source from which to load the feature flag catalog.
 * @param providerName The identifying name for this provider instance.
 * @param logger Logger instance for diagnostic and error messages.
 */
abstract class DataSourceCatalogFeatureFlagProvider internal constructor(
    protected val dataSource: FeatureFlagCatalogDataSource,
    providerName: String,
    protected val logger: Logger,
) : BaseCatalogFeatureFlagProvider(providerName, logger) {
    /**
     * Initializes the feature flag provider with the given context and loads the catalog.
     *
     * @param initialContext The evaluation context containing targeting key and attributes for flag resolution.
     */
    override suspend fun initialize(initialContext: FeatureFlagContext) {
        super.initialize(initialContext)
        try {
            val catalog = loadCatalog()
            resolve(context, catalog)
            logger.verbose(TAG) { "$logPrefix Resolved feature flags: ${resolvedFlags()}" }
        } catch (e: CancellationException) {
            resolve(context, catalog = null)
            throw e
        } catch (e: IOException) {
            logger.error(tag = TAG, throwable = e) { "$logPrefix Failed to read feature flag catalog." }
            resolve(context, catalog = null)
        } catch (_: SerializationException) {
            logger.error(tag = TAG) { "$logPrefix Failed to parse feature flag catalog." }
            resolve(context, catalog = null)
        }
    }

    /** Loads the catalog from [FeatureFlagCatalogDataSource.load]. */
    open suspend fun loadCatalog(): FeatureFlagCatalog? = dataSource.load()
}
