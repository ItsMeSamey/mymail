package app.smallthings.email.legacy.ui.settings.general

import android.content.Context
import android.content.res.Configuration
import android.util.AttributeSet
import android.view.View
import android.widget.FrameLayout
import androidx.preference.*
import app.smallthings.email.core.ui.theme.api.ReverbDropdownOwner
import app.smallthings.email.android.R
import org.smallthingz.ui.settingsGroupBackground
import org.smallthingz.ui.SettingsActionRow
import androidx.appcompat.R as AppCompatR
import app.smallthings.email.core.ui.theme.api.ReverbChoiceContent
import app.smallthings.email.core.ui.theme.api.ReverbChoiceField
import org.smallthingz.ui.NativeRichTextView
import android.widget.ImageView
import app.smallthings.email.core.ui.nativeui.mailTextMetrics
import org.smallthingz.ui.NativeSurfaceMaterial
import org.smallthingz.ui.SettingsSwitchMark
import org.smallthingz.ui.SettingsToggleRow

internal interface ReverbPanelContent {
    fun bindEdges(first: Boolean, last: Boolean)
}

/** Preference continues to own persisted values, dependencies, validation and search identity. */
open class ReverbListPreference @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null,
    defStyleAttr: Int = androidx.preference.R.attr.dialogPreferenceStyle, defStyleRes: Int = 0,
) : ListPreference(context, attrs, defStyleAttr, defStyleRes) {
    init { layoutResource = R.layout.preference_reverb }
    override fun onBindViewHolder(holder: PreferenceViewHolder) { super.onBindViewHolder(holder); bindNative(holder, this) }
}

open class ReverbDropdownPreference @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = androidx.preference.R.attr.dialogPreferenceStyle,
    defStyleRes: Int = 0,
) : ReverbListPreference(context, attrs, defStyleAttr, defStyleRes) {
    internal var boundChoiceVersion: Any? = null
        set(version) {
            if (field === version || (this !is PortableChoicePreference && field == version)) return
            field = version
            notifyChanged()
        }
    internal var onBoundChoice: ((Any, String) -> Unit)? = null
}

open class ReverbCheckBoxPreference @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null,
    defStyleAttr: Int = androidx.preference.R.attr.checkBoxPreferenceStyle, defStyleRes: Int = 0,
) : CheckBoxPreference(context, attrs, defStyleAttr, defStyleRes) {
    init { layoutResource = R.layout.preference_reverb }
    override fun onBindViewHolder(holder: PreferenceViewHolder) { super.onBindViewHolder(holder); bindNative(holder, this) }
}

class ReverbDependentCheckBoxPreference @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = androidx.preference.R.attr.checkBoxPreferenceStyle,
    defStyleRes: Int = 0,
) : ReverbCheckBoxPreference(context, attrs, defStyleAttr, defStyleRes) {
    override fun onDependencyChanged(dependency: Preference, disableDependent: Boolean) {
        super.onDependencyChanged(dependency, disableDependent)
        isVisible = !disableDependent
    }
}

class ReverbSwitchPreference @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null,
    defStyleAttr: Int = androidx.preference.R.attr.switchPreferenceCompatStyle, defStyleRes: Int = 0,
) : SwitchPreferenceCompat(context, attrs, defStyleAttr, defStyleRes) {
    init { layoutResource = R.layout.preference_reverb }
    override fun onBindViewHolder(holder: PreferenceViewHolder) { super.onBindViewHolder(holder); bindNative(holder, this) }
}

class ReverbMultiSelectPreference @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null,
    defStyleAttr: Int = androidx.preference.R.attr.dialogPreferenceStyle, defStyleRes: Int = 0,
) : MultiSelectListPreference(context, attrs, defStyleAttr, defStyleRes) {
    init { layoutResource = R.layout.preference_reverb }
    override fun onBindViewHolder(holder: PreferenceViewHolder) { super.onBindViewHolder(holder); bindNative(holder, this) }
}

open class ReverbActionPreference @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null,
    defStyleAttr: Int = androidx.preference.R.attr.preferenceStyle, defStyleRes: Int = 0,
) : Preference(context, attrs, defStyleAttr, defStyleRes) {
    init { layoutResource = R.layout.preference_reverb }
    override fun onBindViewHolder(holder: PreferenceViewHolder) { super.onBindViewHolder(holder); bindNative(holder, this) }
}

