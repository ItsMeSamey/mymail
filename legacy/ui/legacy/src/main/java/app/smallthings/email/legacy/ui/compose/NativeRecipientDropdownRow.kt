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
import app.smallthings.email.legacy.ui.R
import smallthingz.ui.email.EmailRecipientRow

/**
 * Paint-only native decoration for the original autocomplete/alternate Android rows.
 * The empty surface is deliberately outside the View hierarchy: NativeGroupLayout consumes touch
 * events, but suggestion selection belongs to ListView and alternate actions belong to their children.
 */
class NativeRecipientDropdownRow private constructor(
    context: Context,
    attrs: AttributeSet?,
    private val chrome: RecipientChromePalette,
) : EmailRecipientRow(context, chrome.theme, attrs) {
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
        bindTheme(chrome.theme)
        for (index in 0 until childCount) recolor(getChildAt(index))
    }

    private fun recolor(view: View) {
        when (view) {
            is TextView -> {
                val secondary = view.id == R.id.text2 || view.id == R.id.alternate_header_label ||
                    view.id == R.id.alternate_address_label
                bindAddressText(view, secondary)
            }
            is ImageView -> when (view.id) {
                // Photos, contact badges and crypto availability/error states are not rebound here.
                R.id.alternate_remove, R.id.button_copy_email_address -> bindAddressAction(view)
            }
            is ViewGroup -> {
                if (view.id == R.id.alternate_container_item) view.background = addressActionBackground()
                for (index in 0 until view.childCount) recolor(view.getChildAt(index))
            }
        }
    }
}
