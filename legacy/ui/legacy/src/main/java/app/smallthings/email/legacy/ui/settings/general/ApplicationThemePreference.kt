package app.smallthings.email.legacy.ui.settings.general

import android.content.Context
import android.content.res.Configuration
import android.util.AttributeSet
import android.widget.FrameLayout
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.preference.Preference
import androidx.preference.PreferenceViewHolder
import app.smallthings.email.core.preference.AppTheme
import app.smallthings.email.core.preference.display.coreSettings.DisplayCoreSettingsPreferenceManager
import app.smallthings.email.core.ui.theme.api.ReverbSegmentedTouchTarget
import app.smallthings.email.core.ui.theme.api.ReverbUiEnvironment
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import app.smallthings.email.legacy.ui.R
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.koin.mp.KoinPlatform
import smallthingz.ui.components.NativeThemeMode
import smallthingz.ui.components.NativeThemeSelector

/** The library owns the localized title, mode icons and responsive theme-selector layout. */
class ApplicationThemePreference @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = androidx.preference.R.attr.preferenceStyle,
    defStyleRes: Int = 0,
) : Preference(context, attrs, defStyleAttr, defStyleRes) {
    private val settingsManager: DisplayCoreSettingsPreferenceManager by lazy { KoinPlatform.getKoin().get() }

    init {
        layoutResource = R.layout.preference_application_theme
        isSelectable = false
    }

    override fun onBindViewHolder(holder: PreferenceViewHolder) {
        super.onBindViewHolder(holder)
        holder.isDividerAllowedAbove = false
        holder.isDividerAllowedBelow = false
        val container = holder.findViewById(R.id.application_theme_selector) as FrameLayout
        val row = (container.getChildAt(0) as? ApplicationThemeView) ?: ApplicationThemeView(context, settingsManager).also {
            container.addView(it, FrameLayout.LayoutParams(-1, -2))
        }
        row.bindOwner(isEnabled) { mode ->
            val value = when (mode) {
                NativeThemeMode.SYSTEM -> "follow_system"
                NativeThemeMode.LIGHT -> "light"
                NativeThemeMode.DARK -> "dark"
            }
            isEnabled && callChangeListener(value) && persistString(value)
        }
    }
}

/** A recycled row observes committed preferences only while its view lifecycle is visible. */
private class ApplicationThemeView(
    context: Context,
    private val settingsManager: DisplayCoreSettingsPreferenceManager,
) : FrameLayout(context), AutoCloseable {
    private var onSelectionRequest: (NativeThemeMode) -> Boolean = { false }
    private var selector: NativeThemeSelector? = null
    private var boundMode: NativeThemeMode? = null

    fun bindOwner(enabled: Boolean, onSelection: (NativeThemeMode) -> Boolean) {
        onSelectionRequest = onSelection
        isEnabled = enabled
        selector?.let {
            it.isEnabled = enabled
            bindCommittedMode(force = true)
        }
    }

    private var touchTarget: ReverbSegmentedTouchTarget? = null

    init {
        filterTouchesWhenObscured = true
    }
    private var observation: Job? = null

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (selector == null) {
            val ui = context.reverbUiEnvironment()
            bindPageInsets(ui)
            val mode = currentMode()
            boundMode = mode
            selector = ui.appearance.settingsSelectors.createThemeSelector(
                context = context,
                palette = ui.colors.settingsControls,
                selected = mode,
                textDensity = ui.textDensity,
                fontResolver = ui.fontResolver,
                inputAllowed = { isAttachedToWindow && isEnabled && hasWindowFocus() },
                onSelectionRequest = { requested -> onSelectionRequest(requested) },
            ).also { control ->
                control.isEnabled = isEnabled
                control.filterTouchesWhenObscured = true
                val target = ReverbSegmentedTouchTarget(context, control) {
                    isAttachedToWindow && isEnabled && hasWindowFocus()
                }
                touchTarget = target
                addView(target, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            }
        }
        observation?.cancel()
        val owner = findViewTreeLifecycleOwner() ?: return
        observation = owner.lifecycleScope.launch {
            owner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                settingsManager.getConfigFlow()
                    .map { it.appTheme }
                    .distinctUntilChanged()
                    .collect { bindCommittedMode() }
            }
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        bindCommittedMode(force = true)
    }

    override fun onDetachedFromWindow() {
        close()
        super.onDetachedFromWindow()
    }

    override fun close() {
        observation?.cancel()
        observation = null
        touchTarget?.close()
        touchTarget = null
        selector = null
        boundMode = null
        removeAllViews()
    }

    private fun currentMode(): NativeThemeMode = when (settingsManager.getConfig().appTheme) {
        AppTheme.FOLLOW_SYSTEM -> NativeThemeMode.SYSTEM
        AppTheme.LIGHT -> NativeThemeMode.LIGHT
        AppTheme.DARK -> NativeThemeMode.DARK
    }

    private fun bindPageInsets(ui: ReverbUiEnvironment) {
        val side = (ui.appearance.settingsSelectors.retentionSection.sideInsetDp * ui.textDensity.density).toInt()
        if (paddingStart != side || paddingEnd != side) setPaddingRelative(side, 0, side, 0)
    }

    private fun bindCommittedMode(force: Boolean = false) {
        val control = selector ?: return
        val mode = currentMode()
        if (!force && mode == boundMode) return
        boundMode = mode
        val ui = context.reverbUiEnvironment()
        bindPageInsets(ui)
        control.bind(
            selected = mode,
            palette = ui.colors.settingsControls,
            textDensity = ui.textDensity,
            fontResolver = ui.fontResolver,
        )
    }
}
