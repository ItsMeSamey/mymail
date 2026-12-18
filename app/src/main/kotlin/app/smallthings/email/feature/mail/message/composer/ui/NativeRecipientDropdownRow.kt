package app.smallthings.email.legacy.ui.compose

import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.text.style.CharacterStyle
import android.util.AttributeSet
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import app.smallthings.email.android.R
import android.widget.LinearLayout
import android.content.res.ColorStateList
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.StateListDrawable

/**
 * Paint-only native decoration for the original autocomplete/alternate Android rows.
 * The background leaves suggestion selection with ListView and alternate actions with their children.
 */
class NativeRecipientDropdownRow private constructor(
    context: Context,
    attrs: AttributeSet?,
    private val chrome: RecipientChromePalette,
) : LinearLayout(context, attrs) {
    init { setWillNotDraw(false) }
    @JvmOverloads
    constructor(context: Context, attrs: AttributeSet? = null) : this(context, attrs, RecipientChromePalette(context))

    /** Each match has a distinct span range; the row owns a single live palette for all of them. */
    fun createHighlightSpan(): CharacterStyle = NativeRecipientHighlightSpan(chrome)

    override fun onFinishInflate() {
        super.onFinishInflate()
        bindChrome(force = true)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        bindChrome(force = true)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        bindChrome(force = true)
    }

    override fun onDraw(canvas: Canvas) {
        bindChrome()
        super.onDraw(canvas)
    }

    private fun bindChrome(force: Boolean = false) {
        val changed = chrome.refresh()
        if (!changed && !force) return
        val selected = chrome.surface(chrome.colors.surfaceContainerHighest, chrome.accent, 12)
        background = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_selected), selected)
            addState(intArrayOf(android.R.attr.state_pressed), selected)
        }
        for (index in 0 until childCount) recolor(getChildAt(index))
    }

    private fun recolor(view: View) {
        when (view) {
            is TextView -> {
                val secondary = view.id == R.id.text2 || view.id == R.id.alternate_header_label ||
                    view.id == R.id.alternate_address_label
                view.setTextColor(if (secondary) chrome.colors.onSurfaceVariant else chrome.colors.onSurface)
            }
            is ImageView -> when (view.id) {
                // Photos, contact badges and crypto availability/error states are not rebound here.
                R.id.alternate_remove, R.id.button_copy_email_address -> {
                    view.imageTintList = ColorStateList.valueOf(chrome.colors.onSurfaceVariant)
                    view.background = actionBackground()
                }
            }
            is ViewGroup -> {
                if (view.id == R.id.alternate_container_item) view.background = actionBackground()
                for (index in 0 until view.childCount) recolor(view.getChildAt(index))
            }
        }
    }

    private fun actionBackground() = RippleDrawable(ColorStateList.valueOf(chrome.colors.primary),
        chrome.surface(chrome.colors.surfaceContainerHigh, chrome.colors.outlineVariant, 12), null)
}
