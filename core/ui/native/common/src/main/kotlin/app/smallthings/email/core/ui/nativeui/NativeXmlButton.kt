package app.smallthings.email.core.ui.nativeui

import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Path
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.util.AttributeSet
import android.view.View
import androidx.annotation.StringRes
import app.smallthings.email.compat.core.ui.nativeui.common.R
import app.smallthings.email.core.ui.theme.api.ReverbUiEnvironment
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import smallthingz.ui.components.NativeButtonColorRole
import smallthingz.ui.components.NativeButtonPalette
import smallthingz.ui.components.NativeButtonRecipe
import smallthingz.ui.components.NativeMaterialButtonView
import smallthingz.ui.controls.ControlPalette
import smallthingz.ui.controls.ControlStyle
import smallthingz.ui.text.style.TextOverflow
import kotlin.math.roundToInt

/**
 * XML entry point for the shared native action. The native view owns rendering, pointer/key
 * admission and accessibility; existing owners keep ordinary View IDs and click listeners.
 */
class NativeXmlButton private constructor(
    context: Context,
    attrs: AttributeSet?,
    defStyleAttr: Int,
    initial: ReverbUiEnvironment,
    recipe: NativeButtonRecipe,
) : NativeMaterialButtonView(
    context = context,
    recipe = recipe,
    density = initial.textDensity,
    resolver = initial.fontResolver,
    onClick = {},
) {
    @JvmOverloads
    constructor(
        context: Context,
        attrs: AttributeSet? = null,
        defStyleAttr: Int = 0,
    ) : this(context, attrs, defStyleAttr, context.reverbUiEnvironment())

    /** Build sibling XML actions using their owner's current window typography and palette. */
    constructor(context: Context, attrs: AttributeSet, ui: ReverbUiEnvironment) :
        this(context, attrs, 0, ui)

    private constructor(
        context: Context,
        attrs: AttributeSet?,
        defStyleAttr: Int,
        initial: ReverbUiEnvironment,
    ) : this(context, attrs, defStyleAttr, initial, standaloneRecipe(attrs, initial))

    private val paintsOwnFill = recipe.enabledPaint.container != NativeButtonColorRole.TRANSPARENT
    private var focusOutlinePalette: ControlPalette? = null
    private var focusOutline: Drawable? = null
    private var focusedLabelPalette: NativeButtonPalette? = null
    private var ready = false
    private var palette = initial.colors.buttonPalette
    private var value: CharSequence = ""

    var text: CharSequence
        get() = value
        set(text) {
            value = text
            if (ready) label.setText(text.toString())
        }

    init {
        // The native merged accessibility delegate invokes its action directly. Route that
        // action through the same View listener as pointer/key clicks. Remove only the native
        // constructor's action-forwarding listener first, so an unbound button cannot recurse.
        super.setOnClickListener(null)
        val values = context.obtainStyledAttributes(attrs, R.styleable.core_ui_common_NativeXmlButton, defStyleAttr, 0)
        try {
            val showKeyboardFocusOutline = values.getBoolean(
                R.styleable.core_ui_common_NativeXmlButton_core_ui_common_showKeyboardFocusOutline,
                false,
            )
            if (showKeyboardFocusOutline) {
                focusOutlinePalette = initial.focusOutlinePalette()
                focusedLabelPalette = initial.focusedLabelPalette()
            }
            id = values.getResourceId(R.styleable.core_ui_common_NativeXmlButton_android_id, View.NO_ID)
            visibility = values.getInt(R.styleable.core_ui_common_NativeXmlButton_android_visibility, 0).let {
                when (it) {
                    1 -> View.INVISIBLE
                    2 -> View.GONE
                    else -> View.VISIBLE
                }
            }
            contentDescription = values.getText(R.styleable.core_ui_common_NativeXmlButton_android_contentDescription)
            value = values.getText(R.styleable.core_ui_common_NativeXmlButton_android_text) ?: ""
            val maxLines = values.getInt(R.styleable.core_ui_common_NativeXmlButton_android_maxLines, 0)
            if (maxLines > 0) label.setTextLayout(maxLines = maxLines, overflow = TextOverflow.Ellipsis)
            val leadingIcon = values.getDrawable(R.styleable.core_ui_common_NativeXmlButton_android_drawableStart)
                ?: values.getDrawable(R.styleable.core_ui_common_NativeXmlButton_android_drawableLeft)
            setLeadingIcon(leadingIcon?.mutate())
            isEnabled = values.getBoolean(R.styleable.core_ui_common_NativeXmlButton_android_enabled, true)
        } finally {
            values.recycle()
        }
        ready = true
        bindCurrentState()
    }

    fun setText(@StringRes text: Int) {
        this.text = context.getText(text)
    }

    /** Rebind the retained action; never replaces its label, input owner or click listener. */
    fun rebindAppearance() {
        if (!ready) return
        val ui = context.reverbUiEnvironment()
        palette = ui.colors.buttonPalette
        if (focusOutlinePalette != null) {
            focusOutlinePalette = ui.focusOutlinePalette()
            focusedLabelPalette = ui.focusedLabelPalette()
            bindFocusOutline(width, height)
        }
        bindTypography(ui.textDensity, ui.fontResolver)
        bindCurrentState()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (minOf(w, h) != minOf(oldw, oldh)) bindFocusOutline(w, h)
        else focusOutline?.setBounds(0, 0, w, h)
    }

    private fun bindFocusOutline(w: Int, h: Int) {
        val colors = focusOutlinePalette ?: return
        if (w <= 0 || h <= 0) return
        val radiusDp = (minOf(w, h) / (2f * resources.displayMetrics.density)).roundToInt()
        val controls = ControlStyle(context, colors)
        focusOutline = controls.shape(Color.TRANSPARENT, radiusDp).apply {
            setStroke(controls.dp(2).coerceAtLeast(1), colors.accent)
            setBounds(0, 0, w, h)
        }
        invalidate()
    }

    override fun drawButtonOverlay(canvas: Canvas, clip: Path) {
        if (isEnabled && isFocused) focusOutline?.draw(canvas)
    }

    private fun ReverbUiEnvironment.focusOutlinePalette(): ControlPalette =
        if (paintsOwnFill) colors.pageControls.copy(accent = colors.buttonPalette.onTonal) else colors.pageControls

    private fun ReverbUiEnvironment.focusedLabelPalette(): NativeButtonPalette? =
        if (darkTheme) null else colors.buttonPalette.copy(
            tonalSurface = colors.inverseSurface,
            onTonal = colors.inverseOnSurface,
        )

    override fun onFocusChanged(focused: Boolean, direction: Int, previouslyFocusedRect: Rect?) {
        super.onFocusChanged(focused, direction, previouslyFocusedRect)
        if (ready && focusedLabelPalette != null) bindCurrentState()
        if (focusOutline != null) invalidate()
    }

    private fun bindCurrentState() {
        val colors = if (isEnabled && isFocused) focusedLabelPalette ?: palette else palette
        bind(value.toString(), isEnabled, colors, onClick = { performClick() })
    }

    override fun setEnabled(enabled: Boolean) {
        val wasEnabled = isEnabled
        super.setEnabled(enabled)
        if (ready && isEnabled != wasEnabled) {
            bindCurrentState()
            if (focusOutline != null) invalidate()
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        rebindAppearance()
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (ready && !hasWindowFocus) cancelInput()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (ready && visibility != View.VISIBLE) cancelInput()
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (ready && !isVisible) cancelInput()
    }

    private companion object {
        fun standaloneRecipe(
            attrs: AttributeSet?,
            ui: ReverbUiEnvironment,
        ): NativeButtonRecipe {
            val useTextAction = attrs?.let { attributes ->
                (0 until attributes.attributeCount).any { index ->
                    attributes.getAttributeNameResource(index) == R.attr.core_ui_common_useTextAction &&
                        attributes.getAttributeBooleanValue(index, false)
                }
            } == true
            val recipe = if (useTextAction) ui.appearance.buttons.text else ui.appearance.buttons.tonal
            // XML cannot add the library's external touch-target parent. Use its own minimum
            // as the native surface minimum instead, retaining the library's remaining recipe.
            return recipe.copy(
                surface = recipe.surface.copy(minimumHeightDp = recipe.minimumTouchTargetDp),
            )
        }
    }
}
