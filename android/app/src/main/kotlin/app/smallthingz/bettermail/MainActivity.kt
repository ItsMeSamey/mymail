package app.smallthingz.bettermail

import smallthingz.ui.email.NativeMailToolbar
import smallthingz.ui.email.NativeSearchView
import smallthingz.ui.email.NativeMessageItemView
import smallthingz.ui.R as MailUi
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.text.TextUtils
import android.text.format.DateUtils
import android.util.Base64
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.activity.addCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.floatingactionbutton.FloatingActionButton
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import smallthingz.ui.common.ControlTheme
import smallthingz.ui.common.CredentialFieldGroup
import smallthingz.ui.common.CredentialFieldSpec
import smallthingz.ui.common.CredentialFieldState
import smallthingz.ui.common.CredentialKeyboard
import smallthingz.ui.components.NativeUiAppearance
import smallthingz.ui.components.NativeForeground
import smallthingz.ui.components.NativeGroupLayout
import smallthingz.ui.icons.MaterialRoundedIcon as Glyph
import smallthingz.ui.icons.MaterialRoundedIconDrawable
import com.google.android.material.color.DynamicColors
import android.content.res.ColorStateList

internal fun JSONArray.objects() = List(length()) { getJSONObject(it) }
internal fun JSONObject.label(key: String) = if (isNull(key)) "" else optString(key)

