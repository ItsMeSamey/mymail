package app.smallthings.email.compat.feature.account.server.settings.ui.common

import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.widget.FrameLayout
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import app.smallthings.email.core.ui.theme.api.ReverbDropdownOwner
import app.smallthings.email.core.ui.theme.api.ReverbSegmentedTouchTarget
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import smallthingz.ui.common.DropdownContent
import smallthingz.ui.components.NativeChoice
import smallthingz.ui.components.NativeGroupLayout
import smallthingz.ui.components.NativeSettingsRow

internal class NativeServerChoiceField<T>(
    context: Context,
    dropdowns: ReverbDropdownOwner,
    private val lifecycleOwner: LifecycleOwner,
    private val label: String,
    private val options: () -> List<T>,
    private val selected: () -> T,
    private val display: (T) -> String,
    private val onChanged: (T) -> Unit,
) : FrameLayout(context), AutoCloseable {
    private var ui = context.reverbUiEnvironment()
    private var closed = false
    private var requestedEnabled = true
    private var requestedVisible = true
    private var currentOptions = emptyList<T>()
    private var availableFieldWidth = Int.MAX_VALUE
    private var showInline = true
    // The native segmented API uses strings. These IDs belong to values, never translated labels/positions.
    private val identities = mutableListOf<Pair<T, String>>()
    private var nextIdentity = 0L
    private var layoutMetrics = metrics()

    private val rowGroup = ui.appearance.groupSurfaces.settingsGroup.create(context)
    private val row = NativeSettingsRow(context, ui.colors.settingsControls)
    // Server choices have adjacent text labels. Intrinsic measurement includes this gutter
    // before the native control decides whether the translated choices fit on one row.
    private val selectorStyle = ui.appearance.settingsSelectors.let { style ->
        style.copy(segmented = style.segmented.copy(
            choiceStyle = style.segmented.choiceStyle.copy(horizontalPaddingDp = 8f),
        ))
    }
    private val segments = selectorStyle.createSegmentedControl(
        context, ui.colors.settingsControls, ui.textDensity.density, inputAllowed = ::canInteract,
    )
    private val segmentTarget = ReverbSegmentedTouchTarget(context, segments, ::canInteract)
    private val dropdown = dropdowns.field(context, DropdownContent(label, selected(), emptyList(), display), { rootView }) { value ->
        if (!showInline && canInteract() && value in options() && value != selected()) onChanged(value)
    }

    init {
        row.setAccessory(segmentTarget)
        segments.onSelectionRequest = selection@{ id ->
            if (!showInline || !canInteract()) return@selection false
            val entry = identities.firstOrNull { it.second == id } ?: return@selection false
            if (entry.first !in currentOptions) return@selection false
            onChanged(entry.first)
            true
        }
        rowGroup.addRow(row, NativeGroupLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(rowGroup, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(dropdown.view, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        bind()
    }

    fun bind(enabled: Boolean = true, visible: Boolean = true) {
        if (closed) return
        requestedEnabled = enabled
        requestedVisible = visible
        layoutMetrics = metrics()
        ui = context.reverbUiEnvironment()
        currentOptions = options().distinct()
        isEnabled = enabled
        visibility = if (visible && currentOptions.isNotEmpty()) VISIBLE else GONE
        showInline = when (currentOptions.size) {
            0 -> true
            1 -> currentOptions.single() == selected()
            2 -> {
                segments.bind(
                    currentOptions.map { NativeChoice(identity(it), display(it), enabled = enabled) },
                    identity(selected()), ui.colors.settingsControls, ui.textDensity.density,
                )
                // Include each translated label's padding; a compact selector occupies one row.
                val natural = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
                segments.measure(natural, natural)
                segments.measuredWidth <= availableFieldWidth - paddingLeft - paddingRight -
                    rowGroup.paddingLeft - rowGroup.paddingRight - row.paddingLeft - row.paddingRight
            }
            else -> false
        }
        if (!enabled) showInline = true
        val inlinePair = enabled && showInline && currentOptions.size == 2
        val popupOptions = if (visible && !showInline) currentOptions else emptyList()
        dropdown.bind(DropdownContent(label, selected(), popupOptions, display))
        dropdown.view.visibility = if (showInline) GONE else VISIBLE
        rowGroup.visibility = if (showInline) VISIBLE else GONE
        ui.appearance.groupSurfaces.settingsGroup.bind(rowGroup, ui.colors)
        row.applyPalette(ui.colors.settingsControls)
        row.isEnabled = enabled
        if (showInline) {
            row.bind(title = label, value = if (!inlinePair && currentOptions.isNotEmpty()) display(selected()) else null)
            segmentTarget.visibility = if (inlinePair) VISIBLE else GONE
            segmentTarget.isEnabled = enabled
            segments.isEnabled = enabled
        }
    }

    private fun identity(value: T): String =
        identities.firstOrNull { it.first == value }?.second
            ?: ("choice-" + nextIdentity++).also { identities += value to it }

    private fun canInteract() = !closed && requestedEnabled && requestedVisible &&
        isAttachedToWindow && isShown && hasWindowFocus() && lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED)
            Int.MAX_VALUE else MeasureSpec.getSize(widthMeasureSpec)
        val pairResized = currentOptions.size == 2 && width != availableFieldWidth
        availableFieldWidth = width
        // RTL resolution can invoke callbacks while getPaddingLeft() is still resolving this
        // view's relative padding. Check the selected layout only after that resolution.
        if (pairResized || metrics() != layoutMetrics) bind(requestedEnabled, requestedVisible)
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (closed) return
        if (lifecycleOwner.lifecycle.currentState == Lifecycle.State.DESTROYED) {
            close()
            return
        }
        bind(requestedEnabled, requestedVisible)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        bind(requestedEnabled, requestedVisible)
    }

    override fun close() {
        if (closed) return
        closed = true
        dropdown.close()
        segmentTarget.close()
        identities.clear()
    }

    private fun metrics(): List<Any> {
        val config = resources.configuration
        return listOf(
            resources.displayMetrics.density, config.fontScale, config.locales.toLanguageTags(),
            layoutDirection, if (Build.VERSION.SDK_INT >= 31) config.fontWeightAdjustment else 0,
        )
    }
}
