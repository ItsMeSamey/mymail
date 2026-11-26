package app.smallthings.email.feature.navigation.drawer.dropdown.ui

import smallthingz.ui.components.NativeForeground
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.InsetDrawable
import android.os.Bundle
import android.os.Parcelable
import android.util.SparseArray
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.findViewTreeLifecycleOwner
import app.smallthings.email.compat.core.ui.legacy.designsystem.atom.icon.Icons
import app.smallthings.email.compat.legacy.ui.folder.FolderNameFormatter
import app.smallthings.email.core.ui.theme.api.nativeColorScheme
import app.smallthings.email.core.ui.theme.api.nativeHarmonize
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.avatar.Avatar
import app.smallthings.email.feature.account.avatar.ui.Avatar as NativeAvatar
import app.smallthings.email.feature.account.avatar.ui.AvatarColors
import app.smallthings.email.feature.account.avatar.ui.AvatarSize
import app.smallthings.email.feature.account.avatar.ui.accountAvatarIconTint
import app.smallthings.email.feature.mail.folder.FolderRole
import app.smallthings.email.feature.navigation.drawer.dropdown.R
import app.smallthings.email.feature.navigation.drawer.api.R as DrawerApiR
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.DisplayAccount
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.DisplayFolder
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.DisplayTreeFolder
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.MailDisplayAccount
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.MailDisplayFolder
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.PLACEHOLDER_FOLDER_ID_PREFIX
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.UnifiedDisplayAccount
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.UnifiedDisplayFolder
import app.smallthings.email.feature.navigation.drawer.dropdown.ui.common.labelForCount
import smallthingz.ui.components.NativeText
import smallthingz.ui.components.NativeTextRole
import smallthingz.ui.components.NativeTextStyle
import kotlinx.coroutines.CoroutineScope
import smallthingz.ui.MotionDurationScale
import smallthingz.ui.animation.view.AttachedFrameLoop
import smallthingz.ui.components.NativeModalWindowRuntime
import smallthingz.ui.controls.ControlStyle
import kotlin.math.ceil
import kotlin.math.roundToInt

/** Native rendering of the existing drawer state; all mailbox operations remain in DrawerViewModel. */
internal class NativeDrawerView(context: Context, private val dispatch: (DrawerContract.Event) -> Unit) : LinearLayout(context) {
    private val colors = context.nativeColorScheme()
    private val palette = colors.pageControls.copy(
        surface = colors.surfaceContainerLow,
        selection = colors.secondaryContainer,
    )
    private val selectedPalette = palette.copy(
        content = colors.onSecondaryContainer,
        muted = colors.onSecondaryContainer,
    )
    private val controls = ControlStyle(context, palette)
    private val drawerGutter = dp(12)
    private val header = LinearLayout(context).apply {
        orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        setPaddingRelative(dp(24), dp(8), dp(16), dp(8))
        background = controls.background(radius = 0)
        isFocusable = true
        setOnClickListener {
            if (headerPane?.let(::acceptsHeaderAction) == true) dispatch(DrawerContract.Event.OnAccountSelectorClick)
        }
    }
    private val headerBody = FrameLayout(context)
    private var headerPane: HeaderPane? = null
    private var headerAccountId: String? = null
    private var headerSelection: Boolean? = null
    private val headerMotion = NativeDrawerHeaderMotion(headerBody)
    private val expandIcon = icon(Icons.Outlined.ExpandMore)
    private val expandMotion = NativeDrawerChevronMotion(expandIcon)

    private var nativeMotionRuntime: NativeModalWindowRuntime? = null
    private var nativeMotionVisible = false
    private val folderHeightPayload = Any()
    private var folderHierarchyRestored = true
    private var savedPickerScroll: Bundle? = null
    private var pendingSavedFolderAnchor: SavedFolderAnchor? = null

    private fun canAnimateNativeRows(): Boolean = canAnimateDrawer()

    private fun nativeMotionScope(): CoroutineScope? = nativeMotionRuntime?.scope

    private fun updateNativeMotionAdmission() {
        val runtime = nativeMotionRuntime ?: return
        val admitted = canAnimateNativeRows()
        runtime.setStarted(admitted)
        rows.setFolderMotionAdmitted(admitted)
        if (!admitted) finishMotions()
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        nativeMotionVisible = isVisible
        updateNativeMotionAdmission()
    }

