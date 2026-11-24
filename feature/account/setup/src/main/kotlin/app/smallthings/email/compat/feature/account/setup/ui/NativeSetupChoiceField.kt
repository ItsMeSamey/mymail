package app.smallthings.email.compat.feature.account.setup.ui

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
import app.smallthings.email.compat.feature.account.setup.R
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import smallthingz.ui.components.NativeDropdown
import smallthingz.ui.components.NativeDropdownColors
import smallthingz.ui.components.NativeDropdownContent
import smallthingz.ui.components.NativeDropdownIcon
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
internal class NativeSetupChoiceField<T>(
    context: Context,
    private val owner: () -> LifecycleOwner,
    private val label: String,
    private val options: () -> List<T>,
    private val selected: () -> T,
    private val display: (T) -> String,
    private val onChanged: (T) -> Unit,
) : FrameLayout(context), AutoCloseable {
    private val lifecycleOwner: LifecycleOwner get() = owner()
    private var ui = context.reverbUiEnvironment()
    private var closed = false
    private var requestedEnabled = true
    private var requestedVisible = true
    private var currentOptions = emptyList<T>()
    private var observing = false
    private val scroll = NativeVerticalScrollState()
    private var popup: Session? = null
    private var expanded = false
    private var popupMetrics = metrics()

    private val row = NativeSettingsRow(context, ui.colors.settingsControls)
    private val arrow = ImageView(context).apply {
        setImageResource(R.drawable.account_setup_ic_choice_expand)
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
        addView(row, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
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
        val hasChoices = currentOptions.size > 1
        if (!enabled || visibility != VISIBLE || !hasChoices) retirePopup()
        row.visibility = if (hasChoices) GONE else VISIBLE
        dropdown.visibility = if (hasChoices) VISIBLE else GONE
        row.applyPalette(ui.colors.settingsControls)
        row.isEnabled = enabled
        if (!hasChoices) {
            row.bind(title = label, value = if (currentOptions.size == 1) display(selected()) else null)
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

    private fun content() = NativeDropdownContent(label, selected(), currentOptions, display)

    private fun bindDropdown() {
        if (closed || currentOptions.size <= 1) return
        dropdown.bind(content(), expanded, dropdownColors())
        // NativeDropdown.bind owns its action binding; owner-disabled state is applied afterwards.
        dropdown.isEnabled = requestedEnabled
        dropdown.bindDescription(label)
    }

    private fun canInteract() = !closed && requestedEnabled && requestedVisible &&
        isAttachedToWindow && isShown && lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)

    private fun openPopup() {
        if (!canInteract() || currentOptions.size <= 1) return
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
            ui.appearance.modals.anchoredPanel,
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
            dropdown.close()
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
            setImageResource(R.drawable.account_setup_ic_choice_check)
            setColorFilter(color)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        override fun bind(view: View, icon: Unit, color: Int) {
            (view as ImageView).setColorFilter(color)
        }
    }
}
