package app.smallthings.email.legacy.ui.settings

import android.content.Context
import android.content.res.Configuration
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.appcompat.R as AppCompatR
import org.smallthingz.ui.SettingsActionRow

internal fun createNativeSettingsActionRow(container: ViewGroup): SettingsActionRow {
    val native = SettingsListRowContainer(container.context)
    container.removeAllViews()
    container.background = null
    container.foreground = null
    container.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    container.isFocusable = false
    container.isFocusableInTouchMode = false
    container.addView(native, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    return native.row
}

internal fun bindNativeSettingsPanel(view: View, owner: Any, first: Boolean, last: Boolean) {
    val content = (view as? ViewGroup)?.getChildAt(0) as? SettingsListRowContainer ?: return
    content.bindOwner(owner)
    content.bindEdges(first, last)
}

internal fun SettingsActionRow.unbindSettingsItem() {
    (parent as SettingsListRowContainer).bindOwner(null)
    bind("", null, null)
}

private class SettingsListRowContainer(context: Context) : FrameLayout(context) {
    val row = SettingsActionRow(context, AppCompatR.attr.isLightTheme)
    private var last = true
    private var boundOwner: Any? = null

    fun bindOwner(owner: Any?) {
        if (boundOwner != null && boundOwner !== owner) {
            // A press or queued click started for the previous item must not activate its replacement.
            row.cancelPendingInputEvents()
            val now = SystemClock.uptimeMillis()
            val cancel = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, 0f, 0f, 0)
            try {
                row.dispatchTouchEvent(cancel)
            } finally {
                cancel.recycle()
            }
            row.keyDispatcherState?.reset(row)
            row.isPressed = false
        }
        boundOwner = owner
    }

    init {
        addView(row, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        updateInsets()
    }

    fun bindEdges(first: Boolean, last: Boolean) {
        this.last = last
        row.setEdges(first, last)
        updateInsets()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        row.refreshMaterial()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        updateInsets()
    }

    private fun updateInsets() {
        setPaddingRelative(row.sectionSideInset, 0, row.sectionSideInset, if (last) row.sectionGap else 0)
    }
}
