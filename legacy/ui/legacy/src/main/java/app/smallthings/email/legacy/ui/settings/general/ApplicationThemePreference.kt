package app.smallthings.email.legacy.ui.settings.general

import android.content.Context
import android.content.res.Configuration
import android.util.AttributeSet
import android.view.View
import android.widget.FrameLayout
import androidx.core.view.children
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.preference.Preference
import androidx.preference.PreferenceViewHolder
import app.smallthings.email.core.preference.AppTheme
import app.smallthings.email.core.preference.display.coreSettings.DisplayCoreSettingsPreferenceManager
import app.smallthings.email.core.ui.theme.api.ReverbDropdownOwner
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
import smallthingz.ui.common.DropdownContent
import smallthingz.ui.common.DropdownField
import smallthingz.ui.components.NativeGroupLayout
import smallthingz.ui.components.NativeSegmentedControl
import smallthingz.ui.components.NativeThemeMode
import smallthingz.ui.components.NativeThemeSelector
import kotlin.math.roundToInt

/** The library owns the localized title, mode icons, segmented control and explicit-choice dropdown. */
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
        row.bindOwner(isEnabled, holder.reverbDropdownOwner()) { mode ->
            val value = mode.preferenceValue()
            isEnabled && callChangeListener(value) && persistString(value)
        }
    }
}

internal fun NativeThemeMode.preferenceValue(): String = when (this) {
    NativeThemeMode.SYSTEM -> "follow_system"
    NativeThemeMode.LIGHT -> "light"
    NativeThemeMode.DARK -> "dark"
}

