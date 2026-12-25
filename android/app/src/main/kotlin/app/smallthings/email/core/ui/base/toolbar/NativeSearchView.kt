package app.smallthings.email.legacy.ui.base.toolbar

import android.content.Context
import android.content.res.Configuration
import android.content.res.ColorStateList
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.util.AttributeSet
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.MenuItem
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import androidx.appcompat.view.CollapsibleActionView
import androidx.appcompat.widget.AppCompatEditText
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.findViewTreeLifecycleOwner
import app.smallthings.email.android.R
import org.smallthingz.ui.NativeSemanticPalette
import app.smallthings.email.core.ui.nativeui.mailTextMetrics
import org.smallthingz.ui.NativeSurfaceMaterial
import org.smallthingz.ui.ToolbarIconAction
import kotlin.math.min
import kotlin.math.roundToInt

/** Native editor retaining the query/iconified contract used by the message-list owner. */
class NativeSearchView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) :
    FrameLayout(context, attrs), CollapsibleActionView {
    interface OnQueryTextListener {
        fun onQueryTextSubmit(query: String): Boolean
        fun onQueryTextChange(query: String): Boolean
    }

    private val searchGlyph = ContextCompat.getDrawable(context, androidx.appcompat.R.drawable.abc_ic_search_api_material)
    private val leadingGlyph = ContextCompat.getDrawable(context, androidx.appcompat.R.drawable.abc_ic_search_api_material)?.mutate()
    private val clearGlyph = ContextCompat.getDrawable(context, androidx.appcompat.R.drawable.abc_ic_clear_material)
    private val doneGlyph = ContextCompat.getDrawable(context, R.drawable.native_menu_check)
    private val lightThemeAttribute = androidx.appcompat.R.attr.isLightTheme
    private var palette = resolvePalette()
    private val editor = AppCompatEditText(context)
    private val search = ToolbarIconAction(context, searchGlyph, "", lightThemeAttribute)
    private val clear = ToolbarIconAction(context, clearGlyph, "", lightThemeAttribute)
    private val field = GradientDrawable()
    private val inputRow = FrameLayout(context).apply {
        background = field
        if (Build.VERSION.SDK_INT >= 29) isForceDarkAllowed = false
        addView(editor, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER_VERTICAL))
        addView(clear, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
            Gravity.END or Gravity.CENTER_VERTICAL))
    }
    private var inputReady = false
    private var clearingFocus = false
    internal enum class Input { NONE, FOCUS_ONLY, WITH_IME }
    private var pendingInput = Input.NONE
    private var queryListener: OnQueryTextListener? = null
    private var menuOwner: MenuItem? = null
    private var toolbarInk: Int? = null
    private var clearCommand: ClearCommand? = null
    private var hasBackAction = false
    internal var onExpandRequested: (() -> Unit)? = null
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
                    dp(320f) else MeasureSpec.getSize(widthMeasureSpec)
                val width = min(available, maxWidth)
                val fieldWidth = (width - paddingLeft - paddingRight).coerceAtLeast(0)
                inputRow.measure(MeasureSpec.makeMeasureSpec(fieldWidth, MeasureSpec.EXACTLY), heightMeasureSpec)
                setMeasuredDimension(resolveSize(width, widthMeasureSpec), inputRow.measuredHeight)
            }
        }
        override fun onDetachedFromWindow() {
            suspendNativeInput()
            super.onDetachedFromWindow()
        }

        override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
            super.onWindowFocusChanged(hasWindowFocus)
            if (hasWindowFocus) postPendingEditorFocus()
        }

        override fun onConfigurationChanged(newConfig: Configuration) {
            super.onConfigurationChanged(newConfig)
            search.cancelInput()
            clear.cancelInput()
            rebindEnvironment()
        }
    }

    private val focusRequest = Runnable {
        val owner = presentation.findViewTreeLifecycleOwner()?.lifecycle
        if (pendingInput != Input.NONE && !isIconified && isEnabled && presentation.isAttachedToWindow && presentation.isShown &&
            presentation.hasWindowFocus() && presentation.windowVisibility == View.VISIBLE &&
            owner?.currentState?.isAtLeast(Lifecycle.State.STARTED) != false
        ) {
            val input = pendingInput
            pendingInput = Input.NONE
            if (editor.requestFocus() && input == Input.WITH_IME) {
                keyboard()?.showSoftInput(editor, InputMethodManager.SHOW_IMPLICIT)
            }
        }
    }

    var maxWidth: Int = Int.MAX_VALUE
        set(value) { field = value.coerceAtLeast(0); presentation.requestLayout() }
    var queryHint: CharSequence?
        get() = editor.hint
        set(value) { editor.hint = value; bindSearchDescription() }
    val query: CharSequence get() = editor.text ?: ""
    private var collapsed = true
    var isIconified: Boolean
        get() = collapsed
        set(value) = updateIconified(value, if (value) Input.NONE else Input.WITH_IME)

    internal val draftInput: Input
        get() = when {
            collapsed -> Input.NONE
            !editor.isFocused -> pendingInput
            ViewCompat.getRootWindowInsets(editor)?.isVisible(WindowInsetsCompat.Type.ime()) == true -> Input.WITH_IME
            else -> Input.FOCUS_ONLY
        }

    /** Restoring focus for hardware typing does not imply showing the soft keyboard. */
    internal fun restoreDraft(query: String?, iconified: Boolean, input: Input) {
        setQuery(query, false)
        updateIconified(iconified, input)
    }

    private fun updateIconified(value: Boolean, input: Input) {
        if (collapsed == value) return
        collapsed = value
        search.cancelInput()
        clear.cancelInput()
        bindVisibility()
        if (value) clearFocus() else pendingInput = input
        onStateChanged?.invoke()
        postPendingEditorFocus()
        presentation.requestLayout()
        requestLayout()
    }

    init {
        inputReady = true
        presentation.addView(search)
        presentation.addView(inputRow, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        editor.setSingleLine()
        editor.ellipsize = TextUtils.TruncateAt.END
        editor.gravity = Gravity.START or Gravity.CENTER_VERTICAL
        editor.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        editor.imeOptions = EditorInfo.IME_ACTION_SEARCH
        editor.background = null
        editor.includeFontPadding = false
        editor.setOnFocusChangeListener { _, _ -> bindFieldOutline() }
        editor.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(text: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(text: CharSequence?, start: Int, before: Int, count: Int) {
                bindClear()
                queryListener?.onQueryTextChange(text?.toString().orEmpty())
            }
            override fun afterTextChanged(text: Editable?) = Unit
        })
        editor.setOnEditorActionListener { _, action, event ->
            if (action == EditorInfo.IME_ACTION_SEARCH ||
                event?.let { it.keyCode == KeyEvent.KEYCODE_ENTER && it.action == KeyEvent.ACTION_UP } == true
            ) {
                if (admitted() && !isIconified) submit()
                true
            } else false
        }
        bindVisibility()
        rebindEnvironment()
    }

    fun setOnQueryTextListener(listener: OnQueryTextListener?) { queryListener = listener }

    fun setQuery(value: CharSequence?, submit: Boolean) {
        val next = value?.toString().orEmpty()
        if (query.toString() != next) {
            editor.setText(next)
            editor.setSelection(editor.length())
        }
        if (submit) submit()
    }

    internal fun bindIcon(drawable: Drawable?) = search.bindGlyph(drawable ?: searchGlyph)

    internal fun bindMenuOwner(item: MenuItem) {
        if (menuOwner !== item) {
            search.cancelInput()
            clear.cancelInput()
            menuOwner = item
        }
        bindSearchDescription()
    }

    internal fun bindToolbarInk(ink: Int) {
        toolbarInk = ink
        search.bindInk(ink)
    }

    internal fun postPendingEditorFocus() {
        if (pendingInput == Input.NONE) return
        presentation.removeCallbacks(focusRequest)
        presentation.post(focusRequest)
    }

    internal fun bindBackAction(value: Boolean) {
        if (hasBackAction == value) return
        hasBackAction = value
        bindClear()
    }

    internal fun bindEnabled(value: Boolean) {
        if (isEnabled == value) return
        isEnabled = value
        editor.isEnabled = value
        if (!value) clearFocus()
        bindFieldOutline()
        bindActions()
    }

    override fun clearFocus() {
        if (clearingFocus) return
        clearingFocus = true
        try {
            if (inputReady) {
                pendingInput = Input.NONE
                presentation.removeCallbacks(focusRequest)
            }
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
        pendingInput = Input.NONE
        suspendNativeInput()
    }

    private fun suspendNativeInput() {
        search.cancelInput()
        clear.cancelInput()
        presentation.removeCallbacks(focusRequest)
    }

    private fun keyboard() = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
    private fun admitted() = isEnabled && presentation.isAttachedToWindow && presentation.isShown && presentation.hasWindowFocus()
    private fun dp(value: Float) = (value * resources.displayMetrics.density).roundToInt()

    private fun resolvePalette() = NativeSemanticPalette.resolve(context,
        NativeSurfaceMaterial.isDark(context, lightThemeAttribute))

    private fun bindVisibility() {
        search.visibility = if (isIconified) View.VISIBLE else View.GONE
        inputRow.visibility = if (isIconified) View.GONE else View.VISIBLE
        presentation.setPaddingRelative(if (isIconified) 0 else dp(4f), 0, if (isIconified) 0 else dp(8f), 0)
        bindClear()
    }

    private fun bindClear() {
        val command = when {
            isIconified -> null
            query.isNotEmpty() -> ClearCommand.CLEAR
            hasBackAction -> null
            else -> ClearCommand.DONE
        }
        if (command != clearCommand) {
            clear.cancelInput()
            clearCommand = command
            clear.contentDescription = command?.let { context.getString(it.label) }
            if (command != null) clear.bindGlyph(if (command == ClearCommand.DONE) doneGlyph else clearGlyph, 20f)
        }
        clear.visibility = if (command == null) View.GONE else View.VISIBLE
        editor.setPaddingRelative(dp(16f), dp(8f), dp(if (command == null) 16f else 48f), dp(8f))
    }

    fun rebindEnvironment() {
        palette = resolvePalette()
        val metrics = mailTextMetrics(context, 16f, 24f)
        editor.setTextSize(TypedValue.COMPLEX_UNIT_PX, metrics.fontSizePx)
        editor.setLineHeight(metrics.lineHeightPx.roundToInt())
        editor.letterSpacing = .03125f
        editor.typeface = Typeface.DEFAULT
        editor.minimumHeight = maxOf(dp(48f), metrics.lineHeightPx.roundToInt() + dp(16f))
        editor.setTextColor(enabledInk(palette.onSurface))
        editor.setHintTextColor(enabledInk(palette.onSurfaceVariant))
        editor.highlightColor = palette.primaryContainer
        if (Build.VERSION.SDK_INT >= 29) {
            editor.textCursorDrawable = editor.textCursorDrawable?.mutate()?.apply { setTint(palette.primary) }
        }
        field.cornerRadius = dp(24f).toFloat()
        field.setColor(palette.surfaceContainerLow)
        bindFieldOutline()
        leadingGlyph?.apply {
            val size = dp(20f)
            setBounds(0, 0, size, size)
            setTint(palette.onSurfaceVariant)
        }
        editor.setCompoundDrawablesRelative(leadingGlyph, null, null, null)
        editor.compoundDrawablePadding = dp(12f)
        search.bindInk(toolbarInk ?: palette.onSurface)
        clear.bindInk(palette.onSurfaceVariant)
        bindSearchDescription()
        bindVisibility()
        bindActions()
    }

    private fun bindFieldOutline() {
        val focused = editor.isEnabled && editor.hasFocus()
        field.setStroke(dp(if (focused) 2f else 1f).coerceAtLeast(1),
            if (focused) palette.primary else palette.outlineVariant)
    }

    private fun enabledInk(ink: Int) = ColorStateList(
        arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
        intArrayOf(palette.pageDisabledContent, ink),
    )

    private fun bindSearchDescription() {
        search.contentDescription = queryHint?.takeIf { it.isNotBlank() }
            ?: menuOwner?.contentDescription ?: menuOwner?.title
            ?: context.getString(androidx.appcompat.R.string.abc_searchview_description_search)
    }

    private fun bindActions() {
        search.bindAction(isEnabled) {
            if (admitted() && isIconified) onExpandRequested?.invoke()
        }
        clear.bindAction(isEnabled) {
            if (!admitted() || isIconified) return@bindAction
            when (clearCommand) {
                ClearCommand.CLEAR -> {
                    setQuery(null, false)
                    if (admitted() && !isIconified) editor.requestFocus()
                }
                ClearCommand.DONE -> isIconified = true
                null -> Unit
            }
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        // Width allocation remains stable while the framework owns the invisible menu model.
        val size = dp(48f)
        setMeasuredDimension(resolveSize(size, widthMeasureSpec), resolveSize(size, heightMeasureSpec))
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        search.cancelInput()
        clear.cancelInput()
        rebindEnvironment()
    }

    override fun onDetachedFromWindow() {
        suspendNativeInput()
        super.onDetachedFromWindow()
    }

    override fun onActionViewExpanded() { isIconified = false }
    override fun onActionViewCollapsed() { setQuery(null, false); isIconified = true }

    private enum class ClearCommand(val label: Int) {
        CLEAR(androidx.appcompat.R.string.abc_searchview_description_clear),
        DONE(androidx.appcompat.R.string.abc_action_mode_done),
    }
}
