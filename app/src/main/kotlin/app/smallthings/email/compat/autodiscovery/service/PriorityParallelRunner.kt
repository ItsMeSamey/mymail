package app.smallthings.email.compat.autodiscovery.service

import app.smallthings.email.compat.autodiscovery.api.AutoDiscovery
import app.smallthings.email.compat.autodiscovery.api.AutoDiscoveryRegistry
import app.smallthings.email.compat.autodiscovery.api.AutoDiscoveryResult
import app.smallthings.email.compat.autodiscovery.api.AutoDiscoveryResult.NetworkError
import app.smallthings.email.compat.autodiscovery.api.AutoDiscoveryResult.NoUsableSettingsFound
import app.smallthings.email.compat.autodiscovery.api.AutoDiscoveryResult.Settings
import app.smallthings.email.compat.autodiscovery.api.AutoDiscoveryResult.UnexpectedException
import app.smallthings.email.compat.autodiscovery.api.AutoDiscoveryRunnable
import app.smallthings.email.compat.autodiscovery.api.AutoDiscoveryService
import app.smallthings.email.compat.autodiscovery.autoconfig.AutoconfigUrlConfig
import app.smallthings.email.compat.autodiscovery.autoconfig.createIspDbAutoconfigDiscovery
import app.smallthings.email.compat.autodiscovery.autoconfig.createMxLookupAutoconfigDiscovery
import app.smallthings.email.compat.autodiscovery.autoconfig.createProviderAutoconfigDiscovery
import app.smallthings.email.core.common.mail.EmailAddress
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart.LAZY
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.supervisorScope
import okhttp3.OkHttpClient

/**
 * Runs a list of [AutoDiscoveryRunnable]s with descending priority in parallel and returns the result with the highest
 * priority.
 *
 * As soon as an [AutoDiscoveryRunnable] returns a [Settings] result, runnables with a lower priority are canceled.
 */
internal class PriorityParallelRunner(
    private val runnables: List<AutoDiscoveryRunnable>,
    private val coroutineDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    suspend fun run(): AutoDiscoveryResult {
        return supervisorScope {
            val deferredList = buildList(capacity = runnables.size) {
                // Create coroutines in reverse order. So ones with lower priority are created first.
                for (runnable in runnables.reversed()) {
                    val lowerPriorityCoroutines = toList()

                    val deferred = async(coroutineDispatcher, start = LAZY) {
                        runnable.run().also { discoveryResult ->
                            if (discoveryResult is Settings) {
                                // We've got a positive result, so cancel all coroutines with lower priority.
                                lowerPriorityCoroutines.cancelAll()
                            }
                        }
                    }

                    add(deferred)
                }
            }.asReversed()

            for (deferred in deferredList) {
                deferred.start()
            }

            @Suppress("SwallowedException", "TooGenericExceptionCaught")
            val discoveryResults = deferredList.map { deferred ->
                try {
                    deferred.await()
                } catch (e: CancellationException) {
                    null
                } catch (e: Exception) {
                    UnexpectedException(e)
                }
            }

            discoveryResults.firstOrNull { it is Settings }
                ?: discoveryResults.firstOrNull { it is NetworkError || it is UnexpectedException }
                ?: NoUsableSettingsFound
        }
    }

    private fun List<Deferred<AutoDiscoveryResult?>>.cancelAll() {
        for (deferred in this) {
            deferred.cancel()
        }
    }
}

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

/**
 * Uses Email's Autoconfig mechanism to find mail server settings for a given email address.
 */
class RealAutoDiscoveryService(
    private val autoDiscoveryRegistry: AutoDiscoveryRegistry,
) : AutoDiscoveryService {

    override suspend fun discover(email: EmailAddress): AutoDiscoveryResult {
        val runner = PriorityParallelRunner(
            runnables = autoDiscoveryRegistry.getAutoDiscoveries().flatMap { it.initDiscovery(email) },
        )
        return runner.run()
    }
}
