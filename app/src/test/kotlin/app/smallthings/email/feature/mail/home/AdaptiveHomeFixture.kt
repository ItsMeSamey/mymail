package app.smallthings.email.legacy.activity

import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import app.smallthings.email.android.R

/** Mirror MessageHomeActivity's adaptive host and native-handle lifetime in synthetic windows. */
internal fun FragmentActivity.mountAdaptiveMailWindow(): AdaptiveMailPanes {
    setContentView(R.layout.split_message_list)
    val panes = requireNotNull(findViewById<AdaptiveMailPanes>(R.id.container))
    lifecycle.addObserver(object : DefaultLifecycleObserver {
        override fun onDestroy(owner: LifecycleOwner) { panes.release() }
    })
    return panes
}