class MainActivity : AppCompatActivity() {
    internal val model by viewModels<MailModel>()
    internal val dark get() = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
    internal val controls by lazy { ControlTheme.resolve(this, dark).withColorScheme(palette) }
    internal val palette by lazy { NativeUiAppearance.Default.resolveColorScheme(this, dark) }
    internal fun dp(n: Int) = (n * resources.displayMetrics.density + .5f).toInt()
    internal fun column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    internal fun field(label: String, secret: Boolean = false) = EditText(this).apply {
        hint = label
        setSingleLine()
        isSaveEnabled = false
        if (secret) inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
    }
    private fun glyph(icon: Glyph, color: Int = palette.onSurfaceVariant) = MaterialRoundedIconDrawable(icon, resources.displayMetrics.density, color)
    private val root by lazy { column() }
    private val toolbar by lazy { NativeMailToolbar(this) }
    private val drawer by lazy { smallthingz.ui.email.NativeMailDrawer(toolbar) }
    private val progress by lazy { ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { isIndeterminate = true } }
    private val search by lazy { NativeSearchView(this).apply {
        queryHint = "Search this page"
        setOnQueryTextListener(object : NativeSearchView.OnQueryTextListener {
            override fun onQueryTextSubmit(query: String) = true
            override fun onQueryTextChange(query: String): Boolean {
                model.filter = query
                filter()
                return true
            }
        })
    } }
    private val list by lazy { ListView(this).apply { divider = null; isVerticalScrollBarEnabled = false } }
    private val content by lazy { FrameLayout(this) }
    private val empty by lazy { column().apply { gravity = Gravity.CENTER } }
    private val compose by lazy { FloatingActionButton(this) }
    private val rows = Messages()
    private var web: MessageReader? = null
    private var authorizing = false
    private var pendingName = ""
    internal var editor: Composer? = null
    private val back by lazy {
        onBackPressedDispatcher.addCallback(this, false) {
            if (!model.reading && rows.selection.isEmpty()) {
                model.searching = false
                toolbar.collapseActionView()
                ViewCompat.getWindowInsetsController(search)?.hide(WindowInsetsCompat.Type.ime())
            }
            model.reading = false
            rows.selection.clear()
            render()
        }
    }
    private val save = registerForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val bytes = model.download
        model.download = null
        if (uri != null && bytes != null) lifecycleScope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching { requireNotNull(contentResolver.openOutputStream(uri)).use { it.write(bytes) } }.isSuccess
            }
            notice(if (ok) "Attachment saved" else "Could not save attachment")
        }
    }
    private val attach = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) editor?.attach(uri)
    }
    internal fun pickFile() = attach.launch(arrayOf("*/*"))

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        val link = intent.data?.takeIf { it.scheme.equals("mailto", true) } ?: return
        if (editor != null || model.busy.value) {
            notice("Finish the current action before opening another message")
        } else model.send("mailto", path = link.toString())
    }

    override fun onCreate(state: Bundle?) {
        delegate.localNightMode = mailSettings.nightMode
        DynamicColors.applyToActivityIfAvailable(this)
        super.onCreate(state)
        progress.indeterminateTintList = ColorStateList.valueOf(palette.primary)
        window.setBackgroundDrawable(NativeUiAppearance.Default.backdrops.windowBackground(palette))
        root.background = NativeUiAppearance.Default.backdrops.pageBackground(palette)
        root.addView(toolbar)
        root.addView(progress, -1, dp(3))
        root.addView(content, LinearLayout.LayoutParams(-1, 0, 1f))
        content.addView(list)
        content.addView(empty)
        content.addView(compose, FrameLayout.LayoutParams(-2,-2, Gravity.END or Gravity.BOTTOM).apply {
            marginEnd = dp(20)
            bottomMargin = dp(20)
        })
        list.setPadding(0, 0, 0, dp(96))
        list.clipToPadding = false
        list.adapter = rows
        compose.setImageDrawable(glyph(Glyph.Edit, palette.onPrimaryContainer))
        compose.backgroundTintList = ColorStateList.valueOf(palette.primaryContainer)
        compose.imageTintList = ColorStateList.valueOf(palette.onPrimaryContainer)
        compose.contentDescription = "Compose"
        compose.setOnClickListener { model.send("compose") }
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime() or WindowInsetsCompat.Type.displayCutout())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        setContentView(root)
        android.os.Looper.myQueue().addIdleHandler {
            if (!isDestroyed && !isFinishing && web == null) reader()
            false
        }
        model.start(intent.data?.takeIf { it.scheme.equals("mailto", true) }?.toString())
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { model.page.collect { if (!it.optBoolean("warmed")) rows.selection.clear(); render() } }
                launch { model.accounts.collect { render() } }
                launch { model.busy.collect { busy ->
                    progress.visibility = if (busy) View.VISIBLE else View.INVISIBLE
                    list.isEnabled = !busy
                    compose.isEnabled = !busy
                    if (!busy) { authorizing = false; editor?.enable() }
                    if (!busy || !model.page.value.has("folders")) render()
                } }
                launch { for (event in model.events) handle(event) }
            }
        }
        model.draft?.let { editor = Composer(this, it) }
    }

    internal fun notice(text: String) { Snackbar.make(root, text, Snackbar.LENGTH_LONG).show() }

    private suspend fun handle(event: JSONObject) {
        when {
            event.has("error") -> editor?.failure(event.getString("error")) ?: notice(event.getString("error"))
            event.has("authorize") -> {
                authorizing = true
                render()
                val url = Uri.parse(event.getString("authorize"))
                if (url.scheme != "https" || runCatching { startActivity(Intent(Intent.ACTION_VIEW, url)) }.isFailure) {
                    model.stopPolling()
                    notice("Cannot open sign-in")
                }
            }
            event.has("editor") -> editor = Composer(this, event.getJSONObject("editor"))
            event.optBoolean("sent") -> { editor?.close(); notice("Accepted by SMTP server") }
            event.has("data") -> {
                model.download = withContext(Dispatchers.Default) { Base64.decode(event.getString("data"), Base64.DEFAULT) }
                save.launch(pendingName.ifEmpty { "attachment" })
            }
        }
    }

    private fun filter() {
        rows.items = model.page.value.optJSONArray("rows")?.objects().orEmpty().filter {
            it.label("sender").contains(model.filter, true) || it.label("subject").contains(model.filter, true) ||
                it.label("preview").contains(model.filter, true)
        }.groupBy { it.label("thread").ifEmpty { it.getInt("id") } }.values.flatten()
        rows.notifyDataSetChanged()
    }

    private fun render() {
        val page = model.page.value
        val folders = page.optJSONArray("folders")?.objects().orEmpty()
        val folder = folders.getOrNull(page.optInt("folder", -1))
        val row = page.optJSONArray("rows")?.optJSONObject(page.optInt("selected",-1))
        val reading = model.reading && row != null
        val selecting = rows.selection.isNotEmpty()
        back.isEnabled = reading || selecting || model.searching
        toolbar.menu.clear()
        if (reading || selecting || folder == null) drawer.bind(null, null)
        toolbar.setHeadingView(if (reading) reader().senderHeading else null)
        toolbar.setHeading(folder?.label("name") ?: "BetterMail", model.activeUser.takeIf { folder != null })
        var actionId = 100
        toolbar.navigationIcon = null
        fun action(title: String, symbol: Glyph? = null, handler: () -> Unit) {
            toolbar.menu.add(0, when (title) { "Settings" -> MailUi.id.home_settings; "Select all" -> MailUi.id.select_all; else -> actionId++ }, 0, title).apply {
                if (symbol != null) { setIcon(glyph(symbol)); setShowAsAction(android.view.MenuItem.SHOW_AS_ACTION_IF_ROOM) }
                setOnMenuItemClickListener { if (!model.busy.value || authorizing) handler(); true }
            }
        }
        fun batch(entries: List<JSONObject>, operation: String, next: Int? = null) {
            val keys = JSONArray(entries.map { it.getString("key") })
            val apply = {
                if (model.page.value === page) model.send("batch", keys, operation, next?.let { JSONObject().put("next", it) })
            }
            if (operation == "trash") MaterialAlertDialogBuilder(this)
                .setMessage(if (entries.any { it.optBoolean("star") }) "Move starred mail to trash?" else "Move to trash?")
                .setPositiveButton("Move") { _, _ -> apply() }.setNegativeButton("Cancel", null).show()
            else apply()
        }
        fun move(entries: List<JSONObject>) {
            val targets = folders.filter { it.optInt("id") != page.optInt("folder") }
            choose("Move to", targets.map { it.label("name") }) { index ->
                if (page === model.page.value) model.send("batch", JSONArray(entries.map { it.getString("key") }),
                    "move", JSONObject().put("destination", targets[index].getInt("id")))
            }
        }
        if (selecting) {
            val entries = page.getJSONArray("rows").objects().filter { it.getInt("id") in rows.selection }
            toolbar.setHeading(entries.size.toString())
            toolbar.setNavigationIcon(glyph(Glyph.Close))
            toolbar.navigationContentDescription = "Clear selection"
            toolbar.setNavigationOnClickListener { rows.clearSelection() }
            val allRead = entries.all { it.optBoolean("read") }
            val allStarred = entries.all { it.optBoolean("star") }
            action(if (allRead) "Mark unread" else "Mark read", if (allRead) Glyph.VisibilityOff else Glyph.Visibility) {
                batch(entries, if (allRead) "unread" else "read")
            }
            if (folders.size > 1) action("Move to", Glyph.Folder) { move(entries) }
            if (page.optBoolean("trash")) action("Trash", Glyph.Delete) { batch(entries, "trash") }
            action(if (allStarred) "Remove stars" else "Star") { batch(entries, if (allStarred) "unstar" else "star") }
            action("Select all") { rows.items.forEach { rows.selection.add(it.getInt("id")) }; render() }
            rows.notifyDataSetChanged()
        } else if (reading) {
            toolbar.setNavigationIcon(glyph(Glyph.ArrowBack))
            toolbar.navigationContentDescription = "Back"
            toolbar.setNavigationOnClickListener { back.handleOnBackPressed() }
            if (folders.size > 1) action("Move to") { move(listOf(row)) }
            val starred = row.optBoolean("star")
            action(if (starred) "★  Remove star" else "☆  Star") {
                model.send("star", row.getInt("id"))
            }
            if (page.optBoolean("trash")) action("Trash", Glyph.Delete) {
                batch(listOf(row), "trash", row.getInt("id"))
            }
            if (page.optJSONArray("files")?.length() ?: 0 > 0) {
                toolbar.menu.add(0, actionId++, 0, "Attachments").apply {
                    setIcon(R.drawable.ic_attachment)
                    setShowAsAction(android.view.MenuItem.SHOW_AS_ACTION_IF_ROOM)
                    setOnMenuItemClickListener { attachments(page); true }
                }
            }
            action(if (row.optBoolean("read")) "Mark unread" else "Mark read") { model.send("seen", row.getInt("id")) }
            if (page.label("rich").contains("<!--bm-image:")) action("Load images") { reader().images(true) }
            display(page)
        } else {
            if (folder != null) {
                toolbar.setNavigationIcon(R.drawable.ic_menu)
                toolbar.navigationContentDescription = "Accounts"
                toolbar.setNavigationOnClickListener { accounts() }
                toolbar.menu.add(0, 99, 0, "Search").apply {
                    setIcon(R.drawable.ic_search)
                    setShowAsAction(android.view.MenuItem.SHOW_AS_ACTION_IF_ROOM or android.view.MenuItem.SHOW_AS_ACTION_COLLAPSE_ACTION_VIEW)
                    actionView = search
                    setOnActionExpandListener(object : android.view.MenuItem.OnActionExpandListener {
                        override fun onMenuItemActionExpand(item: android.view.MenuItem): Boolean {
                            back.isEnabled = true
                            model.searching = true
                            return true
                        }
                        override fun onMenuItemActionCollapse(item: android.view.MenuItem): Boolean {
                            model.searching = false
                            back.isEnabled = model.reading || rows.selection.isNotEmpty()
                            return true
                        }
                    })
                }
                val chooseFolder: () -> Unit = {
                    if (!model.busy.value) drawer.folders(folders.map { it.label("name") },
                        page.getInt("folder"), { folders[it].optInt("unread") }) { index ->
                        val live = model.page.value
                        if (!model.busy.value && live.opt("folder") == page.opt("folder") &&
                            live.optJSONArray("folders")?.optJSONObject(index)?.opt("key") == folders[index].opt("key")) {
                            list.setSelection(0)
                            model.send("folder", index)
                        }
                    }
                }
                drawer.bind(model.activeUser, chooseFolder.takeIf { folders.size > 1 })
                val stars = page.getJSONArray("rows").objects().filter { it.optBoolean("star") }
                if (stars.isNotEmpty()) action("Starred on page (${stars.size})") {
                    choose("Starred", stars.map { it.label("subject").ifBlank { "(No subject)" } }) { model.send("read", stars[it].getInt("id")) }
                }
                action("Refresh", if (resources.configuration.screenWidthDp < 300) null else Glyph.Loop) { model.send("refresh") }
                if (page.optBoolean("newer")) action("Newer") { model.send("newer") }
                if (page.optBoolean("older")) action("Older") { model.send("older") }
            }
            if (authorizing) action("Cancel sign-in", Glyph.Close) { model.stopPolling() }
            else if (folder != null) action("Settings", Glyph.Settings) { settings() }
            if (search.query.toString() != model.filter) search.setQuery(model.filter, false)
            filter()
        }
        web?.isVisible = reading
        list.isVisible = !reading && folder != null
        if (model.searching && !selecting && !reading) toolbar.menu.findItem(99)?.expandActionView()
        val restoring = folder == null && model.busy.value && !authorizing
        compose.isVisible = !restoring && !reading && !selecting
        empty.isVisible = !restoring && !reading && (folder == null || rows.items.isEmpty())
        if (empty.isVisible) {
            empty.removeAllViews()
            if (folder == null) {
                empty.addView(ImageView(this).apply { setImageResource(R.drawable.ic_email_launcher_foreground)
                    setBackgroundResource(R.drawable.email_launcher_plate) }, dp(84), dp(84))
                empty.addView(MaterialButton(this).apply {
                    text = when {
                        authorizing -> "Cancel sign-in"
                        model.accounts.value.isEmpty() -> "Connect account"
                        else -> "Choose account"
                    }
                    setOnClickListener { if (authorizing) model.stopPolling() else if (!model.busy.value) accounts() }
                })
            } else empty.addView(TextView(this).apply { text = if (model.filter.isBlank()) "No messages" else "No matches" })
        }
    }

    internal fun reply(page: JSONObject) {
        if (!model.busy.value && model.page.value === page) editor = Composer(this, page.getJSONObject("replyFields"))
    }

    internal fun attachments(page: JSONObject) {
        val parts = page.getJSONArray("files").objects()
        choose("Attachments", parts.map { it.getString("name") }) { i ->
            if (model.page.value === page) {
                pendingName = parts[i].getString("name")
                model.send("attachment", parts[i].getLong("id"))
            }
        }
    }

    private fun reader() = web ?: MessageReader(this).also {
        it.isVisible = false
        content.addView(it)
        web = it
    }

    private fun display(page: JSONObject) = reader().display(page)

    internal fun choose(title: String, names: List<String>, onPick: (Int) -> Unit) {
        MaterialAlertDialogBuilder(this).setTitle(title).setItems(names.toTypedArray()) { _, i -> onPick(i) }.show()
    }

    internal fun accounts() {
        if (model.busy.value) return
        val labels = model.accounts.value
        if (labels.isEmpty()) return signIn()
        val selected = labels.indexOfFirst { it.substringBefore(" · ") == model.activeUser }
        val inbox = model.page.value.optJSONArray("folders")?.objects()?.firstOrNull {
            it.label("name").equals("Inbox", ignoreCase = true)
        }
        fun valid() = !model.busy.value && model.accounts.value == labels
        drawer.accounts(labels, selected, inbox?.optInt("unread") ?: 0,
            add = { if (valid()) signIn() },
            forget = {
                if (valid()) choose("Forget account", labels) { index ->
                    MaterialAlertDialogBuilder(this).setMessage("Forget ${labels[index]}?")
                        .setNegativeButton("Cancel", null)
                        .setPositiveButton("Forget") { _, _ -> if (valid()) model.forget(index) }.show()
                }
            },
            select = { if (valid()) { list.setSelection(0); model.signIn(it) } })
    }

    private enum class Login { USER, HOST, PASSWORD }

    private fun signIn() {
        choose("Connect account", listOf("Google", "Microsoft", "IMAP over TLS")) { i ->
            val manual = i == 2
            val specs = listOf(
                CredentialFieldSpec(Login.USER, if (manual) "Username" else "Email", CredentialKeyboard.TEXT),
                CredentialFieldSpec(Login.HOST, "IMAP server · 993", CredentialKeyboard.URI),
                CredentialFieldSpec(Login.PASSWORD, "App password"),
            ).take(if (manual) 3 else 1)
            val values = mutableMapOf<Login, String>()
            val form = CredentialFieldGroup(this, controls, specs) { id, text -> values[id] = text }
            fun bind(validate: Boolean) = form.bind(specs.map {
                val value = values[it.id].orEmpty()
                CredentialFieldState(it.id, value, error = if (validate && value.isBlank()) "Required" else null)
            })
            bind(false)
            val dialog = MaterialAlertDialogBuilder(this).setTitle("Sign in")
                .setView(ScrollView(this).apply { setPadding(dp(20),dp(8),dp(20),0); addView(form.view) })
                .setNegativeButton("Cancel", null).setPositiveButton("Continue", null).show()
            dialog.setOnDismissListener { form.close(); values.clear() }
            dialog.getButton(-1).setOnClickListener {
                if (specs.any { values[it.id].isNullOrBlank() }) { bind(true); return@setOnClickListener }
                val login = JSONObject().put("user", values.getValue(Login.USER).trim())
                if (manual) model.send("connect", login.put("host", values.getValue(Login.HOST).trim()).put("password", values[Login.PASSWORD]))
                else model.send("oauth", login.put("provider", if (i == 0) "google" else "microsoft"))
                dialog.dismiss()
            }
        }
    }

    private inner class Messages : BaseAdapter() {
        var items = listOf<JSONObject>()
        val selection: MutableSet<Int> = linkedSetOf()
        fun clearSelection() {
            if (selection.isEmpty()) return
            selection.clear()
            render()
        }
        private fun toggle(id: Int) {
            if (!selection.add(id)) selection.remove(id)
            render()
        }
        private fun timestamp(millis: Long): String {
            val time = java.time.Instant.ofEpochMilli(millis).atZone(java.time.ZoneId.systemDefault()).toLocalDate()
            val flags = when (java.time.temporal.ChronoUnit.DAYS.between(time, java.time.LocalDate.now())) {
                0L -> DateUtils.FORMAT_SHOW_TIME
                in 1L..6L -> DateUtils.FORMAT_SHOW_WEEKDAY or DateUtils.FORMAT_ABBREV_WEEKDAY
                else -> DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH
            }
            return DateUtils.formatDateTime(this@MainActivity, millis, flags)
        }
        override fun getCount() = items.size
        override fun getItem(position: Int) = items[position]
        override fun getItemId(position: Int) = items[position].getLong("id")
        private val backgrounds by lazy {
            resources.getIntArray(if (dark) MailUi.array.contact_picture_fallback_background_colors_dark
                else MailUi.array.contact_picture_fallback_background_colors_light)
        }
        override fun getView(position: Int, convert: View?, parent: ViewGroup): View {
            val row = convert as? NativeMessageItemView ?: NativeMessageItemView(
                this@MainActivity, palette, backgrounds,
                onOpen = { if (selection.isEmpty()) model.send("read", it) else toggle(it) },
                onSelect = ::toggle,
                onStar = { model.send("star", it) },
                onSeen = { model.send("seen", it) },
                showAvatar = mailSettings.contactPicture, senderFirst = mailSettings.senderAboveSubject,
                previewLines = mailSettings.previewLines, swipe = mailSettings.swipe,
            )
            val item = items[position]
            val message = NativeMessageItemView.Message(
                item.getInt("id"), item.label("subject"), item.label("sender"), item.label("address"),
                item.label("preview"), item.optBoolean("read"), item.optBoolean("star"),
                answered = item.optBoolean("answered"), forwarded = item.optBoolean("forwarded"),
                attachments = item.optBoolean("attachments"), threadCount = item.optInt("threadCount"),
            )
            row.bind(message, message.id in selection, if (item.isNull("date")) "" else timestamp(item.getLong("date")))
            return row
        }
    }

    override fun onResume() {
        super.onResume()
        app.smallthingz.bettermail.mcp.McpTools.foreground = java.lang.ref.WeakReference(this)
    }

    override fun onPause() {
        if (app.smallthingz.bettermail.mcp.McpTools.foreground.get() === this)
            app.smallthingz.bettermail.mcp.McpTools.foreground.clear()
        super.onPause()
    }

    override fun onStop() {
        drawer.close()
        editor?.retain()
        super.onStop()
    }

    override fun onDestroy() {
        web?.let { content.removeView(it); it.destroy() }
        super.onDestroy()
    }
}
