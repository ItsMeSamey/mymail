package app.smallthings.email.android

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
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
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
import smallthingz.ui.components.NativeColorScheme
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
    internal val palette by lazy { NativeColorScheme.resolve(this, dark) }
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
    private val toolbar by lazy { MaterialToolbar(this) }
    private val progress by lazy { ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { isIndeterminate = true } }
    private val search by lazy { field("Search this page").apply {
        background = null
        setTextColor(palette.onSurface)
        setHintTextColor(palette.onSurfaceVariant)
        setPaddingRelative(dp(18), 0, dp(16), 0)
        textSize = 16f
        imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
    } }
    private val searchBar by lazy { NativeGroupLayout(this, 26f).apply {
        setPaletteImmediately(palette.surfaceContainerHigh, android.graphics.Color.TRANSPARENT)
        addRow(search, NativeGroupLayout.LayoutParams(-1, dp(48)))
    } }
    private val list by lazy { ListView(this).apply { divider = null; isVerticalScrollBarEnabled = false } }
    private val content by lazy { FrameLayout(this) }
    private val empty by lazy { column().apply { gravity = Gravity.CENTER } }
    private val compose by lazy { FloatingActionButton(this) }
    private val rows = Messages()
    private var web: WebView? = null
    private var rendered: Pair<String, String>? = null
    private var authorizing = false
    private var pendingName = ""
    internal var editor: Composer? = null
    private val back by lazy {
        onBackPressedDispatcher.addCallback(this, false) {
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
        DynamicColors.applyToActivityIfAvailable(this)
        super.onCreate(state)
        toolbar.setBackgroundColor(palette.surface)
        toolbar.setTitleTextColor(palette.onSurface)
        toolbar.setTitleTextAppearance(this, com.google.android.material.R.style.TextAppearance_Material3_TitleLarge)
        progress.indeterminateTintList = ColorStateList.valueOf(palette.primary)
        root.setBackgroundColor(palette.surface)
        root.addView(toolbar)
        root.addView(progress, -1, dp(3))
        root.addView(searchBar, LinearLayout.LayoutParams(-1, -2).apply { setMargins(dp(12),0,dp(12),dp(8)) })
        root.addView(content, LinearLayout.LayoutParams(-1, 0, 1f))
        content.addView(list)
        content.addView(empty)
        content.addView(compose, FrameLayout.LayoutParams(-2,-2, Gravity.END or Gravity.BOTTOM).apply {
            marginEnd = dp(20)
            bottomMargin = dp(20)
        })
        list.setPadding(dp(12), 0, dp(12), dp(96))
        list.clipToPadding = false
        list.adapter = rows
        search.setText(model.filter)
        search.doAfterTextChanged { model.filter = it.toString(); filter() }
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
                    if (!busy) { authorizing = false; editor?.enable(); render() }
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
        back.isEnabled = reading || selecting
        toolbar.menu.clear()
        toolbar.title = if (reading) "" else folder?.label("name") ?: "MyMail"
        toolbar.navigationIcon = null
        fun action(title: String, symbol: Glyph? = null, handler: () -> Unit) {
            toolbar.menu.add(title).apply {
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
            toolbar.title = entries.size.toString()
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
            if (page.optBoolean("reply")) action("Reply", Glyph.Undo) {
                editor = Composer(this, page.getJSONObject("replyFields"))
            }
            if (page.optBoolean("trash")) action("Trash", Glyph.Delete) {
                batch(listOf(row), "trash", row.getInt("id"))
            }
            val parts = page.optJSONArray("files")?.objects().orEmpty()
            if (parts.isNotEmpty()) action("Attachments", Glyph.Save) {
                choose("Attachments", parts.map { it.getString("name") }) { i ->
                    pendingName = parts[i].getString("name")
                    model.send("attachment", parts[i].getLong("id"))
                }
            }
            action(if (row.optBoolean("read")) "Mark unread" else "Mark read") { model.send("seen", row.getInt("id")) }
            display(page)
        } else {
            if (folder != null) {
                toolbar.setNavigationIcon(glyph(Glyph.Folder))
                toolbar.navigationContentDescription = "Folders"
                toolbar.setNavigationOnClickListener {
                    choose("Folders", folders.map { it.label("name") + it.optInt("unread").takeIf { n -> n > 0 }?.let { n -> "  ($n)" }.orEmpty() }) {
                        list.setSelection(0)
                        model.send("folder", it)
                    }
                }
                val stars = page.getJSONArray("rows").objects().filter { it.optBoolean("star") }
                if (stars.isNotEmpty()) action("Starred on page (${stars.size})") {
                    choose("Starred", stars.map { it.label("subject").ifBlank { "(No subject)" } }) { model.send("read", stars[it].getInt("id")) }
                }
                action("Refresh", if (resources.configuration.screenWidthDp < 300) null else Glyph.Loop) { model.send("refresh") }
                if (page.optBoolean("newer")) action("Newer") { model.send("newer") }
                if (page.optBoolean("older")) action("Older") { model.send("older") }
            }
            if (authorizing) action("Cancel sign-in", Glyph.Close) { model.stopPolling() }
            else if (folder != null) action("Accounts", Glyph.Settings) { accounts() }
            if (search.text.toString() != model.filter) search.setText(model.filter)
            filter()
        }
        web?.isVisible = reading
        list.isVisible = !reading && folder != null
        searchBar.isVisible = list.isVisible && !selecting
        compose.isVisible = !reading && !selecting
        empty.isVisible = !reading && (folder == null || rows.items.isEmpty())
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

    private fun reader(): WebView = web ?: WebView(this).apply {
            visibility = View.GONE
            isVerticalScrollBarEnabled = false
            setBackgroundColor(palette.surface)
            settings.apply {
                javaScriptEnabled = false
                blockNetworkLoads = true
                allowFileAccess = false
                allowContentAccess = false
                domStorageEnabled = false
                setBuiltInZoomControls(true)
                displayZoomControls = false
                textZoom = (resources.configuration.fontScale * 100).toInt()
            }
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    if (request.hasGesture() && request.url.scheme in listOf("http", "https")) {
                        MaterialAlertDialogBuilder(this@MainActivity).setMessage(request.url.toString())
                            .setNegativeButton("Cancel", null).setPositiveButton("Open") { _, _ ->
                                runCatching { startActivity(Intent(Intent.ACTION_VIEW, request.url)) }
                            }.show()
                    }
                    return true
                }
            }
            content.addView(this)
            web = this
        }

    private fun display(page: JSONObject) {
        val body = page.label("rich") to page.label("body")
        if (rendered == body) return
        val view = reader()
        fun color(value: Int) = "#%06x".format(value and 0xffffff)
        val html = body.first.ifEmpty { "<div style='white-space:pre-wrap'>" + TextUtils.htmlEncode(body.second) + "</div>" }
        val document = """<!doctype html><meta name="viewport" content="width=device-width,initial-scale=1">
          <meta http-equiv="Content-Security-Policy" content="default-src 'none';style-src 'unsafe-inline'">
          <style>body{background:${color(palette.surface)};color:${color(palette.onSurface)};font:17px/1.5 sans-serif;
          margin:16px;overflow-wrap:anywhere}a{color:${color(palette.primary)}}table{max-width:100%;border-collapse:collapse}td,th{padding:5px 9px;text-align:start}th{background:${color(palette.surfaceContainerHigh)}}</style>$html"""
        view.loadDataWithBaseURL(null, document, "text/html", "utf-8", null)
        rendered = body
    }

    internal fun choose(title: String, names: List<String>, onPick: (Int) -> Unit) {
        MaterialAlertDialogBuilder(this).setTitle(title).setItems(names.toTypedArray()) { _, i -> onPick(i) }.show()
    }

    private fun accounts() {
        val labels = model.accounts.value
        if (labels.isEmpty()) return signIn()
        choose("Accounts", labels + listOf("Add account", "Forget account")) { i ->
            when (i) {
                labels.size -> signIn()
                labels.size + 1 -> choose("Forget account", labels) { index ->
                    MaterialAlertDialogBuilder(this).setMessage("Forget ${labels[index]}?")
                        .setNegativeButton("Cancel", null).setPositiveButton("Forget") { _, _ -> model.forget(index) }.show()
                }
                else -> model.signIn(i)
            }
        }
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
        override fun getView(position: Int, convert: View?, parent: ViewGroup): View {
            val holder = convert?.tag as? InboxRow ?: InboxRow()
            holder.bind(items[position], position)
            return holder.group
        }

        private inner class InboxRow {
            private fun label(size: Float) = TextView(this@MainActivity).apply {
                textSize = size
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setTextColor(palette.onSurface)
            }

            private val initial = label(17f).apply {
                gravity = Gravity.CENTER
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                background = android.graphics.drawable.GradientDrawable().apply {
                    shape = android.graphics.drawable.GradientDrawable.OVAL
                }
                setOnClickListener { toggle(messageId) }
                isFocusable = false
            }
            private val subject = label(16f)
            private val sender = label(14f)
            private val preview = label(14f).apply { maxLines = 2 }
            private val date = label(12f).apply { maxEms = 6; gravity = Gravity.END }
            private var messageId = -1
            private val star = TextView(this@MainActivity).apply {
                textSize = 23f
                gravity = Gravity.CENTER
                isFocusable = false
                val ripple = android.util.TypedValue()
                context.theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, ripple, true)
                setBackgroundResource(ripple.resourceId)
                setOnClickListener { model.send("star", messageId) }
            }
            val group = smallthingz.ui.components.NativeGroupLayout(this@MainActivity).apply {
                tag = this@InboxRow
                val row = LinearLayout(context).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    setPaddingRelative(dp(16), dp(4), dp(8), dp(4))
                    addView(initial, LinearLayout.LayoutParams(dp(40), dp(40)).apply { marginEnd = dp(16) })
                    addView(column().apply {
                        setPaddingRelative(0, dp(4), dp(6), dp(4))
                        addView(subject)
                        addView(sender)
                        addView(preview)
                    }, LinearLayout.LayoutParams(0, -2, 1f))
                    addView(column().apply {
                        gravity = Gravity.END
                        date.setPaddingRelative(0, dp(4), dp(8), 0)
                        addView(date)
                        addView(star, dp(48), dp(48))
                    })
                    background = android.graphics.drawable.RippleDrawable(
                        android.content.res.ColorStateList.valueOf(palette.onSurface and 0xffffff or 0x18000000),
                        null, android.graphics.drawable.ColorDrawable(android.graphics.Color.WHITE))
                    setOnClickListener { if (selection.isEmpty()) model.send("read", messageId) else toggle(messageId) }
                    setOnLongClickListener { toggle(messageId); true }
                    bindSwipe(this)
                }
                addRow(row)
            }

            private fun bindSwipe(row: View) {
                var dx = 0f
                val gestures = android.view.GestureDetector(row.context, object : android.view.GestureDetector.SimpleOnGestureListener() {
                    override fun onDown(e: android.view.MotionEvent): Boolean {
                        dx = 0f
                        return true
                    }
                    override fun onScroll(start: android.view.MotionEvent?, e: android.view.MotionEvent, x: Float, y: Float): Boolean {
                        if (start == null) return false
                        val offset = e.rawX - start.rawX
                        if (dx == 0f && kotlin.math.abs(offset) < 1.5f * kotlin.math.abs(e.rawY - start.rawY)) return false
                        row.parent.requestDisallowInterceptTouchEvent(true)
                        row.cancelLongPress()
                        row.isPressed = false
                        dx = offset
                        row.translationX = dx.coerceIn(-dp(88).toFloat(), dp(88).toFloat())
                        return true
                    }
                }).apply { setIsLongpressEnabled(false) }
                row.setOnTouchListener { view, e ->
                    gestures.onTouchEvent(e)
                    if (dx == 0f) return@setOnTouchListener false
                    if (e.actionMasked == android.view.MotionEvent.ACTION_UP || e.actionMasked == android.view.MotionEvent.ACTION_CANCEL) {
                        view.animate().translationX(0f).setDuration(150).start()
                        if (e.actionMasked == android.view.MotionEvent.ACTION_UP) {
                            if (dx <= -dp(56)) model.send("seen", messageId)
                            else if (dx >= dp(56)) toggle(messageId)
                        }
                        dx = 0f
                    }
                    true
                }
            }

            fun bind(item: JSONObject, position: Int) {
                messageId = item.getInt("id")
                val read = item.optBoolean("read")
                val starred = item.optBoolean("star")
                group.setJoinedEdges(smallthingz.ui.components.NativeGroupEdges(position == 0, position == items.lastIndex))
                val selected = messageId in selection
                group.isSelected = selected
                group.setPaletteImmediately(when {
                    selected -> palette.secondaryContainer
                    read -> palette.surfaceContainerLow
                    else -> palette.surfaceContainerHigh
                }, 0)
                val name = item.label("sender").trim().ifBlank { "Unknown sender" }
                val (fill, ink) = when {
                    selected -> palette.primary to palette.onPrimary
                    name.hashCode().mod(3) == 0 -> palette.tertiaryContainer to palette.onTertiaryContainer
                    name.hashCode().mod(3) == 1 -> palette.primaryContainer to palette.onPrimaryContainer
                    else -> palette.secondaryContainer to palette.onSecondaryContainer
                }
                (initial.background as android.graphics.drawable.GradientDrawable).setColor(fill)
                initial.setTextColor(ink)
                initial.isVisible = resources.configuration.run { screenWidthDp >= 320 * fontScale.coerceAtLeast(1f) }
                initial.text = if (selected) "✓" else name.substring(0, name.offsetByCodePoints(0, 1)).uppercase()
                val tone = if (selected) palette.onSecondaryContainer else palette.onSurface
                val detail = if (selected) tone else palette.onSurfaceVariant
                val weight = if (read) Typeface.NORMAL else Typeface.BOLD
                val thread = item.label("thread")
                val nested = thread.isNotEmpty() && items.getOrNull(position - 1)?.label("thread") == thread
                subject.text = (if (nested) "↳ " else "") + item.label("subject").ifBlank { "(No subject)" }
                subject.setTypeface(null, weight)
                subject.setTextColor(tone)
                sender.text = name
                sender.setTypeface(null, weight)
                sender.setTextColor(if (read) detail else tone)
                preview.text = item.label("preview").trim()
                preview.isVisible = preview.text.isNotEmpty()
                preview.setTextColor(detail)
                date.isVisible = !item.isNull("date")
                if (date.isVisible) date.text = timestamp(item.getLong("date"))
                date.setTextColor(if (read || selected) detail else palette.primary)
                star.contentDescription = if (starred) "Remove star" else "Star"
                star.text = if (starred) "★" else "☆"
                star.setTextColor(if (starred) palette.primary else palette.onSurfaceVariant)
            }
        }
    }

    override fun onStop() {
        editor?.retain()
        super.onStop()
    }

    override fun onDestroy() {
        web?.let { content.removeView(it); it.destroy() }
        super.onDestroy()
    }
}
