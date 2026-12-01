package app.smallthings.email.app.common.feature

import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.thunderbird.components.core.logging.file.FileLogSink

internal class LoggerLifecycleObserver(private val recordingSink: () -> FileLogSink?) : DefaultLifecycleObserver {
    override fun onStop(owner: LifecycleOwner) {
        super.onStop(owner)
        recordingSink()?.let { sink ->
            owner.lifecycleScope.launch {
                withContext(Dispatchers.IO) {
                    sink.flush()
                }
            }
        }
    }
}
