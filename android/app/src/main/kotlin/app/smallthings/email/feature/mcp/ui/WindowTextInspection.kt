package app.smallthings.email.feature.mcp.ui

import android.graphics.Rect
import android.graphics.RectF
import android.os.Bundle
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.view.ViewGroup
import android.view.accessibility.AccessibilityEvent
import androidx.core.view.AccessibilityDelegateCompat
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.core.view.accessibility.AccessibilityNodeProviderCompat

/** One UTF-16 inspection cursor for the lifetime of a mounted modal. */
internal class WindowTextInspection(
    private val root: View,
    private val isOpen: () -> Boolean,
) : AutoCloseable {
    private var closed = false
    private var offset = -1
    private var lastTraversal: View? = null
    private val bindings = mutableListOf<() -> Unit>()
    private val retireOnDetach = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(view: View) = Unit
        override fun onViewDetachedFromWindow(view: View) = close()
    }

    init { root.addOnAttachStateChangeListener(retireOnDetach) }

    private fun visibleBounds(host: View): Rect? {
        if (closed || !isOpen() || !host.isShown) return null
        val bounds = Rect()
        if (!host.getGlobalVisibleRect(bounds)) return null
        val origin = IntArray(2)
        root.rootView.getLocationOnScreen(origin)
        bounds.offset(origin[0], origin[1])
        return bounds
    }

    @Suppress("DEPRECATION")
    fun clipCharacterLocations(host: View, info: AccessibilityNodeInfo, key: String) {
        if (key != AccessibilityNodeInfo.EXTRA_DATA_TEXT_CHARACTER_LOCATION_KEY) return
        val boxes = info.extras.getParcelableArray(key) ?: return
        val visible = visibleBounds(host)
        if (visible == null) {
            info.extras.remove(key)
            return
        }
        val bounds = RectF(visible)
        val clipped = Array<RectF?>(boxes.size) { index ->
            (boxes[index] as? RectF)?.let { RectF(it).takeIf { rect -> rect.intersect(bounds) } }
        }
        info.extras.putParcelableArray(key, clipped)
    }

    fun bind(label: View) {
        check(!closed)
        val inherited = ViewCompat.getAccessibilityDelegate(label)
        val platform = inherited ?: AccessibilityDelegateCompat()
        var frameworkSelection = false
        val delegate = object : AccessibilityDelegateCompat() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfoCompat) {
                platform.onInitializeAccessibilityNodeInfo(host, info)
                if (!frameworkSelection) info.setTextSelection(offset, offset)
                val visible = visibleBounds(host)
                if (visible == null) {
                    info.isVisibleToUser = false
                    info.setBoundsInScreen(Rect())
                } else {
                    val bounds = Rect()
                    info.getBoundsInScreen(bounds)
                    if (bounds.intersect(visible)) info.setBoundsInScreen(bounds)
                    else {
                        info.isVisibleToUser = false
                        info.setBoundsInScreen(Rect())
                    }
                }
            }

            override fun getAccessibilityNodeProvider(host: View): AccessibilityNodeProviderCompat? =
                platform.getAccessibilityNodeProvider(host)

            override fun onInitializeAccessibilityEvent(host: View, event: AccessibilityEvent) =
                platform.onInitializeAccessibilityEvent(host, event)

            override fun dispatchPopulateAccessibilityEvent(host: View, event: AccessibilityEvent): Boolean =
                platform.dispatchPopulateAccessibilityEvent(host, event)

            override fun onPopulateAccessibilityEvent(host: View, event: AccessibilityEvent) =
                platform.onPopulateAccessibilityEvent(host, event)

            override fun onRequestSendAccessibilityEvent(host: ViewGroup, child: View, event: AccessibilityEvent): Boolean =
                platform.onRequestSendAccessibilityEvent(host, child, event)

            override fun sendAccessibilityEvent(host: View, eventType: Int) =
                platform.sendAccessibilityEvent(host, eventType)

            override fun sendAccessibilityEventUnchecked(host: View, event: AccessibilityEvent) =
                platform.sendAccessibilityEventUnchecked(host, event)

            override fun performAccessibilityAction(host: View, action: Int, args: Bundle?): Boolean {
                if (visibleBounds(host) == null) return false
                val move = action == AccessibilityNodeInfo.ACTION_NEXT_AT_MOVEMENT_GRANULARITY ||
                    action == AccessibilityNodeInfo.ACTION_PREVIOUS_AT_MOVEMENT_GRANULARITY
                if (!move && action != AccessibilityNodeInfo.ACTION_SET_SELECTION) {
                    return platform.performAccessibilityAction(host, action, args)
                }
                frameworkSelection = true
                try {
                    if (move && lastTraversal !== label) {
                        platform.performAccessibilityAction(host, AccessibilityNodeInfo.ACTION_SET_SELECTION, Bundle())
                        lastTraversal = label
                    }
                    if (!platform.performAccessibilityAction(host, action, args)) return false
                    val node = host.createAccessibilityNodeInfo()
                    try {
                        offset = node.textSelectionEnd
                    } finally {
                        @Suppress("DEPRECATION")
                        node.recycle()
                    }
                    return true
                } finally {
                    frameworkSelection = false
                }
            }
        }
        ViewCompat.setAccessibilityDelegate(label, delegate)
        bindings += {
            if (ViewCompat.getAccessibilityDelegate(label) === delegate) {
                ViewCompat.setAccessibilityDelegate(label, inherited)
            }
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        root.removeOnAttachStateChangeListener(retireOnDetach)
        bindings.asReversed().forEach { it() }
        bindings.clear()
        lastTraversal = null
        offset = -1
    }
}
