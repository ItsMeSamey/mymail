package app.smallthings.email.compat.feature.account.server.settings.ui.common

import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.view.Choreographer
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import app.smallthings.email.compat.feature.account.server.settings.R
import app.smallthings.email.core.ui.theme.api.ReverbSegmentedTouchTarget
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import smallthingz.ui.components.NativeChoice
import smallthingz.ui.components.NativeDropdown
import smallthingz.ui.components.NativeDropdownColors
import smallthingz.ui.components.NativeDropdownContent
import smallthingz.ui.components.NativeDropdownIcon
import smallthingz.ui.components.NativeGroupLayout
import smallthingz.ui.components.NativeMenuChoices
import smallthingz.ui.components.NativeMenuColors
import smallthingz.ui.components.NativeMenuIcons
import smallthingz.ui.components.NativePopupMenu
import smallthingz.ui.components.NativeSettingsRow
import smallthingz.ui.platform.AndroidUiFrameClock
import smallthingz.ui.scroll.NativeVerticalScrollState
import smallthingz.ui.text.NativeTypographyRole
import smallthingz.ui.text.view.ParagraphView

/**
 * Retains native controls while the owner publishes authoritative typed choices.
 * Detach/STOP retires only the popup; [close] retires this logical field.
 */
internal class NativeServerChoiceField<T>(
    context: Context,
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
    private var observing = false
    private val scroll = NativeVerticalScrollState()
    private var popup: Session? = null
    private var expanded = false
    private var popupMetrics = metrics()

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
    private val arrow = ImageView(context).apply {
        setImageResource(R.drawable.account_server_settings_ic_choice_expand)
        scaleType = ImageView.ScaleType.CENTER_INSIDE
    }
    private val dropdown = NativeDropdown<T>(
        context,
        paragraph(NativeTypographyRole.BODY_SMALL),
        paragraph(NativeTypographyRole.BODY_LARGE),
        NativeDropdownIcon(arrow) { arrow.setColorFilter(it) },
        dropdownColors(),
        inputRoot = { rootView },
        onBinding = { _, content -> popup?.let { bindPopup(it, content) } },
        open = { _, _ -> if (canInteract()) openPopup() },
    )
    private val lifecycleObserver = LifecycleEventObserver { _, event ->
        when (event) {
            Lifecycle.Event.ON_STOP -> retirePopup()
            Lifecycle.Event.ON_DESTROY -> close()
            else -> Unit
        }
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
        addView(dropdown, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        bind()
    }

    fun bind(enabled: Boolean = true, visible: Boolean = true) {
        if (closed) return
        requestedEnabled = enabled
        requestedVisible = visible
        val nextMetrics = metrics()
        val reopen = popup != null && expanded && nextMetrics != popupMetrics
        if (nextMetrics != popupMetrics) retirePopup()
        popupMetrics = nextMetrics
        ui = context.reverbUiEnvironment()
        currentOptions = options().distinct()
        isEnabled = enabled
        visibility = if (visible && currentOptions.isNotEmpty()) VISIBLE else GONE
        showInline = when (currentOptions.size) {
            0, 1 -> true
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
        if (!enabled || visibility != VISIBLE || showInline) retirePopup()
        rowGroup.visibility = if (showInline) VISIBLE else GONE
        ui.appearance.groupSurfaces.settingsGroup.bind(rowGroup, ui.colors)
        dropdown.visibility = if (showInline) GONE else VISIBLE
        row.applyPalette(ui.colors.settingsControls)
        row.isEnabled = enabled
        if (showInline) {
            row.bind(title = label, value = if (currentOptions.size == 1) display(selected()) else null)
            segmentTarget.visibility = if (currentOptions.size > 1) VISIBLE else GONE
            segmentTarget.isEnabled = enabled
            segments.isEnabled = enabled
        } else {
            dropdown.bindTypography(
                ui.appearance.typography[NativeTypographyRole.BODY_SMALL],
                ui.appearance.typography[NativeTypographyRole.BODY_LARGE],
                ui.textDensity, ui.fontResolver,
            )
            bindDropdown()
            if (reopen && canInteract()) openPopup()
        }
    }

    private fun identity(value: T): String =
        identities.firstOrNull { it.first == value }?.second
            ?: ("choice-" + nextIdentity++).also { identities += value to it }

    private fun content() = NativeDropdownContent(label, selected(), currentOptions, display)

    private fun bindDropdown() {
        if (closed || showInline) return
        dropdown.bind(content(), expanded, dropdownColors())
        // NativeDropdown.bind owns its action binding; owner-disabled state is applied afterwards.
        dropdown.isEnabled = requestedEnabled
        dropdown.bindDescription(label)
    }

    private fun canInteract() = !closed && requestedEnabled && requestedVisible &&
        isAttachedToWindow && isShown && lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)

    private fun openPopup() {
        if (!canInteract() || showInline) return
        popup?.let {
            expanded = true
            bindDropdown()
            it.window.expanded(true)
            return
        }
        val frames = AndroidUiFrameClock(Choreographer.getInstance())
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + frames)
        lateinit var session: Session
        val window = NativePopupMenu(
            dropdown, ui.textDensity,
            ui.appearance.typography.defaultTextStyle.merge(ui.appearance.typography[NativeTypographyRole.LABEL_LARGE]),
            ui.fontResolver, menuColors(), scroll, frames, scope, MenuIcons,
            onDismissRequest = { if (popup === session) dismissPopup() },
            onTerminal = { if (popup === session) retirePopup() },
        )
        session = Session(window, scope)
        // Publish ownership before binding/show: native callbacks and detach can be synchronous.
        popup = session
        expanded = true
        try {
            bindDropdown()
            window.show()
        } catch (failure: Throwable) {
            if (popup === session) {
                try { retirePopup() } catch (cleanup: Throwable) { failure.addSuppressed(cleanup) }
            }
            throw failure
        }
    }

    private fun bindPopup(session: Session, content: NativeDropdownContent<T>) {
        session.window.bindChoices(
            NativeMenuChoices(content.selected, content.options, content.optionLabel), menuColors(),
        ) { value ->
            if (popup === session && canInteract() && value in currentOptions) {
                onChanged(value)
                if (popup === session) dismissPopup()
            }
        }
    }

    private fun dismissPopup() {
        val session = popup ?: return
        expanded = false
        bindDropdown()
        session.window.expanded(false)
    }

    private fun retirePopup() {
        val session = popup
        popup = null
        expanded = false
        try { session?.window?.close() } finally { session?.scope?.cancel() }
        bindDropdown()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED)
            Int.MAX_VALUE else MeasureSpec.getSize(widthMeasureSpec)
        if (width != availableFieldWidth) {
            availableFieldWidth = width
            if (currentOptions.size == 2) bind(requestedEnabled, requestedVisible)
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (closed) return
        if (lifecycleOwner.lifecycle.currentState == Lifecycle.State.DESTROYED) {
            close()
            return
        }
        observing = true
        lifecycleOwner.lifecycle.addObserver(lifecycleObserver)
        bind(requestedEnabled, requestedVisible)
    }

    override fun onDetachedFromWindow() {
        removeObserver()
        retirePopup()
        super.onDetachedFromWindow()
    }

    private fun removeObserver() {
        if (observing) {
            observing = false
            lifecycleOwner.lifecycle.removeObserver(lifecycleObserver)
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        bind(requestedEnabled, requestedVisible)
    }

    override fun onRtlPropertiesChanged(layoutDirection: Int) {
        super.onRtlPropertiesChanged(layoutDirection)
        // Android may dispatch this during View construction, before child initialization.
        if (isAttachedToWindow) bind(requestedEnabled, requestedVisible)
    }

    override fun close() {
        if (closed) return
        closed = true
        removeObserver()
        try { retirePopup() } finally {
            segmentTarget.close()
            dropdown.close()
            identities.clear()
        }
    }

    private fun paragraph(role: NativeTypographyRole) = ParagraphView(
        context, ui.appearance.typography[role], ui.textDensity, ui.fontResolver, ui.colors.ink,
    )

    private fun dropdownColors() = NativeDropdownColors(
        ui.colors.field, ui.colors.raised, ui.colors.muted, ui.colors.ink, ui.colors.border,
    )

    private fun menuColors() = NativeMenuColors(
        ui.colors.raised, ui.colors.surfaceContainerHigh, ui.colors.ink, ui.colors.muted, ui.colors.primary,
    )

    private fun metrics(): List<Any> {
        val config = resources.configuration
        return listOf(
            resources.displayMetrics.density, config.fontScale, config.locales.toLanguageTags(),
            layoutDirection, if (Build.VERSION.SDK_INT >= 31) config.fontWeightAdjustment else 0,
        )
    }

    private class Session(val window: NativePopupMenu<Unit>, val scope: CoroutineScope)

    private object MenuIcons : NativeMenuIcons<Unit> {
        override val check = Unit
        override fun create(context: Context, icon: Unit, color: Int): View = ImageView(context).apply {
            setImageResource(R.drawable.account_server_settings_ic_choice_check)
            setColorFilter(color)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        override fun bind(view: View, icon: Unit, color: Int) {
            (view as ImageView).setColorFilter(color)
        }
    }
}
