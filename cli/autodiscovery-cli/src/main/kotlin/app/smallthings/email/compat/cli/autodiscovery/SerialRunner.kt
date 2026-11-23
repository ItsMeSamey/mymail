package app.smallthings.email.compat.cli.autodiscovery

import app.smallthings.email.compat.autodiscovery.api.AutoDiscoveryResult
import app.smallthings.email.compat.autodiscovery.api.AutoDiscoveryResult.NetworkError
import app.smallthings.email.compat.autodiscovery.api.AutoDiscoveryResult.NoUsableSettingsFound
import app.smallthings.email.compat.autodiscovery.api.AutoDiscoveryResult.Settings
import app.smallthings.email.compat.autodiscovery.api.AutoDiscoveryResult.UnexpectedException
import app.smallthings.email.compat.autodiscovery.api.AutoDiscoveryRunnable
import app.smallthings.email.legacy.logging.Log

private const val TAG = "SerialRunner"

/**
 * Run a list of [AutoDiscoveryRunnable] one after the other until one returns a [Settings] result.
 */
class SerialRunner(private val runnables: List<AutoDiscoveryRunnable>) {
    suspend fun run(): AutoDiscoveryResult {
        var networkErrorCount = 0
        var networkError: NetworkError? = null

        for (runnable in runnables) {
            when (val discoveryResult = runnable.run()) {
                is Settings -> {
                    return discoveryResult
                }

                is NetworkError -> {
                    networkErrorCount++
                    if (networkError == null) {
                        networkError = discoveryResult
                    }
                }

                NoUsableSettingsFound -> { }

                is UnexpectedException -> {
                    Log.w(TAG, discoveryResult.exception, "Unexpected exception")
                }
            }
        }

        return if (networkError != null && networkErrorCount == runnables.size) {
            networkError
        } else {
            NoUsableSettingsFound
        }
    }
}
