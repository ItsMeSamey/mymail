package app.smallthings.email.legacy.ui.settings.general

import android.content.Context
import android.content.res.Configuration
import android.util.AttributeSet
import android.view.View
import android.widget.FrameLayout
import androidx.core.view.ViewCompat
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceViewHolder
import app.smallthings.email.android.R
import app.smallthings.email.core.ui.theme.api.nativeThemeIsDark
import kotlin.math.roundToInt
import org.smallthingz.ui.NativeSettingsLabel

class ReverbPreferenceCategory @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null,
    defStyleAttr: Int = androidx.preference.R.attr.preferenceCategoryStyle, defStyleRes: Int = 0,
) : PreferenceCategory(context, attrs, defStyleAttr, defStyleRes) {
    init { layoutResource = R.layout.preference_reverb }
    override fun onBindViewHolder(holder: PreferenceViewHolder) {
        super.onBindViewHolder(holder)
        holder.isDividerAllowedAbove = false
        holder.isDividerAllowedBelow = false
        holder.itemView.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        val container = holder.findViewById(R.id.reverb_preference_content) as FrameLayout
        val value = title?.toString().orEmpty()
        val content = container.getChildAt(0) as? ReverbSectionTitle
        if (content == null) {
            container.removeAllViews()
            container.addView(ReverbSectionTitle(container.context, value), FrameLayout.LayoutParams(-1, -2))
        } else {
            content.bind(value)
        }
    }
}

internal class ReverbSectionTitle(context: Context, title: String, labelId: Int = View.NO_ID) : FrameLayout(context) {
    private val label = NativeSettingsLabel(context, NativeSettingsLabel.Role.SECTION_TITLE,
        androidx.appcompat.R.attr.isLightTheme).apply { id = labelId }
    private var configuration: Configuration? = null
    private var dark = false
    private var refreshOnAttach = false

    init {
        addView(label, LayoutParams(-1, -2))
        ViewCompat.setAccessibilityHeading(label, true)
        label.setLabel(title)
        bindAppearance()
    }

    fun bind(value: String) {
        label.setLabel(value)
        bindAppearance()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (refreshOnAttach) {
            refreshOnAttach = false
            bindAppearance()
        }
    }

    override fun onDetachedFromWindow() {
        refreshOnAttach = true
        super.onDetachedFromWindow()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        bindAppearance()
    }

    private fun bindAppearance() {
        val next = resources.configuration
        val nextDark = context.nativeThemeIsDark()
        if (configuration == next && dark == nextDark) return
        configuration = Configuration(next)
        dark = nextDark
        label.refreshAppearance()
        val density = resources.displayMetrics.density
        val side = (16 * density).roundToInt()
        setPaddingRelative(side, side, side, (8 * density).roundToInt())
    }
}
