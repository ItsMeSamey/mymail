package app.smallthingz.bettermail

import smallthingz.ui.email.ReaderHeaderActions
import android.content.Intent
import android.text.TextUtils
import android.text.format.DateUtils
import android.view.Gravity
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ImageButton
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import smallthingz.ui.controls.ControlStyle
import androidx.core.view.isVisible
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import org.json.JSONObject
import smallthingz.ui.components.NativeText
import smallthingz.ui.components.NativeTextStyle

/** Keep Chromium at viewport size. The native header travels with the same scroll offset. */
internal class MessageReader(private val ui: MainActivity) : FrameLayout(ui) {
    private val colors = ui.palette
    private fun dp(value: Int) = ui.dp(value)
    private fun label(size: Float, line: Float, weight: Int = 400) =
        NativeText(ui, colors.pageControls, NativeTextStyle(size, line, weight)).apply {
            ellipsize = TextUtils.TruncateAt.END
            maxLines = 1
            setTextColor(if (size < 16f) colors.onSurfaceVariant else colors.onSurface)
        }

    private val controls = ControlStyle(ui, colors.pageControls)
    internal val senderHeading = ReaderSenderHeading(ui) {
        activePage()?.let { page ->
            val row = page.getJSONArray("rows").getJSONObject(page.getInt("selected"))
            MaterialAlertDialogBuilder(ui).setTitle(row.label("sender"))
                .setMessage(row.label("address")).setPositiveButton("OK", null).show()
        }
    }
    private val subject = label(22f, 28f, 700).apply {
        maxLines = 3
        minimumHeight = dp(48)
        setPaddingRelative(0, dp(8), 0, dp(8))
        gravity = Gravity.CENTER_VERTICAL
        isAccessibilityHeading = true
        minimumWidth = dp(48)
        background = controls.background()
        setOnClickListener { maxLines = if (maxLines == 3) Int.MAX_VALUE else 3 }
        setOnLongClickListener {
            context.getSystemService(android.content.ClipboardManager::class.java)
                ?.setPrimaryClip(android.content.ClipData.newPlainText("Subject", text))
            true
        }
    }
    private val address = label(12f, 16f).apply { ellipsize = TextUtils.TruncateAt.MIDDLE }
    private val date = label(12f, 16f).apply { maxLines = 2 }
    private fun button(icon: Int, title: String, action: (JSONObject) -> Unit) = ImageButton(ui).apply {
        setImageResource(icon)
        setPadding(dp(12), dp(12), dp(12), dp(12))
        contentDescription = title
        tooltipText = title
        backgroundTintList = null
        background = controls.background()
        imageTintList = controls.foregroundStates(normal = colors.primary, selected = colors.primary)
        setOnClickListener { activePage()?.let(action) }
    }
    private val reply = button(R.drawable.ic_reply, "Reply", ui::reply)
    private val header = ui.column().apply {
        setBackgroundColor(colors.surface)
        for (field in listOf(subject, address, date)) {
            addView(field, LinearLayout.LayoutParams(-1, -2).apply {
                marginStart = dp(16)
                marginEnd = dp(16)
            })
        }
        addView(ReaderHeaderActions(ui).apply {
            setPaddingRelative(dp(8), 0, dp(8), 0)
            addView(reply, dp(48), dp(48))
            addView(button(R.drawable.ic_forward, "Forward", ::forward), dp(48), dp(48))
        }, -1, -2)
    }

    private fun activePage() = current?.takeIf {
        ui.model.reading && ui.model.page.value === it && !ui.model.busy.value && ui.editor == null
    }

    private fun forward(page: JSONObject) {
        val row = page.getJSONArray("rows").getJSONObject(page.getInt("selected"))
        ui.lifecycleScope.launch {
            val message = withContext(Dispatchers.Default) {
                val plain = page.label("body").substringAfter("\n\n")
                plain.ifBlank {
                    android.text.Html.fromHtml(page.label("rich").substringAfter("</p>"),
                        android.text.Html.FROM_HTML_MODE_COMPACT).toString()
                }
            }
            if (activePage() !== page) return@launch
            val title = row.label("subject")
            val sender = row.label("address").ifBlank { row.label("sender") }
            ui.editor = Composer(ui, JSONObject().put("subject", "Fwd: $title")
                .put("body", "\n\n---------- Forwarded message ----------\nFrom: $sender\nSubject: $title\n\n$message"))
        }
    }

