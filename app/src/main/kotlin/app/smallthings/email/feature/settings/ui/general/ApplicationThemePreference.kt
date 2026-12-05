package app.smallthings.email.legacy.ui.settings.general

import android.content.Context
import android.content.res.Configuration
import android.util.AttributeSet
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.view.Gravity
import app.smallthings.email.core.ui.setting.dialog.SettingsSegments
import app.smallthings.email.core.ui.nativeui.MailParagraph
import app.smallthings.email.core.ui.nativeui.MailParagraphRole
import app.smallthings.email.core.ui.theme.api.nativeSemanticPalette
import app.smallthings.email.core.ui.theme.api.nativeReaderPalette
import app.smallthings.email.core.ui.theme.api.nativeThemeIsDark
import org.smallthingz.ui.MailFormGroup
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.preference.Preference
import androidx.preference.PreferenceViewHolder
import app.smallthings.email.core.preference.display.coreSettings.DisplayCoreSettingsPreferenceManager
import app.smallthings.email.core.ui.theme.api.ReverbDropdownOwner
import app.smallthings.email.android.R
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.koin.mp.KoinPlatform
import app.smallthings.email.core.ui.theme.api.ReverbChoiceContent
import app.smallthings.email.core.ui.theme.api.ReverbChoiceField
import app.smallthings.email.core.preference.AppTheme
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

internal fun AppTheme.preferenceValue(): String = when (this) {
    AppTheme.FOLLOW_SYSTEM -> "follow_system"
    AppTheme.LIGHT -> "light"
    AppTheme.DARK -> "dark"
}

