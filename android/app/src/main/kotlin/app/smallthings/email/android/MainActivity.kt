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
import smallthingz.ui.components.NativeUiAppearance

internal fun JSONArray.objects() = List(length()) { getJSONObject(it) }
internal fun JSONObject.label(key: String) = if (isNull(key)) "" else optString(key)

class MainActivity : AppCompatActivity() {
    internal val model by viewModels<MailModel>()
    internal val dark get() = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
    internal val controls by lazy { ControlTheme.resolve(this, dark) }
    internal val palette by lazy { NativeUiAppearance.Default.resolveColorScheme(this, dark) }
    internal fun dp(n: Int) = (n * resources.displayMetrics.density + .5f).toInt()
    internal fun column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    internal fun field(label: String, secret: Boolean = false) = EditText(this).apply {
        hint = label
        setSingleLine()
        isSaveEnabled = false
        if (secret) inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
    }
    private val root by lazy { column() }
    private val toolbar by lazy { MaterialToolbar(this) }
    private val progress by lazy { ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { isIndeterminate = true } }
    private val search by lazy { field("Filter this page") }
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

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        root.setBackgroundColor(palette.surface)
        root.addView(toolbar)
        root.addView(progress, -1, dp(3))
        root.addView(search, LinearLayout.LayoutParams(-1, dp(52)).apply { setMargins(dp(16),0,dp(16),0) })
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
        list.setOnItemClickListener { _, _, position, _ -> model.send("read", rows.items[position].getInt("id")) }
        search.setText(model.filter)
        search.doAfterTextChanged { model.filter = it.toString(); filter() }
        compose.setImageResource(android.R.drawable.ic_menu_edit)
        compose.contentDescription = "Compose"
        compose.setOnClickListener { model.send("compose") }
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime() or WindowInsetsCompat.Type.displayCutout())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        setContentView(root)
        model.start(intent.data?.takeIf { it.scheme.equals("mailto", true) }?.toString())
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { model.page.collect { render() } }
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
            it.label("sender").contains(model.filter, true) || it.label("subject").contains(model.filter, true)
        }
        rows.notifyDataSetChanged()
    }

    private fun render() {
        val page = model.page.value
        val folders = page.optJSONArray("folders")?.objects().orEmpty()
        val folder = folders.getOrNull(page.optInt("folder", -1))
        val row = page.optJSONArray("rows")?.optJSONObject(page.optInt("selected",-1))
        val reading = model.reading && row != null
        back.isEnabled = reading
        toolbar.menu.clear()
        toolbar.title = if (reading) row?.label("subject") else folder?.label("name") ?: "MyMail"
        toolbar.navigationIcon = null
        fun action(title: String, icon: Int = 0, handler: () -> Unit) {
            toolbar.menu.add(title).apply {
                if (icon != 0) { setIcon(icon); setShowAsAction(android.view.MenuItem.SHOW_AS_ACTION_IF_ROOM) }
                setOnMenuItemClickListener { if (!model.busy.value || authorizing) handler(); true }
            }
        }
        if (reading) {
            toolbar.setNavigationIcon(androidx.appcompat.R.drawable.abc_ic_ab_back_material)
            toolbar.navigationContentDescription = "Back"
            toolbar.setNavigationOnClickListener { back.handleOnBackPressed() }
            val starred = row.optBoolean("star")
            action(if (starred) "Remove star" else "Star", if (starred) android.R.drawable.btn_star_big_on else android.R.drawable.btn_star_big_off) {
                model.send("star", row.getInt("id"))
            }
            if (page.optBoolean("reply")) action("Reply", android.R.drawable.ic_menu_revert) {
                editor = Composer(this, page.getJSONObject("replyFields"))
            }
            val parts = page.optJSONArray("files")?.objects().orEmpty()
            if (parts.isNotEmpty()) action("Attachments", android.R.drawable.ic_menu_save) {
                choose("Attachments", parts.map { it.getString("name") }) { i ->
                    pendingName = parts[i].getString("name")
                    model.send("attachment", parts[i].getLong("id"))
                }
            }
            action(if (row.optBoolean("read")) "Mark unread" else "Mark read") { model.send("seen", row.getInt("id")) }
            display(page)
        } else {
            if (folder != null) {
                toolbar.setNavigationIcon(android.R.drawable.ic_menu_sort_by_size)
                toolbar.navigationContentDescription = "Folders"
                toolbar.setNavigationOnClickListener {
                    choose("Folders", folders.map { it.label("name") + it.optInt("unread").takeIf { n -> n > 0 }?.let { n -> "  ($n)" }.orEmpty() }) {
                        list.setSelection(0)
                        model.send("folder", it)
                    }
                }
                action("Refresh", android.R.drawable.ic_popup_sync) { model.send("refresh") }
                if (page.optBoolean("newer")) action("Newer", android.R.drawable.ic_media_previous) { model.send("newer") }
                if (page.optBoolean("older")) action("Older", android.R.drawable.ic_media_next) { model.send("older") }
            }
            if (authorizing) action("Cancel sign-in", android.R.drawable.ic_menu_close_clear_cancel) { model.stopPolling() }
            else if (folder != null) action("Accounts", android.R.drawable.ic_menu_manage) { accounts() }
            if (search.text.toString() != model.filter) search.setText(model.filter)
            filter()
        }
        web?.isVisible = reading
        list.isVisible = !reading && folder != null
        search.isVisible = list.isVisible
        compose.isVisible = !reading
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

    private fun display(page: JSONObject) {
        val body = page.label("rich") to page.label("body")
        if (rendered == body) return
        val view = web ?: WebView(this).apply {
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
        fun color(value: Int) = "#%06x".format(value and 0xffffff)
        val html = body.first.ifEmpty { "<div style='white-space:pre-wrap'>" + TextUtils.htmlEncode(body.second) + "</div>" }
        val document = """<!doctype html><meta name="viewport" content="width=device-width,initial-scale=1">
          <meta http-equiv="Content-Security-Policy" content="default-src 'none';style-src 'unsafe-inline'">
          <style>body{background:${color(palette.surface)};color:${color(palette.onSurface)};font:17px/1.5 sans-serif;
          margin:16px;overflow-wrap:anywhere}a{color:${color(palette.primary)}}table{max-width:100%;border-collapse:collapse}</style>$html"""
        view.setBackgroundColor(palette.surface)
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

    private fun signIn() {
        choose("Connect account", listOf("Google", "Microsoft", "IMAP over TLS")) { i ->
            val manual = i == 2
            val user = field(if (manual) "Username" else "Email")
            val host = field("IMAP server · 993")
            val password = field("App password", true)
            val form = column().apply {
                setPadding(dp(20), 0, dp(20), 0)
                addView(user)
                if (manual) { addView(host); addView(password) }
            }
            val dialog = MaterialAlertDialogBuilder(this).setTitle("Sign in").setView(form)
                .setNegativeButton("Cancel", null).setPositiveButton("Continue", null).show()
            dialog.getButton(-1).setOnClickListener {
                val missing = listOf(user, host, password).take(if (manual) 3 else 1).firstOrNull { it.text.isBlank() }
                if (missing != null) { missing.error = "Required"; return@setOnClickListener }
                val login = JSONObject().put("user", user.text.toString().trim())
                if (manual) model.send("connect", login.put("host", host.text.toString().trim()).put("password", password.text.toString()))
                else model.send("oauth", login.put("provider", if (i == 0) "google" else "microsoft"))
                password.text.clear()
                dialog.dismiss()
            }
        }
    }

    private inner class Messages : BaseAdapter() {
        var items = listOf<JSONObject>()
        override fun getCount() = items.size
        override fun getItem(position: Int) = items[position]
        override fun getItemId(position: Int) = items[position].getLong("id")
        override fun getView(position: Int, convert: View?, parent: ViewGroup): View {
            val item = items[position]
            val view = convert as? LinearLayout ?: column().apply {
                setPadding(dp(20),dp(11),dp(20),dp(11))
                val line = LinearLayout(context)
                line.addView(TextView(context).apply { textSize = 16f; maxLines = 1; ellipsize = TextUtils.TruncateAt.END },
                    LinearLayout.LayoutParams(0,-2,1f))
                line.addView(TextView(context).apply { textSize = 13f; setTextColor(palette.primary) })
                addView(line)
                addView(TextView(context).apply { textSize = 15f; maxLines = 2; ellipsize = TextUtils.TruncateAt.END })
            }
            val line = view.getChildAt(0) as LinearLayout
            val weight = if (item.optBoolean("read")) Typeface.NORMAL else Typeface.BOLD
            (line.getChildAt(0) as TextView).apply {
                text = item.label("sender").ifBlank { "Unknown sender" }
                setTypeface(null, weight)
            }
            (line.getChildAt(1) as TextView).text = (if (item.optBoolean("star")) "★  " else "") +
                if (item.isNull("date")) "" else DateUtils.getRelativeTimeSpanString(item.getLong("date")).toString()
            (view.getChildAt(1) as TextView).apply {
                text = item.label("subject").ifBlank { "(No subject)" }
                setTypeface(null, weight)
            }
            return view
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