/** A recycled row observes committed preferences only while its view lifecycle is visible. */
internal class ApplicationThemeView(
    context: Context,
    private val settingsManager: DisplayCoreSettingsPreferenceManager,
) : FrameLayout(context), AutoCloseable {
    private var onSelectionRequest: (NativeThemeMode) -> Boolean = { false }
    private var selector: NativeThemeSelector? = null
    private var boundMode: NativeThemeMode? = null

    private var capsule: NativeSegmentedControl? = null
    private var singleLineWidth = 0
    private var fieldWidth = -1
    private var sectionInset = 0
    private var pendingResize: Runnable? = null
    private var latestWidth = 0
    private var dropdownOwner: ReverbDropdownOwner? = null
    private var dropdown: DropdownField<NativeThemeMode>? = null
    private var dropdownGroup: NativeGroupLayout? = null

    fun bindOwner(enabled: Boolean, owner: ReverbDropdownOwner?, onSelection: (NativeThemeMode) -> Boolean) {
        if (owner !== dropdownOwner || enabled != isEnabled) {
            touchTarget?.cancelInput()
            retireDropdown()
            dropdownOwner = owner
            requestLayout()
        }
        onSelectionRequest = onSelection
        isEnabled = enabled
        selector?.let {
            it.isEnabled = enabled
            touchTarget?.isEnabled = enabled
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
            bindSectionInset(ui)
            val mode = currentMode()
            boundMode = mode
            selector = ui.appearance.settingsSelectors.createThemeSelector(
                context = context,
                palette = ui.colors.settingsControls,
                selected = mode,
                textDensity = ui.textDensity,
                fontResolver = ui.fontResolver,
                inputAllowed = { pendingResize == null && touchTarget?.isShown == true && isEnabled && hasWindowFocus() },
                onSelectionRequest = { requested -> onSelectionRequest(requested) },
            ).also { control ->
                capsule = control.children.filterIsInstance<NativeSegmentedControl>().single()
                control.isEnabled = isEnabled
                control.filterTouchesWhenObscured = true
                val target = ReverbSegmentedTouchTarget(context, control) {
                    isAttachedToWindow && isEnabled && hasWindowFocus()
                }
                target.isEnabled = isEnabled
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

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        if (touchTarget != null) {
            val available = if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED) Int.MAX_VALUE
                else (MeasureSpec.getSize(widthMeasureSpec) - 2 * sectionInset).coerceAtLeast(0)
            latestWidth = available
            val owner = dropdownOwner
            val useDropdown = requiresDropdown(available)
            val willRetire = dropdown != null && (!useDropdown || fieldWidth != available)
            val willCreate = useDropdown && dropdown == null
            if (pendingResize == null) {
                if ((willRetire || willCreate) && owner?.isExpanded == true) {
                    deferResize(owner, dropdown)
                } else {
                    setPresentation(available)
                }
            }
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    private fun requiresDropdown(available: Int): Boolean {
        val segments = capsule ?: return false
        if (singleLineWidth == 0) {
            // Measure the actual icon/label cells. The title can occupy its own line.
            val natural = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
            segments.measure(natural, natural)
            singleLineWidth = segments.measuredWidth
            selector?.forceLayout()
            touchTarget?.forceLayout()
        }
        return dropdownOwner != null && available < singleLineWidth
    }

    private fun deferResize(owner: ReverbDropdownOwner, oldField: DropdownField<NativeThemeMode>?) {
        // A live popup is a sibling in the ancestor content frame. Closing its field,
        // detaching its anchor, or rebinding its group theme here can change that frame's
        // child count during measurement. Leave its focus target intact until traversal ends.
        val transition = Runnable {
            pendingResize = null
            if (isAttachedToWindow && dropdownOwner === owner && dropdown === oldField) {
                setPresentation(latestWidth, retireOldField = oldField != null)
                requestLayout()
            }
        }
        pendingResize = transition
        touchTarget?.cancelInput()
        oldField?.view?.let { trigger ->
            trigger.cancelPendingInputEvents()
            trigger.setOnClickListener(null)
            trigger.isClickable = false
        }
        post(transition)
    }

    private fun setPresentation(available: Int, retireOldField: Boolean = false) {
        val target = touchTarget ?: return
        val owner = dropdownOwner
        val useDropdown = requiresDropdown(available)
        val hadFocus = target.hasFocus() || dropdown?.view?.hasFocus() == true
        val focusReturnedToField = (retireOldField || !useDropdown || fieldWidth != available) && retireDropdown()
        fieldWidth = available
        if (useDropdown && target.visibility == VISIBLE) target.cancelInput()
        target.visibility = if (useDropdown) GONE else VISIBLE
        if (useDropdown && dropdown == null) createDropdown(checkNotNull(owner))
        if ((hadFocus || focusReturnedToField) && !hasFocus()) {
            if (useDropdown) dropdown?.view?.requestFocus() else target.requestFocus(View.FOCUS_FORWARD)
        }
    }

    private fun content(mode: NativeThemeMode) = DropdownContent(
        context.getString(smallthingz.ui.R.string.native_theme_title), mode, NativeThemeMode.entries,
    ) { context.getString(it.labelRes) }

    private fun createDropdown(owner: ReverbDropdownOwner) {
        val ui = context.reverbUiEnvironment()
        owner.bindTheme(ui)
        val group = ui.appearance.groupSurfaces.settingsGroup.create(context)
        val field = owner.field(context, content(checkNotNull(boundMode)), { rootView }) { mode ->
            if (pendingResize == null && dropdownOwner === owner && dropdownGroup === group &&
                group.isShown && isEnabled && hasWindowFocus()
            ) {
                // The settings owner may change before its flow collector updates this open field.
                val current = currentMode()
                if (current == boundMode && mode != current) onSelectionRequest(mode)
                if (dropdownGroup === group) bindCommittedMode(force = true)
            }
        }
        dropdown = field
        dropdownGroup = group
        field.view.isEnabled = isEnabled
        field.view.filterTouchesWhenObscured = true
        group.addRow(field.view, NativeGroupLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        ui.appearance.groupSurfaces.settingsGroup.bind(group, ui.colors)
        addView(group, dropdownLayoutParams())
    }

    private fun retireDropdown(): Boolean {
        pendingResize?.let { removeCallbacks(it) }
        pendingResize = null
        val field = dropdown ?: return false
        dropdown = null
        val group = dropdownGroup
        dropdownGroup = null
        val trigger = field.view
        var hadKeyboardFocus = trigger.hasFocus()
        // Closing the modal restores its previous focus before the field disables its trigger.
        // A different previous owner keeps focus when this row changes shape.
        trigger.onFocusChangeListener = OnFocusChangeListener { view, focused ->
            if (view.isEnabled && view.isFocusable) hadKeyboardFocus = focused
        }
        try {
            field.close()
        } finally {
            trigger.onFocusChangeListener = null
            if (group != null) removeView(group)
        }
        return hadKeyboardFocus
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // The screen owner dismisses old popup geometry while retaining the focused trigger.
        bindCommittedMode(force = true)
    }

    override fun onDetachedFromWindow() {
        close()
        super.onDetachedFromWindow()
    }

    override fun close() {
        observation?.cancel()
        observation = null
        retireDropdown()
        capsule = null
        singleLineWidth = 0
        fieldWidth = -1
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

    private fun bindSectionInset(ui: ReverbUiEnvironment) {
        val inset = (ui.appearance.settingsSelectors.retentionSection.sideInsetDp * ui.textDensity.density).roundToInt()
        if (sectionInset == inset) return
        sectionInset = inset
        dropdownGroup?.layoutParams = dropdownLayoutParams()
        requestLayout()
    }

    // The shared Theme selector owns its gutter. Match it when the compact dropdown replaces it.
    private fun dropdownLayoutParams() = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
        marginStart = sectionInset
        marginEnd = sectionInset
    }

    private fun bindCommittedMode(force: Boolean = false) {
        val control = selector ?: return
        val mode = currentMode()
        if (!force && mode == boundMode) return
        boundMode = mode
        val ui = context.reverbUiEnvironment()
        bindSectionInset(ui)
        singleLineWidth = 0
        control.bind(
            selected = mode,
            palette = ui.colors.settingsControls,
            textDensity = ui.textDensity,
            fontResolver = ui.fontResolver,
        )
        dropdown?.let { field ->
            dropdownOwner?.bindTheme(ui)
            field.bind(content(mode))
            field.view.isEnabled = isEnabled
            dropdownGroup?.let { ui.appearance.groupSurfaces.settingsGroup.bind(it, ui.colors) }
        }
        requestLayout()
    }
}
