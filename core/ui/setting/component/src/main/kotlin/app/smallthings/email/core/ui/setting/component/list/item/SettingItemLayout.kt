package app.smallthings.email.core.ui.setting.component.list.item

import android.content.Context
import android.graphics.drawable.Drawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import app.smallthings.email.core.ui.setting.component.nativeSettingPalette
import app.smallthings.email.core.ui.setting.component.settingDp
import smallthingz.ui.controls.ControlStyle

/** Native counterpart of the 16dp horizontal / 12dp vertical setting item layout. */
fun SettingItemLayout(
    context: Context,
    onClick: (() -> Unit)?,
    icon: Drawable?,
    trailingContent: View? = null,
    content: View,
): View = LinearLayout(context).apply {
    orientation = LinearLayout.HORIZONTAL
    gravity = Gravity.CENTER_VERTICAL
    setPaddingRelative(context.settingDp(16), context.settingDp(12), context.settingDp(16), context.settingDp(12))
    val palette = nativeSettingPalette(context)
    background = ControlStyle(context, palette).background(radius = 0)
    if (icon != null) {
        addView(ImageView(context).apply {
            setImageDrawable(icon)
            imageTintList = android.content.res.ColorStateList.valueOf(palette.content)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(context.settingDp(24), context.settingDp(24)).apply {
            marginEnd = context.settingDp(8)
        })
    }
    addView(content, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
    trailingContent?.let { addView(it, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
        marginStart = context.settingDp(8)
    }) }
    isClickable = onClick != null
    isFocusable = onClick != null
    if (onClick != null) setOnClickListener { onClick() }
}