    private val browser = WebView(ui).apply {
        isVerticalScrollBarEnabled = false
        isHorizontalScrollBarEnabled = false
        setBackgroundColor(colors.surface)
        settings.apply {
            javaScriptEnabled = false
            blockNetworkLoads = true
            allowFileAccess = false
            allowContentAccess = false
            domStorageEnabled = false
            builtInZoomControls = true
            displayZoomControls = false
            textZoom = (resources.configuration.fontScale * ui.mailSettings.fontPercent).toInt()
        }
        setOnScrollChangeListener { _, _, y, _, _ -> header.translationY = -y.toFloat() }
        webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                if (request.hasGesture() && request.url.scheme in listOf("http", "https")) {
                    MaterialAlertDialogBuilder(ui).setMessage(request.url.toString())
                        .setNegativeButton("Cancel", null).setPositiveButton("Open") { _, _ ->
                            runCatching { ui.startActivity(Intent(Intent.ACTION_VIEW, request.url)) }
                        }.show()
                }
                return true
            }
            override fun onPageCommitVisible(view: WebView, url: String?) { view.alpha = 1f }
            override fun onPageFinished(view: WebView, url: String?) { view.alpha = 1f }
        }
    }

    init {
        addView(browser)
        addView(header, -1, -2)
    }

    private var current: JSONObject? = null
    private var loaded: String? = null
    private var generation = 0
    private var fetching = false

    fun images(enabled: Boolean) {
        val rich = current?.label("rich") ?: return
        if (!rich.contains("<!--bm-image:") || fetching) return
        val token = ++generation
        fetching = true
        ui.lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                val request = JSONObject().put("action", "images").put("id", rich)
                    .put("enabled", enabled).put("path", ui.cacheDir.resolve("images").absolutePath)
                JSONObject(MailEngine.request(request.toString()))
            }
            if (token != generation) return@launch
            fetching = false
            if (result.has("html") && result.label("html").contains("<img ")) {
                loaded = result.label("html")
                documentWidth = 0
                requestLayout()
            }
            if (enabled && result.optBoolean("missing", true)) ui.notice("Some images were unavailable")
        }
    }

    private var documentInset = 0
    private var documentWidth = 0

    private fun timestamp(millis: Long): String {
        val time = java.time.Instant.ofEpochMilli(millis).atZone(java.time.ZoneId.systemDefault()).toLocalDate()
        val flags = when (java.time.temporal.ChronoUnit.DAYS.between(time, java.time.LocalDate.now())) {
            0L -> DateUtils.FORMAT_SHOW_TIME
            in 1L..6L -> DateUtils.FORMAT_SHOW_WEEKDAY or DateUtils.FORMAT_ABBREV_WEEKDAY
            else -> DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH
        }
        return DateUtils.formatDateTime(ui, millis, flags)
    }

    fun display(page: JSONObject) {
        val row = page.getJSONArray("rows").getJSONObject(page.getInt("selected"))
        val previous = current
        current = page
        reply.isEnabled = page.optBoolean("reply")
        if (previous === page || (previous != null && previous.opt("rich") == page.opt("rich") &&
                previous.opt("body") == page.opt("body") && previous.opt("selected") == page.opt("selected") &&
                previous.opt("folder") == page.opt("folder") &&
                previous.optJSONArray("rows")?.optJSONObject(page.getInt("selected"))?.opt("key") == row.opt("key"))) return
        generation++
        fetching = false
        loaded = null
        images(false)
        val email = row.label("address").trim()
        val name = row.label("sender").trim().takeUnless { it.isBlank() || it.equals(email, true) } ?: "From"
        subject.maxLines = 3
        subject.text = row.label("subject").ifBlank { "(No subject)" }
        senderHeading.bindSender(name, email)
        address.text = email
        address.isVisible = email.isNotBlank()
        date.isVisible = !row.isNull("date")
        if (date.isVisible) date.text = timestamp(row.getLong("date"))
        browser.alpha = 0f
        browser.scrollTo(0, 0)
        header.translationY = 0f
        documentWidth = 0
        requestLayout()
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        val page = current ?: return
        if (width == 0 || (width == documentWidth && header.height == documentInset)) return
        documentInset = header.height
        documentWidth = width
        fun color(value: Int) = "#%06x".format(value and 0xffffff)
        // Both shared body formats start with a generated subject and sender.
        val rich = loaded ?: page.label("rich")
        val html = if (rich.isNotEmpty()) rich.substringAfter("</p>") else
            "<div style='white-space:pre-wrap'>" + TextUtils.htmlEncode(page.label("body").substringAfter("\n\n")) + "</div>"
        val inset = header.height / resources.displayMetrics.density
        val document = """<!doctype html><meta name="viewport" content="width=device-width,initial-scale=1">
          <meta http-equiv="Content-Security-Policy" content="default-src 'none';style-src 'unsafe-inline'; img-src data:">
          <style>body{background:${color(colors.surface)};color:${color(colors.onSurface)};font:16px/1.5 sans-serif;
          margin:0 16px 24px;padding-top:${inset}px;overflow-wrap:anywhere}a{color:${color(colors.primary)}}
          img{max-width:100%;height:auto}table{max-width:100%;border-collapse:collapse}td,th{padding:5px 9px;text-align:start}
          th{background:${color(colors.surfaceContainerHigh)}}</style>$html"""
        browser.loadDataWithBaseURL(null, document, "text/html", "utf-8", null)
    }

    fun destroy() {
        removeView(browser)
        browser.destroy()
    }
}
