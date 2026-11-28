package app.smallthings.email.visual

import android.content.ComponentName
import android.content.Intent
import android.content.res.Configuration
import android.content.res.Resources
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Rect
import android.graphics.RectF
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.Window
import android.view.ViewGroup
import android.view.autofill.AutofillManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ScrollView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.fragment.app.FragmentActivity
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.smallthings.email.core.ui.theme.api.nativeColorScheme
import app.smallthings.email.core.ui.theme.api.nativeThemeIsDark
import app.smallthings.email.legacy.LegacyMail
import app.smallthings.email.legacy.mailstore.MessageViewInfo
import app.smallthings.email.legacy.ui.R
import app.smallthings.email.legacy.ui.helper.SizeFormatter
import app.smallthings.email.legacy.view.MessageWebView
import app.smallthings.email.visual.VisualLargeTextComponentFactory.Companion.LARGE_TEXT_MODE
import app.smallthings.email.visual.VisualLargeTextComponentFactory.Companion.MODE_EXTRA
import app.smallthings.email.visual.VisualLargeTextComponentFactory.Companion.NONCE_EXTRA
import java.io.File
import kotlin.math.abs
import kotlin.math.roundToInt
import app.smallthings.email.visual.ReaderContentVisualFixtures.AttachmentPhase
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import smallthingz.ui.components.NativeMaterialButtonView
import smallthingz.ui.components.NativeSettingsRow
import app.smallthings.email.feature.mail.message.reader.api.R as MessageReaderR