    private inner class ContentPane : LinearLayout(context) {
        var retired = false
            private set
        val rows = DrawerAdapter()
        val list = RecyclerView(context).apply {
            id = DrawerApiR.id.navigation_drawer_native_list
            // The two panes share a view ID but their adapters have different identities.
            isSaveFromParentEnabled = false
            layoutManager = LinearLayoutManager(context)
            adapter = rows
            clipToPadding = false
            setPadding(0, dp(8), 0, dp(8))
            // The enclosing account/folder scene owns the vertical selector transition.
            // Folder-subtree expansion motion is separate from this scene owner.
            itemAnimator = null
        }
        val footer = LinearLayout(context)
        var footerState: FooterState? = null
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            if (!retired) rows.resize(MeasureSpec.getSize(widthMeasureSpec))
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }
        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            rows.attachFolderMotion(nativeMotionScope())
        }
        override fun onDetachedFromWindow() {
            rows.detachFolderMotion()
            rows.finishMotions()
            super.onDetachedFromWindow()
        }
        init {
            orientation = VERTICAL
            background = NativeForeground.foregroundBackground(palette, palette.surface)
            addView(list, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
            addView(divider())
            addView(footer, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
        fun retire() {
            if (retired) return
            retired = true
            rows.retireFolderMotion()
            val now = android.os.SystemClock.uptimeMillis()
            val cancel = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, 0f, 0f, 0)
            try { super.dispatchTouchEvent(cancel) } finally { cancel.recycle() }
            list.id = View.NO_ID
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            descendantFocusability = FOCUS_BLOCK_DESCENDANTS
            clearFocus()
            cancelPendingInputEvents()
        }
        override fun dispatchTouchEvent(event: MotionEvent): Boolean = if (retired) true else super.dispatchTouchEvent(event)
        override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean =
            if (retired) true else super.dispatchGenericMotionEvent(event)
        override fun dispatchKeyEvent(event: KeyEvent): Boolean = if (retired) true else super.dispatchKeyEvent(event)
    }
    private val contentHost = FrameLayout(context)
    private var contentPane = ContentPane()
    private val rows get() = contentPane.rows
    private val list get() = contentPane.list
    private val footer get() = contentPane.footer
    private val contentMotion = NativeDrawerContentMotion(contentHost)
    private var hasRendered = false
    private var motionLifecycle: LifecycleOwner? = null
    private val motionObserver = LifecycleEventObserver { _, event ->
        if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP ||
            event == Lifecycle.Event.ON_DESTROY) finishMotions()
        updateNativeMotionAdmission()
    }
    private var state = DrawerContract.State()
    private val expandedFolders = mutableMapOf<String, Boolean>()
    private var displayedAccount: String? = null
    private var expandByDefault = false
    private val folderNames = FolderNameFormatter(resources)

    init {
        id = DrawerApiR.id.navigation_drawer_native_content
        orientation = VERTICAL
        background = NativeForeground.foregroundBackground(palette, palette.surface)
        header.minimumHeight = dp(80)
        header.addView(headerBody, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        header.addView(expandIcon, LayoutParams(dp(24), dp(24)))
        headerBody.addOnLayoutChangeListener { _, left, _, right, _, oldLeft, _, oldRight, _ ->
            if (right - left != oldRight - oldLeft) headerMotion.finish()
        }
        addView(header, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(divider())
        contentHost.addView(contentPane, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(contentHost, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        // Header content may grow or shrink as the selector changes. Only a new drawer viewport
        // invalidates the scene transition; an internal reflow must not settle its chevron.
        addOnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
            if (right - left != oldRight - oldLeft || bottom - top != oldBottom - oldTop) finishMotions()
        }
        ViewCompat.setOnApplyWindowInsetsListener(this) { view, insets ->
            val safe = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            view.setPadding(safe.left, safe.top, safe.right, safe.bottom)
            insets
        }
    }

    fun render(next: DrawerContract.State) {
        if (hasRendered && next == state) return
        val previous = state
        val selectorChanged = hasRendered && state.showAccountSelection != next.showAccountSelection
        val animateFolderRefresh = hasRendered && !selectorChanged && !next.showAccountSelection &&
            state.selectedAccountId != null && state.selectedAccountId == next.selectedAccountId &&
            rows.hasFolderRows() && canAnimateNativeRows()
        if (selectorChanged && next.showAccountSelection) {
            pendingSavedFolderAnchor = pendingSavedFolderAnchor ?: rows.captureBoundFolderAnchor()
        }
        pendingSavedFolderAnchor?.let { saved ->
            if (next.accounts.isNotEmpty() && next.selectedAccountId != null &&
                next.selectedAccountId.toString() != saved.account) pendingSavedFolderAnchor = null
        }
        val previousPane = contentPane
        val previousOffset = previousPane.translationY
        if (selectorChanged) {
            contentMotion.finish()
            previousPane.retire()
            contentPane = ContentPane()
            contentHost.addView(contentPane, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        }
        val accountKey = next.selectedAccountId?.toString()
        // Initial asynchronous loading must not erase state restored for this account.
        val folderScopeChanged = next.accounts.isNotEmpty() && accountKey != null &&
            (accountKey != displayedAccount || next.config.expandAllFolder != expandByDefault)
        if (folderScopeChanged) {
            expandedFolders.clear()
            displayedAccount = accountKey
            expandByDefault = next.config.expandAllFolder
        }
        state = next
        renderHeader()
        val rowsChanged = if (next.showAccountSelection) {
            previous.accounts != next.accounts || previous.selectedAccountId != next.selectedAccountId
        } else {
            previous.rootFolder != next.rootFolder || previous.selectedFolderId != next.selectedFolderId || folderScopeChanged
        }
        if (!hasRendered || selectorChanged || rowsChanged || previous.config.showStarredCount != next.config.showStarredCount) {
            renderRows(animateFolders = animateFolderRefresh)
        }
        if (previous.showAccountSelection && !next.showAccountSelection) savedPickerScroll = null
        restorePickerScroll()
        renderFooter()
        if (selectorChanged) {
            contentMotion.start(previousPane, contentPane, opening = next.showAccountSelection,
                startOffset = previousOffset, animate = canAnimateDrawer())
        }
        hasRendered = true
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        motionLifecycle = findViewTreeLifecycleOwner()
        motionLifecycle?.lifecycle?.addObserver(motionObserver)
        nativeMotionRuntime = NativeModalWindowRuntime(context)
        updateNativeMotionAdmission()
    }

    override fun onDetachedFromWindow() {
        nativeMotionRuntime?.setStarted(false)
        finishMotions()
        rows.detachFolderMotion()
        nativeMotionRuntime?.close()
        nativeMotionRuntime = null
        motionLifecycle?.lifecycle?.removeObserver(motionObserver)
        motionLifecycle = null
        super.onDetachedFromWindow()
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (!hasWindowFocus) finishMotions()
        updateNativeMotionAdmission()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility != VISIBLE) finishMotions()
        updateNativeMotionAdmission()
    }

    private fun acceptsContentAction(view: View): Boolean {
        if (!isAttachedToWindow || !hasWindowFocus() || contentPane.retired) return false
        var current: View? = view
        while (current != null && current !== contentPane) current = current.parent as? View
        return current === contentPane &&
            (motionLifecycle?.lifecycle?.currentState?.isAtLeast(Lifecycle.State.STARTED) != false)
    }

    override fun onSaveInstanceState(): Parcelable = Bundle().apply {
        val anchor = pendingSavedFolderAnchor ?: if (!state.showAccountSelection) rows.captureBoundFolderAnchor() else null
        val picker = savedPickerScroll ?: if (state.showAccountSelection && state.accounts.isNotEmpty()) Bundle().apply {
            putStringArrayList("ids", ArrayList(state.accounts.map { it.id.toString() }))
            putParcelable("layout", list.layoutManager?.onSaveInstanceState())
        } else null
        putBundle("pickerScroll", picker)
        finishMotions()
        anchor?.let { putBundle("folderScrollAnchor", it.bundle()) }
        putParcelable("super", super.onSaveInstanceState())
        putString("account", displayedAccount)
        putBoolean("expandDefault", expandByDefault)
        putStringArrayList("folders", ArrayList(expandedFolders.keys))
        putBooleanArray("expanded", expandedFolders.values.toBooleanArray())
    }

    override fun dispatchRestoreInstanceState(container: SparseArray<Parcelable>) {
        super.dispatchRestoreInstanceState(container)
        folderHierarchyRestored = true
        rows.restoreSavedFolderAnchor()
        restorePickerScroll()
    }

    @Suppress("DEPRECATION")
    private fun restorePickerScroll() {
        val saved = savedPickerScroll ?: return
        if (!folderHierarchyRestored || !state.showAccountSelection || state.accounts.isEmpty()) return
        savedPickerScroll = null
        if (saved.getStringArrayList("ids") == state.accounts.map { it.id.toString() }) {
            list.layoutManager?.onRestoreInstanceState(saved.getParcelable<Parcelable>("layout"))
        }
    }

    @Suppress("DEPRECATION")
    override fun onRestoreInstanceState(savedState: Parcelable?) {
        pendingSavedFolderAnchor = null
        savedPickerScroll = null
        folderHierarchyRestored = false
        finishMotions()
        if (savedState !is Bundle) {
            super.onRestoreInstanceState(savedState)
            return
        }
        super.onRestoreInstanceState(savedState.getParcelable<Parcelable>("super"))
        pendingSavedFolderAnchor = readSavedFolderAnchor(savedState.getBundle("folderScrollAnchor"))
        savedPickerScroll = savedState.getBundle("pickerScroll")
        displayedAccount = savedState.getString("account")
        expandByDefault = savedState.getBoolean("expandDefault")
        expandedFolders.clear()
        val folders = savedState.getStringArrayList("folders").orEmpty()
        val expanded = savedState.getBooleanArray("expanded") ?: BooleanArray(0)
        folders.forEachIndexed { index, folder ->
            if (index < expanded.size) expandedFolders[folder] = expanded[index]
        }
        // Account routing can complete before Android restores the view hierarchy.
        if (state.accounts.isNotEmpty() && state.selectedAccountId != null &&
            (state.selectedAccountId?.toString() != displayedAccount || state.config.expandAllFolder != expandByDefault)
        ) {
            expandedFolders.clear()
            displayedAccount = state.selectedAccountId?.toString()
            expandByDefault = state.config.expandAllFolder
        }
        renderRows()
    }

    private inner class HeaderPane : LinearLayout(context) {
        var retired = false
            private set
        private var boundAccount: DisplayAccount? = null
        private var presentation: HeaderPresentation? = null
        init { orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        fun bind(account: DisplayAccount, selection: Boolean) {
            boundAccount = account
            val mail = account as? MailDisplayAccount
            val next = if (selection) {
                HeaderPresentation(context.getString(R.string.navigation_drawer_dropdown_avount_view_selection_title))
            } else {
                HeaderPresentation(
                    accountName(account),
                    mail?.let { if (it.email != it.name) it.email else null },
                    mail?.avatar,
                    mail?.color,
                )
            }
            if (presentation == next) return
            presentation = next
            removeAllViews()
            if (!selection) addView(avatar(account, harmonize = true).apply {
                setOnClickListener {
                    if (acceptsHeaderAction(this)) boundAccount?.let { dispatch(DrawerContract.Event.OnAccountViewClick(it)) }
                }
            }, LayoutParams(dp(48), dp(48)).apply { marginEnd = dp(16) })
            val labels = LinearLayout(context).apply { orientation = VERTICAL; gravity = Gravity.CENTER_VERTICAL }
            labels.addView(text(next.title, 16f, 700, 24f).apply { maxLines = 2 })
            next.subtitle?.let {
                labels.addView(text(it, 14f, 400, 20f, muted = true).apply { maxLines = 1 })
            }
            addView(labels, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        }
        fun retire() {
            if (retired) return
            retired = true
            val now = android.os.SystemClock.uptimeMillis()
            val cancel = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, 0f, 0f, 0)
            try { super.dispatchTouchEvent(cancel) } finally { cancel.recycle() }
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            descendantFocusability = FOCUS_BLOCK_DESCENDANTS
            clearFocus()
            cancelPendingInputEvents()
        }
        override fun dispatchTouchEvent(event: MotionEvent): Boolean = if (retired) true else super.dispatchTouchEvent(event)
        override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean =
            if (retired) true else super.dispatchGenericMotionEvent(event)
        override fun dispatchKeyEvent(event: KeyEvent): Boolean = if (retired) true else super.dispatchKeyEvent(event)
    }

    private data class HeaderPresentation(
        val title: String,
        val subtitle: String? = null,
        val avatar: Avatar? = null,
        val color: Int? = null,
    )

    private fun canAnimateDrawer(): Boolean = nativeMotionVisible && isShown && windowVisibility == VISIBLE &&
        isAttachedToWindow && hasWindowFocus() &&
        (motionLifecycle?.lifecycle?.currentState?.isAtLeast(Lifecycle.State.RESUMED) != false)

    private fun acceptsHeaderAction(view: View): Boolean {
        val pane = headerPane ?: return false
        if (!isAttachedToWindow || !hasWindowFocus() || pane.retired ||
            motionLifecycle?.lifecycle?.currentState?.isAtLeast(Lifecycle.State.STARTED) == false) return false
        var current: View? = view
        while (current != null && current !== pane) current = current.parent as? View
        return current === pane
    }

    private fun finishMotions() {
        contentMotion.finish()
        headerMotion.finish()
        expandMotion.finish()
        rows.finishMotions()
    }

    private fun renderHeader() {
        val account = state.accounts.firstOrNull { it.id == state.selectedAccountId }
        val selection = state.showAccountSelection
        if (account == null) {
            headerMotion.finish()
            headerPane?.retire()
            headerBody.removeAllViews()
            headerPane = null
            headerAccountId = null
            headerSelection = null
            expandMotion.bind(selection, animate = false)
            header.visibility = GONE
            return
        }
        header.visibility = VISIBLE
        val accountId = account.id.toString()
        val prior = headerPane
        if (prior != null && headerAccountId == accountId && headerSelection == selection) {
            // Content updates retain the active scene and its in-flight pose.
            prior.bind(account, selection)
        } else {
            val pose = prior?.let(headerMotion::capture)
            headerMotion.finish()
            prior?.retire()
            val next = HeaderPane().apply { bind(account, selection) }
            headerPane = next
            headerBody.addView(next, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER_VERTICAL))
            // Changing the actual account also animates when selector dismissal and selection coalesce.
            if (prior != null && pose != null && !selection &&
                headerAccountId != accountId) {
                headerMotion.start(prior, next, pose, animate = canAnimateDrawer())
            } else {
                prior?.let(headerBody::removeView)
            }
        }
        expandMotion.bind(selection, animate = headerSelection != null && canAnimateDrawer())
        headerAccountId = accountId
        headerSelection = selection
    }

    private fun renderRows(animateFolders: Boolean = false) {
        val next = mutableListOf<DrawerRow>()
        val showStarredCount = state.config.showStarredCount
        if (state.showAccountSelection) {
            state.accounts.forEach { account ->
                next += DrawerRow(
                    key = "account:" + account.id, label = accountName(account),
                    secondary = (account as? MailDisplayAccount)?.let { if (it.email != it.name) it.email else null },
                    account = account, selected = account.id == state.selectedAccountId,
                    unread = account.unreadMessageCount,
                    starred = if (showStarredCount) account.starredMessageCount else 0,
                    error = account.hasError,
                    action = { dispatch(DrawerContract.Event.OnAccountClick(account)) },
                )
            }
        } else {
            fun append(node: DisplayTreeFolder, depth: Int, prefix: String?) {
                val folder = node.displayFolder ?: return
                val expanded = expandedFolders[folder.folderId] ?: expandByDefault
                val name = when (folder) {
                    is MailDisplayFolder -> folderNames.displayName(folder.folder)
                        .removePrefix((prefix ?: "") + folder.pathDelimiter)
                    is UnifiedDisplayFolder -> context.getString(unifiedName(folder.role))
                    else -> node.displayName.orEmpty()
                }
                val toggle = { expandedFolders[folder.folderId] = !expanded; renderRows(animateFolders = true) }
                next += DrawerRow(
                    key = folder.folderId, label = name, depth = depth, icon = folderIcon(folder),
                    selected = folder.folderId == state.selectedFolderId,
                    unread = if (expanded) folder.unreadMessageCount else node.totalUnreadCount,
                    starred = when {
                        !showStarredCount -> 0
                        expanded -> folder.starredMessageCount
                        else -> node.totalStarredCount
                    },
                    expanded = if (node.children.isNotEmpty()) expanded else null,
                    expand = toggle,
                    action = {
                        if (folder is MailDisplayFolder && folder.isPlaceholder) toggle()
                        else dispatch(DrawerContract.Event.OnFolderClick(folder))
                    },
                )
                if (expanded) node.children.forEach { append(it, depth + 1, (folder as? MailDisplayFolder)?.folder?.name) }
            }
            state.rootFolder.children.forEach { append(it, 0, null) }
        }
        rows.submit(next, animateFolders)
    }

    private fun renderFooter() {
        val compact = resources.configuration.let {
            (it.screenWidthDp > it.screenHeightDp && it.screenHeightDp < 480) || it.screenWidthDp < 300 || it.screenHeightDp < 300
        }
        val selected = state.accounts.firstOrNull { it.id == state.selectedAccountId }
        val unified = selected is UnifiedDisplayAccount
        val manageAccount = (selected as? MailDisplayAccount)?.id?.takeUnless { state.showAccountSelection }
        val next = FooterState(compact, state.showAccountSelection, unified, state.isLoading, manageAccount)
        if (contentPane.footerState == next) return
        contentPane.footerState = next
        footer.removeAllViews()
        footer.orientation = if (compact) HORIZONTAL else VERTICAL
        footer.setPadding(0, dp(if (compact) 16 else 8), 0, dp(if (compact) 16 else 8))
        fun action(label: Int, image: Int, loading: Boolean = false, event: DrawerContract.Event) {
            val row = LinearLayout(context).apply {
                orientation = HORIZONTAL; gravity = if (compact) Gravity.CENTER else Gravity.CENTER_VERTICAL
                minimumHeight = dp(48)
                if (!compact) setPaddingRelative(dp(28), 0, dp(24), 0)
                background = controls.background(radius = 18)
                contentDescription = context.getString(label)
                isEnabled = !loading
                setOnClickListener { if (acceptsContentAction(this)) dispatch(event) }
            }
            row.addView(if (loading) ProgressBar(context).apply {
                indeterminateTintList = ColorStateList.valueOf(palette.muted)
            } else icon(image), LayoutParams(dp(24), dp(24)))
            if (!compact) row.addView(text(context.getString(label), 14f, 500, 20f),
                LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(16) })
            footer.addView(row, if (compact) LayoutParams(0, dp(48), 1f) else LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
        if (state.showAccountSelection || unified) {
            action(R.string.navigation_drawer_dropdown_action_sync_all_accounts, Icons.Outlined.Sync, state.isLoading,
                DrawerContract.Event.OnSyncAllAccounts)
        } else {
            action(R.string.navigation_drawer_dropdown_action_sync_account, Icons.Outlined.Sync, state.isLoading,
                DrawerContract.Event.OnSyncAccount)
        }
        if (manageAccount != null) action(R.string.navigation_drawer_dropdown_action_manage_folders, Icons.Outlined.Folder,
            event = DrawerContract.Event.OnManageFoldersClick(manageAccount))
        if (state.showAccountSelection) action(R.string.navigation_drawer_dropdown_action_add_account, Icons.Outlined.Add,
            event = DrawerContract.Event.OnAddAccountClick)
        action(R.string.navigation_drawer_dropdown_action_settings, Icons.Outlined.Settings,
            event = DrawerContract.Event.OnSettingsClick)
    }

    private data class FooterState(
        val compact: Boolean,
        val selectingAccount: Boolean,
        val unified: Boolean,
        val loading: Boolean,
        val manageAccount: AccountId?,
    )

    private data class DrawerRow(
        val key: String, val label: String, val secondary: String? = null, val account: DisplayAccount? = null,
        val icon: Int = 0, val depth: Int = 0, val selected: Boolean = false, val unread: Int = 0, val starred: Int = 0,
        val error: Boolean = false, val expanded: Boolean? = null, val expand: (() -> Unit)? = null, val action: () -> Unit,
    )
    private class SavedFolderAnchor(
        val identity: NativeDrawerFolderProjection.Identity,
        val offset: Int,
        val ancestors: List<String>,
        val account: String,
    ) {
        fun bundle() = Bundle().apply {
            putString("key", identity.key)
            putBoolean("spacer", identity.spacer)
            putInt("offset", offset)
            putStringArrayList("ancestors", ArrayList(ancestors))
            putString("account", account)
        }
    }

    private fun readSavedFolderAnchor(value: Bundle?): SavedFolderAnchor? {
        val key = value?.getString("key") ?: return null
        val account = value.getString("account") ?: return null
        return SavedFolderAnchor(
            NativeDrawerFolderProjection.Identity(key, value.getBoolean("spacer")),
            value.getInt("offset"), value.getStringArrayList("ancestors").orEmpty().toList(), account,
        )
    }

    private data class FolderAnchor(
        val identity: NativeDrawerFolderProjection.Identity,
        val scrollEpoch: Long,
        val ancestors: List<String>,
    )

    private data class RowSize(
        val height: Int, val start: Int, val end: Int, val iconGap: Int, val badgeBelow: Boolean, val gutter: Int,
    )
    private data class MeasuredRow(val item: DrawerRow, val size: RowSize)

    private fun DrawerRow.sameGeometry(other: DrawerRow) =
        label == other.label && secondary == other.secondary && (account == null) == (other.account == null) &&
            depth == other.depth && unread == other.unread && starred == other.starred && error == other.error &&
            (expanded == null) == (other.expanded == null)

    /** Use the same label metrics as the bound row before the folder animation allocates its height. */
    private inner class RowMeasurements {
        private val accountTitle = probe(16f, 700, 24f).apply { maxLines = 2 }
        private val folderTitle = probe(14f, 500, 20f).apply { maxLines = 2 }
        private val subtitle = probe(14f, 400, 20f).apply { maxLines = 1 }
        private val unread = probe(14f, 500, 20f)
        private val starred = probe(12f, 500, 16f)
        private val unbounded = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)

        private fun probe(size: Float, weight: Int, line: Float) = text("", size, weight, line).apply {
            // TextView consults layoutParams when setText replaces a previously measured layout.
            layoutParams = ViewGroup.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
        }

        fun measure(item: DrawerRow, outerWidth: Int): RowSize {
            // Reserve the capsule edges before assigning room to the count, text and folder indent.
            // On especially narrow panes the inset scales down with the viewport.
            val gutter = minOf(drawerGutter, outerWidth / 16)
            val width = outerWidth - 2 * gutter
            val account = item.account != null
            val iconSize = dp(if (account) 48 else 24)
            val expander = if (item.expanded != null) dp(48) else 0
            val badge = if (item.error) dp(24) else {
                val star = if (item.starred > 0) dp(28) + countWidth(starred, item.starred) else 0
                star + countWidth(unread, item.unread)
            }
            val titleCapacity = (width - iconSize - expander).coerceAtLeast(0)
            val minimumLabel = (width / 3).coerceIn(dp(64), dp(88)).coerceAtMost(titleCapacity)
            val badgeBelow = badge > 0 && titleCapacity - badge < minimumLabel
            val available = (titleCapacity - if (badgeBelow) 0 else badge).coerceAtLeast(0)
            // Leave a readable label before spending spare width on indentation and outer gutters.
            val spare = minOf(available - minimumLabel, if (badgeBelow) width - badge else width).coerceAtLeast(0)
            val gap = minOf(dp(16), spare / 3)
            val padding = dp(28) - gutter
            val side = minOf(padding, (spare - gap) / 2)
            val start = minOf(padding + dp(16) * item.depth, spare - side - gap)
            val textWidth = MeasureSpec.makeMeasureSpec((available - gap - side - start).coerceAtLeast(1), MeasureSpec.EXACTLY)
            val title = if (account) accountTitle else folderTitle
            title.text = item.label
            title.measure(textWidth, unbounded)
            val detailHeight = item.secondary?.let {
                subtitle.text = it
                subtitle.measure(textWidth, unbounded)
                subtitle.measuredHeight
            } ?: 0
            val badgeHeight = when {
                !badgeBelow -> 0
                item.error -> dp(24)
                else -> maxOf(if (item.unread > 0) unread.measuredHeight else 0,
                    if (item.starred > 0) maxOf(dp(16), starred.measuredHeight) else 0)
            }
            val titleBand = maxOf(iconSize, expander, title.measuredHeight + detailHeight)
            return RowSize(maxOf(dp(if (account) 64 else 56), titleBand + badgeHeight),
                start + gutter, side + gutter, gap, badgeBelow, gutter)
        }

        private fun countWidth(probe: NativeText, count: Int): Int {
            if (count <= 0) return 0
            probe.text = labelForCount(count, resources)
            probe.measure(unbounded, unbounded)
            return probe.measuredWidth
        }
    }

    private val rowMeasurements by lazy { RowMeasurements() }

    private inner class DrawerAdapter : RecyclerView.Adapter<RowHolder>() {
        private var rowWidth = dp(320)
        private var measuredWidth = 0

        fun resize(width: Int) {
            if (width <= 0 || width == rowWidth) return
            rowWidth = width
            if (items.isNotEmpty()) submit(items.values.toList())
        }

        private var items = emptyMap<String, DrawerRow>()
        private var boundItems = emptyMap<String, MeasuredRow>()
        private var pendingRows: List<DrawerRow>? = null
        private var pendingAnimate = false
        private var publishing = false
        private var finishQueued = false
        private var drainPosted = false
        private var drainEpoch = 0L
        private val projection = NativeDrawerFolderProjection()
        private var recycler: RecyclerView? = null
        private var folderScope: CoroutineScope? = null
        private var folderFrames: AttachedFrameLoop? = null
        private val syntheticRowIds = mutableMapOf<NativeDrawerFolderProjection.Identity, Long>()
        private var nextSyntheticRowId = 1L shl 33
        private var scrollEpoch = 0L
        private val scrollObserver = object : RecyclerView.OnScrollListener() {
            override fun onScrolled(view: RecyclerView, dx: Int, dy: Int) {
                if (dx != 0 || dy != 0) scrollEpoch++
            }
            override fun onScrollStateChanged(view: RecyclerView, newState: Int) {
                scrollEpoch++
                if (newState != RecyclerView.SCROLL_STATE_IDLE && !state.showAccountSelection && rows === this@DrawerAdapter) {
                    pendingSavedFolderAnchor = null
                }
            }
        }
        private val attachedHolders = mutableSetOf<RowHolder>()

        fun attachFolderMotion(scope: CoroutineScope?) {
            if (scope !== folderScope) {
                folderFrames?.close()
                folderScope = scope
                folderFrames = scope?.let {
                    AttachedFrameLoop(it, { projection.running }) { time, scale ->
                        val view = recycler
                        if (view == null || contentPane.rows !== this || !canAnimateNativeRows() || !view.isShown) {
                            finishFolderMotion()
                        } else if (!view.isComputingLayout && !publishing && pendingRows == null && !finishQueued) {
                            val anchor = captureFolderAnchor()
                            val previous = projection.frame
                            projection.sample(time, scale)
                            publishFrame(previous, anchor)
                        }
                    }
                }
            }
            setFolderMotionAdmitted(canAnimateNativeRows() && recycler?.isShown == true)
        }

        fun retireFolderMotion() {
            // The vertical selector exit keeps this pane's last presented geometry.
            pendingRows = null
            finishQueued = false
            folderFrames?.close()
            folderFrames = null
            folderScope = null
        }

        fun detachFolderMotion() {
            folderFrames?.close()
            folderFrames = null
            folderScope = null
            finishFolderMotion()
        }

        fun setFolderMotionAdmitted(admitted: Boolean) {
            if (admitted) folderFrames?.attached() else {
                folderFrames?.detached()
                finishFolderMotion()
            }
        }

        fun finishFolderMotion() {
            if (!projection.running) return
            finishQueued = true
            drainUpdates()
        }

        private fun scheduleDrain() {
            val view = recycler ?: return
            if (drainPosted) return
            drainPosted = true
            val epoch = ++drainEpoch
            view.post {
                if (epoch == drainEpoch) {
                    drainPosted = false
                    if (recycler === view) drainUpdates()
                }
            }
        }

        private fun drainUpdates() {
            val view = recycler ?: return
            if (publishing || view.isComputingLayout) {
                scheduleDrain()
                return
            }
            val next = pendingRows
            if (next != null) {
                val animate = pendingAnimate
                pendingRows = null
                applyRows(next, animate)
            } else if (finishQueued) {
                finishQueued = false
                val before = projection.frame
                val anchor = captureFolderAnchor()
                projection.finish()
                publishFrame(before, anchor)
            } else restoreSavedFolderAnchor()
        }

        private fun afterPublication() {
            if (pendingRows != null || finishQueued) { scheduleDrain(); return }
            restoreSavedFolderAnchor()
            if (pendingRows != null || finishQueued) scheduleDrain() else folderFrames?.schedule()
        }

        fun finishMotions() {
            finishFolderMotion()
            attachedHolders.toList().forEach { it.finishMotion() }
        }

        override fun onAttachedToRecyclerView(recyclerView: RecyclerView) {
            super.onAttachedToRecyclerView(recyclerView)
            recycler = recyclerView
            recyclerView.addOnScrollListener(scrollObserver)
            drainUpdates()
        }

        override fun onViewAttachedToWindow(holder: RowHolder) {
            super.onViewAttachedToWindow(holder)
            attachedHolders += holder
            holder.startMotion()
        }
        override fun onViewDetachedFromWindow(holder: RowHolder) {
            holder.detachMotion()
            attachedHolders -= holder
            super.onViewDetachedFromWindow(holder)
        }
        override fun onViewRecycled(holder: RowHolder) {
            holder.recycle()
            attachedHolders -= holder
            super.onViewRecycled(holder)
        }
        override fun onDetachedFromRecyclerView(recyclerView: RecyclerView) {
            detachFolderMotion()
            finishMotions()
            attachedHolders.clear()
            recyclerView.removeOnScrollListener(scrollObserver)
            drainEpoch++
            drainPosted = false
            recycler = null
            super.onDetachedFromRecyclerView(recyclerView)
        }
        init {
            setHasStableIds(true)
            stateRestorationPolicy = RecyclerView.Adapter.StateRestorationPolicy.PREVENT_WHEN_EMPTY
        }

        fun submit(next: List<DrawerRow>, animateFolders: Boolean = false) {
            // Revoke removed logical actions synchronously, even when layout/publication must wait.
            items = next.associateBy { it.key }
            pendingRows = next
            pendingAnimate = animateFolders
            attachedHolders.toList().forEach { it.refreshGeometry() }
            drainUpdates()
        }

        private fun applyRows(next: List<DrawerRow>, animateFolders: Boolean) {
            val anchor = captureFolderAnchor()
            publishing = true
            try {
                boundItems = next.associate { row ->
                    val old = boundItems[row.key]
                    val size = if (measuredWidth == rowWidth && old != null && old.item.sameGeometry(row)) {
                        old.size
                    } else rowMeasurements.measure(row, rowWidth)
                    row.key to MeasuredRow(row, size)
                }
                measuredWidth = rowWidth
                projection.update(
                    boundItems.values.map { NativeDrawerFolderProjection.Entry(it.item.key, it.item.depth, it.size.height) },
                    animate = animateFolders && canAnimateNativeRows() && recycler?.isShown == true,
                    scale = folderScope?.coroutineContext?.get(MotionDurationScale)?.scaleFactor ?: 1f,
                )
                if (!canAnimateNativeRows()) projection.finish()
                attachedHolders.toList().forEach { it.refreshGeometry() }
                // Logical/tree or badge data changed once; animation frames use frontier deltas.
                notifyDataSetChanged()
                if (pendingRows == null) restoreFolderAnchor(anchor)
            } finally {
                publishing = false
                afterPublication()
            }
        }

        private fun captureFolderAnchor(): FolderAnchor? {
            val view = recycler ?: return null
            val manager = view.layoutManager as? LinearLayoutManager ?: return null
            return firstVisibleHolder(view, manager)?.frameAnchor(scrollEpoch)
        }

        private fun restoreFolderAnchor(anchor: FolderAnchor?) {
            val view = recycler ?: return
            if (anchor == null || view.scrollState != RecyclerView.SCROLL_STATE_IDLE ||
                scrollEpoch != anchor.scrollEpoch) return
            // Stable IDs and LinearLayoutManager preserve surviving anchors, including user/fling deltas.
            if (projection.positionOf(anchor.identity) >= 0) return
            val manager = view.layoutManager as? LinearLayoutManager ?: return
            val fallback = listOf(anchor.identity.key) + anchor.ancestors
            fallback.firstNotNullOfOrNull { key ->
                projection.positionOf(NativeDrawerFolderProjection.Identity(key)).takeIf { it >= 0 }
            }?.let { manager.scrollToPositionWithOffset(it, 0) }
        }

        private fun publishFrame(previous: NativeDrawerFolderProjection.Frame, anchor: FolderAnchor?) {
            publishing = true
            try {
                val published = projection.frame
                attachedHolders.toList().forEach { it.refreshGeometry() }
                var changed = false
                published.dispatchFrom(previous, object : NativeDrawerFolderProjection.Updates {
                    override fun insert(position: Int, count: Int) {
                        changed = true
                        notifyItemRangeInserted(position, count)
                    }
                    override fun remove(position: Int, count: Int) {
                        changed = true
                        notifyItemRangeRemoved(position, count)
                    }
                    override fun resize(position: Int) {
                        changed = true
                        notifyItemChanged(position, folderHeightPayload)
                    }
                })
                // Reentrant requests have only changed desired actions; this entire batch stays coherent.
                if (changed && pendingRows == null) restoreFolderAnchor(anchor)
            } finally {
                publishing = false
                afterPublication()
            }
        }

        fun folderAncestors(key: String): List<String> = projection.ancestors(key)

        private fun firstVisibleHolder(view: RecyclerView, manager: LinearLayoutManager): RowHolder? {
            val child = (0 until view.childCount).asSequence().mapNotNull { view.getChildAt(it) }
                .filter { manager.getDecoratedBottom(it) > view.paddingTop &&
                    manager.getDecoratedTop(it) < view.height - view.paddingBottom }
                .minByOrNull { manager.getDecoratedTop(it) } ?: return null
            return view.getChildViewHolder(child) as? RowHolder
        }

        fun captureBoundFolderAnchor(): SavedFolderAnchor? {
            val view = recycler ?: return null
            val manager = view.layoutManager as? LinearLayoutManager ?: return null
            val account = state.selectedAccountId?.toString() ?: displayedAccount ?: return null
            // Bound identities stay valid while finalization inserts await layout.
            val holder = firstVisibleHolder(view, manager) ?: return null
            return holder.savedAnchor(account, manager.getDecoratedTop(holder.itemView) - view.paddingTop)
        }

        fun restoreSavedFolderAnchor() {
            val saved = pendingSavedFolderAnchor ?: return
            if (rows !== this || !folderHierarchyRestored || publishing || pendingRows != null || finishQueued) return
            val view = recycler ?: return
            if (view.isComputingLayout) { scheduleDrain(); return }
            // Unknown/loading selection is not an account change.
            val account = state.selectedAccountId?.toString() ?: return
            if (state.accounts.isEmpty()) return
            if (account != saved.account) {
                pendingSavedFolderAnchor = null
                return
            }
            if (state.showAccountSelection || !hasFolderRows()) return
            if (projection.running) {
                finishQueued = true
                scheduleDrain()
                return
            }
            val exact = if (!saved.identity.spacer) projection.positionOf(saved.identity) else -1
            val position = if (exact >= 0) exact else {
                (listOf(saved.identity.key) + saved.ancestors).firstNotNullOfOrNull { key ->
                    projection.positionOf(NativeDrawerFolderProjection.Identity(key)).takeIf { it >= 0 }
                } ?: -1
            }
            pendingSavedFolderAnchor = null
            if (position >= 0) {
                (view.layoutManager as? LinearLayoutManager)?.scrollToPositionWithOffset(
                    position, if (exact >= 0) saved.offset else 0,
                )
            }
        }

        fun hasFolderRows(): Boolean = boundItems.values.any { it.item.account == null }

        fun activate(key: String, expand: Boolean = false) {
            if (!state.showAccountSelection) pendingSavedFolderAnchor = null
            val current = items[key] ?: return
            if (expand) current.expand?.invoke() else current.action()
        }

        fun admits(key: String): Boolean = recycler?.adapter === this && items.containsKey(key) && projection.admits(key)
        fun geometry(key: String): NativeDrawerFolderProjection.Slot? =
            projection.positionOf(NativeDrawerFolderProjection.Identity(key)).takeIf { it >= 0 }?.let { projection.frame[it] }

        override fun getItemCount() = projection.frame.count
        override fun getItemId(position: Int): Long {
            val identity = projection.frame[position].identity
            return if (identity.spacer || identity.key.startsWith(PLACEHOLDER_FOLDER_ID_PREFIX)) {
                syntheticRowIds.getOrPut(identity) { nextSyntheticRowId++ }
            } else {
                identity.key.hashCode().toLong()
            }
        }
        override fun getItemViewType(position: Int) = if (projection.frame[position].identity.spacer) 1 else 0
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            RowHolder(NativeDrawerFolderRow(parent.context), this)
        override fun onBindViewHolder(holder: RowHolder, position: Int) {
            val slot = projection.frame[position]
            if (slot.identity.spacer) holder.bindSpacer(slot) else holder.bind(checkNotNull(boundItems[slot.identity.key]))
        }
        override fun onBindViewHolder(holder: RowHolder, position: Int, payloads: MutableList<Any>) {
            if (payloads.isNotEmpty() && payloads.all { it === folderHeightPayload }) {
                val slot = projection.frame[position]
                if (slot.identity.spacer) holder.bindSpacer(slot) else holder.refreshGeometry()
            } else super.onBindViewHolder(holder, position, payloads)
        }
    }

    private inner class RowHolder(
        private val viewport: NativeDrawerFolderRow,
        private val owner: DrawerAdapter,
    ) : RecyclerView.ViewHolder(viewport) {
        private val row = viewport.content.apply { orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        private var capsuleRadius = -1
        private var capsuleInset = -1
        private var bindGeneration = 0L
        private var boundKey: String? = null
        private var boundIdentity: NativeDrawerFolderProjection.Identity? = null
        private var boundAncestors = emptyList<String>()
        init {
            viewport.onUserInteraction = {
                if (!state.showAccountSelection && rows === owner) pendingSavedFolderAnchor = null
            }
        }

        fun frameAnchor(epoch: Long): FolderAnchor? = boundIdentity?.let {
            FolderAnchor(it, epoch, boundAncestors)
        }

        fun savedAnchor(account: String, offset: Int): SavedFolderAnchor? = boundIdentity?.let {
            SavedFolderAnchor(it, offset, boundAncestors, account)
        }
        private var arrowMotion: NativeDrawerChevronMotion? = null
        private var pendingExpanded: Boolean? = null
        private var pendingPose: NativeDrawerChevronPose? = null
        private var retainedPose: NativeDrawerChevronPose? = null
        private var badgeHost: FrameLayout? = null
        private var badgeMotion: NativeDrawerBadgeMotion? = null
        private var badgeIdentity: String? = null
        private var pendingBadge: DrawerRow? = null
        private var badgeFlushPosted = false

        private fun ensureBadgeHost(): FrameLayout {
            badgeHost?.let { return it }
            val host = FrameLayout(context)
            badgeHost = host
            badgeMotion = NativeDrawerBadgeMotion(host) { nativeMotionScope() }
            host.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(view: View) {
                    flushBadge(canAnimateNativeRows())
                }
                override fun onViewDetachedFromWindow(view: View) {
                    flushBadge(animate = false)
                    badgeMotion?.finish()
                }
            })
            return host
        }

        private fun clearBadge() {
            pendingBadge = null
            badgeIdentity = null
            badgeMotion?.clear()
        }

        private fun flushBadge(animate: Boolean) {
            val item = pendingBadge ?: return
            pendingBadge = null
            if (item.key != boundKey || item.account == null || owner !== contentPane.rows) return
            badgeIdentity = item.key
            badgeMotion?.bind(item.key, item.error, animate) { error, scene ->
                scene.removeAllViews()
                val content = LinearLayout(context).apply {
                    orientation = HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                renderBadgeContent(content, item, error)
                scene.addView(content, FrameLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
            }
        }

        private fun bindBadge(item: DrawerRow) {
            val host = ensureBadgeHost()
            pendingBadge = item
            if (host.parent !== row) row.addView(host, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
            if (badgeIdentity != item.key) {
                // First binding or actual account reuse is immediate, including detached preparation.
                flushBadge(animate = false)
            } else if (viewport.isAttachedToWindow && viewport.parent != null) {
                flushBadge(canAnimateNativeRows())
            } else {
                postBadgeFlush()
            }
            // Temporary RecyclerView detach retains the scene until reattachment. A real window
            // detach is handled by the host listener; hidden attached drawers settle immediately.
        }

        private fun postBadgeFlush() {
            if (badgeFlushPosted) return
            badgeFlushPosted = true
            viewport.post {
                badgeFlushPosted = false
                // RecyclerView temporary attach does not necessarily emit a window attach callback.
                // Read only the latest pending binding; recycled/retired owners cannot resurrect it.
                if (viewport.isAttachedToWindow && viewport.parent != null) flushBadge(canAnimateNativeRows())
            }
        }

        fun finishMotion() {
            finishArrowMotion()
            flushBadge(animate = false)
            badgeMotion?.finish()
        }

        private fun finishArrowMotion() {
            pendingExpanded?.let { arrowMotion?.bind(it, animate = false) }
            pendingExpanded = null
            pendingPose = null
            retainedPose = null
            arrowMotion?.finish()
        }
        fun detachMotion() {
            val pose = pendingPose ?: arrowMotion?.snapshot()
            finishArrowMotion()
            retainedPose = pose
        }
        fun startMotion() {
            val expanded = pendingExpanded
            val pose = pendingPose
            pendingExpanded = null
            pendingPose = null
            retainedPose = null
            if (expanded != null) arrowMotion?.bind(expanded, animate = canAnimateDrawer(), initial = pose)
            flushBadge(canAnimateNativeRows())
        }
        fun recycle() {
            bindGeneration++
            boundKey = null
            boundIdentity = null
            boundAncestors = emptyList()
            finishMotion()
            clearBadge()
            viewport.geometry(0, 0, false)
        }

        fun bindSpacer(slot: NativeDrawerFolderProjection.Slot) {
            recycle()
            boundIdentity = slot.identity
            boundAncestors = owner.folderAncestors(slot.identity.key)
            row.setOnClickListener(null)
            row.removeAllViews()
            viewport.geometry(slot.height, 0, false)
        }

        fun refreshGeometry() {
            val key = boundKey ?: return
            val slot = owner.geometry(key)
            if (slot == null) viewport.geometry(0, 0, false)
            else viewport.geometry(slot.height, slot.naturalHeight, owner.admits(key))
        }

        private fun acceptsBoundAction(key: String, generation: Long, action: View): Boolean =
            boundKey == key && bindGeneration == generation && viewport.isAttachedToWindow &&
                owner.admits(key) && viewport.actionClip(action) != null && acceptsContentAction(row)

        private fun gateAccessibility(action: View, key: String, generation: Long) {
            action.accessibilityDelegate = object : View.AccessibilityDelegate() {
                override fun onInitializeAccessibilityNodeInfo(host: View, info: android.view.accessibility.AccessibilityNodeInfo) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    val clip = viewport.actionClip(host)
                    val admitted = acceptsBoundAction(key, generation, host)
                    info.isVisibleToUser = info.isVisibleToUser && admitted
                    if (!admitted) {
                        info.isClickable = false
                        info.removeAction(android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK)
                    } else if (clip != null) {
                        val location = IntArray(2)
                        viewport.getLocationOnScreen(location)
                        clip.offset(location[0], location[1])
                        info.setBoundsInScreen(clip)
                    }
                }

                override fun performAccessibilityAction(host: View, action: Int, arguments: Bundle?): Boolean =
                    acceptsBoundAction(key, generation, host) && super.performAccessibilityAction(host, action, arguments)
            }
        }

        fun bind(measured: MeasuredRow) {
            val item = measured.item
            val actionGeneration = ++bindGeneration
            val pose = if (boundKey == item.key) retainedPose ?: pendingPose ?: arrowMotion?.snapshot() else null
            finishArrowMotion()
            arrowMotion = null
            boundKey = item.key
            boundIdentity = NativeDrawerFolderProjection.Identity(item.key)
            boundAncestors = owner.folderAncestors(item.key)
            if (item.account == null) clearBadge()
            val retainedBadge = badgeHost?.takeIf { item.account != null && it.parent === row }
            for (index in row.childCount - 1 downTo 0) {
                if (row.getChildAt(index) !== retainedBadge) row.removeViewAt(index)
            }
            val size = measured.size
            row.orientation = if (size.badgeBelow) VERTICAL else HORIZONTAL
            val line = if (size.badgeBelow) LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                appendRowChild(this, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            } else row
            // Keep the full row target and measured label width, including at large font scales.
            // Only the painted capsule and ripple are inset from the drawer edges.
            val inset = size.gutter
            val radius = ceil(size.height / (2f * resources.displayMetrics.density)).toInt()
            if (capsuleRadius != radius || capsuleInset != inset) {
                row.background = InsetDrawable(controls.background(radius = radius), inset, 0, inset, 0)
                capsuleRadius = radius
                capsuleInset = inset
            }
            row.setPaddingRelative(size.start, 0, size.end, 0)
            row.isSelected = item.selected
            row.setOnClickListener { if (acceptsBoundAction(item.key, actionGeneration, row)) owner.activate(item.key) }
            gateAccessibility(row, item.key, actionGeneration)
            appendRowChild(item.account?.let {
                avatar(it, surfaceColor = if (item.selected) palette.selection else palette.surface)
            } ?: icon(item.icon, tint = if (item.selected) colors.onSecondaryContainer else palette.muted),
                LayoutParams(dp(if (item.account != null) 48 else 24), dp(if (item.account != null) 48 else 24))
                    .apply { marginEnd = size.iconGap }, line)
            val labels = LinearLayout(context).apply { orientation = VERTICAL; gravity = Gravity.CENTER_VERTICAL }
            labels.addView(text(item.label, if (item.account != null) 16f else 14f, if (item.account != null) 700 else 500,
                if (item.account != null) 24f else 20f, selected = item.selected).apply { maxLines = 2 })
            item.secondary?.let {
                labels.addView(text(it, 14f, 400, 20f, selected = item.selected, muted = true).apply { maxLines = 1 })
            }
            appendRowChild(labels, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f), line)
            item.expanded?.let { expanded ->
                val arrow = icon(Icons.Outlined.ExpandMore)
                appendRowChild(FrameLayout(context).apply {
                    addView(arrow,
                        FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER))
                    background = controls.background(radius = 24)
                    contentDescription = item.label
                    isSelected = expanded
                    setOnClickListener { if (acceptsBoundAction(item.key, actionGeneration, this)) owner.activate(item.key, expand = true) }
                    gateAccessibility(this, item.key, actionGeneration)
                }, LayoutParams(dp(48), dp(48)), line)
                arrowMotion = NativeDrawerChevronMotion(arrow).also {
                    if (pose != null && !row.isAttachedToWindow) {
                        arrow.rotation = pose.value
                        pendingExpanded = expanded
                        pendingPose = pose
                    } else it.bind(expanded, animate = pose != null && canAnimateDrawer(), initial = pose)
                }
            }
            if (item.account != null) bindBadge(item)
            else {
                val badgeRow = if (size.badgeBelow) LinearLayout(context).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    row.addView(this, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
                } else row
                renderBadgeContent(badgeRow, item, item.error)
            }
            refreshGeometry()
        }
        private fun appendRowChild(view: View, params: LayoutParams, parent: LinearLayout = row) {
            val retained = badgeHost?.takeIf { it.parent === parent }
            val index = retained?.let(parent::indexOfChild) ?: parent.childCount
            parent.addView(view, index, params)
        }

        private fun renderBadgeContent(target: LinearLayout, item: DrawerRow, error: Boolean) {
            if (error) target.addView(icon(Icons.Outlined.Warning).apply {
                imageTintList = ColorStateList.valueOf(colors.error)
            }, LayoutParams(dp(24), dp(24)))
            else {
                if (item.starred > 0) {
                    val starTint = if (item.selected) colors.onSecondaryContainer else palette.muted
                    target.addView(icon(Icons.Outlined.Star, tint = starTint),
                        LayoutParams(dp(16), dp(16)).apply { marginStart = dp(4) })
                    target.addView(text(labelForCount(item.starred, resources), 12f, 500, 16f, selected = item.selected),
                        LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(8) })
                }
                if (item.unread > 0) target.addView(text(labelForCount(item.unread, resources), 14f, 500, 20f, selected = item.selected),
                    LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
            }
        }

    }

    private fun avatar(
        account: DisplayAccount,
        harmonize: Boolean = false,
        surfaceColor: Int = palette.surface,
    ): View {
        val mail = account as? MailDisplayAccount
        val avatarColor = (mail?.color ?: palette.muted).let {
            if (harmonize) nativeHarmonize(it, palette.surface) else it
        }
        return NativeAvatar(
            context = context,
            avatar = mail?.avatar ?: Avatar.Icon(account.id, "group"),
            color = avatarColor,
            size = AvatarSize.MEDIUM,
            colors = AvatarColors(
                monogramSurface = palette.raised,
                iconTint = accountAvatarIconTint(
                    accountColor = avatarColor,
                    surfaceColor = surfaceColor,
                    preferredColor = colors.onSecondary,
                ),
            ),
        )
    }

    private fun accountName(account: DisplayAccount): String = when (account) {
        is MailDisplayAccount -> account.name
        is UnifiedDisplayAccount -> context.getString(R.string.navigation_drawer_dropdown_unified_account_title)
    }
    private fun unifiedName(role: FolderRole) = when (role) {
        FolderRole.INBOX -> R.string.navigation_drawer_dropdown_unified_inbox_title
        FolderRole.OUTBOX -> R.string.navigation_drawer_dropdown_unified_outbox_title
        FolderRole.DRAFTS -> R.string.navigation_drawer_dropdown_unified_drafts_title
        FolderRole.SENT -> R.string.navigation_drawer_dropdown_unified_sent_title
        FolderRole.ARCHIVE -> R.string.navigation_drawer_dropdown_unified_archive_title
        FolderRole.SPAM -> R.string.navigation_drawer_dropdown_unified_spam_title
        FolderRole.TRASH -> R.string.navigation_drawer_dropdown_unified_trash_title
    }
    private fun folderIcon(folder: DisplayFolder): Int = when (when (folder) {
        is MailDisplayFolder -> folder.folder.type.name
        is UnifiedDisplayFolder -> folder.role.name
        else -> "REGULAR"
    }) {
        "INBOX" -> Icons.Outlined.Inbox
        "OUTBOX" -> Icons.Outlined.Outbox
        "SENT" -> Icons.Outlined.Send
        "TRASH" -> Icons.Outlined.Delete
        "DRAFTS" -> Icons.Outlined.Draft
        "ARCHIVE" -> Icons.Outlined.Archive
        "SPAM" -> Icons.Outlined.Report
        else -> Icons.Outlined.Folder
    }

    private fun text(value: String, size: Float, weight: Int, line: Float, selected: Boolean = false, muted: Boolean = false) =
        NativeText(context, if (selected) selectedPalette else palette,
            NativeTextStyle(sizeSp = size, lineHeightSp = line, weight = weight),
            role = if (muted) NativeTextRole.MUTED else NativeTextRole.CONTENT).apply {
            text = value; ellipsize = TextUtils.TruncateAt.END
        }
    private fun icon(resource: Int, tint: Int = palette.muted) = ImageView(context).apply {
        setImageResource(resource)
        imageTintList = ColorStateList.valueOf(tint)
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    private fun divider() = View(context).apply {
        setBackgroundColor(colors.border)
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        // Match the shared grouped-surface hairline and align its edges with the row capsules.
        layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, 1).apply {
            marginStart = drawerGutter
            marginEnd = drawerGutter
        }
    }
    private fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()
}
