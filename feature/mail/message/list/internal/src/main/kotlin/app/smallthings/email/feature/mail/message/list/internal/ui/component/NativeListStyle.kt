package app.smallthings.email.feature.mail.message.list.internal.ui.component

import android.content.Context
import android.view.Gravity
import android.view.View
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import smallthingz.ui.components.NativeText
import smallthingz.ui.components.NativeTextRole
import smallthingz.ui.components.NativeTextStyle
import app.smallthings.email.core.ui.theme.api.nativePalette
import smallthingz.ui.controls.ControlPalette
import smallthingz.ui.controls.ControlStyle
import kotlin.math.roundToInt

internal fun Context.listDp(value: Int): Int = (value * resources.displayMetrics.density).roundToInt()

internal fun Context.listPalette(): ControlPalette = nativePalette()

internal fun Context.listText(value: CharSequence, size: Float = 14f, lineHeight: Float = 20f): NativeText =
    NativeText(this, listPalette(), NativeTextStyle(size, lineHeight)).apply { text = value }

internal fun Context.listButton(value: CharSequence, action: () -> Unit): NativeText =
    NativeText(this, listPalette(), NativeTextStyle(14f, 20f, weight = 500), NativeTextRole.ACCENT).apply {
        text = value
        gravity = Gravity.CENTER
        minHeight = listDp(48)
        minimumWidth = listDp(58)
        setPadding(listDp(12), 0, listDp(12), 0)
        background = ControlStyle(context, listPalette()).background(radius = 20)
        isFocusable = true
        setOnClickListener { action() }
        ViewCompat.setAccessibilityDelegate(this, object : androidx.core.view.AccessibilityDelegateCompat() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfoCompat) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.className = android.widget.Button::class.java.name
            }
        })
    }
