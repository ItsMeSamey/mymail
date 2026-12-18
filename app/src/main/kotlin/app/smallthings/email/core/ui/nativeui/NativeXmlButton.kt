package app.smallthings.email.core.ui.nativeui

import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Paint
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import android.util.AttributeSet
import android.view.View
import androidx.annotation.StringRes
import app.smallthings.email.android.R
import app.smallthings.email.core.ui.theme.api.nativeSemanticPalette
import app.smallthings.email.core.ui.theme.api.nativeThemeIsDark
import org.smallthingz.ui.MaterialActionButton

/** XML entry point for the shared native action, retaining the ordinary View click owner. */
class NativeXmlButton @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : MaterialActionButton(context, role(context, attrs, defStyleAttr), {}) {
    private var explicitDescription: CharSequence? = null
    private var showFocusOutline = false
    private val outlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }

    var text: CharSequence
        get() = label
        set(value) {
            bind(value.toString(), isEnabled, context.nativeThemeIsDark())
            explicitDescription?.let { contentDescription = it }
        }

    init {
        val style = R.styleable.core_ui_common_NativeXmlButton
        val values = context.obtainStyledAttributes(attrs, style, defStyleAttr, 0)
        try {
            id = values.getResourceId(R.styleable.core_ui_common_NativeXmlButton_android_id, View.NO_ID)
            visibility = when (values.getInt(R.styleable.core_ui_common_NativeXmlButton_android_visibility, 0)) {
                1 -> INVISIBLE
                2 -> GONE
                else -> VISIBLE
            }
            explicitDescription = values.getText(R.styleable.core_ui_common_NativeXmlButton_android_contentDescription)
            showFocusOutline = values.getBoolean(R.styleable.core_ui_common_NativeXmlButton_core_ui_common_showKeyboardFocusOutline, false)
            isEnabled = values.getBoolean(R.styleable.core_ui_common_NativeXmlButton_android_enabled, true)
            text = values.getText(R.styleable.core_ui_common_NativeXmlButton_android_text) ?: ""
            val icon = values.getDrawable(R.styleable.core_ui_common_NativeXmlButton_android_drawableStart)
                ?: values.getDrawable(R.styleable.core_ui_common_NativeXmlButton_android_drawableLeft)
            if (icon != null) setLeadingIcon(icon)
        } finally {
            values.recycle()
        }
        rebindAppearance()
    }

    fun setText(@StringRes resource: Int) { text = context.getText(resource) }

    fun rebindAppearance() {
        val dark = context.nativeThemeIsDark()
        bind(label, isEnabled, dark)
        explicitDescription?.let { contentDescription = it }
        if (showFocusOutline) {
            outlinePaint.color = context.nativeSemanticPalette(dark).onSurface
            outlinePaint.strokeWidth = 2f * resources.displayMetrics.density
            invalidate()
        }
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        if (showFocusOutline && isEnabled && isFocused) {
            val inset = outlinePaint.strokeWidth / 2
            val radius = height / 2f - inset
            canvas.drawRoundRect(inset, inset, width - inset, height - inset, radius, radius, outlinePaint)
        }
    }

    override fun performClick(): Boolean = hasOnClickListeners() && super.performClick()

    override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean {
        if (action == AccessibilityNodeInfo.ACTION_CLICK) return performClick()
        return super.performAccessibilityAction(action, arguments)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        rebindAppearance()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility != VISIBLE) cancelInput()
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (!isVisible) cancelInput()
    }

    private companion object {
        fun role(context: Context, attrs: AttributeSet?, defStyleAttr: Int): Role {
            val values = context.obtainStyledAttributes(attrs, intArrayOf(R.attr.core_ui_common_useTextAction), defStyleAttr, 0)
            return try { if (values.getBoolean(0, false)) Role.TEXT else Role.TONAL } finally { values.recycle() }
        }
    }
}
