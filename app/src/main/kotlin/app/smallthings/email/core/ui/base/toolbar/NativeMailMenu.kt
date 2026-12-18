package app.smallthings.email.legacy.ui.base.toolbar

import android.annotation.SuppressLint
import android.graphics.drawable.Drawable
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewTreeObserver
import android.view.WindowManager
import androidx.appcompat.view.menu.MenuBuilder
import androidx.appcompat.view.menu.MenuItemImpl
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.findViewTreeLifecycleOwner
import app.smallthings.email.core.ui.theme.api.nativeBackIcon
import app.smallthings.email.android.R
import org.smallthingz.ui.AnchoredCommand
import org.smallthingz.ui.AnchoredCommandMenu
import org.smallthingz.ui.CommandSelection

/** Native presentation of the existing framework Menu; it never owns mail commands. */
class NativeMailMenu @JvmOverloads constructor(
    private val anchor: View,
    private val menu: Menu,
    private val excludedIds: Set<Int> = emptySet(),
    initialSubmenu: MenuItem? = null,
) : AutoCloseable {
    private var popup: AnchoredCommandMenu? = null
    private var lifecycle: Lifecycle? = null
    private var anchorObserver: ViewTreeObserver? = null
    private var closed = false
    private val path = mutableListOf<MenuItem>().apply { initialSubmenu?.let(::add) }
    private val rootDepth = path.size
    private var presentedRows: List<MenuRow> = emptyList()
    private var presentedBack: MenuItem? = null
    private var presentedBackTitle: String? = null
    private var backOwner: Any? = null

    // This popup is a direct WindowManager root. Its parent is assigned on registration,
    // before the first traversal attaches it, and cleared when the window is removed.
    val isShowing: Boolean get() = !closed && popup?.parent != null

    private val ownerEvents = LifecycleEventObserver { _, event ->
        if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP || event == Lifecycle.Event.ON_DESTROY) {
            close()
        }
    }
    private val anchorVisibility = ViewTreeObserver.OnGlobalLayoutListener {
        if (!anchor.isShown) close()
    }
    private val attachment = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(view: View) = Unit
        override fun onViewDetachedFromWindow(view: View) = close()
    }

    private fun validPath(): Boolean {
        var parent = menu
        for (item in path) {
            val submenu = item.subMenu ?: return false
            if (!item.isVisible || !item.isEnabled || (0 until parent.size()).none { parent.getItem(it) === item }) return false
            parent = submenu
        }
        return true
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
        val window = AnchoredCommandMenu(anchor, androidx.appcompat.R.attr.isLightTheme, onTerminal = ::close)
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
            if (window.parent == null) close()
        } catch (_: WindowManager.BadTokenException) {
            close()
        } catch (failure: Throwable) {
            try { close() } catch (cleanup: Throwable) { failure.addSuppressed(cleanup) }
            throw failure
        }
    }

    /** Called after the Activity has prepared its authoritative visibility and enabled state. */
    @SuppressLint("RestrictedApi") // AppCompat exposes the exclusive-group flag on the real menu item.
    fun rebind() {
        if (closed) return
        val current = popup ?: return
        if (!validPath()) { close(); return }
        val rows = visibleItems().map { item ->
            val label = item.title?.toString().orEmpty()
            MenuRow(item, label, item.contentDescription?.toString() ?: label,
                item.icon, item.isEnabled, item.isCheckable, item.isChecked)
        }
        if (rows.isEmpty()) {
            close()
            return
        }
        // A submenu opened directly from its toolbar action is the top of this popup.
        // Back is shown only when this popup itself navigated deeper.
        val back = if (path.size > rootDepth) path.last() else null
        val backTitle = back?.title?.toString()
        if (rows == presentedRows && back === presentedBack && backTitle == presentedBackTitle) return
        if (back !== presentedBack) backOwner = back?.let { Any() }
        presentedRows = rows
        presentedBack = back
        presentedBackTitle = backTitle
        val currentBackOwner = backOwner
        current.bindCommands(
            buildList {
                if (back != null && currentBackOwner != null) {
                    add(AnchoredCommand(
                        owner = currentBackOwner,
                        label = backTitle.orEmpty(),
                        icon = anchor.context.nativeBackIcon(),
                        enabled = true,
                        description = anchor.context.getString(androidx.appcompat.R.string.abc_action_bar_up_description),
                    ) {
                        if (!closed && popup?.hasWindowFocus() == true && path.lastOrNull() === back && validPath()) {
                            path.removeAt(path.lastIndex)
                            rebind()
                        }
                    })
                }
                rows.forEach { row ->
                    add(AnchoredCommand(
                        owner = row.item,
                        label = row.label,
                        icon = row.icon,
                        selection = if (row.checkable) CommandSelection(
                            checked = row.checked,
                            exclusive = (row.item as? MenuItemImpl)?.isExclusiveCheckable == true ||
                                row.item.groupId == R.id.native_menu_single_choice,
                        ) else null,
                        destructive = row.item.groupId == R.id.native_menu_destructive,
                        enabled = row.enabled,
                        description = row.description,
                    ) { admit(row.item) })
                }
            },
        )
    }

    @SuppressLint("RestrictedApi") // Use the existing framework action model for exact item identity.
    private fun admit(boundItem: MenuItem) {
        if (closed || !anchor.isAttachedToWindow || !anchor.isShown || popup?.hasWindowFocus() != true) return
        if (lifecycle?.currentState?.isAtLeast(Lifecycle.State.STARTED) == false) return
        if (!validPath()) { close(); return }
        if (!boundItem.isEnabled || visibleItems().none { it === boundItem }) return
        if (boundItem.hasSubMenu()) {
            path.add(boundItem)
            rebind()
            return
        }
        val model = path.lastOrNull()?.subMenu ?: menu
        // Some framework menus have multiple anonymous entries using the same id.
        // AppCompat can dispatch the exact live MenuItem, while generic Menu dispatches by id.
        if (model !is MenuBuilder && model.findItem(boundItem.itemId) !== boundItem) return
        close()
        if (model is MenuBuilder) model.performItemAction(boundItem, 0)
        else model.performIdentifierAction(boundItem.itemId, 0)
    }

    private data class MenuRow(
        val item: MenuItem,
        val label: String,
        val description: String,
        val icon: Drawable?,
        val enabled: Boolean,
        val checkable: Boolean,
        val checked: Boolean,
    )

    override fun close() {
        if (closed) return
        closed = true
        anchor.removeOnAttachStateChangeListener(attachment)
        anchorObserver?.takeIf { it.isAlive }?.removeOnGlobalLayoutListener(anchorVisibility)
        anchorObserver = null
        lifecycle?.removeObserver(ownerEvents)
        lifecycle = null
        val current = popup
        popup = null
        current?.close()
    }
}
