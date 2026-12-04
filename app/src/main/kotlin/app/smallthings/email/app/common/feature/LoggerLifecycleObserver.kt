package app.smallthings.email.app.common.feature

import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import app.smallthings.email.core.logging.DebugLogConfigurator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class LoggerLifecycleObserver(private val debugLogging: DebugLogConfigurator) : DefaultLifecycleObserver {
    override fun onStop(owner: LifecycleOwner) {
        super.onStop(owner)
        debugLogging.recordingFlush()?.let { flush ->
            owner.lifecycleScope.launch {
                withContext(Dispatchers.IO) {
                    flush()
                }
            }
        }
    }
}
