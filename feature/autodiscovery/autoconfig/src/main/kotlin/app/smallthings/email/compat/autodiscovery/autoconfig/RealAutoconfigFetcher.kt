package app.smallthings.email.compat.autodiscovery.autoconfig

import app.smallthings.email.compat.autodiscovery.api.AutoDiscoveryResult
import app.smallthings.email.compat.autodiscovery.autoconfig.AutoconfigParserResult.ParserError
import app.smallthings.email.compat.autodiscovery.autoconfig.AutoconfigParserResult.Settings
import app.smallthings.email.compat.autodiscovery.autoconfig.HttpFetchResult.ErrorResponse
import app.smallthings.email.compat.autodiscovery.autoconfig.HttpFetchResult.SuccessResponse
import java.io.IOException
import app.smallthings.email.core.common.mail.EmailAddress
import app.smallthings.email.legacy.logging.Log
import okhttp3.HttpUrl

private const val TAG = "RealAutoconfigFetcher"

internal class RealAutoconfigFetcher(
    private val fetcher: HttpFetcher,
    private val parser: SuspendableAutoconfigParser,
) : AutoconfigFetcher {
    override suspend fun fetchAutoconfig(autoconfigUrl: HttpUrl, email: EmailAddress): AutoDiscoveryResult {
        return try {
            when (val fetchResult = fetcher.fetch(autoconfigUrl)) {
                is SuccessResponse -> {
                    parseSettings(fetchResult, email, autoconfigUrl)
                }

                is ErrorResponse -> AutoDiscoveryResult.NoUsableSettingsFound
            }
        } catch (e: IOException) {
            Log.d(TAG, e, "Error fetching Autoconfig from URL: %s", autoconfigUrl)
            AutoDiscoveryResult.NetworkError(e)
        }
    }

    private suspend fun parseSettings(
        fetchResult: SuccessResponse,
        email: EmailAddress,
        autoconfigUrl: HttpUrl,
    ): AutoDiscoveryResult {
        return try {
            fetchResult.inputStream.use { inputStream ->
                return when (val parserResult = parser.parseSettings(inputStream, email)) {
                    is Settings -> {
                        AutoDiscoveryResult.Settings(
                            incomingServerSettings = parserResult.incomingServerSettings.first(),
                            outgoingServerSettings = parserResult.outgoingServerSettings.first(),
                            isTrusted = fetchResult.isTrusted,
                            source = autoconfigUrl.toString(),
                        )
                    }

                    is ParserError -> AutoDiscoveryResult.NoUsableSettingsFound
                }
            }
        } catch (e: AutoconfigParserException) {
            Log.d(TAG, e, "Failed to parse config from URL: %s", autoconfigUrl)
            AutoDiscoveryResult.NoUsableSettingsFound
        }
    }
}