internal fun bindNative(holder: PreferenceViewHolder, preference: Preference, forceAction: Boolean = false) {
    holder.isDividerAllowedAbove = false
    holder.isDividerAllowedBelow = false
    holder.itemView.isClickable = false
    holder.itemView.isFocusable = false
    holder.itemView.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    val container = holder.findViewById(R.id.reverb_preference_content) as FrameLayout
    val content = (container.getChildAt(0) as? ReverbPreferenceContent) ?: ReverbPreferenceContent(
        container.context, holder.itemView,
    ).also {
        container.removeAllViews()
        container.addView(it, FrameLayout.LayoutParams(-1, -2))
    }
    content.bind(preference, forceAction, holder.rowBindings()?.dropdowns)
}

/** Adapter-owned. Hold just the current row context until its adapter and view are retired. */
internal class PreferenceRowBindings(val holderOwned: Boolean = false) {
    var dropdowns: ReverbDropdownOwner? = null
}

private fun PreferenceViewHolder.rowBindings(): PreferenceRowBindings? =
    itemView.getTag(R.id.reverb_preference_dropdown_owner) as? PreferenceRowBindings

internal fun PreferenceViewHolder.reverbDropdownOwner(): ReverbDropdownOwner? =
    rowBindings()?.dropdowns

/** Bind a standalone preference holder to its screen-owned dropdown group. */
fun bindReverbDropdownOwner(holder: PreferenceViewHolder, owner: ReverbDropdownOwner) {
    bindReverbDropdownOwner(holder, owner, PreferenceRowBindings())
}

internal fun bindReverbDropdownOwner(
    holder: PreferenceViewHolder, owner: ReverbDropdownOwner?, bindings: PreferenceRowBindings = PreferenceRowBindings(),
) {
    holder.rowBindings()?.takeIf { it.holderOwned && it.dropdowns !== owner }?.dropdowns?.close()
    bindings.dropdowns = owner
    holder.itemView.setTag(R.id.reverb_preference_dropdown_owner, bindings)
}

/** Snapshot before the native anchor's detach listener can dismiss its expanded session. */
internal fun PreferenceViewHolder.prepareCachedDropdownDetach() {
    val container = findViewById(R.id.reverb_preference_content) as? FrameLayout
    (container?.getChildAt(0) as? ReverbPreferenceContent)?.prepareCachedDetach()
}

internal fun PreferenceViewHolder.releaseCachedPreferenceDropdown() {
    val container = findViewById(R.id.reverb_preference_content) as? FrameLayout
    (container?.getChildAt(0) as? ReverbPreferenceContent)?.unbind()
    // Screen owners are shared. Only a standalone holder owns its group's attach listener.
    rowBindings()?.takeIf { it.holderOwned }?.dropdowns?.close()
    itemView.setTag(R.id.reverb_preference_dropdown_owner, null)
    itemView.setOnClickListener(null)
    itemView.isClickable = false
}

internal fun bindNativePreferenceEdges(holder: PreferenceViewHolder, first: Boolean, last: Boolean) {
    val container = holder.findViewById(R.id.reverb_preference_content) as? FrameLayout ?: return
    (container.getChildAt(0) as? ReverbPanelContent)?.bindEdges(first, last)
}

/** Keep the panel's one trailing gap outside the animated header and rows. */
internal fun bindDisclosureHeaderEdges(holder: PreferenceViewHolder, first: Boolean, last: Boolean, joined: Boolean) {
    val header = holder.findViewById(R.id.reverb_preference_content) as FrameLayout
    (header.getChildAt(0) as? ReverbPreferenceContent)?.bindEdges(
        first, last && !joined, appendGap = last, gapOwner = holder.itemView,
    )
}

