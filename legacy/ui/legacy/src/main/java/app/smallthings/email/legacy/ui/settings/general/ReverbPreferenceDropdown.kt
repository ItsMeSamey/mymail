package app.smallthings.email.legacy.ui.settings.general

import android.content.Context
import android.view.Choreographer
import android.view.View
import android.view.ViewTreeObserver
import android.view.WindowManager
import android.widget.ImageView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.findViewTreeLifecycleOwner
import app.smallthings.email.compat.core.ui.legacy.designsystem.atom.icon.Icons
import app.smallthings.email.core.ui.theme.api.ReverbUiEnvironment
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import smallthingz.ui.components.NativeMenuChoices
import smallthingz.ui.components.NativeMenuColors
import smallthingz.ui.components.NativeMenuIcons
import smallthingz.ui.components.NativePopupMenu
import smallthingz.ui.platform.AndroidUiFrameClock
import smallthingz.ui.scroll.NativeVerticalScrollState
import smallthingz.ui.text.NativeTypographyRole

internal class ReverbPreferenceDropdown(
    private val anchor: View,
    private val preference: ReverbDropdownPreference,
    private val ui: ReverbUiEnvironment,
    private val onClosed: (ReverbPreferenceDropdown) -> Unit,
) : AutoCloseable {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var popup: NativePopupMenu<Unit>? = null
    private var lifecycle: Lifecycle? = null
    private var focusObserver: ViewTreeObserver? = null
    private var dismissing = false
    private var closed = false

    private val ownerEvents = LifecycleEventObserver { _, event ->
        if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP ||
            event == Lifecycle.Event.ON_DESTROY
        ) close()
    }
    private val windowFocus = ViewTreeObserver.OnWindowFocusChangeListener { focused ->
        if (!focused) close()
    }

    fun show() {
        if (closed || popup != null) return
        val owner = anchor.findViewTreeLifecycleOwner()?.lifecycle
        val options = preference.entryValues.zip(preference.entries) { id, label ->
            id.toString() to label.toString()
        }.toMap()
        if (options.isEmpty() || !anchor.isAttachedToWindow || !anchor.isShown ||
            owner?.currentState?.isAtLeast(Lifecycle.State.STARTED) == false
        ) {
            close()
            return
        }

        val colors = ui.colors
        val palette = NativeMenuColors(
            colors.raised, colors.surfaceContainerHigh, colors.ink, colors.muted, colors.primary,
        )
        val menu = NativePopupMenu(
            anchor,
            ui.textDensity,
            ui.appearance.typography[NativeTypographyRole.BODY_LARGE],
            ui.fontResolver,
            palette,
            NativeVerticalScrollState(),
            AndroidUiFrameClock(Choreographer.getInstance()),
            scope,
            SelectionIcon,
            ui.appearance.modals.anchoredPanel,
            onDismissRequest = {
                if (!closed && !dismissing) {
                    dismissing = true
                    popup?.expanded(false)
                }
            },
            onTerminal = ::close,
        )
        popup = menu
        val selected = preference.value?.takeIf { it in options } ?: options.keys.first()
        menu.bindChoices(NativeMenuChoices(selected, options.keys.toList(), options::getValue), palette) { id ->
            if (closed || dismissing || !anchor.isAttachedToWindow || !anchor.isShown || !menu.hasWindowFocus() ||
                !preference.isEnabled || !preference.isSelectable ||
                lifecycle?.currentState?.isAtLeast(Lifecycle.State.STARTED) == false
            ) {
                return@bindChoices
            }
            if (id != preference.value && preference.entryValues.any { it.toString() == id } &&
                preference.callChangeListener(id)
            ) {
                preference.value = id
            }
            close()
        }
        lifecycle = owner
        owner?.addObserver(ownerEvents)
        if (closed) return
        try {
            menu.show()
            if (!closed && popup === menu && menu.parent != null) {
                focusObserver = menu.viewTreeObserver.also { it.addOnWindowFocusChangeListener(windowFocus) }
            }
        } catch (_: WindowManager.BadTokenException) {
            close()
        } catch (failure: Throwable) {
            try {
                close()
            } catch (cleanup: Throwable) {
                failure.addSuppressed(cleanup)
            }
            throw failure
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        lifecycle?.removeObserver(ownerEvents)
        lifecycle = null
        focusObserver?.takeIf { it.isAlive }?.removeOnWindowFocusChangeListener(windowFocus)
        focusObserver = null
        val opened = popup
        popup = null
        try {
            opened?.close()
        } finally {
            scope.cancel()
            onClosed(this)
        }
    }

    private object SelectionIcon : NativeMenuIcons<Unit> {
        override val check = Unit

        override fun create(context: Context, icon: Unit, color: Int): View = ImageView(context).apply {
            setImageResource(Icons.Outlined.Check)
            setColorFilter(color)
        }

        override fun bind(view: View, icon: Unit, color: Int) {
            (view as ImageView).setColorFilter(color)
        }
    }
}