/** A recycled row observes committed preferences only while its view lifecycle is visible. */
internal class ApplicationThemeView(
    context: Context,
    private val settingsManager: DisplayCoreSettingsPreferenceManager,
) : FrameLayout(context), AutoCloseable {
    private var onSelectionRequest: (AppTheme) -> Boolean = { false }
    private var selector: ThemeSegments? = null
    private var boundMode: AppTheme? = null

    private var singleLineWidth = 0
    private var fieldWidth = -1
    private val sectionInset get() = (16 * resources.displayMetrics.density).roundToInt()
    private var pendingResize: Runnable? = null
    private var latestWidth = 0
    private var dropdownOwner: ReverbDropdownOwner? = null
    private var dropdown: ReverbChoiceField<AppTheme>? = null
    private var dropdownGroup: MailFormGroup? = null

    fun bindOwner(enabled: Boolean, owner: ReverbDropdownOwner?, onSelection: (AppTheme) -> Boolean) {
        if (owner !== dropdownOwner || enabled != isEnabled) {
            selector?.options?.cancelInput()
            retireDropdown()
            dropdownOwner = owner
            requestLayout()
        }
        onSelectionRequest = onSelection
        isEnabled = enabled
        selector?.let {
            it.isEnabled = enabled
            bindCommittedMode(force = true)
        }
    }


    init {
        filterTouchesWhenObscured = true
    }
    private var observation: Job? = null

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (selector == null) {
            selector = ThemeSegments(context).also { control ->
                addView(control, dropdownLayoutParams())
            }
            bindCommittedMode(force = true)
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
        if (selector != null) {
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
        val control = selector ?: return false
        if (singleLineWidth == 0) singleLineWidth = control.options.preferredWidth()
        return dropdownOwner != null && available < singleLineWidth
    }

    private fun deferResize(owner: ReverbDropdownOwner, oldField: ReverbChoiceField<AppTheme>?) {
        // A live popup is a sibling in the ancestor content frame. Closing its field,
        // detaching its anchor, or rebinding its group theme here can change that frame's
        // child count during measurement. Leave its focus target intact until traversal ends.
        val previousFocus = oldField?.takeIf { owner.isExpanded }?.beforeOpenFocus
        val transition = Runnable {
            pendingResize = null
            if (isAttachedToWindow && dropdownOwner === owner && dropdown === oldField) {
                setPresentation(latestWidth, retireOldField = oldField != null)
                if (previousFocus != null && previousFocus !== oldField?.trigger && previousFocus.isAttachedToWindow &&
                    previousFocus.isShown && !previousFocus.hasFocus()
                ) previousFocus.requestFocusFromTouch()
                requestLayout()
            }
        }
        pendingResize = transition
        selector?.options?.cancelInput()
        oldField?.suspendInput()
        post(transition)
    }

    private fun setPresentation(available: Int, retireOldField: Boolean = false) {
        val target = selector ?: return
        val owner = dropdownOwner
        val useDropdown = requiresDropdown(available)
        val hadFocus = target.hasFocus() || dropdown?.view?.hasFocus() == true
        val focusReturnedToField = (retireOldField || !useDropdown || fieldWidth != available) && retireDropdown()
        fieldWidth = available
        if (useDropdown && target.visibility == VISIBLE) target.options.cancelInput()
        target.visibility = if (useDropdown) GONE else VISIBLE
        if (useDropdown && dropdown == null) createDropdown(checkNotNull(owner))
        if ((hadFocus || focusReturnedToField) && !hasFocus()) {
            if (useDropdown) dropdown?.trigger?.requestFocus() else target.requestFocus(View.FOCUS_FORWARD)
        }
    }

    private fun content(mode: AppTheme) = ReverbChoiceContent(
        context.getString(R.string.email_shared_native_theme_title), mode, themeModes,
    ) { context.getString(it.themeLabel) }

    private fun createDropdown(owner: ReverbDropdownOwner) {
        owner.bindTheme()
        val group = MailFormGroup(context)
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
        field.enabled = isEnabled
        field.view.filterTouchesWhenObscured = true
        group.addView(field.view, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        group.bindPalette(context.nativeReaderPalette(), context.nativeThemeIsDark())
        addView(group, dropdownLayoutParams())
    }

    private fun retireDropdown(): Boolean {
        pendingResize?.let { removeCallbacks(it) }
        pendingResize = null
        val field = dropdown ?: return false
        dropdown = null
        val group = dropdownGroup
        dropdownGroup = null
        val trigger = field.trigger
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
        singleLineWidth = 0
        fieldWidth = -1
        selector?.options?.close()
        selector = null
        boundMode = null
        removeAllViews()
    }

    private fun currentMode(): AppTheme = settingsManager.getConfig().appTheme

    private fun dropdownLayoutParams() = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
        marginStart = sectionInset
        marginEnd = sectionInset
    }

    private fun bindCommittedMode(force: Boolean = false) {
        val control = selector ?: return
        val mode = currentMode()
        if (!force && mode == boundMode) return
        boundMode = mode
        singleLineWidth = 0
        control.title.setPlainText(context.getString(R.string.email_shared_native_theme_title))
        control.title.setTextColor(context.nativeSemanticPalette().onSurface)
        control.options.bind(themeModes.map { it.name to context.getString(it.themeLabel) }, mode.name, isEnabled) { id ->
            val requested = AppTheme.valueOf(id)
            if (pendingResize == null && control.isShown && isEnabled && hasWindowFocus() && currentMode() == boundMode) {
                onSelectionRequest(requested)
            }
            bindCommittedMode(force = true)
        }
        dropdown?.let { field ->
            dropdownOwner?.bindTheme()
            field.bind(content(mode))
            field.enabled = isEnabled
            dropdownGroup?.bindPalette(context.nativeReaderPalette(), context.nativeThemeIsDark())
        }
        requestLayout()
    }
}

private val themeModes = listOf(AppTheme.FOLLOW_SYSTEM, AppTheme.LIGHT, AppTheme.DARK)

private val AppTheme.themeLabel get() = when (this) {
    AppTheme.FOLLOW_SYSTEM -> R.string.email_shared_native_theme_system
    AppTheme.LIGHT -> R.string.email_shared_native_theme_light
    AppTheme.DARK -> R.string.email_shared_native_theme_dark
}

private class ThemeSegments(context: Context) : LinearLayout(context) {
    val title = MailParagraph(context, MailParagraphRole.TITLE_SMALL, context.nativeSemanticPalette().onSurface)
    val options = SettingsSegments(context) { id ->
        context.getDrawable(when (AppTheme.valueOf(id)) {
            AppTheme.FOLLOW_SYSTEM -> R.drawable.ic_theme_system
            AppTheme.LIGHT -> R.drawable.ic_theme_light
            AppTheme.DARK -> R.drawable.ic_theme_dark
        })
    }

    init {
        gravity = Gravity.CENTER_VERTICAL
        val vertical = (12 * resources.displayMetrics.density).roundToInt()
        setPaddingRelative(0, vertical, 0, vertical * 2)
        addView(title, LayoutParams(-2, -2))
        addView(options, LayoutParams(-2, -2))
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val available = MeasureSpec.getSize(widthMeasureSpec)
        val gap = (16 * resources.displayMetrics.density).roundToInt()
        title.measure(MeasureSpec.UNSPECIFIED, MeasureSpec.UNSPECIFIED)
        val desired = options.preferredWidth()
        val stacked = title.measuredWidth + gap + desired > available
        orientation = if (stacked) VERTICAL else HORIZONTAL
        (title.layoutParams as LayoutParams).apply {
            width = if (stacked) -1 else 0
            weight = if (stacked) 0f else 1f
            bottomMargin = if (stacked) gap / 2 else 0
        }
        (options.layoutParams as LayoutParams).width = desired.coerceAtMost(available)
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }
}
