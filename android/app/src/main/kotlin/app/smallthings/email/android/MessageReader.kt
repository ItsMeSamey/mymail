package app.smallthings.email.android

import android.content.Intent
import android.text.TextUtils
import android.text.format.DateUtils
import android.view.Gravity
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.core.view.isVisible
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import org.json.JSONObject
import smallthingz.ui.components.NativeBadge
import smallthingz.ui.components.NativeBadgeStyle
import smallthingz.ui.components.NativeSurfaceStyle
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

    private val subject = label(22f, 28f, 700).apply {
        maxLines = 3
        minimumHeight = dp(48)
        setPaddingRelative(0, dp(8), 0, dp(8))
        gravity = Gravity.CENTER_VERTICAL
        isAccessibilityHeading = true
    }
    private val sender = label(16f, 24f)
    private val address = label(12f, 16f).apply { ellipsize = TextUtils.TruncateAt.MIDDLE }
    private val date = label(12f, 16f).apply { maxLines = 2 }
    private val avatar = NativeBadge(ui, colors.pageControls, NativeBadgeStyle(
        surface = NativeSurfaceStyle(colors.primaryContainer, cornerRadiusDp = 24f),
        contentColor = colors.onPrimaryContainer, textStyle = NativeTextStyle(20f, weight = 600),
        singleLine = true,
    ))
    private val header = ui.column().apply {
        setPaddingRelative(dp(16), 0, dp(16), 0)
        setBackgroundColor(colors.surface)
        addView(subject, -1, -2)
        addView(LinearLayout(ui).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(16), 0, dp(16))
            addView(avatar, LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginEnd = dp(16) })
            addView(ui.column().apply {
                addView(sender)
                addView(address)
                addView(date)
            }, LinearLayout.LayoutParams(0, -2, 1f))
        }, -1, -2)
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
            textZoom = (resources.configuration.fontScale * 100).toInt()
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
    private var documentWidth = 0

    fun display(page: JSONObject) {
        val row = page.getJSONArray("rows").getJSONObject(page.getInt("selected"))
        val previous = current
        if (previous === page || (previous != null && previous.opt("rich") == page.opt("rich") &&
                previous.opt("body") == page.opt("body") && previous.opt("selected") == page.opt("selected") &&
                previous.opt("folder") == page.opt("folder") &&
                previous.optJSONArray("rows")?.optJSONObject(page.getInt("selected"))?.opt("key") == row.opt("key"))) return
        current = page
        val name = row.label("sender").trim().ifBlank { "Unknown sender" }
        subject.text = row.label("subject").ifBlank { "(No subject)" }
        sender.text = name
        address.text = row.label("address")
        address.isVisible = address.text.isNotBlank() && address.text.toString() != name
        date.isVisible = !row.isNull("date")
        if (date.isVisible) date.text = DateUtils.formatDateTime(ui, row.getLong("date"),
            DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_MONTH)
        avatar.setContent(null, name.substring(0, name.offsetByCodePoints(0, 1)).uppercase())
        browser.alpha = 0f
        browser.scrollTo(0, 0)
        header.translationY = 0f
        documentWidth = 0
        requestLayout()
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        val page = current ?: return
        if (width == documentWidth || width == 0) return
        documentWidth = width
        fun color(value: Int) = "#%06x".format(value and 0xffffff)
        // Both shared body formats start with a generated subject and sender.
        val rich = page.label("rich")
        val html = if (rich.isNotEmpty()) rich.substringAfter("</p>") else
            "<div style='white-space:pre-wrap'>" + TextUtils.htmlEncode(page.label("body").substringAfter("\n\n")) + "</div>"
        val inset = header.height / resources.displayMetrics.density
        val document = """<!doctype html><meta name="viewport" content="width=device-width,initial-scale=1">
          <meta http-equiv="Content-Security-Policy" content="default-src 'none';style-src 'unsafe-inline'">
          <style>body{background:${color(colors.surface)};color:${color(colors.onSurface)};font:16px/1.5 sans-serif;
          margin:0 16px 24px;padding-top:${inset}px;overflow-wrap:anywhere}a{color:${color(colors.primary)}}
          table{max-width:100%;border-collapse:collapse}td,th{padding:5px 9px;text-align:start}
          th{background:${color(colors.surfaceContainerHigh)}}</style>$html"""
        browser.loadDataWithBaseURL(null, document, "text/html", "utf-8", null)
    }

    fun destroy() {
        removeView(browser)
        browser.destroy()
    }
}
