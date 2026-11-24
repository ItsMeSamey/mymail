package app.smallthings.email.core.ui.nativeui

import android.content.Context
import android.content.res.Configuration
import android.util.AttributeSet
import android.view.View
import androidx.annotation.StringRes
import app.smallthings.email.compat.core.ui.nativeui.common.R
import app.smallthings.email.core.ui.theme.api.ReverbUiEnvironment
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import smallthingz.ui.components.NativeButtonRecipe
import smallthingz.ui.components.NativeMaterialButtonView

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

    private constructor(
        context: Context,
        attrs: AttributeSet?,
        defStyleAttr: Int,
        initial: ReverbUiEnvironment,
    ) : this(context, attrs, defStyleAttr, initial, standaloneRecipe(initial))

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
        bindTypography(ui.textDensity, ui.fontResolver)
        bindCurrentState()
    }

    private fun bindCurrentState() {
        bind(value.toString(), isEnabled, palette, onClick = { performClick() })
    }

    override fun setEnabled(enabled: Boolean) {
        val wasEnabled = isEnabled
        super.setEnabled(enabled)
        if (ready && isEnabled != wasEnabled) bindCurrentState()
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
        fun standaloneRecipe(ui: ReverbUiEnvironment): NativeButtonRecipe {
            val recipe = ui.appearance.buttons.tonal
            // XML cannot add the library's external touch-target parent. Use its own minimum
            // as the native surface minimum instead, retaining the library's remaining recipe.
            return recipe.copy(
                surface = recipe.surface.copy(minimumHeightDp = recipe.minimumTouchTargetDp),
            )
        }
    }
}
