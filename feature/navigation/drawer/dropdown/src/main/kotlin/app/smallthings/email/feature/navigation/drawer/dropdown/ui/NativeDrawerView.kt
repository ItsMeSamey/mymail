package app.smallthings.email.feature.navigation.drawer.dropdown.ui

import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.os.Bundle
import android.os.Parcelable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import androidx.appcompat.R as AppCompatR
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import app.smallthings.email.compat.core.ui.legacy.designsystem.atom.icon.Icons
import app.smallthings.email.compat.legacy.ui.folder.FolderNameFormatter
import com.google.android.material.color.MaterialColors
import app.smallthings.email.feature.account.avatar.Avatar
import app.smallthings.email.feature.account.avatar.ui.Avatar as NativeAvatar
import app.smallthings.email.feature.account.avatar.ui.AvatarSize
import app.smallthings.email.feature.mail.folder.FolderRole
import app.smallthings.email.feature.navigation.drawer.dropdown.R
import app.smallthings.email.feature.navigation.drawer.api.R as DrawerApiR
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.DisplayAccount
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.DisplayFolder
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.DisplayTreeFolder
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.MailDisplayAccount
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.MailDisplayFolder
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.UnifiedDisplayAccount
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.UnifiedDisplayFolder
import app.smallthings.email.feature.navigation.drawer.dropdown.ui.common.labelForCount
import smallthingz.ui.components.NativeText
import smallthingz.ui.components.NativeTextStyle
import smallthingz.ui.controls.ControlPalette
import kotlin.math.roundToInt

/** Native rendering of the existing drawer state; all mailbox operations remain in DrawerViewModel. */
internal class NativeDrawerView(context: Context, private val dispatch: (DrawerContract.Event) -> Unit) : LinearLayout(context) {
    private val dark = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
    private fun color(attribute: Int, fallback: Int) = MaterialColors.getColor(context, attribute, fallback)
    private val palette = ControlPalette(
        surface = color(com.google.android.material.R.attr.colorSurfaceContainerLow, if (dark) 0xff1b1b1f.toInt() else 0xfff3f3fa.toInt()),
        raised = color(com.google.android.material.R.attr.colorSurfaceContainer, if (dark) 0xff202024.toInt() else 0xffededf4.toInt()),
        content = color(com.google.android.material.R.attr.colorOnSurface, if (dark) Color.WHITE else 0xff1b1b1f.toInt()),
        muted = color(com.google.android.material.R.attr.colorOnSurfaceVariant, if (dark) 0xffc4c6d0.toInt() else 0xff45464f.toInt()),
        accent = color(AppCompatR.attr.colorPrimary, 0xff0060df.toInt()),
        onAccent = color(com.google.android.material.R.attr.colorOnPrimary, Color.WHITE),
        selection = color(com.google.android.material.R.attr.colorSecondaryContainer, if (dark) 0xff434659.toInt() else 0xffdfe2f9.toInt()),
        outline = color(com.google.android.material.R.attr.colorOutlineVariant, if (dark) 0xff45464f.toInt() else 0xffc5c6d0.toInt()),
    )
    private val header = LinearLayout(context).apply {
        orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        setPaddingRelative(dp(24), dp(8), dp(16), dp(8))
    }
    private val rows = DrawerAdapter()
    private val list = RecyclerView(context).apply {
        id = DrawerApiR.id.navigation_drawer_native_list
        layoutManager = LinearLayoutManager(context)
        adapter = rows
        clipToPadding = false
        setPadding(0, dp(8), 0, dp(8))
        itemAnimator = null
    }
    private val footer = LinearLayout(context)
    private var state = DrawerContract.State()
    private val expandedFolders = mutableMapOf<String, Boolean>()
    private var displayedAccount: String? = null
    private var expandByDefault = false
    private val folderNames = FolderNameFormatter(resources)

