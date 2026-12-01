package app.smallthings.email.legacy.view

import android.content.Context
import android.content.res.Configuration
import android.text.TextUtils
import android.view.Gravity
import android.view.View.OnClickListener
import android.widget.LinearLayout
import androidx.core.view.ViewCompat
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import app.smallthings.email.legacy.ui.NativeContactAvatarView
import app.smallthings.email.legacy.ui.base.toolbar.ToolbarHeadingInk
import app.smallthings.email.legacy.ui.base.toolbar.ToolbarHeadingSpace
import app.smallthings.email.android.R
import smallthingz.ui.components.NativeText
import smallthingz.ui.components.NativeTextStyle
import smallthingz.ui.controls.ControlStyle
import smallthingz.ui.text.NativeTypographyRole
import kotlin.math.roundToInt

/** Sender presentation for the selected full-screen reader's existing navigation toolbar. */
internal class ReaderSenderHeading(context: Context, onDetails: OnClickListener) : LinearLayout(context), ToolbarHeadingInk, ToolbarHeadingSpace {
    override val preferredHeadingWidthDp: Int
        get() = maxOf(72, kotlin.math.ceil(largeMailboxWidth() / resources.displayMetrics.density).toInt())
    override val collapsibleActionId get() = R.id.delete
    private var showAvatar = false
    val avatar = NativeContactAvatarView(context).apply {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    }
    val sender = NativeText(context, context.reverbUiEnvironment().colors.pageControls).apply {
        textAlignment = TEXT_ALIGNMENT_VIEW_START
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    val address = NativeText(context, context.reverbUiEnvironment().colors.pageControls).apply {
        textAlignment = TEXT_ALIGNMENT_VIEW_START
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.MIDDLE
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        visibility = GONE
    }

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(48)
        setPaddingRelative(dp(2), 0, dp(4), 0)
        addView(avatar, LayoutParams(dp(32), dp(32)).apply { marginEnd = dp(6) })
        addView(LinearLayout(context).apply {
            orientation = VERTICAL
            addView(sender, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            addView(address, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        setOnClickListener(onDetails)
        isFocusable = true
        ViewCompat.setAccessibilityHeading(this, true)
        bindAppearance()
    }

    fun showAvatar(value: Boolean) {
        if (showAvatar == value) return
        showAvatar = value
        requestLayout()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val avatarParams = avatar.layoutParams as LayoutParams
        val widthWithAvatar = paddingStart + avatarParams.width + avatarParams.marginEnd +
            maxOf(dp(48), largeMailboxWidth()) + paddingEnd
        val hasRoom = MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED ||
            MeasureSpec.getSize(widthMeasureSpec) >= widthWithAvatar
        avatar.visibility = if (showAvatar && hasRoom) VISIBLE else GONE
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    private fun largeMailboxWidth(): Int =
        if (address.visibility == VISIBLE && resources.configuration.fontScale >= 1.5f) {
            kotlin.math.ceil(address.paint.measureText(address.text.toString())).toInt()
        } else 0

    override fun setToolbarHeadingInk(color: Int) {
        if (sender.currentTextColor != color) sender.setTextColor(color)
        if (address.currentTextColor != color) address.setTextColor(color)
    }

    fun bindSender(value: CharSequence, subtitle: CharSequence = "") {
        sender.text = value
        address.text = subtitle
        address.visibility = if (subtitle.isEmpty()) GONE else VISIBLE
        contentDescription = if (subtitle.isEmpty()) value else "$value, $subtitle"
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        bindAppearance()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        bindAppearance()
    }

    private fun bindAppearance() {
        val ui = context.reverbUiEnvironment()
        val style = ui.appearance.typography[NativeTypographyRole.TITLE_MEDIUM]
        sender.applyStyle(NativeTextStyle(
            sizeSp = style.fontSize.value,
            lineHeightSp = style.lineHeight.value,
            weight = style.fontWeight?.weight ?: 500,
        ))
        val caption = ui.appearance.typography[NativeTypographyRole.BODY_SMALL]
        address.applyStyle(NativeTextStyle(
            sizeSp = caption.fontSize.value,
            lineHeightSp = caption.lineHeight.value,
            weight = caption.fontWeight?.weight ?: 400,
        ))
        foreground = ControlStyle(context, ui.colors.pageControls).background()
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()
}