/** Actual reader content renderer: header/body only, excluding outer navigation chrome. */
@RunWith(AndroidJUnit4::class)
class ReaderContentCaptureTest {
    @Test
    fun captureActualReaderContent(): Unit = IsolatedVisualDisplay.runIfRequested {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("visualCapture") == "true")
        check(args.getString("visualFixtureScope") == "synthetic-reader-content")
        check(!args.getString("visualSourceRevision").isNullOrBlank())
        val id = checkNotNull(args.getString("visualFixture"))
        check(id in ReaderContentVisualFixtures.ids)
        val recovery = id == ReaderContentVisualFixtures.attachmentRecoveryId
        val authoredCard = id == ReaderContentVisualFixtures.newsletterCardId
        val newsletter = id == ReaderContentVisualFixtures.newsletterId || authoredCard
        val blockedImage = id == ReaderContentVisualFixtures.blockedImageId
        val paper = id in ReaderContentVisualFixtures.paperIds
        val emptyStyle = id in ReaderContentVisualFixtures.emptyStyleIds
        val compareCanvas = paper || emptyStyle
        val noInsetPaper = id == ReaderContentVisualFixtures.noInsetPaperId
        val prose = id in ReaderContentVisualFixtures.proseIds
        val largeText = args.getString("visualReaderLargeText") == "true"
        val badgeAccent = args.getString("visualReaderBadgeAccent")
        val badgeColor = when (badgeAccent) {
            null -> null
            "white" -> Color.WHITE
            "navy" -> Color.rgb(35, 55, 75)
            else -> error("Expected a synthetic white or navy badge accent")
        }
        check(badgeColor == null || (largeText && id == "reader-content-plain"))
        check(!prose || largeText)
        if (compareCanvas) check(IsolatedVisualDisplay.isActive() && (!largeText || noInsetPaper) && badgeColor == null &&
            !args.getString("visualRouteNonce").isNullOrBlank())
        val systemScale = Resources.getSystem().configuration.fontScale
        if (largeText) {
            check(IsolatedVisualDisplay.isActive() && !recovery)
            check(systemScale != 2f) {
                "The reader font-scale regression needs an existing system scale distinct from its 2.0 Activity override."
            }
        }
        val appScale = instrumentation.targetContext.applicationContext.resources.configuration.fontScale
        val theme = when {
            recovery || newsletter || prose || blockedImage || compareCanvas -> {
                check(IsolatedVisualDisplay.isActive())
                checkNotNull(args.getString("visualTheme"))
            }
            largeText -> args.getString("visualTheme") ?: "light"
            else -> null
        }
        check(theme == null || theme == "light" || theme == "dark")
        if (largeText) assertInkOracleControls()
        if (compareCanvas) assertLightBackdropControls()
        VisualFixtureAdapter.assertEmptyFixture(instrumentation.targetContext)
        var fixture: ReaderContentVisualFixtures.Session? = null
        var attachmentRecovery: ReaderContentVisualFixtures.AttachmentRecovery? = null
        lateinit var capture: WindowCapture
        capture = WindowCapture(instrumentation) {
            VisualFixtureAdapter.assertEmptyFixture(instrumentation.targetContext)
            capture.onMain {
                val ready = checkNotNull(fixture)
                ready.assertSafe()
                check(ready.isReady())
                check(views(ready.view).filterIsInstance<EditText>().all { it.text.isNullOrEmpty() })
            }
        }
        val activity = IsolatedVisualDisplay.startActivity(Intent().apply {
            val host = if (recovery || largeText || newsletter || blockedImage || compareCanvas) "NativeThemeFixtureActivity" else "VisualFixtureActivity"
            component = ComponentName(VisualFixtureAdapter.expectedPackage, "app.smallthings.email.visual.$host")
            if (theme != null) {
                putExtra("visualCapture", true)
                putExtra("visualTheme", theme)
            }
            if (largeText) {
                putExtra(MODE_EXTRA, LARGE_TEXT_MODE)
                putExtra(NONCE_EXTRA, checkNotNull(args.getString("visualRouteNonce")))
            }
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        }) as FragmentActivity
        var originalCallback: Window.Callback? = null
        try {
            capture.onMain {
                if (noInsetPaper && largeText) activity.window.decorView.layoutDirection = View.LAYOUT_DIRECTION_RTL
                originalCallback = activity.window.callback
                val callback = checkNotNull(originalCallback)
                activity.window.callback = object : Window.Callback by callback {
                    override fun dispatchTouchEvent(event: MotionEvent) = true
                    override fun dispatchKeyEvent(event: KeyEvent) = true
                    override fun dispatchGenericMotionEvent(event: MotionEvent) = true
                }
                activity.window.decorView.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
                activity.getSystemService(AutofillManager::class.java)?.cancel()
            }
            val phases = if (recovery) AttachmentPhase.entries else listOf(null)
            if (recovery) {
                attachmentRecovery = ReaderContentVisualFixtures.AttachmentRecovery(
                    instrumentation.targetContext, useDarkMode = theme == "dark",
                )
            }
            for (phase in phases) {
                val info = when {
                    newsletter -> ReaderContentVisualFixtures.extractNewsletter(theme == "dark", bothEdges = largeText, authoredCard = authoredCard)
                    emptyStyle -> ReaderContentVisualFixtures.extractEmptyStyleProse(id, theme == "dark")
                    paper -> ReaderContentVisualFixtures.extractWhiteSurface(id, theme == "dark")
                    blockedImage -> ReaderContentVisualFixtures.extractBlockedImage(theme == "dark", rtl = largeText)
                    prose -> ReaderContentVisualFixtures.extractProse(
                        dark = theme == "dark",
                        authoredInset = id == ReaderContentVisualFixtures.proseInsetControlId,
                    )
                    else -> phase?.let { checkNotNull(attachmentRecovery).extract(it) }
                }
                val expectedRows = info?.attachments.orEmpty().count { !it.inlineAttachment }
                capture.onMain {
                    val created = ReaderContentVisualFixtures.create(
                        activity, id, info,
                        stressPlainWrapping = largeText && id == "reader-content-plain",
                        badgeColor = badgeColor,
                    )
                    fixture = created
                    mountFixture(activity, created.view)
                }
                val deadline = SystemClock.uptimeMillis() + 15_000
                while (!capture.onMain {
                    val ready = checkNotNull(fixture)
                    ready.isReady() && (info == null || attachmentRows(ready.view).size == expectedRows)
                }) {
                    check(SystemClock.uptimeMillis() < deadline) { "Synthetic reader content did not become visually ready." }
                    SystemClock.sleep(100)
                }
                instrumentation.waitForIdleSync()
                val captureId = when {
                    badgeColor != null -> "$id-badge-$badgeAccent-$theme"
                    largeText && theme == "dark" -> "$id-font-scale-2-dark"
                    largeText -> "$id-font-scale-2"
                    newsletter || blockedImage || compareCanvas -> "$id-$theme"
                    phase == null -> id
                    else -> "reader-attachment-${phase.suffix}-$theme"
                }
                val witness = if (info == null || phase == null) null else {
                    val settled = CountDownLatch(1)
                    val initialScrollY = capture.onMain {
                        val root = checkNotNull(fixture).view
                        val scroll = root.findViewById<ScrollView>(R.id.message_scrollview)
                        val block = scroll.findViewById<View>(R.id.attachments_container)
                        val before = scroll.scrollY
                        // Ask the production reader to reveal all attachments together.
                        block.requestRectangleOnScreen(Rect(0, 0, block.width, block.height), true)
                        scroll.postOnAnimation {
                            scroll.postOnAnimation {
                                val fadeWaitMs = if (scroll.isVerticalScrollBarEnabled && scroll.isScrollbarFadingEnabled) {
                                    // An initially hidden scrollbar stays visible for at least 750 ms on API 35.
                                    maxOf(750L, scroll.scrollBarDefaultDelayBeforeFade.toLong()) +
                                        scroll.scrollBarFadeDuration.toLong()
                                } else {
                                    0L
                                }
                                scroll.postDelayed({
                                    scroll.postOnAnimation { scroll.postOnAnimation { settled.countDown() } }
                                }, fadeWaitMs)
                            }
                        }
                        before
                    }
                    check(settled.await(5, TimeUnit.SECONDS)) {
                        "Reader scroll and scrollbar fade did not settle for ${phase.suffix}."
                    }
                    instrumentation.waitForIdleSync()
                    capture.onMain {
                        assertAttachmentWitness(activity, checkNotNull(fixture), info, phase, checkNotNull(theme), initialScrollY)
                    }
                }
                val consentInline = if (blockedImage) capture.onMain {
                    val ready = checkNotNull(fixture)
                    val id = activity.resources.getIdentifier("show_pictures", "id", activity.packageName)
                    check(id != 0)
                    val action = checkNotNull(ready.view.findViewById<View>(id))
                    check(action.isEnabled && action.isClickable && action.hasOnClickListeners())
                    // This fixture hosts the reader header, without the selected page's toolbar/overflow.
                    if (!largeText || action.isShown) {
                        check(action.isShown)
                        fullyVisibleBounds(action) { "Inline image consent before capturing the body" }
                    }
                    action.isShown
                } else false
                var largeTextWitness: JSONObject? = null
                val bodyBounds: Rect? = if (largeText) {
                    val ready = checkNotNull(fixture)
                    largeTextWitness = capture.onMain { assertLargeTextReader(activity, ready, checkNotNull(theme)) }
                    val settled = CountDownLatch(1)
                    capture.onMain {
                        val body = ready.view.findViewById<MessageWebView>(R.id.message_content)
                        body.requestRectangleOnScreen(Rect(0, 0, body.width, minOf(body.height, 100)), true)
                        body.postOnAnimation { body.postOnAnimation { settled.countDown() } }
                    }
                    check(settled.await(5, TimeUnit.SECONDS))
                    capture.onMain { readerBodyBounds(activity, ready) }
                } else {
                    null
                }
                val messageBounds = if (newsletter || blockedImage || compareCanvas) {
                    bodyBounds ?: capture.onMain { readerBodyBounds(activity, checkNotNull(fixture)) }
                } else {
                    null
                }
                val png = capture.captureActivity(activity, captureId)
                if (compareCanvas) {
                    val ready = checkNotNull(fixture)
                    val bounds = checkNotNull(messageBounds)
                    val dark = theme == "dark"
                    val media = id == ReaderContentVisualFixtures.darkMediaPaperId
                    val web = capture.onMain { ready.view.findViewById<MessageWebView>(R.id.message_content) }
                    val palette = capture.onMain {
                        check(web.context.nativeThemeIsDark() == dark && ready.view.context.nativeThemeIsDark() == dark)
                        check(ready.isReady() && bounds == readerBodyBounds(activity, ready))
                        val colors = web.context.nativeColorScheme()
                        InkPalette(colors.surface, colors.onSurface, colors.primary,
                            smallthingz.ui.components.NativeUiAppearance.Default.backdrops.pageBackground(colors).paintedTextSurface.toInt())
                    }
                    val reference = if (!media) {
                        capture.onMain {
                            check(web.alpha == 1f && bounds == readerBodyBounds(activity, ready))
                            web.alpha = 0f
                        }
                        try {
                            capture.captureActivity(activity, "$captureId-native-reference").also {
                                capture.onMain { check(web.alpha == 0f && bounds == readerBodyBounds(activity, ready)) }
                            }
                        } finally {
                            capture.onMain { web.alpha = 1f }
                        }
                    } else null
                    capture.onMain { check(web.alpha == 1f && ready.isReady() && bounds == readerBodyBounds(activity, ready)) }
                    val paperWitness = if (emptyStyle) {
                        val native = checkNotNull(reference)
                        val witness = backdropPixels(bodySample(png, bounds), bodySample(native, bounds), bounds, palette, dark) {
                            reportBackdrop(it, png, native)
                        }
                        val expectedCssPx = if (id == ReaderContentVisualFixtures.emptyStyleSpacingId) 32 else 16
                        val density = activity.resources.displayMetrics.density
                        val (left, right) = measureInkGutters(png, bounds, palette)
                        // Rasterized glyphs include a small side bearing beyond the CSS box.
                        val range = ((expectedCssPx - 2) * density).roundToInt()..((expectedCssPx + 4) * density).roundToInt()
                        check(left in range && right in range) { "Expected ${expectedCssPx}px CSS inset; saw $left/$right device px" }
                        witness.put("readerOnSurfaceArgb", palette.foreground).put("expectedCssPx", expectedCssPx).put("leftGutterPx", left).put("rightGutterPx", right)
                    } else whiteSurfacePixels(png, reference, bounds, palette, dark, media)
                    if (noInsetPaper) {
                        if (largeText) capture.onMain { check(web.layoutDirection == View.LAYOUT_DIRECTION_RTL) }
                        val ink = if (dark) palette else palette.copy(foreground = Color.BLACK)
                        val (left, right) = measureInkGutters(png, bounds, ink)
                        val dp = activity.resources.displayMetrics.density
                        val expected = (12 * dp).roundToInt()..(22 * dp).roundToInt()
                        check(left in expected && right in expected) { "Neutral paper gutters: $left/$right in $bounds" }
                        paperWitness.put("leftGutterPx", left).put("rightGutterPx", right)
                    }
                    instrumentation.sendStatus(0, Bundle().apply {
                        putString(if (emptyStyle) "readerEmptyStyleWitness" else "readerWhiteSurfaceWitness", paperWitness.put("id", id).put("theme", theme)
                            .put("capture", png.name).put("nativeReference", reference?.name ?: JSONObject.NULL).toString())
                    })
                }
                if (blockedImage) {
                    val bounds = checkNotNull(messageBounds)
                    val palette = capture.onMain {
                        val ready = checkNotNull(fixture)
                        val web = ready.view.findViewById<MessageWebView>(R.id.message_content)
                        check(bounds == readerBodyBounds(activity, ready) && web.settings.blockNetworkLoads)
                        check(web.context.nativeThemeIsDark() == (theme == "dark"))
                        val colors = web.context.nativeColorScheme()
                        InkPalette(colors.background, colors.onSurface)
                    }
                    val density = activity.resources.displayMetrics.density
                    val width = bounds.width()
                    val pixels = bodySample(png, bounds)
                    // Only the marker text spans 64dp. An empty or broken image icon cannot provide this witness.
                    val gutter = (0 until bounds.height()).asSequence().mapNotNull { row ->
                        inkGutters(pixels, width, palette, row * width, (row + 1) * width)
                    }.filter { width - it.first - it.second >= 64 * density }
                        .minOf { if (largeText) it.second else it.first }
                    check(gutter in (12 * density).roundToInt()..(22 * density).roundToInt()) {
                        "Blocked image paragraph inline-start gutter is ${gutter}px in $bounds"
                    }
                    instrumentation.sendStatus(0, Bundle().apply {
                        putString("readerBlockedImageGutter", JSONObject().put("startInkGutterPx", gutter)
                            .put("direction", if (largeText) "rtl" else "ltr").put("consentInlineBeforeCapture", consentInline)
                            .put("bodyBounds", bounds.toShortString()).put("theme", theme).put("capture", png.name).toString())
                    })
                }
                if (newsletter) {
                    val dark = theme == "dark"
                    val bounds = capture.onMain {
                        val ready = checkNotNull(fixture)
                        val body = ready.view.findViewById<MessageWebView>(R.id.message_content)
                        check(body.context.nativeThemeIsDark() == dark)
                        readerBodyBounds(activity, ready)
                    }
                    check(bounds == messageBounds) { "Newsletter body bounds changed during capture" }
                    val ready = checkNotNull(fixture)
                    val palette = capture.onMain {
                        val downloadId = activity.resources.getIdentifier("download_remainder", "id", activity.packageName)
                        check(downloadId != 0) { "Missing target resource id/download_remainder" }
                        check(ready.view.findViewById<View>(downloadId)?.isShown != true)
                        val colors = ready.view.context.nativeColorScheme()
                        InkPalette(colors.background, colors.onSurface)
                    }
                    val witness = if (authoredCard) {
                        authoredCardPixels(png, bounds, dark)
                    } else {
                        val web = capture.onMain { checkNotNull(ready.view.findViewById<MessageWebView>(R.id.message_content)) }
                        val originalAlpha = capture.onMain {
                            // Hide only WebView paint. Keep this page, layout, scroll and native backdrop.
                            web.alpha.also {
                                check(it == 1f && bounds == readerBodyBounds(activity, ready))
                                web.alpha = 0f
                            }
                        }
                        val reference = try {
                            capture.captureActivity(activity, "$captureId-native-reference").also {
                                capture.onMain { check(web.alpha == 0f && bounds == readerBodyBounds(activity, ready)) }
                            }
                        } finally {
                            capture.onMain { web.alpha = originalAlpha }
                        }
                        check(bounds == capture.onMain { readerBodyBounds(activity, ready) })
                        backdropPixels(png, reference, bounds, palette).put("nativeReference", reference.name)
                    }
                    instrumentation.sendStatus(0, Bundle().apply {
                        putString("readerNewsletterWitness", witness.put("theme", theme).put("capture", png.name).toString())
                    })
                }
                if (badgeColor != null) {
                    val witness = capture.onMain {
                        val badge = checkNotNull(fixture).view.findViewById<android.widget.TextView>(R.id.account_name)
                        val bounds = fullyVisibleBounds(badge) { "Reader account badge" }
                        val node = badge.createAccessibilityNodeInfo()
                        check(node.text.toString() == "Preview account" && !node.isClickable && node.childCount == 0)
                        val ratio = androidx.core.graphics.ColorUtils.calculateContrast(badge.currentTextColor, badgeColor)
                        JSONObject()
                            .put("fillArgb", badgeColor)
                            .put("inkArgb", badge.currentTextColor)
                            .put("bounds", bounds.toShortString())
                            .put("contrast", ratio)
                            .put("capture", png.name)
                    }
                    instrumentation.sendStatus(0, Bundle().apply { putString("readerBadgeWitness", witness.toString()) })
                    check(witness.getDouble("contrast") >= 4.5)
                }
                if (bodyBounds != null && !authoredCard) {
                    if (prose) {
                        val after = capture.onMain { readerBodyBounds(activity, checkNotNull(fixture)) }
                        check(bodyBounds == after) { "Prose body bounds changed during capture" }
                    }
                    val palette = capture.onMain {
                        val reader = checkNotNull(fixture).view
                        val body = reader.findViewById<MessageWebView>(R.id.message_content)
                        InkPalette(reader.context.nativeColorScheme().background, body.context.nativeColorScheme().onSurface)
                    }
                    val gutters = measureInkGutters(png, bodyBounds, palette)
                    val density = capture.onMain { activity.resources.displayMetrics.density }
                    if (id == "reader-content-plain" || prose || newsletter) {
                        val minimum = (8 * density).roundToInt()
                        val expected = if (id == ReaderContentVisualFixtures.proseInsetControlId) {
                            gutters.first < minimum && gutters.second < minimum
                        } else {
                            gutters.first >= minimum && gutters.second >= minimum
                        }
                        check(expected) {
                            "Unexpected ink gutters for $id: ${gutters.first}px / ${gutters.second}px at threshold ${minimum}px"
                        }
                        if (newsletter) {
                            // Both edge-aligned paragraphs must be visible in the WebView crop.
                            val maximum = (24 * density).roundToInt()
                            check(gutters.first <= maximum && gutters.second <= maximum) {
                                "Newsletter edge text missing: ${gutters.first}px / ${gutters.second}px beyond ${maximum}px"
                            }
                        }
                    }
                    instrumentation.sendStatus(0, Bundle().apply {
                        putString("readerLargeTextWitness", checkNotNull(largeTextWitness)
                            .put("capture", png.name)
                            .put("systemFontScale", systemScale.toDouble())
                            .put("leftInkGutterPx", gutters.first)
                            .put("rightInkGutterPx", gutters.second).toString())
                    })
                }
                if (witness != null) {
                    instrumentation.sendStatus(0, Bundle().apply {
                        putString("readerAttachmentWitness", witness.put("capture", png.name).toString())
                    })
                }
                if (phase != null) {
                    // Each phase opens a fresh reader without the previous document, rows or callbacks.
                    capture.onMain {
                        activity.setContentView(FrameLayout(activity))
                        val displayed = fixture
                        fixture = null
                        displayed?.close()
                    }
                }
            }
        } finally {
            try {
                capture.onMain {
                    try {
                        originalCallback?.let { activity.window.callback = it }
                        if (!activity.isDestroyed) activity.setContentView(FrameLayout(activity))
                    } finally {
                        try {
                            fixture?.close()
                        } finally {
                            activity.viewModelStore.clear()
                            if (compareCanvas && IsolatedVisualDisplay.isActive()) {
                                IsolatedVisualDisplay.retirePaperHostOnClose(activity)
                            } else {
                                activity.finish()
                            }
                        }
                    }
                }
                instrumentation.waitForIdleSync()
            } finally {
                attachmentRecovery?.close()
            }
        }
        if (recovery) {
            instrumentation.sendStatus(0, Bundle().apply { putString("readerAttachmentCleanup", theme) })
        }
        if (largeText) {
            val context = instrumentation.targetContext
            check(context.applicationContext.resources.configuration.fontScale == appScale)
            check(Resources.getSystem().configuration.fontScale == systemScale)
            VisualFixtureAdapter.assertEmptyFixture(context)
        }
    }

    private fun bodySample(file: File, bounds: Rect): IntArray {
        val bitmap = checkNotNull(BitmapFactory.decodeFile(file.absolutePath))
        try {
            check(Rect(0, 0, bitmap.width, bitmap.height).contains(bounds))
            val width = bounds.width()
            val height = bounds.height()
            check(width >= 64 && height >= 16)
            return IntArray(width * height).also {
                bitmap.getPixels(it, 0, width, bounds.left, bounds.top, width, height)
            }
        } finally {
            bitmap.recycle()
        }
    }

    private fun reportBackdrop(metrics: JSONObject, content: File, reference: File) {
        InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply {
            putString("readerBackdropDiagnostic", JSONObject(metrics.toString())
                .put("capture", content.name).put("nativeReference", reference.name).toString())
        })
    }

    private fun backdropPixels(content: File, reference: File, bounds: Rect, palette: InkPalette): JSONObject =
        backdropPixels(bodySample(content, bounds), bodySample(reference, bounds), bounds, palette)

    private fun backdropPixels(
        actual: IntArray, native: IntArray, bounds: Rect, palette: InkPalette,
        paperDark: Boolean? = null, report: (JSONObject) -> Unit = {},
    ): JSONObject {
        val width = bounds.width()
        val redCounts = IntArray(256)
        var matched = 0
        var ink = 0
        var nativeNearFill = 0
        var matchedEdges = 0
        var edgePixels = 0
        for (i in actual.indices) {
            val referenceColor = native[i]
            redCounts[Color.red(referenceColor)]++
            if (colorDistance(referenceColor, palette.background) <= 20) nativeNearFill++
            val matches = colorDistance(actual[i], referenceColor) <= 1
            if (matches) matched++
            if (actual[i] == palette.foreground && colorDistance(actual[i], referenceColor) >= 48) ink++
            val x = i % width
            if (x < 4 || x >= width - 4) {
                edgePixels++
                if (matches) matchedEdges++
            }
        }
        fun redPercentile(percent: Int): Int {
            var count = 0L
            return redCounts.indices.first { red ->
                count += redCounts[red]
                count * 100 >= native.size.toLong() * percent
            }
        }
        val p10 = redPercentile(10)
        val p90 = redPercentile(90)
        // NativeDefaultColorScheme paints its light #F6F6F6 page with 22% of the shared grain.
        val minimumSpread = if (paperDark == false) 3 else 4
        val metrics = JSONObject().put("samplePixels", actual.size).put("nativeMatched", matched)
            .put("edgePixels", edgePixels).put("edgeMatched", matchedEdges).put("nativeInkPixels", ink)
            .put("nativeRedP90MinusP10", p90 - p10).put("bodyBounds", bounds.toShortString())
        if (paperDark == null) {
            check(p90 - p10 >= 4 && nativeNearFill >= native.size * 0.98) {
                "Reference must contain the active native page's textured fill"
            }
        } else {
            metrics.put("nativeRedP10", p10).put("nativeRedP90", p90).put("minimumSpread", minimumSpread)
                .put("nearFillPixels", nativeNearFill).put("paletteBackgroundArgb", palette.background)
                .put("expectedInkArgb", palette.foreground).put("dark", paperDark)
            report(metrics)
            check(p90 - p10 >= minimumSpread) { "Insufficient native reference texture: $metrics" }
            check(nativeNearFill >= native.size * 0.98) { "Native reference fill differs: $metrics" }
        }
        check(matched >= actual.size * 0.78 && matchedEdges >= edgePixels * 0.98 && ink >= 8) {
            "Canvas or ink differs: matched=$matched/${actual.size}, edges=$matchedEdges/$edgePixels, ink=$ink"
        }
        return metrics
    }

    private fun whiteSurfacePixels(
        content: File, reference: File?, bounds: Rect, palette: InkPalette, dark: Boolean, media: Boolean,
    ): JSONObject {
        val pixels = bodySample(content, bounds)
        val native = reference?.let { bodySample(it, bounds) }
        check(!media == (native != null))
        val inkPalette = if (dark) palette else palette.copy(foreground = Color.BLACK)
        val witness = if (native != null) {
            backdropPixels(pixels, native, bounds, inkPalette, dark) {
                reportBackdrop(it, content, checkNotNull(reference))
            }
        } else JSONObject()
        val originalFill = if (dark) Color.rgb(34, 53, 74) else Color.WHITE
        val originalInk = if (dark) Color.rgb(255, 233, 187) else Color.BLACK
        val originalAccent = if (dark) Color.rgb(255, 162, 77) else Color.BLUE
        // This strip is inside the explicit 16 CSS px top padding of the white wrapper/body.
        // It isolates that surface even when most of the remaining WebView viewport is blank.
        val width = bounds.width()
        val strip = Rect(width / 4, 2, width * 3 / 4, 6)
        var stripMatches = 0
        for (y in strip.top until strip.bottom) for (x in strip.left until strip.right) {
            val i = y * width + x
            val expected = native?.get(i) ?: originalFill
            if (colorDistance(pixels[i], expected) <= 1) stripMatches++
        }
        check(stripMatches >= strip.width() * strip.height() * .98) { "Paper fill mismatch inside authored padding" }
        val accent = if (dark && native != null) {
            // Require actual colored glyphs and contrast against the same scene behind each pixel.
            // An older provider taking the native monocolor fallback cannot qualify this mix witness.
            fun mixed(author: Int, percent: Int): Int {
                fun channel(shared: Int, authored: Int) = (shared * (100 - percent) + authored * percent) / 100
                return Color.rgb(channel(Color.red(palette.foreground), Color.red(author)),
                    channel(Color.green(palette.foreground), Color.green(author)),
                    channel(Color.blue(palette.foreground), Color.blue(author)))
            }
            val base = Color.luminance(checkNotNull(palette.brightestPage))
            val share = listOf(60, 40, 20).firstOrNull {
                (Color.luminance(mixed(Color.BLACK, it)) + 0.05) / (base + 0.05) >= 4.7
            } ?: error("This palette cannot qualify colored accent rendering")
            val expected = mixed(Color.BLUE, share)
            check(colorDistance(expected, palette.foreground) > 4 && colorDistance(expected, checkNotNull(palette.primary)) > 4) {
                "Plain text or native link ink cannot distinguish the expected author accent in this palette"
            }
            val matches = pixels.indices.count { i ->
                if (colorDistance(pixels[i], expected) > 2) return@count false
                check((Color.luminance(pixels[i]) + 0.05) / (Color.luminance(native[i]) + 0.05) >= 4.5) {
                    "Solid accent ink falls below 4.5 on the sampled native page"
                }
                true
            }
            witness.put("expectedAccentArgb", expected).put("authoredAccentPercent", share)
            matches
        } else {
            var ink = 0
            var accentPixels = 0
            for (i in pixels.indices) {
                val baseGlyph = colorDistance(pixels[i], originalInk) <= 1
                val accentGlyph = colorDistance(pixels[i], originalAccent) <= 1
                if (baseGlyph) ink++
                if (accentGlyph) accentPixels++
                if (native != null && (baseGlyph || accentGlyph)) {
                    check(androidx.core.graphics.ColorUtils.calculateContrast(pixels[i], native[i]) >= 4.5) {
                        "Authored light glyph falls below 4.5 on the sampled native page"
                    }
                }
            }
            check(ink >= 8) { "Authored base or dark-media letter ink missing" }
            witness.put("authoredInkPixels", ink)
            accentPixels
        }
        check(accent >= 8) { "Authored or contrast-adjusted accent missing" }
        return witness.put("sampledPaperPixels", strip.width() * strip.height()).put("matchedPaperPixels", stripMatches)
            .put("accentPixels", accent).put("bodyBounds", bounds.toShortString())
    }

    private fun authoredCardPixels(file: File, bounds: Rect, dark: Boolean): JSONObject {
        val pixels = bodySample(file, bounds)
        val root = if (dark) Color.rgb(33, 51, 68) else Color.rgb(250, 250, 250)
        val card = Color.rgb(83, 59, 99)
        val ink = Color.rgb(255, 242, 206)
        val rootPixels = pixels.count { it == root }
        val cardPixels = pixels.count { it == card }
        val inkPixels = pixels.count { it == ink }
        // The authored card's explicit inline margins leave both side strips on the root canvas.
        val width = bounds.width()
        val edgeSamples = 4 * bounds.height()
        val leftRoot = pixels.indices.count { index -> index % width in 8..11 && pixels[index] == root }
        val rightRoot = pixels.indices.count { index -> index % width in width - 12..width - 9 && pixels[index] == root }
        check(leftRoot >= edgeSamples * .90 && rightRoot >= edgeSamples * .90 && cardPixels >= 128 && inkPixels >= 8) {
            "Authored root or nested card colors missing: left=$leftRoot right=$rightRoot card=$cardPixels ink=$inkPixels"
        }
        return JSONObject().put("authoredRootPixels", rootPixels).put("authoredCardPixels", cardPixels)
            .put("authoredRootEdgeSamples", edgeSamples).put("authoredRootLeftPixels", leftRoot)
            .put("authoredRootRightPixels", rightRoot)
            .put("authoredCardInkPixels", inkPixels).put("bodyBounds", bounds.toShortString())
    }

    private fun assertLargeTextReader(
        activity: FragmentActivity,
        fixture: ReaderContentVisualFixtures.Session,
        requestedTheme: String,
    ): JSONObject {
        val dark = requestedTheme == "dark"
        val nightMode = if (dark) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
        check(activity.resources.configuration.fontScale == 2f)
        check(activity.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == nightMode)
        val body = fixture.view.findViewById<MessageWebView>(R.id.message_content)
        check(body.resources.configuration.fontScale == 2f)
        check(fixture.view.context.nativeThemeIsDark() == dark && body.context.nativeThemeIsDark() == dark)
        check(body.settings.textZoom == 2 * LegacyMail.fontSizes.messageViewContentAsPercent)
        check(!body.canScrollHorizontally(-1) && !body.canScrollHorizontally(1) && body.scrollX == 0)
        val star = fixture.view.findViewById<View>(R.id.flagged)
        val starBounds = fullyVisibleBounds(star) { "Reader's header star at fontScale 2.0" }
        val subject = fixture.view.findViewById<android.widget.TextView>(R.id.subject)
        val subjectBounds = fullyVisibleBounds(subject) { "Reader subject at fontScale 2.0" }
        check(subject.text.toString() == "Project update" && !Rect.intersects(subjectBounds, starBounds))
        val sender = fixture.view.findViewById<android.widget.TextView>(R.id.from)
        fullyVisibleBounds(sender) { "Reader correspondent at fontScale 2.0" }
        check(sender.text.isNotBlank())
        check(star.isEnabled && star.isClickable)
        IsolatedVisualDisplay.beforeLocalInput(activity, activity.window.decorView)
        check(star.performClick() && fixture.flagClicks == 1)
        return JSONObject()
            .put("fontScale", body.resources.configuration.fontScale.toDouble())
            .put("textZoom", body.settings.textZoom)
            .put("horizontalOverflow", false)
            .put("headerStarVisibleAndListenerInvoked", true)
            .put("bodyWidthPx", body.width)
            .put("readerTheme", requestedTheme)
    }

    private fun readerBodyBounds(
        activity: FragmentActivity,
        fixture: ReaderContentVisualFixtures.Session,
    ): Rect {
        val body = fixture.view.findViewById<MessageWebView>(R.id.message_content)
        val bounds = Rect()
        check(body.getLocalVisibleRect(bounds) && bounds.width() == body.width && bounds.top == 0)
        val location = IntArray(2).also(body::getLocationInWindow)
        val decor = IntArray(2).also(activity.window.decorView::getLocationInWindow)
        bounds.offset(location[0] - decor[0], location[1] - decor[1])
        return bounds
    }

    private data class InkPalette(val background: Int, val foreground: Int, val primary: Int? = null, val brightestPage: Int? = null)

    private fun measureInkGutters(file: File, bounds: Rect, palette: InkPalette): Pair<Int, Int> {
        val frame = checkNotNull(BitmapFactory.decodeFile(file.absolutePath))
        try {
            check(Rect(0, 0, frame.width, frame.height).contains(bounds))
            val pixels = IntArray(bounds.width() * bounds.height())
            frame.getPixels(pixels, 0, bounds.width(), bounds.left, bounds.top, bounds.width(), bounds.height())
            return checkNotNull(inkGutters(pixels, bounds.width(), palette)) { "No readable body ink in $bounds" }
        } finally {
            frame.recycle()
        }
    }

    private fun inkGutters(
        pixels: IntArray, width: Int, palette: InkPalette, start: Int = 0, end: Int = pixels.size,
    ): Pair<Int, Int>? {
        // Native grain shifts each channel by at most 17. Require ink to exceed that range
        // and be closer to the reader's actual foreground than to its backdrop fill.
        var left = width
        var right = -1
        var count = 0
        for (index in start until end) {
            val color = pixels[index]
            val fromBackground = colorDistance(color, palette.background)
            if (fromBackground <= 17 || colorDistance(color, palette.foreground) >= fromBackground) continue
            val x = index % width
            left = minOf(left, x)
            right = maxOf(right, x)
            count++
        }
        return if (count >= 32) left to (width - right - 1) else null
    }

    private fun colorDistance(first: Int, second: Int): Int = maxOf(
        abs(Color.red(first) - Color.red(second)),
        abs(Color.green(first) - Color.green(second)),
        abs(Color.blue(first) - Color.blue(second)),
    )

    private fun assertLightBackdropControls() {
        val bounds = Rect(0, 0, 64, 16)
        val fill = Color.rgb(246, 246, 246)
        val shade = Color.rgb(243, 243, 243)
        val reference = IntArray(bounds.width() * bounds.height()) { if (it % 2 == 0) shade else fill }
        val palette = InkPalette(fill, Color.BLACK)
        fun canvas(background: IntArray) = background.copyOf().apply { java.util.Arrays.fill(this, 16, 24, Color.BLACK) }
        fun checkSample(actual: IntArray, native: IntArray) = backdropPixels(actual, native, bounds, palette, false) {}
        val flat = IntArray(reference.size) { fill }
        checkSample(canvas(reference), reference)
        check(runCatching { checkSample(canvas(flat), flat) }.exceptionOrNull()?.message
            ?.startsWith("Insufficient native reference texture") == true)
        check(runCatching { checkSample(canvas(flat), reference) }.exceptionOrNull()?.message
            ?.startsWith("Canvas or ink differs") == true)
    }

    private fun assertInkOracleControls() {
        val width = 64
        for (dark in listOf(false, true)) {
            val background = if (dark) 15 else 240
            val foreground = if (dark) Color.WHITE else Color.BLACK
            val palette = InkPalette(Color.rgb(background, background, background), foreground)
            val contrast = if (dark) 17 else -17
            val grain = background + contrast
            val pixels = IntArray(width * 4) { Color.rgb(grain, grain, grain) }
            check(inkGutters(pixels, width, palette) == null)
            for (x in 16 until 48) pixels[width + x] = foreground
            check(inkGutters(pixels, width, palette) == (16 to 16))
            pixels[width] = foreground
            pixels[2 * width - 1] = foreground
            check(inkGutters(pixels, width, palette) == (0 to 0))
        }
    }

    private fun mountFixture(activity: FragmentActivity, content: View) {
        val frame = FrameLayout(activity).apply {
            isFocusableInTouchMode = true
            addView(content, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT,
            ))
            ViewCompat.setOnApplyWindowInsetsListener(this) { view, insets ->
                val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
                view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
                WindowInsetsCompat.CONSUMED
            }
        }
        activity.setContentView(frame)
        ViewCompat.requestApplyInsets(frame)
        frame.requestFocus()
    }

    private fun attachmentRows(root: View): List<NativeSettingsRow> {
        val attachments = root.findViewById<View>(R.id.attachments_container) ?: return emptyList()
        return views(attachments).filterIsInstance<NativeSettingsRow>()
            .filter { it.isShown && it.isLaidOut && it.width > 0 && it.height > 0 }
            .toList()
    }

    private fun assertAttachmentWitness(
        activity: FragmentActivity,
        fixture: ReaderContentVisualFixtures.Session,
        info: MessageViewInfo,
        phase: AttachmentPhase,
        theme: String,
        initialScrollY: Int,
    ): JSONObject {
        val nightMode = if (theme == "dark") Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
        check(activity.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == nightMode)
        val rows = attachmentRows(fixture.view)
        val attachments = info.attachments.orEmpty().filterNot { it.inlineAttachment }
        check(rows.size == attachments.size && fixture.openClicks.isEmpty() && fixture.saveClicks.isEmpty())
        val sizes = SizeFormatter(activity.resources)
        val status = activity.getString(MessageReaderR.string.reader_attachment_unavailable)
        val receipts = JSONArray()
        val scroll = fixture.view.findViewById<ScrollView>(R.id.message_scrollview)
        for ((row, attachment) in rows.zip(attachments)) {
            val name = checkNotNull(attachment.displayName)
            val formattedSize = sizes.formatSize(attachment.size)
            val buttons = views(row).filterIsInstance<NativeMaterialButtonView>().toList()
            val bounds = fullyVisibleBounds(row) {
                "${phase.suffix} row=$name scrollY=$initialScrollY->${scroll.scrollY} viewport=${scroll.width}x${scroll.height}"
            }
            check(row.titleView.isShown && row.titleView.text.toString() == name && row.detailView.isShown)
            if (attachment.isUnavailable) {
                check(row.detailView.text.toString() == status)
                check(row.valueView.isShown && row.valueView.text.toString() == formattedSize)
                check(!row.isClickable && !row.isFocusable && buttons.isEmpty())
                check(row.detailView.importantForAccessibility != View.IMPORTANT_FOR_ACCESSIBILITY_NO)
            } else {
                check(row.detailView.text.toString() == formattedSize && row.isClickable)
                val button = buttons.single()
                check(button.isShown && button.isEnabled)
                IsolatedVisualDisplay.beforeLocalInput(activity, activity.window.decorView)
                check(button.performClick() && fixture.saveClicks.lastOrNull() === attachment)
            }
            receipts.put(JSONObject()
                .put("name", name)
                .put("formattedSize", formattedSize)
                .put("status", if (attachment.isUnavailable) status else JSONObject.NULL)
                .put("emptyUri", attachment.internalUri == Uri.EMPTY)
                .put("unavailable", attachment.isUnavailable)
                .put("downloaded", attachment.isContentAvailable)
                .put("actionCount", buttons.size)
                .put("widthPx", bounds.width())
                .put("heightPx", bounds.height()))
        }
        check(fixture.openClicks.isEmpty() && fixture.saveClicks.size == attachments.count { !it.isUnavailable })
        return JSONObject()
            .put("theme", theme)
            .put("phase", phase.suffix)
            .put("initialScrollY", initialScrollY)
            .put("witnessScrollY", scroll.scrollY)
            .put("allRowsFullyVisible", true)
            .put("rows", receipts)
            .put("isolatedSaveCallbacks", fixture.saveClicks.size)
            .put("inlineCidResolved", info.attachmentResolver.getAttachmentUriForContentId("fixture-diagram") != null)
    }

    private fun fullyVisibleBounds(view: View, description: () -> String): Rect {
        val expected = Rect(0, 0, view.width, view.height)
        val transformed = RectF()
        var child = view
        val root = view.rootView
        // Match Android's coordinate placement through the view tree before comparing against clipping.
        while (child !== root) {
            val parent = child.parent as ViewGroup
            transformed.set(expected)
            check(child.matrix.mapRect(transformed))
            transformed.offset((child.left - parent.scrollX).toFloat(), (child.top - parent.scrollY).toFloat())
            transformed.roundOut(expected)
            child = parent
        }
        val visible = Rect()
        val intersects = view.getGlobalVisibleRect(visible)
        check(intersects && visible == expected) {
            "${description()} intersects=$intersects expected=$expected visible=$visible"
        }
        return visible
    }

    private fun views(root: View): Sequence<View> = sequence {
        yield(root)
        if (root is ViewGroup) for (index in 0 until root.childCount) yieldAll(views(root.getChildAt(index)))
    }
}
