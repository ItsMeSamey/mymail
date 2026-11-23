package app.smallthings.email.core.ui.nativeui

import android.content.Context
import android.content.res.Configuration
import android.util.AttributeSet
import android.view.View
import androidx.annotation.StringRes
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
    private var rebinding = false
    private var value: CharSequence = ""

    var text: CharSequence
        get() = value
        set(text) {
            value = text
            if (ready) rebindAppearance()
        }

    init {
        // The native merged accessibility delegate invokes its action directly. Route that
        // action through the same View listener as pointer/key clicks. Remove only the native
        // constructor's action-forwarding listener first, so an unbound button cannot recurse.
        super.setOnClickListener(null)
        val values = context.obtainStyledAttributes(attrs, XML_ATTRIBUTES, defStyleAttr, 0)
        try {
            id = values.getResourceId(ID, View.NO_ID)
            visibility = values.getInt(VISIBILITY, 0).let {
                when (it) {
                    1 -> View.INVISIBLE
                    2 -> View.GONE
                    else -> View.VISIBLE
                }
            }
            contentDescription = values.getText(CONTENT_DESCRIPTION)
            value = values.getText(TEXT) ?: ""
            setLeadingIcon((values.getDrawable(DRAWABLE_START) ?: values.getDrawable(DRAWABLE_LEFT))?.mutate())
            isEnabled = values.getBoolean(ENABLED, true)
        } finally {
            values.recycle()
        }
        ready = true
        rebindAppearance()
    }

    fun setText(@StringRes text: Int) {
        this.text = context.getText(text)
    }

    /** Rebind the retained action; never replaces its label, input owner or click listener. */
    fun rebindAppearance() {
        if (!ready || rebinding) return
        rebinding = true
        try {
            val ui = context.reverbUiEnvironment()
            bindTypography(ui.textDensity, ui.fontResolver)
            bind(value.toString(), isEnabled, ui.colors.buttonPalette, onClick = { performClick() })
        } finally {
            rebinding = false
        }
    }

    override fun setEnabled(enabled: Boolean) {
        super.setEnabled(enabled)
        if (ready && !rebinding) rebindAppearance()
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
        const val ID = 0
        const val VISIBILITY = 1
        const val ENABLED = 2
        const val CONTENT_DESCRIPTION = 3
        const val TEXT = 4
        const val DRAWABLE_START = 5
        const val DRAWABLE_LEFT = 6
        val XML_ATTRIBUTES = intArrayOf(
            android.R.attr.id,
            android.R.attr.visibility,
            android.R.attr.enabled,
            android.R.attr.contentDescription,
            android.R.attr.text,
            android.R.attr.drawableStart,
            android.R.attr.drawableLeft,
        )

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
