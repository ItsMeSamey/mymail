package app.smallthings.email.legacy.ui.base.toolbar

import android.content.Context
import android.content.res.Configuration
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.util.AttributeSet
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.appcompat.view.CollapsibleActionView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.findViewTreeLifecycleOwner
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import smallthingz.ui.components.NativeTopBarAction
import kotlin.math.min
import kotlin.math.roundToInt

/** Native editor retaining the query/iconified contract used by the message-list owner. */
class NativeSearchView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) :
    FrameLayout(context, attrs), CollapsibleActionView {
    interface OnQueryTextListener {
        fun onQueryTextSubmit(query: String): Boolean
        fun onQueryTextChange(query: String): Boolean
    }

    private var ui = context.reverbUiEnvironment()
    private val editor = ui.appearance.compactField.createField(context, ui.colors)
    private val search = action()
    private val clear = action()
    private val inputRow = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = android.view.Gravity.CENTER_VERTICAL
        addView(editor, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        addView(clear)
    }
    private var inputReady = false
    private var clearingFocus = false
    private var queryListener: OnQueryTextListener? = null
    private var icon: Drawable? = ContextCompat.getDrawable(context, androidx.appcompat.R.drawable.abc_ic_search_api_material)
    internal var onStateChanged: (() -> Unit)? = null

    // AppCompat owns this action-view model. Only this separate native surface is rendered.
    // A menu refresh can reparent the model without detaching the focused editor.
    internal val presentation: FrameLayout = object : FrameLayout(context) {
        override fun onRequestFocusInDescendants(direction: Int, previouslyFocusedRect: Rect?): Boolean =
            !clearingFocus && super.onRequestFocusInDescendants(direction, previouslyFocusedRect)

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            if (isIconified) {
                search.measure(widthMeasureSpec, heightMeasureSpec)
                setMeasuredDimension(search.measuredWidth, search.measuredHeight)
            } else {
                val available = if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED)
                    (320f * ui.textDensity.density).roundToInt() else MeasureSpec.getSize(widthMeasureSpec)
                val width = min(available, maxWidth)
                inputRow.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), heightMeasureSpec)
                setMeasuredDimension(resolveSize(width, widthMeasureSpec), inputRow.measuredHeight)
            }
        }
        override fun onDetachedFromWindow() {
            cancelNativeInput()
            super.onDetachedFromWindow()
        }
    }


    private val focusRequest = Runnable {
        val owner = presentation.findViewTreeLifecycleOwner()?.lifecycle
        if (!isIconified && isEnabled && presentation.isAttachedToWindow && presentation.isShown &&
            presentation.hasWindowFocus() && presentation.windowVisibility == View.VISIBLE &&
            owner?.currentState?.isAtLeast(Lifecycle.State.STARTED) != false
        ) {
            editor.requestFocus()
            keyboard()?.showSoftInput(editor, InputMethodManager.SHOW_IMPLICIT)
        }
    }

    var maxWidth: Int = Int.MAX_VALUE
        set(value) { field = value.coerceAtLeast(0); requestLayout() }
    var queryHint: CharSequence?
        get() = editor.hint
        set(value) { editor.hint = value; search.setDescription(value?.toString().orEmpty()) }
    val query: CharSequence get() = editor.text
    var isIconified: Boolean = true
        set(value) {
            if (field == value) return
            field = value
            bindVisibility()
            if (value) {
                editor.clearFocus()
                keyboard()?.hideSoftInputFromWindow(presentation.windowToken, 0)
            }
            onStateChanged?.invoke()
            if (value) presentation.removeCallbacks(focusRequest) else requestEditorFocus()
            presentation.requestLayout()
            requestLayout()
        }

    init {
        inputReady = true
        presentation.addView(search)
        presentation.addView(inputRow, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        editor.setSingleLine()
        editor.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        editor.imeOptions = EditorInfo.IME_ACTION_SEARCH
        editor.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(text: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(text: CharSequence?, start: Int, before: Int, count: Int) {
                queryListener?.onQueryTextChange(text?.toString().orEmpty())
            }
            override fun afterTextChanged(text: Editable?) = Unit
        })
        editor.setOnEditorActionListener { _, action, event ->
            if (action == EditorInfo.IME_ACTION_SEARCH ||
                event?.let { it.keyCode == KeyEvent.KEYCODE_ENTER && it.action == KeyEvent.ACTION_UP } == true
            ) {
                submit()
                true
            } else false
        }
        bindVisibility()
        rebindEnvironment()
    }

    fun setOnQueryTextListener(listener: OnQueryTextListener?) { queryListener = listener }

    fun setQuery(value: CharSequence?, submit: Boolean) {
        val next = value?.toString().orEmpty()
        if (editor.text.toString() != next) {
            editor.setText(next)
            editor.setSelection(editor.length())
        }
        if (submit) submit()
    }

    internal fun bindIcon(drawable: Drawable?) {
        if (icon === drawable) return
        icon = drawable
        bindSearchGlyph()
    }

    internal fun requestEditorFocus() {
        presentation.removeCallbacks(focusRequest)
        presentation.post(focusRequest)
    }

    internal fun bindEnabled(value: Boolean) {
        if (isEnabled == value) return
        isEnabled = value
        editor.isEnabled = value
        if (!value) clearFocus()
        bindActions()
    }

    override fun clearFocus() {
        if (clearingFocus) return
        clearingFocus = true
        try {
            if (inputReady) presentation.removeCallbacks(focusRequest)
            super.clearFocus()
            if (inputReady) {
                // Android may request root focus while clearing the editor. Both the model
                // and its separately retained presentation must reject that refocus.
                editor.clearFocus()
                keyboard()?.hideSoftInputFromWindow(presentation.windowToken, 0)
            }
        } finally {
            clearingFocus = false
        }
    }

    override fun requestFocus(direction: Int, previouslyFocusedRect: Rect?): Boolean =
        if (clearingFocus) false
        else if (inputReady && !isIconified) editor.requestFocus(direction, previouslyFocusedRect)
        else super.requestFocus(direction, previouslyFocusedRect)

    private fun submit() {
        val value = query.toString()
        if (value.trim().isNotEmpty() && queryListener?.onQueryTextSubmit(value) != true) {
            keyboard()?.hideSoftInputFromWindow(presentation.windowToken, 0)
        }
    }

    internal fun cancelNativeInput() {
        search.cancelInput()
        clear.cancelInput()
        presentation.removeCallbacks(focusRequest)
    }

    private fun keyboard() = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
    private fun admitted() = isEnabled && presentation.isAttachedToWindow && presentation.isShown && presentation.hasWindowFocus()

    private fun action() = NativeTopBarAction(
        context, ui.textDensity.density, { presentation }, "", selectionWrapper = true,
        sharedSurface = true, rolePresent = true, initialTint = ui.colors.ink, actionStyle = ui.appearance.toolbars.action,
    )

    private fun bindVisibility() {
        search.visibility = if (isIconified) View.VISIBLE else View.GONE
        inputRow.visibility = if (isIconified) View.GONE else View.VISIBLE
    }

    fun rebindEnvironment() {
        ui = context.reverbUiEnvironment()
        ui.appearance.compactField.bind(editor, ui.colors)
        search.bindStyle(ui.appearance.toolbars.action)
        clear.bindStyle(ui.appearance.toolbars.action)
        bindSearchGlyph()
        search.setDescription(queryHint?.toString().orEmpty())
        ContextCompat.getDrawable(context, androidx.appcompat.R.drawable.abc_ic_clear_material)?.mutate()?.let {
            it.setTint(ui.colors.ink)
            clear.setGlyph(it, ui.colors.ink)
        }
        clear.setDescription(context.getString(androidx.appcompat.R.string.abc_searchview_description_clear))
        bindActions()
    }

    private fun bindSearchGlyph() {
        val glyph = icon ?: ContextCompat.getDrawable(context, androidx.appcompat.R.drawable.abc_ic_search_api_material)
        val copy = glyph?.let { it.constantState?.newDrawable()?.mutate() ?: it.mutate() } ?: return
        copy.setTint(ui.colors.ink)
        search.setGlyph(copy, ui.colors.ink)
    }

    private fun bindActions() {
        search.bindAction(ui.textDensity.density, isEnabled, ui.colors.ink, ui.colors.ink) {
            if (admitted()) isIconified = false
        }
        clear.bindAction(ui.textDensity.density, isEnabled, ui.colors.ink, ui.colors.ink) {
            if (admitted()) {
                if (query.isNotEmpty()) { setQuery(null, false); editor.requestFocus() }
                else isIconified = true
            }
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        // Width allocation remains stable while the framework owns the invisible menu model.
        val size = (48f * ui.textDensity.density).roundToInt()
        setMeasuredDimension(resolveSize(size, widthMeasureSpec), resolveSize(size, heightMeasureSpec))
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        search.cancelInput()
        clear.cancelInput()
        rebindEnvironment()
    }

    override fun onDetachedFromWindow() {
        cancelNativeInput()
        super.onDetachedFromWindow()
    }

    override fun onActionViewExpanded() { isIconified = false }
    override fun onActionViewCollapsed() { setQuery(null, false); isIconified = true }
}