internal class ReverbPreferenceContent(
    context: Context,
    private val preferenceView: View,
) : FrameLayout(context), ReverbPanelContent {
    private val dark get() = NativeSurfaceMaterial.isDark(context, AppCompatR.attr.isLightTheme)
    private var lastDark = dark
    private var lastConfiguration = Configuration(resources.configuration)
    private var retainForNextDetach = false
    private var returning = false
    private var preference: Preference? = null
    private var currentKind: String? = null
    internal var choiceInputAllowed = true
        set(value) {
            field = value
            dropdown?.enabled = value && preference?.isEnabled == true && preference?.isSelectable == true
        }
    private var actionOnly = false
    private var firstEdge = true
    private var lastEdge = true
    private var appendGap = true
    private var gapOwner: View? = null
    private var group: FrameLayout? = null
    private var action: SettingsActionRow? = null
    private var toggle: SettingsToggleRow? = null
    private var toggleTitle: NativeRichTextView? = null
    private var toggleSummary: NativeRichTextView? = null
    private var toggleIcon: ImageView? = null
    private var dropdownOwner: ReverbDropdownOwner? = null
    private var dropdown: ReverbChoiceField<PreferenceChoice>? = null
    private var dropdownContent: ReverbChoiceContent<PreferenceChoice>? = null

    init { filterTouchesWhenObscured = true; importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }

    fun bind(next: Preference, forceAction: Boolean, nextOwner: ReverbDropdownOwner?, forceAppearance: Boolean = false) {
        val changedOwner = preference !== next || dropdownOwner !== nextOwner
        if (changedOwner) retainForNextDetach = false
        preference = next
        actionOnly = forceAction
        dropdownOwner = nextOwner
        val choice = (next as? ListPreference)?.takeUnless { forceAction }
        val revisionChanged = next is PortableChoicePreference &&
            dropdownContent?.selected?.version !== next.boundChoiceVersion
        dropdownContent = choice?.takeIf {
            nextOwner != null && it.isEnabled && it.isSelectable
        }?.dropdownContent()
        val kind = when {
            forceAction -> "action"
            next is TwoStatePreference -> "toggle"
            dropdownContent != null -> "dropdown"
            choice != null -> "read_only"
            else -> "action"
        }
        val mounted = group != null || action != null
        val rebuild = changedOwner || revisionChanged || currentKind != kind || !mounted
        val changedAppearance = forceAppearance || lastDark != dark || lastConfiguration != resources.configuration
        if (changedAppearance) {
            lastDark = dark
            lastConfiguration = Configuration(resources.configuration)
        }
        if (changedAppearance) nextOwner?.bindTheme()
        if (rebuild) {
            if (mounted) retire()
            currentKind = kind
            create(kind)
        }
        // A newly created dropdown is bound by the field constructor.
        paint(appearanceChanged = rebuild || changedAppearance, rebindDropdown = !rebuild)
    }

    fun allowsPortableInput(): Boolean {
        val selected = preference as? PortableChoicePreference ?: return false
        return selected.isShown && selected.isEnabled && selected.isSelectable && selected.ownsRoute() &&
            selected.boundChoiceVersion === dropdownContent?.selected?.version
    }

    val isDropdownExpanded: Boolean get() = dropdown != null && dropdownOwner?.isExpanded == true

    fun openDropdown() {
        dropdown?.trigger?.performClick()
    }

    fun isBoundTo(field: Preference) = preference === field

    override fun bindEdges(first: Boolean, last: Boolean) = bindEdges(first, last, appendGap = last)

    fun bindEdges(first: Boolean, last: Boolean, appendGap: Boolean, gapOwner: View? = null) {
        if (firstEdge == first && lastEdge == last && this.appendGap == appendGap && this.gapOwner === gapOwner) return
        firstEdge = first
        lastEdge = last
        this.appendGap = appendGap
        this.gapOwner = gapOwner
        bindPanel()
    }

    private fun dispatchPreferenceClick() {
        if (!isAttachedToWindow || !isShown || preference?.isEnabled != true) return
        // AndroidX installed this listener during onBindViewHolder; it owns the complete guarded click pipeline.
        // The native control already emits click feedback, so do not call the parent's performClick().
        preferenceView.callOnClick()
    }

    private fun create(kind: String) {
        if (kind == "action" || kind == "read_only") {
            val row = SettingsActionRow(context, AppCompatR.attr.isLightTheme)
            action = row
            addView(row, LayoutParams(-1, -2))
            return
        }
        val container = FrameLayout(context).apply { clipToOutline = true }
        group = container
        val control: View = when (kind) {
            "toggle" -> {
                val owner = checkNotNull(preference)
                val title = toggleLabel(.5f / 16f).also { toggleTitle = it }
                val summary = toggleLabel(.4f / 12f).also { toggleSummary = it }
                SettingsToggleRow(context, title, summary, SettingsSwitchMark(context, darkTheme = dark)) {
                    // Framework click feedback can synchronously rebind this RecyclerView holder.
                    if (toggleTitle === title && preference === owner && owner.isSelectable) {
                        dispatchPreferenceClick()
                        if (toggleTitle === title) paint()
                    }
                }.also { toggle = it }
            }
            "dropdown" -> {
                checkNotNull(dropdownOwner).field(context, checkNotNull(dropdownContent), onSelected = ::selectChoice)
                    .also { dropdown = it }.view
            }
            else -> error("Unexpected preference kind $kind")
        }
        control.filterTouchesWhenObscured = true
        container.addView(control, LayoutParams(-1, -2))
        addView(container, LayoutParams(-1, -2))
    }

    private fun toggleLabel(tracking: Float) = NativeRichTextView(context).apply {
        includeFontPadding = false
        letterSpacing = tracking
    }

    private fun NativeRichTextView.bindToggleMetrics(sizeSp: Float, lineSp: Float) {
        val metrics = mailTextMetrics(context, sizeSp, lineSp)
        setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, metrics.fontSizePx)
        setLineSpacing(metrics.lineHeightPx - paint.getFontMetricsInt(null), 1f)
    }

    private fun bindSwitch(selected: TwoStatePreference) {
        val row = toggle ?: return
        toggleTitle?.apply {
            text = selected.title
            setTextColor(NativeSurfaceMaterial.color(context, dark, NativeSurfaceMaterial.NEUTRAL_INK))
        }
        toggleSummary?.apply {
            text = selected.summary
            visibility = if (text.isNullOrEmpty()) View.GONE else View.VISIBLE
            setTextColor(NativeSurfaceMaterial.color(context, dark, NativeSurfaceMaterial.MUTED_INK))
        }
        val drawable = selected.icon
        if (drawable == null) {
            row.setLeadingView(null)
            toggleIcon = null
        } else {
            val icon = toggleIcon ?: ImageView(context).also { toggleIcon = it; row.setLeadingView(it) }
            icon.setImageDrawable(drawable)
        }
        row.bindToggle(selected.isChecked, selected.isEnabled && selected.isSelectable, dark, resources.displayMetrics.density)
    }

    private fun bindPanel() {
        val row = action
        if (row == null && group == null) return
        val side = row?.sectionSideInset ?: (16 * resources.displayMetrics.density).toInt()
        val gap = if (!appendGap) 0 else row?.sectionGap ?: (8 * resources.displayMetrics.density).toInt()
        val outside = gapOwner
        setPaddingRelative(side, 0, side, if (outside == null) gap else 0)
        outside?.setPaddingRelative(outside.paddingStart, outside.paddingTop, outside.paddingEnd, gap)
        row?.setEdges(firstEdge, lastEdge)
        group?.background = settingsGroupBackground(context, AppCompatR.attr.isLightTheme, firstEdge, lastEdge)
    }

    private fun paint(appearanceChanged: Boolean = false, rebindDropdown: Boolean = true) {
        val selected = preference ?: return
        if (appearanceChanged) {
            bindPanel()
            action?.refreshMaterial()
            toggleTitle?.bindToggleMetrics(16f, 24f)
            toggleSummary?.bindToggleMetrics(12f, 16f)
        }
        isEnabled = selected.isEnabled
        if (selected is TwoStatePreference) bindSwitch(selected)
        action?.apply {
            when (currentKind) {
                "read_only" -> {
                    bind(selected.title ?: "", detail = selected.summary ?: (selected as ListPreference).entry,
                        icon = selected.icon)
                }
                else -> bind(selected.title ?: "", detail = selected.summary, icon = selected.icon,
                    onClick = if (selected.isSelectable) ({
                        if (this@apply === action && preference === selected) dispatchPreferenceClick()
                    }) else null)
            }
            isEnabled = selected.isEnabled
        }
        if (selected is ListPreference && !actionOnly) {
            dropdown?.apply {
                if (rebindDropdown) bind(checkNotNull(dropdownContent))
                enabled = choiceInputAllowed && selected.isEnabled && selected.isSelectable
            }
        }
    }

    private fun selectChoice(choice: PreferenceChoice) {
        val selected = preference as? ListPreference ?: return
        val id = choice.id ?: return
        if (!choiceInputAllowed || !isAttachedToWindow || !isShown || !selected.isEnabled || !selected.isSelectable ||
            selected.entryValues.orEmpty().none { it.toString() == id }
        ) return
        val onBoundChoice = (selected as? ReverbDropdownPreference)?.onBoundChoice
        val openingVersion = choice.version
        if (selected is PortableChoicePreference) {
            val opening = dropdownContent ?: return
            fun stillCurrent() = preference === selected && dropdownContent === opening &&
                isAttachedToWindow && isShown && allowsPortableInput() && selected.boundChoiceVersion === openingVersion &&
                selected.onBoundChoice === onBoundChoice && selected.dropdownContent() == opening
            if (id != opening.selected.id && stillCurrent() && selected.callChangeListener(id) && stillCurrent()) {
                if (openingVersion != null) onBoundChoice?.invoke(openingVersion, id)
                else if (onBoundChoice == null) selected.value = id
            }
        } else if (openingVersion != null) {
            // A versioned option cannot become an ordinary preference write after its owner is retired.
            if (onBoundChoice != null && selected.callChangeListener(id)) onBoundChoice(openingVersion, id)
        } else if (onBoundChoice == null && id != selected.value &&
            dropdownContent?.selected?.id == selected.value && selected.callChangeListener(id)
        ) {
            // An owner update can reach the preference before RecyclerView rebinds its open field.
            selected.value = id
        }
        if (isAttachedToWindow && preference === selected) bind(selected, actionOnly, dropdownOwner)
    }

    private data class PreferenceChoice(val id: String?, val label: String, val version: Any?)

    private fun ListPreference.dropdownContent(): ReverbChoiceContent<PreferenceChoice>? {
        val preference = this as? ReverbDropdownPreference
        val version = preference?.boundChoiceVersion
        if (preference?.onBoundChoice != null && version == null) return null
        if (this is PortableChoicePreference) {
            val ids = entryValues.orEmpty()
            if (!isShown || ids.size !in 2..65535 || ids.size != entries.orEmpty().size ||
                ids.distinctBy(CharSequence::toString).size != ids.size
            ) return null
        }
        val options = entryValues.zip(entries) { id, label -> PreferenceChoice(id.toString(), label.toString(), version) }
            .distinctBy(PreferenceChoice::id)
        if (options.isEmpty()) return null
        val current = options.find { it.id == value }
        if (options.size == 1 && current != null) return null
        // Represent an unknown stored value without substituting or persisting another typed option.
        val selected = current ?: PreferenceChoice(
            value,
            summary?.toString()?.takeIf(String::isNotBlank) ?: context.getString(androidx.preference.R.string.not_set),
            version,
        )
        return ReverbChoiceContent(title?.toString().orEmpty(), selected, options, PreferenceChoice::label)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        retainForNextDetach = false
        if (returning) {
            returning = false
            preference?.let { bind(it, actionOnly, dropdownOwner, forceAppearance = true) }
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        preference?.let { bind(it, actionOnly, dropdownOwner, forceAppearance = true) }
    }

    fun prepareCachedDetach() {
        retainForNextDetach = dropdown != null && dropdownOwner?.isExpanded == false
    }

    override fun onDetachedFromWindow() {
        returning = true
        // An expanded screen group may own this field or a sibling. Retiring only this
        // field closes its own session. Closed, same-owner cached fields retain text measurements.
        if (dropdown != null && (!retainForNextDetach || dropdownOwner?.isExpanded != false)) retire()
        retainForNextDetach = false
        super.onDetachedFromWindow()
    }

    /** Release only this field's input and popup while its measured pixels finish a clipped exit. */
    fun retireDropdownForExit() {
        preference = null
        dropdownOwner = null
        dropdownContent = null
        currentKind = null
        dropdown?.close()
        dropdown = null
    }

    fun unbind() {
        retainForNextDetach = false
        returning = false
        preference = null
        dropdownOwner = null
        dropdownContent = null
        currentKind = null
        retire()
    }

    private fun retire() {
        dropdown?.close()
        toggle?.close()
        dropdown = null
        toggle = null
        toggleTitle = null
        toggleSummary = null
        toggleIcon = null
        action = null; group = null
        removeAllViews()
    }
}
