package app.smallthings.email.compat.autodiscovery.service

import app.smallthings.email.compat.autodiscovery.api.AutoDiscovery
import app.smallthings.email.compat.autodiscovery.api.AutoDiscoveryRegistry
import app.smallthings.email.compat.autodiscovery.autoconfig.AutoconfigUrlConfig
import app.smallthings.email.compat.autodiscovery.autoconfig.createIspDbAutoconfigDiscovery
import app.smallthings.email.compat.autodiscovery.autoconfig.createMxLookupAutoconfigDiscovery
import app.smallthings.email.compat.autodiscovery.autoconfig.createProviderAutoconfigDiscovery
import okhttp3.OkHttpClient

class RealAutoDiscoveryRegistry(
    private val autoDiscoveries: List<AutoDiscovery> = emptyList(),
) : AutoDiscoveryRegistry {

    override fun getAutoDiscoveries(): List<AutoDiscovery> = autoDiscoveries

    companion object {
        private val defaultAutoconfigUrlConfig = AutoconfigUrlConfig(
            httpsOnly = false,
            includeEmailAddress = false,
        )

        fun createDefaultAutoDiscoveries(
            okHttpClient: OkHttpClient,
            autoconfigUrlConfig: AutoconfigUrlConfig = defaultAutoconfigUrlConfig,
        ): List<AutoDiscovery> {
            return listOf(
                createProviderAutoconfigDiscovery(
                    okHttpClient = okHttpClient,
                    config = autoconfigUrlConfig,
                ),
                createIspDbAutoconfigDiscovery(
                    okHttpClient = okHttpClient,
                ),
                createMxLookupAutoconfigDiscovery(
                    okHttpClient = okHttpClient,
                    config = autoconfigUrlConfig,
                ),
            )
        }
    }
}
