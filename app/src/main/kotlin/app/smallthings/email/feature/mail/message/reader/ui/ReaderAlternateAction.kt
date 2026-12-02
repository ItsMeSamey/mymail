package app.smallthings.email.legacy.ui.messageview

import android.view.KeyEvent
import android.view.View
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat

/** Binds the same alternate operation to hold, the named accessibility action, and hardware keys. */
internal fun bindReaderAlternateAction(
    view: View,
    label: CharSequence,
    activate: () -> Unit,
): AutoCloseable {
    var alternateKey = KeyEvent.KEYCODE_UNKNOWN

    fun runAlternate(): Boolean {
        if (!view.isAttachedToWindow || !view.isShown || !view.isEnabled || !view.hasWindowFocus()) return false
        activate()
        return true
    }

    view.setOnLongClickListener { runAlternate() }
    view.setOnKeyListener { _, code, event ->
        when (event.action) {
            KeyEvent.ACTION_DOWN -> {
                val shortcut = code == KeyEvent.KEYCODE_MENU ||
                    (code == KeyEvent.KEYCODE_ENTER || code == KeyEvent.KEYCODE_NUMPAD_ENTER) &&
                    event.hasModifiers(KeyEvent.META_SHIFT_ON)
                if (shortcut && event.repeatCount == 0) alternateKey = code
                shortcut
            }

            KeyEvent.ACTION_UP -> {
                val claimed = code == alternateKey
                if (claimed) {
                    alternateKey = KeyEvent.KEYCODE_UNKNOWN
                    if (!event.isCanceled && view.isFocused) runAlternate()
                }
                claimed
            }

            else -> false
        }
    }
    val longClick = AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_LONG_CLICK
    ViewCompat.replaceAccessibilityAction(view, longClick, label) { _, _ -> runAlternate() }
    return AutoCloseable {
        view.cancelPendingInputEvents()
        view.setOnLongClickListener(null)
        view.isLongClickable = false
        view.setOnKeyListener(null)
        ViewCompat.removeAccessibilityAction(view, longClick.id)
    }
}
