package app.smallthings.email.legacy.ui.settings

import android.content.Context
import android.content.res.Configuration
import android.widget.FrameLayout
import app.smallthings.email.core.ui.theme.api.ReverbUiEnvironment
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import smallthingz.ui.components.NativeGroupLayout
import android.view.View
import android.view.ViewGroup
import smallthingz.ui.components.NativeGroupEdges
import app.smallthings.email.legacy.ui.R
import smallthingz.ui.components.NativeSettingsRow
import smallthingz.ui.text.NativeTypographyRole
import smallthingz.ui.text.view.ParagraphView
import kotlin.math.roundToInt

internal fun ViewGroup.addNativeSettingsEmptyState(): ParagraphView {
    val ui = context.reverbUiEnvironment()
    val spacing = ui.appearance.settingsSelectors.retentionSection
    val side = (spacing.sideInsetDp * ui.textDensity.density).roundToInt()
    val gap = (spacing.stackedGapDp * ui.textDensity.density).roundToInt()
    return ParagraphView(context, ui.appearance.typography[NativeTypographyRole.BODY_MEDIUM],
        ui.textDensity, ui.fontResolver, ui.colors.muted).apply {
        setPaddingRelative(side, gap, side, gap)
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        visibility = View.GONE
        addView(this, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }
}

internal fun createNativeSettingsActionRow(container: ViewGroup): NativeSettingsRow {
    val native = ReverbSettingsActionContainer(container.context)
    container.removeAllViews()
    container.background = null
    container.foreground = null
    container.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    container.isFocusable = false
    container.isFocusableInTouchMode = false
    container.addView(native, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    return native.row
}

interface NativeSettingsPanelItem {
    var panelFirst: Boolean
    var panelLast: Boolean
}

internal fun updateNativeSettingsPanelEdges(items: List<*>) {
    val accounts = items.filterIsInstance<AccountItem>()
    accounts.forEachIndexed { index, item ->
        item.canMoveUp = item.isDraggable && index > 0
        item.canMoveDown = item.isDraggable && index < accounts.lastIndex
    }
    items.forEachIndexed { index, item ->
        if (item is NativeSettingsPanelItem) {
            item.panelFirst = items.getOrNull(index - 1) !is NativeSettingsPanelItem
            item.panelLast = items.getOrNull(index + 1) !is NativeSettingsPanelItem
        }
    }
}

internal fun bindNativeSettingsPanel(view: View, first: Boolean, last: Boolean) {
    val content = (view as? ViewGroup)?.getChildAt(0) as? ReverbSettingsActionContainer ?: return
    content.bindEdges(first, last)
}

/** Retains both the row and its group when rebinding a window palette. */
private class ReverbSettingsActionContainer(context: Context) : FrameLayout(context) {
    private var ui = context.reverbUiEnvironment()
    private var configuration = Configuration(resources.configuration)
    private var edges = NativeGroupEdges(first = true, last = true)
    private var hasBound = false
    private var refreshOnAttach = false
    private val group = ui.appearance.groupSurfaces.settingsGroup.create(context)
    val row = NativeSettingsRow(context, ui.colors.settingsControls)

    init {
        group.addRow(row, NativeGroupLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(group, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        bindAppearance()
    }

    fun bindEdges(first: Boolean, last: Boolean) {
        val nextEdges = NativeGroupEdges(first, last)
        val changedEdges = edges != nextEdges
        edges = nextEdges
        if (hasBound && refreshAppearance()) return
        hasBound = true
        if (changedEdges) bindPanelEdges()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (refreshOnAttach) refreshAppearance()
    }

    override fun onDetachedFromWindow() {
        refreshOnAttach = true
        super.onDetachedFromWindow()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        refreshAppearance()
    }

    private fun refreshAppearance(): Boolean {
        refreshOnAttach = false
        val next = context.reverbUiEnvironment()
        val current = resources.configuration
        if (configuration == current && ui.colors == next.colors && ui.darkTheme == next.darkTheme) return false
        configuration = Configuration(current)
        ui = next
        bindAppearance()
        return true
    }

    private fun bindAppearance() {
        ui.appearance.groupSurfaces.settingsGroup.bind(group, ui.colors)
        group.setJoinedSeparatorColor(ui.colors.border)
        row.applyPalette(ui.colors.settingsControls)
        bindPanelEdges()
    }

    private fun bindPanelEdges() {
        val layout = ui.appearance.settingsSelectors.retentionSection
        val side = (layout.sideInsetDp * ui.textDensity.density).toInt()
        setPaddingRelative(side, 0, side, if (edges.last) (layout.stackedGapDp * ui.textDensity.density).toInt() else 0)
        group.setJoinedEdges(edges)
    }
}

internal fun createReverbSettingsSectionTitle(original: View): View =
    ReverbSettingsHeader(original.context).apply { layoutParams = original.layoutParams }

private class ReverbSettingsHeader(context: Context) : FrameLayout(context) {
    private val initial = context.reverbUiEnvironment()
    private val label = smallthingz.ui.text.view.ParagraphView(
        context, initial.appearance.settingsSelectors.sectionTitle,
        initial.textDensity, initial.fontResolver, initial.colors.ink,
    ).apply { id = R.id.text }

    init {
        addView(label, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        androidx.core.view.ViewCompat.setAccessibilityHeading(label, true)
        bindAppearance(initial)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        bindAppearance(context.reverbUiEnvironment())
    }

    private fun bindAppearance(ui: ReverbUiEnvironment) {
        val layout = ui.appearance.settingsSelectors
        label.setTypography(layout.sectionTitle, ui.textDensity, ui.fontResolver)
        label.animateTextColor(ui.colors.ink)
        val side = (layout.recordingSection.sideInsetDp * ui.textDensity.density).toInt()
        setPaddingRelative(side, (layout.recordingSection.titleTopInsetDp * ui.textDensity.density).toInt(),
            side, (layout.retentionSection.stackedGapDp * ui.textDensity.density).toInt())
    }
}
