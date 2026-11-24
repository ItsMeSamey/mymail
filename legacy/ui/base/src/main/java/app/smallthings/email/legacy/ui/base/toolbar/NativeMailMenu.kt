package app.smallthings.email.legacy.ui.base.toolbar

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.drawable.Drawable
import android.view.Choreographer
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewTreeObserver
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.ImageView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.findViewTreeLifecycleOwner
import app.smallthings.email.core.ui.theme.api.nativeBackIcon
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import app.smallthings.email.legacy.ui.base.R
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
import smallthingz.ui.text.NativeTypographyRole

/** Native presentation of the existing framework Menu; it never owns mail commands. */
class NativeMailMenu @JvmOverloads constructor(
    private val anchor: View,
    private val menu: Menu,
    private val excludedIds: Set<Int> = emptySet(),
    initialSubmenu: MenuItem? = null,
) : AutoCloseable {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var popup: NativePopupMenu<MenuIcon?>? = null
    private var lifecycle: Lifecycle? = null
    private var focusObserver: ViewTreeObserver? = null
    private var anchorObserver: ViewTreeObserver? = null
    private var closed = false
    private var dismissing = false
    private val path = mutableListOf<MenuItem>().apply { initialSubmenu?.let(::add) }
    private val rootDepth = path.size
    private val ui by lazy(LazyThreadSafetyMode.NONE) { anchor.context.reverbUiEnvironment() }
    private var presentedRows: List<MenuRow> = emptyList()
    private var presentedBack: String? = null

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

    private fun validPath(): Boolean = path.all {
        menu.findItem(it.itemId) === it && it.isVisible && it.isEnabled && it.hasSubMenu()
    }

    private fun visibleItems(): List<MenuItem> = buildList {
        val current = path.lastOrNull()?.subMenu ?: menu
        for (index in 0 until current.size()) {
            val item = current.getItem(index)
            if (item.isVisible && (path.isNotEmpty() || item.itemId !in excludedIds)) add(item)
        }
    }

    fun show() {
        if (closed || popup != null) return
        val owner = anchor.findViewTreeLifecycleOwner()?.lifecycle
        if (!anchor.isAttachedToWindow || !anchor.isShown || !validPath() || visibleItems().isEmpty() ||
            owner?.currentState?.isAtLeast(Lifecycle.State.STARTED) == false
        ) {
            close()
            return
        }
        val colors = NativeMenuColors(
            ui.colors.raised, ui.colors.surfaceContainerHigh, ui.colors.ink, ui.colors.muted, ui.colors.primary,
        )
        val window = NativePopupMenu(
            anchor, ui.textDensity, ui.appearance.typography[NativeTypographyRole.BODY_LARGE], ui.fontResolver,
            colors, NativeVerticalScrollState(), AndroidUiFrameClock(Choreographer.getInstance()), scope,
            object : NativeMenuIcons<MenuIcon?> {
                override val check = MenuIcon(
                    ContextCompat.getDrawable(anchor.context, R.drawable.native_menu_check),
                    checkable = true, checked = true,
                )
                override fun create(context: Context, icon: MenuIcon?, color: Int): View =
                    MenuIconView(context).also { it.bind(icon, color) }
                override fun bind(view: View, icon: MenuIcon?, color: Int) {
                    (view as MenuIconView).bind(icon, color)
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
        } catch (_: WindowManager.BadTokenException) {
            close()
        } catch (failure: Throwable) {
            try { close() } catch (cleanup: Throwable) { failure.addSuppressed(cleanup) }
            throw failure
        }
    }

    /** Called after the Activity has prepared its authoritative visibility and enabled state. */
    fun rebind() {
        if (closed || dismissing) return
        val current = popup ?: return
        if (!validPath()) { close(); return }
        val rows = visibleItems().map { item ->
            MenuRow(item, item.title?.toString().orEmpty(), item.icon, item.isEnabled, item.isCheckable, item.isChecked)
        }
        if (rows.isEmpty()) {
            close()
            return
        }
        // A submenu opened directly from its toolbar action is the top of this popup.
        // Back is shown only when this popup itself navigated deeper.
        val back = if (path.size > rootDepth) path.last().title?.toString().orEmpty() else null
        if (rows == presentedRows && back == presentedBack) return
        presentedRows = rows
        presentedBack = back
        val colors = ui.colors
        current.bindActions(
            buildList {
                if (back != null) {
                    add(NativeMenuAction<MenuIcon?>(
                        label = back,
                        icon = MenuIcon(anchor.context.nativeBackIcon()),
                        textColor = colors.ink, iconColor = colors.ink,
                    ) {
                        if (!closed && !dismissing && popup?.hasWindowFocus() == true && validPath()) {
                            path.removeAt(path.lastIndex)
                            rebind()
                        }
                    })
                }
                rows.forEach { row ->
                    val ink = when {
                        !row.enabled -> colors.muted
                        row.item.groupId == R.id.native_menu_destructive -> colors.error
                        else -> colors.ink
                    }
                    val icon = if (row.checkable && row.checked)
                        ContextCompat.getDrawable(anchor.context, R.drawable.native_menu_check) else row.icon
                    add(NativeMenuAction<MenuIcon?>(
                        label = row.label,
                        icon = MenuIcon(icon, row.checkable, row.checked),
                        textColor = ink,
                        iconColor = if (row.enabled && row.checkable && row.checked) colors.primary else ink,
                        enabled = row.enabled,
                    ) { admit(row.item) })
                }
            },
            NativeMenuColors(colors.raised, colors.surfaceContainerHigh, colors.ink, colors.muted, colors.primary),
        )
    }

    private fun admit(boundItem: MenuItem) {
        if (closed || dismissing || !anchor.isAttachedToWindow || !anchor.isShown || popup?.hasWindowFocus() != true) return
        if (lifecycle?.currentState?.isAtLeast(Lifecycle.State.STARTED) == false) return
        if (!validPath()) { close(); return }
        if (!boundItem.isEnabled || visibleItems().none { it === boundItem }) return
        if (boundItem.hasSubMenu()) {
            path.add(boundItem)
            rebind()
            return
        }
        close()
        // Dispatch only through the authoritative menu; screen owners retain admission and side effects.
        menu.performIdentifierAction(boundItem.itemId, 0)
    }

    private data class MenuRow(
        val item: MenuItem,
        val label: String,
        val icon: Drawable?,
        val enabled: Boolean,
        val checkable: Boolean,
        val checked: Boolean,
    )

    private data class MenuIcon(val drawable: Drawable?, val checkable: Boolean = false, val checked: Boolean = false)

    /**
     * NativeMenuIcons owns the row's icon. The pinned native menu places it directly in its
     * accessible row; attach a delegate there to supply framework MenuItem checked semantics.
     * The native row still owns click admission, focus, enabled state and input cancellation.
     */
    // Native menu icon payload; its row owns palette, input and checked semantics.
    @SuppressLint("AppCompatCustomView")
    private class MenuIconView(context: Context) : ImageView(context) {
        private var bound: MenuIcon? = null
        private val semantics = object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.isCheckable = bound?.checkable == true
                info.isChecked = bound?.checkable == true && bound?.checked == true
                if (bound?.checkable == true) info.className = "android.widget.CheckBox"
            }
        }

        init { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }

        fun bind(icon: MenuIcon?, color: Int) {
            bound = icon
            setImageDrawable(icon?.drawable?.let { it.constantState?.newDrawable(resources)?.mutate() ?: it.mutate() })
            setColorFilter(color)
            (parent as? View)?.accessibilityDelegate = semantics
        }

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            (parent as? View)?.accessibilityDelegate = semantics
        }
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
