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
import app.smallthings.email.legacy.LegacyMail
import app.smallthings.email.legacy.mailstore.MessageViewInfo
import app.smallthings.email.legacy.ui.R
import app.smallthings.email.legacy.ui.helper.SizeFormatter
import app.smallthings.email.legacy.view.MessageWebView
import app.smallthings.email.visual.VisualLargeTextComponentFactory.Companion.LARGE_TEXT_MODE
import app.smallthings.email.visual.VisualLargeTextComponentFactory.Companion.MODE_EXTRA
import app.smallthings.email.visual.VisualLargeTextComponentFactory.Companion.NONCE_EXTRA
import java.io.File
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
        val largeText = args.getString("visualReaderLargeText") == "true"
        val systemScale = Resources.getSystem().configuration.fontScale
        if (largeText) {
            check(IsolatedVisualDisplay.isActive() && !recovery)
            check(systemScale != 2f) {
                "The reader font-scale regression needs an existing system scale distinct from its 2.0 Activity override."
            }
        }
        val appScale = instrumentation.targetContext.applicationContext.resources.configuration.fontScale
        val theme = if (recovery) {
            check(IsolatedVisualDisplay.isActive())
            checkNotNull(args.getString("visualTheme")).also { check(it == "light" || it == "dark") }
        } else {
            "light".takeIf { largeText }
        }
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
            val host = if (recovery || largeText) "NativeThemeFixtureActivity" else "VisualFixtureActivity"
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
                val info = phase?.let { checkNotNull(attachmentRecovery).extract(it) }
                val expectedRows = info?.attachments.orEmpty().count { !it.inlineAttachment }
                capture.onMain {
                    val created = ReaderContentVisualFixtures.create(
                        activity, id, info, stressPlainWrapping = largeText && id == "reader-content-plain",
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
                    largeText -> "$id-font-scale-2"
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
                        scroll.postOnAnimation { scroll.postOnAnimation { settled.countDown() } }
                        before
                    }
                    check(settled.await(5, TimeUnit.SECONDS)) { "Reader scroll did not draw for ${phase.suffix}." }
                    instrumentation.waitForIdleSync()
                    capture.onMain {
                        assertAttachmentWitness(activity, checkNotNull(fixture), info, phase, checkNotNull(theme), initialScrollY)
                    }
                }
                var largeTextWitness: JSONObject? = null
                val bodyBounds: Rect? = if (largeText) {
                    val ready = checkNotNull(fixture)
                    largeTextWitness = capture.onMain { assertLargeTextReader(activity, ready) }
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
                val png = capture.captureActivity(activity, captureId)
                if (bodyBounds != null) {
                    val gutters = measureInkGutters(png, bodyBounds)
                    val density = capture.onMain { activity.resources.displayMetrics.density }
                    if (id == "reader-content-plain") {
                        val minimum = (8 * density).roundToInt()
                        check(gutters.first >= minimum && gutters.second >= minimum) {
                            "Plain-text ink gutters ${gutters.first}px / ${gutters.second}px, expected at least ${minimum}px"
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
                            activity.finish()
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

    private fun assertLargeTextReader(
        activity: FragmentActivity,
        fixture: ReaderContentVisualFixtures.Session,
    ): JSONObject {
        check(activity.resources.configuration.fontScale == 2f)
        val body = fixture.view.findViewById<MessageWebView>(R.id.message_content)
        check(body.resources.configuration.fontScale == 2f)
        check(body.settings.textZoom == 2 * LegacyMail.fontSizes.messageViewContentAsPercent)
        check(!body.canScrollHorizontally(-1) && !body.canScrollHorizontally(1) && body.scrollX == 0)
        val star = fixture.view.findViewById<View>(R.id.flagged)
        fullyVisibleBounds(star) { "Reader's header star at fontScale 2.0" }
        check(star.isEnabled && star.isClickable)
        IsolatedVisualDisplay.beforeLocalInput(activity, activity.window.decorView)
        check(star.performClick() && fixture.flagClicks == 1)
        return JSONObject()
            .put("fontScale", body.resources.configuration.fontScale.toDouble())
            .put("textZoom", body.settings.textZoom)
            .put("horizontalOverflow", false)
            .put("headerStarVisibleAndListenerInvoked", true)
            .put("bodyWidthPx", body.width)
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

    private fun measureInkGutters(file: File, bounds: Rect): Pair<Int, Int> {
        val frame = checkNotNull(BitmapFactory.decodeFile(file.absolutePath))
        try {
            check(Rect(0, 0, frame.width, frame.height).contains(bounds))
            val pixels = IntArray(bounds.width() * bounds.height())
            frame.getPixels(pixels, 0, bounds.width(), bounds.left, bounds.top, bounds.width(), bounds.height())
            var left = bounds.width()
            var right = -1
            var count = 0
            val width = bounds.width()
            for ((index, color) in pixels.withIndex()) {
                if (maxOf(Color.red(color), Color.green(color), Color.blue(color)) >= 96) continue
                val x = index % width
                left = minOf(left, x)
                right = maxOf(right, x)
                count++
            }
            check(count >= 32) { "No readable light-theme body ink in $bounds" }
            return left to (width - right - 1)
        } finally {
            frame.recycle()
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
