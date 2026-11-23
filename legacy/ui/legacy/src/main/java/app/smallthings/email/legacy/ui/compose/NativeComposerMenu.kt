package app.smallthings.email.legacy.ui.compose

import android.content.Context
import android.graphics.drawable.Drawable
import android.view.Choreographer
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewTreeObserver
import android.widget.ImageView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.findViewTreeLifecycleOwner
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import smallthingz.ui.components.NativeMenuAction
import smallthingz.ui.components.NativeMenuColors
import smallthingz.ui.components.NativeMenuIcons
import smallthingz.ui.components.NativePopupMenu
import smallthingz.ui.platform.AndroidUiFrameClock
import smallthingz.ui.scroll.NativeVerticalScrollState

/** Native presentation of the existing framework Menu; it never owns composer commands. */
class NativeComposerMenu @JvmOverloads constructor(
    private val anchor: View,
    private val menu: Menu,
    private val excludedIds: Set<Int> = emptySet(),
) : AutoCloseable {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var popup: NativePopupMenu<Drawable?>? = null
    private var lifecycle: Lifecycle? = null
    private var focusObserver: ViewTreeObserver? = null
    private var anchorObserver: ViewTreeObserver? = null
    private var closed = false
    private var dismissing = false

    // This popup is a direct WindowManager root. Its parent is assigned on registration,
    // before the first traversal attaches it, and cleared when the window is removed.
    val isShowing: Boolean get() = !closed && popup?.parent != null

    private val ownerEvents = LifecycleEventObserver { _, event ->
        if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP || event == Lifecycle.Event.ON_DESTROY) {
            close()
        }
    }
    private val windowFocus = ViewTreeObserver.OnWindowFocusChangeListener { focused ->
        if (!focused) close()
    }
    private val anchorVisibility = ViewTreeObserver.OnGlobalLayoutListener {
        if (!anchor.isShown) close()
    }
    private val attachment = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(view: View) = Unit
        override fun onViewDetachedFromWindow(view: View) = close()
    }

    private fun visibleItems(): List<MenuItem> = buildList {
        for (index in 0 until menu.size()) {
            val item = menu.getItem(index)
            if (item.isVisible && item.itemId !in excludedIds) add(item)
        }
    }

    fun show() {
        if (closed || popup != null) return
        val owner = anchor.findViewTreeLifecycleOwner()?.lifecycle
        if (!anchor.isAttachedToWindow || !anchor.isShown || visibleItems().isEmpty() ||
            owner?.currentState?.isAtLeast(Lifecycle.State.STARTED) == false
        ) {
            close()
            return
        }
        val ui = anchor.context.reverbUiEnvironment()
        val colors = NativeMenuColors(
            ui.colors.raised, ui.colors.surfaceContainerHigh, ui.colors.ink, ui.colors.muted, ui.colors.primary,
        )
        val window = NativePopupMenu(
            anchor, ui.textDensity, ui.appearance.typography.buttonLabelStyle, ui.fontResolver,
            colors, NativeVerticalScrollState(), AndroidUiFrameClock(Choreographer.getInstance()), scope,
            object : NativeMenuIcons<Drawable?> {
                override val check: Drawable? = null
                override fun create(context: Context, icon: Drawable?, color: Int): View =
                    ImageView(context).apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }
                        .also { bind(it, icon, color) }
                override fun bind(view: View, icon: Drawable?, color: Int) {
                    (view as ImageView).apply {
                        setImageDrawable(icon?.constantState?.newDrawable(resources)?.mutate() ?: icon?.mutate())
                        setColorFilter(color)
                    }
                }
            },
            ui.appearance.modals.anchoredPanel,
            onDismissRequest = {
                if (!closed && !dismissing) {
                    dismissing = true
                    popup?.expanded(false)
                }
            },
            onTerminal = { close() },
        )
        popup = window
        rebind()
        if (closed) return
        anchor.addOnAttachStateChangeListener(attachment)
        anchorObserver = anchor.viewTreeObserver.also { it.addOnGlobalLayoutListener(anchorVisibility) }
        lifecycle = owner
        lifecycle?.addObserver(ownerEvents)
        if (closed) return
        try {
            window.show()
            if (closed || popup !== window || window.parent == null) return
            focusObserver = window.viewTreeObserver.also { it.addOnWindowFocusChangeListener(windowFocus) }
        } catch (failure: Throwable) {
            try { close() } catch (cleanup: Throwable) { failure.addSuppressed(cleanup) }
            throw failure
        }
    }

    /** Called after the Activity has prepared its authoritative visibility and enabled state. */
    fun rebind() {
        if (closed || dismissing) return
        val current = popup ?: return
        val items = visibleItems()
        if (items.isEmpty()) {
            close()
            return
        }
        val colors = anchor.context.reverbUiEnvironment().colors
        current.bindActions(
            items.map { item ->
                val ink = if (item.isEnabled) colors.ink else colors.muted
                NativeMenuAction(
                    label = item.title?.toString().orEmpty(),
                    icon = item.icon,
                    textColor = ink,
                    iconColor = ink,
                    enabled = item.isEnabled,
                ) { admit(item) }
            },
            NativeMenuColors(colors.raised, colors.surfaceContainerHigh, colors.ink, colors.muted, colors.primary),
        )
    }

    private fun admit(boundItem: MenuItem) {
        if (closed || dismissing || !anchor.isAttachedToWindow || !anchor.isShown || popup?.hasWindowFocus() != true) return
        if (lifecycle?.currentState?.isAtLeast(Lifecycle.State.STARTED) == false) return
        val current = menu.findItem(boundItem.itemId)
        if (current !== boundItem || !current.isVisible || !current.isEnabled || current.itemId in excludedIds) return
        close()
        // Existing MenuBuilder callbacks retain camera/permission, draft, send and crypto admission.
        menu.performIdentifierAction(current.itemId, 0)
    }

    override fun close() {
        if (closed) return
        closed = true
        anchor.removeOnAttachStateChangeListener(attachment)
        anchorObserver?.takeIf { it.isAlive }?.removeOnGlobalLayoutListener(anchorVisibility)
        anchorObserver = null
        lifecycle?.removeObserver(ownerEvents)
        lifecycle = null
        focusObserver?.takeIf { it.isAlive }?.removeOnWindowFocusChangeListener(windowFocus)
        focusObserver = null
        val current = popup
        popup = null
        try { current?.close() } finally { scope.cancel() }
    }
}