    init {
        id = DrawerApiR.id.navigation_drawer_native_content
        orientation = VERTICAL
        setBackgroundColor(palette.surface)
        addView(header, LayoutParams(LayoutParams.MATCH_PARENT, dp(80)))
        addView(divider())
        addView(list, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        addView(divider())
        addView(footer, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        ViewCompat.setOnApplyWindowInsetsListener(this) { view, insets ->
            val safe = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            view.setPadding(safe.left, safe.top, safe.right, safe.bottom)
            insets
        }
    }

    fun render(next: DrawerContract.State) {
        if (next == state && rows.itemCount > 0) return
        val accountKey = next.selectedAccountId?.toString()
        // Initial asynchronous loading must not erase state restored for this account.
        if (next.accounts.isNotEmpty() &&
            (accountKey != displayedAccount || next.config.expandAllFolder != expandByDefault)
        ) {
            expandedFolders.clear()
            displayedAccount = accountKey
            expandByDefault = next.config.expandAllFolder
        }
        state = next
        renderHeader()
        renderRows()
        renderFooter()
    }

    override fun onSaveInstanceState(): Parcelable = Bundle().apply {
        putParcelable("super", super.onSaveInstanceState())
        putString("account", displayedAccount)
        putBoolean("expandDefault", expandByDefault)
        putStringArrayList("folders", ArrayList(expandedFolders.keys))
        putBooleanArray("expanded", expandedFolders.values.toBooleanArray())
    }

    @Suppress("DEPRECATION")
    override fun onRestoreInstanceState(savedState: Parcelable?) {
        if (savedState !is Bundle) {
            super.onRestoreInstanceState(savedState)
            return
        }
        super.onRestoreInstanceState(savedState.getParcelable<Parcelable>("super"))
        displayedAccount = savedState.getString("account")
        expandByDefault = savedState.getBoolean("expandDefault")
        expandedFolders.clear()
        val folders = savedState.getStringArrayList("folders").orEmpty()
        val expanded = savedState.getBooleanArray("expanded") ?: BooleanArray(0)
        folders.forEachIndexed { index, folder ->
            if (index < expanded.size) expandedFolders[folder] = expanded[index]
        }
        // Account routing can complete before Android restores the view hierarchy.
        if (state.accounts.isNotEmpty() &&
            (state.selectedAccountId?.toString() != displayedAccount || state.config.expandAllFolder != expandByDefault)
        ) {
            expandedFolders.clear()
            displayedAccount = state.selectedAccountId?.toString()
            expandByDefault = state.config.expandAllFolder
        }
        // The child RecyclerView restores its own saved position once rows become available.
        renderRows()
    }

    private fun renderHeader() {
        header.removeAllViews()
        val account = state.accounts.firstOrNull { it.id == state.selectedAccountId }
        header.visibility = if (account == null) GONE else VISIBLE
        if (account == null) return
        if (!state.showAccountSelection) {
            header.addView(avatar(account, harmonize = true).apply {
                setOnClickListener { dispatch(DrawerContract.Event.OnAccountViewClick(account)) }
            }, LayoutParams(dp(48), dp(48)).apply { marginEnd = dp(16) })
        }
        val labels = LinearLayout(context).apply { orientation = VERTICAL; gravity = Gravity.CENTER_VERTICAL }
        labels.addView(text(if (state.showAccountSelection)
            context.getString(R.string.navigation_drawer_dropdown_avount_view_selection_title) else accountName(account),
            16f, 700, 24f).apply { maxLines = 2 })
        if (!state.showAccountSelection && account is MailDisplayAccount && account.name != account.email) {
            labels.addView(text(account.email, 14f, 400, 20f).apply { maxLines = 1 })
        }
        header.addView(labels, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
        header.addView(icon(if (state.showAccountSelection) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore),
            LayoutParams(dp(24), dp(24)))
        header.background = ripple(Color.TRANSPARENT, 0)
        header.setOnClickListener { dispatch(DrawerContract.Event.OnAccountSelectorClick) }
    }

    private fun renderRows() {
        val next = mutableListOf<DrawerRow>()
        if (state.showAccountSelection) {
            state.accounts.forEach { account ->
                next += DrawerRow(
                    key = "account:" + account.id, label = accountName(account),
                    secondary = (account as? MailDisplayAccount)?.let { if (it.email != it.name) it.email else null },
                    account = account, selected = account.id == state.selectedAccountId,
                    unread = account.unreadMessageCount, starred = account.starredMessageCount, error = account.hasError,
                    action = { dispatch(DrawerContract.Event.OnAccountClick(account)) },
                )
            }
        } else {
            fun append(node: DisplayTreeFolder, depth: Int, prefix: String?) {
                val folder = node.displayFolder ?: return
                val expanded = expandedFolders.getOrPut(folder.folderId) { depth == 0 && expandByDefault }
                val name = when (folder) {
                    is MailDisplayFolder -> folderNames.displayName(folder.folder)
                        .removePrefix((prefix ?: "") + folder.pathDelimiter)
                    is UnifiedDisplayFolder -> context.getString(unifiedName(folder.role))
                    else -> node.displayName.orEmpty()
                }
                val toggle = { expandedFolders[folder.folderId] = !expanded; renderRows() }
                next += DrawerRow(
                    key = folder.folderId, label = name, depth = depth, icon = folderIcon(folder),
                    selected = folder.folderId == state.selectedFolderId,
                    unread = if (expanded) folder.unreadMessageCount else node.totalUnreadCount,
                    starred = if (expanded) folder.starredMessageCount else node.totalStarredCount,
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
        rows.submit(next)
    }

    private fun renderFooter() {
        footer.removeAllViews()
        val compact = resources.configuration.let {
            (it.screenWidthDp > it.screenHeightDp && it.screenHeightDp < 480) || it.screenWidthDp < 300 || it.screenHeightDp < 300
        }
        footer.orientation = if (compact) HORIZONTAL else VERTICAL
        footer.setPadding(0, dp(if (compact) 16 else 8), 0, dp(if (compact) 16 else 8))
        val unified = state.accounts.firstOrNull { it.id == state.selectedAccountId } is UnifiedDisplayAccount
        fun action(label: Int, image: Int, loading: Boolean = false, event: DrawerContract.Event) {
            val row = LinearLayout(context).apply {
                orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(48)
                setPaddingRelative(dp(28), 0, dp(24), 0)
                background = ripple(Color.TRANSPARENT, 28)
                contentDescription = context.getString(label)
                isEnabled = !loading
                setOnClickListener { dispatch(event) }
            }
            row.addView(if (loading) ProgressBar(context).apply {
                indeterminateTintList = ColorStateList.valueOf(palette.muted)
            } else icon(image), LayoutParams(dp(24), dp(24)))
            if (!compact) row.addView(text(context.getString(label), 14f, 500, 20f),
                LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(16) })
            footer.addView(row, if (compact) LayoutParams(0, dp(48), 1f) else LayoutParams(LayoutParams.MATCH_PARENT, dp(48)))
        }
        if (state.showAccountSelection || unified) {
            action(R.string.navigation_drawer_dropdown_action_sync_all_accounts, Icons.Outlined.Sync, state.isLoading,
                DrawerContract.Event.OnSyncAllAccounts)
        } else {
            action(R.string.navigation_drawer_dropdown_action_sync_account, Icons.Outlined.Sync, state.isLoading,
                DrawerContract.Event.OnSyncAccount)
        }
        if (state.showAccountSelection) action(R.string.navigation_drawer_dropdown_action_add_account, Icons.Outlined.Add,
            event = DrawerContract.Event.OnAddAccountClick)
        action(R.string.navigation_drawer_dropdown_action_settings, Icons.Outlined.Settings,
            event = DrawerContract.Event.OnSettingsClick)
    }

    private data class DrawerRow(
        val key: String, val label: String, val secondary: String? = null, val account: DisplayAccount? = null,
        val icon: Int = 0, val depth: Int = 0, val selected: Boolean = false, val unread: Int = 0, val starred: Int = 0,
        val error: Boolean = false, val expanded: Boolean? = null, val expand: (() -> Unit)? = null, val action: () -> Unit,
    )
    private inner class DrawerAdapter : RecyclerView.Adapter<RowHolder>() {
        private var items = emptyList<DrawerRow>()
        init {
            setHasStableIds(true)
            stateRestorationPolicy = RecyclerView.Adapter.StateRestorationPolicy.PREVENT_WHEN_EMPTY
        }
        fun submit(next: List<DrawerRow>) { items = next; notifyDataSetChanged() }
        override fun getItemCount() = items.size
        override fun getItemId(position: Int) = items[position].key.hashCode().toLong()
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            RowHolder(LinearLayout(parent.context).apply { orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL })
        override fun onBindViewHolder(holder: RowHolder, position: Int) = holder.bind(items[position])
    }

    private inner class RowHolder(private val row: LinearLayout) : RecyclerView.ViewHolder(row) {
        fun bind(item: DrawerRow) {
            row.removeAllViews()
            row.layoutParams = RecyclerView.LayoutParams(LayoutParams.MATCH_PARENT, dp(if (item.account != null) 64 else 56))
            row.setPaddingRelative(dp(28 + item.depth * 16), 0, dp(28), 0)
            row.background = ripple(if (item.selected) palette.selection else Color.TRANSPARENT, 28)
            row.isSelected = item.selected
            row.setOnClickListener { item.action() }
            row.addView(item.account?.let { avatar(it) } ?: icon(item.icon),
                LayoutParams(dp(if (item.account != null) 48 else 24), dp(if (item.account != null) 48 else 24))
                    .apply { marginEnd = dp(16) })
            val labels = LinearLayout(context).apply { orientation = VERTICAL; gravity = Gravity.CENTER_VERTICAL }
            labels.addView(text(item.label, if (item.account != null) 16f else 14f, if (item.account != null) 700 else 500,
                if (item.account != null) 24f else 20f).apply { maxLines = 2 })
            item.secondary?.let { labels.addView(text(it, 14f, 400, 20f).apply { maxLines = 1 }) }
            row.addView(labels, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            item.expanded?.let { expanded ->
                row.addView(FrameLayout(context).apply {
                    addView(icon(if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore),
                        FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER))
                    background = ripple(Color.TRANSPARENT, 24)
                    contentDescription = item.label
                    isSelected = expanded
                    setOnClickListener { item.expand?.invoke() }
                }, LayoutParams(dp(40), dp(48)))
            }
            if (item.error) row.addView(icon(Icons.Outlined.Warning).apply {
                imageTintList = ColorStateList.valueOf(color(AppCompatR.attr.colorError, Color.RED))
            }, LayoutParams(dp(24), dp(24)))
            else {
                if (state.config.showStarredCount && item.starred > 0) {
                    row.addView(icon(Icons.Outlined.Star), LayoutParams(dp(16), dp(16)).apply { marginStart = dp(4) })
                    row.addView(text(labelForCount(item.starred, resources), 12f, 500, 16f),
                        LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(8) })
                }
                if (item.unread > 0) row.addView(text(labelForCount(item.unread, resources), 14f, 500, 20f),
                    LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
            }
        }
    }

    private fun avatar(account: DisplayAccount, harmonize: Boolean = false): View {
        val mail = account as? MailDisplayAccount
        return NativeAvatar(
            context = context,
            avatar = mail?.avatar ?: Avatar.Icon(account.id, "group"),
            color = (mail?.color ?: palette.muted).let {
                if (harmonize) MaterialColors.harmonize(it, color(com.google.android.material.R.attr.colorSurface, palette.surface)) else it
            },
            size = AvatarSize.MEDIUM,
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

    private fun text(value: String, size: Float, weight: Int, line: Float) =
        NativeText(context, palette, NativeTextStyle(sizeSp = size, lineHeightSp = line, weight = weight)).apply {
            text = value; ellipsize = TextUtils.TruncateAt.END
        }
    private fun icon(resource: Int) = ImageView(context).apply {
        setImageResource(resource)
        imageTintList = ColorStateList.valueOf(palette.muted)
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    private fun divider() = View(context).apply {
        setBackgroundColor(palette.outline); layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, dp(1))
    }
    private fun ripple(fill: Int, radius: Int) = RippleDrawable(
        ColorStateList.valueOf(androidx.core.graphics.ColorUtils.setAlphaComponent(palette.content, 30)),
        GradientDrawable().apply { setColor(fill); cornerRadius = dp(radius).toFloat() }, null,
    )
    private fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()
}
