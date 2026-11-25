package app.smallthings.email.visual

import android.content.ComponentName
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Rect
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.accessibility.AccessibilityNodeInfo
import android.view.autofill.AutofillManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.smallthings.email.core.ui.theme.api.nativePalette
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import app.smallthings.email.legacy.ui.R
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import smallthingz.ui.R as NativeR
import smallthingz.ui.components.NativeDropdown
import smallthingz.ui.components.NativeSegmentedChoice
import smallthingz.ui.components.NativeSegmentedControl
import smallthingz.ui.components.NativeThemeSelector
import smallthingz.ui.text.view.ParagraphView
import kotlin.math.abs
import kotlin.math.roundToInt

/** Native-only redesign evidence; never compare this selector to the replaced upstream dialog. */
@RunWith(AndroidJUnit4::class)
class NativeThemeSelectorCaptureTest {
    @Test
    fun captureNativeSelector() {
        val captures = mutableListOf<File>()
        try {
            IsolatedVisualDisplay.runIfRequested { captureSelector(captures) }
        } catch (failure: Throwable) {
            captures.forEach { png ->
                val metadata = File(png.parentFile, png.nameWithoutExtension + ".json")
                for (file in listOf(png, metadata)) {
                    runCatching { check(!file.exists() || file.delete()) { "Could not remove owned theme capture" } }
                        .exceptionOrNull()?.let(failure::addSuppressed)
                }
            }
            throw failure
        }
    }

    private fun captureSelector(captures: MutableList<File>) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("visualCapture") == "true")
        check(args.getString("visualFixtureScope") == "synthetic-native-theme")
        check(!args.getString("visualSourceRevision").isNullOrBlank())
        val id = checkNotNull(args.getString("visualFixture"))
        check(id in setOf("native-theme-selector-light", "native-theme-selector-dark"))
        val dark = id.endsWith("-dark")
        VisualFixtureAdapter.assertEmptyFixture(instrumentation.targetContext)
        val initialDefaultNightMode = AppCompatDelegate.getDefaultNightMode()
        var fixture: NativeThemeSelectorFixture? = null
        var activity: AppCompatActivity? = null
        var originalCallback: Window.Callback? = null
        val capture = WindowCapture(instrumentation) {
            VisualFixtureAdapter.assertEmptyFixture(instrumentation.targetContext)
            check(AppCompatDelegate.getDefaultNightMode() == initialDefaultNightMode)
            checkNotNull(fixture).assertUnchanged()
            activity?.let { host ->
                instrumentation.runOnMainSync {
                    IsolatedVisualDisplay.checkActivity(host)
                    check(views(host.window.decorView).filterIsInstance<EditText>().all { it.text.isNullOrEmpty() })
                }
            }
        }
        try {
            fixture = capture.onMain { NativeThemeSelectorFixture(instrumentation.targetContext, dark) }
            val host = IsolatedVisualDisplay.startActivity(Intent().apply {
                component = ComponentName(VisualFixtureAdapter.expectedPackage, "app.smallthings.email.visual.NativeThemeFixtureActivity")
                putExtra("visualCapture", true)
                putExtra("visualTheme", if (dark) "dark" else "light")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            }) as AppCompatActivity
            activity = host
            val root = capture.onMain {
                host.window.decorView.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
                host.getSystemService(AutofillManager::class.java)?.cancel()
                originalCallback = host.window.callback
                val callback = checkNotNull(originalCallback)
                host.window.callback = object : Window.Callback by callback {
                    override fun dispatchTouchEvent(event: MotionEvent) = true
                    override fun dispatchKeyEvent(event: KeyEvent) = true
                    override fun dispatchGenericMotionEvent(event: MotionEvent) = true
                }
                FrameLayout(host).apply {
                    isFocusableInTouchMode = true
                    setBackgroundColor(host.nativePalette().surface)
                    addView(checkNotNull(fixture).create(host, this), FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                    ))
                    ViewCompat.setOnApplyWindowInsetsListener(this) { view, insets ->
                        val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
                        view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
                        WindowInsetsCompat.CONSUMED
                    }
                    host.setContentView(this)
                    ViewCompat.requestApplyInsets(this)
                    requestFocus()
                }
            }
            val deadline = SystemClock.uptimeMillis() + 10_000
            while (!capture.onMain {
                views(root).any {
                    (it is NativeThemeSelector || it is NativeDropdown<*>) && it.isShown &&
                        it.isAttachedToWindow && it.isLaidOut && it.width > 0 && it.height > 0
                }
            }) {
                check(SystemClock.uptimeMillis() < deadline) { "Production native selector did not attach/layout." }
                SystemClock.sleep(100)
            }
            instrumentation.waitForIdleSync()
            val compact = capture.onMain {
                val expected = if (dark) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
                check(host.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == expected)
                val row = root.findViewById<ViewGroup>(R.id.application_theme_selector)
                val selector = views(row).single { it.isShown && (it is NativeThemeSelector || it is NativeDropdown<*>) }
                val compact = selector is NativeDropdown<*>
                val widthDp = (row.width / row.resources.displayMetrics.density).roundToInt()
                val defaultEnglish = row.resources.configuration.locales[0].language == "en" &&
                    row.resources.configuration.fontScale == 1f
                if (defaultEnglish) when (widthDp) {
                    224 -> check(compact) { "224 dp requires one Theme dropdown" }
                    360 -> check(!compact) { "360 dp requires the inline theme choices" }
                }
                val ui = row.context.reverbUiEnvironment()
                val inset = (ui.appearance.settingsSelectors.retentionSection.sideInsetDp * ui.textDensity.density).roundToInt()
                fun bounds(view: View) = Rect(0, 0, view.width, view.height).also {
                    row.offsetDescendantRectToMyCoords(view, it)
                }
                check(inset > 0)
                if (compact) {
                    val labels = views(selector).filterIsInstance<ParagraphView>().filter { it.isShown }
                        .map { it.getText().toString() }.toList()
                    check(labels == listOf(host.getString(NativeR.string.native_theme_title),
                        host.getString(if (dark) NativeR.string.native_theme_dark else NativeR.string.native_theme_light)))
                    check(views(row).filterIsInstance<NativeSegmentedChoice>().none { it.isShown })
                    val field = bounds(selector)
                    check(field.left == inset && row.width - field.right == inset)
                } else {
                    val choices = views(selector).filterIsInstance<NativeSegmentedChoice>().single()
                    check(choices.childCount == 3 && choices.selectedId == if (dark) "DARK" else "LIGHT")
                    check((0 until choices.childCount).map { choices.getChildAt(it).top }.distinct().size == 1)
                    val title = bounds(views(selector).filterIsInstance<ParagraphView>().single())
                    val capsule = bounds(views(selector).filterIsInstance<NativeSegmentedControl>().single())
                    val rtl = selector.layoutDirection == View.LAYOUT_DIRECTION_RTL
                    check((if (rtl) row.width - title.right else title.left) == inset)
                    check((if (rtl) capsule.left else row.width - capsule.right) == inset)
                    if (defaultEnglish && widthDp == 360) {
                        check(title.top < capsule.bottom && capsule.top < title.bottom) {
                            "The title and choices must share one row at 360 dp"
                        }
                        val options = (0 until choices.childCount).map { choices.getChildAt(it) as TextView }
                        for (option in options) {
                            val layout = checkNotNull(option.layout)
                            check(layout.getLineEnd(layout.lineCount - 1) == option.text.length)
                            check((0 until layout.lineCount).all { layout.getEllipsisCount(it) == 0 })
                        }
                    }
                }
                compact
            }
            val palette = capture.onMain { host.nativePalette() }
            val captured = if (compact) capture.captureCompactThemeActivity(host, id) else capture.captureActivity(host, id)
            captures += captured
            if (compact) verifyCompactMenu(capture, host, root, checkNotNull(fixture), dark) {
                captures += capture.captureCompactThemeActivity(host, "$id-menu")
            }
            val json = File(captured.parentFile, captured.nameWithoutExtension + ".json")
            val metadata = JSONObject(json.readText())
            val afterPalette = capture.onMain { host.nativePalette() }
            check(listOf(afterPalette.surface, afterPalette.raised, afterPalette.content, afterPalette.muted,
                afterPalette.accent, afterPalette.onAccent, afterPalette.selection, afterPalette.outline) ==
                listOf(palette.surface, palette.raised, palette.content, palette.muted, palette.accent,
                    palette.onAccent, palette.selection, palette.outline)) { "Selector palette changed during capture." }
            metadata.put("intentionalRedesign", true)
                .put("renderer", if (compact) "ApplicationThemePreference/NativeDropdown" else "ApplicationThemePreference/NativeThemeSelector")
                .put("storedSettingsModified", false)
                .put("selectedAppTheme", if (dark) "DARK" else "LIGHT")
                .put("palette", JSONObject().put("surface", palette.surface).put("raised", palette.raised)
                    .put("content", palette.content).put("muted", palette.muted).put("accent", palette.accent)
                    .put("onAccent", palette.onAccent).put("selection", palette.selection).put("outline", palette.outline))
            json.writeText(metadata.toString(2) + "\n")
            checkNotNull(fixture).assertUnchanged()
        } finally {
            capture.onMain {
                try {
                    activity?.let { host ->
                        originalCallback?.let { host.window.callback = it }
                        if (!host.isDestroyed) host.setContentView(FrameLayout(host))
                        host.finish()
                    }
                } finally {
                    fixture?.close()
                }
            }
            instrumentation.waitForIdleSync()
            check(AppCompatDelegate.getDefaultNightMode() == initialDefaultNightMode)
        }
    }

    private fun verifyCompactMenu(
        capture: WindowCapture, host: AppCompatActivity, root: View, fixture: NativeThemeSelectorFixture, dark: Boolean,
        captureOpenMenu: () -> Unit,
    ) {
        val decor = host.window.decorView
        fun guard() = IsolatedVisualDisplay.beforeLocalInput(host, decor)
        val title = host.getString(NativeR.string.native_theme_title)
        val light = host.getString(NativeR.string.native_theme_light)
        val night = host.getString(NativeR.string.native_theme_dark)
        val labels = setOf(host.getString(NativeR.string.native_theme_system), light, night)
        val selected = if (dark) night else light
        val alternative = if (dark) light else night
        val trigger = capture.onMain { views(root).filterIsInstance<NativeDropdown<*>>().single { it.isShown } }
        fun settledPane(options: List<NativeDropdown<*>>): ViewGroup? {
            val pane = views(decor).filterIsInstance<ViewGroup>().singleOrNull { it.accessibilityPaneTitle == title }
                ?: return null
            val scrim = (0 until pane.childCount).map(pane::getChildAt).singleOrNull {
                it.isClickable && it.importantForAccessibility == View.IMPORTANT_FOR_ACCESSIBILITY_NO
            } ?: return null
            // The shared dropdown drives the scrim with its reveal fraction.
            val expectedOpacity = trigger.context.reverbUiEnvironment().appearance.anchoredDropdown.scrimOpacity
            if (abs(scrim.alpha - expectedOpacity) > .0001f) return null

            fun frame(view: View): Rect {
                val location = IntArray(2).also(view::getLocationInWindow)
                return Rect(location[0], location[1], location[0] + view.width, location[1] + view.height)
            }
            val window = frame(decor)
            fun fullyInside(view: View): Boolean {
                if (!view.isAttachedToWindow || !view.isShown || !view.isLaidOut ||
                    view.windowToken != decor.windowToken || view.width <= 0 || view.height <= 0) return false
                val visible = Rect()
                return view.getLocalVisibleRect(visible) && visible.contains(0, 0, view.width, view.height) &&
                    window.contains(frame(view)) && generateSequence(view) { it.parent as? View }.all { it.alpha == 1f }
            }
            val paneViews = views(pane).toList()
            return pane.takeIf { fullyInside(it) && options.all { row -> row.isEnabled && row in paneViews && fullyInside(row) } }
        }
        fun open(requireSettledCapture: Boolean = false): List<NativeDropdown<*>> {
            capture.onMain { guard(); check(trigger.performClick()) }
            val deadline = SystemClock.uptimeMillis() + 8_000
            do {
                val rows = capture.onMain {
                    val options = views(decor).filterIsInstance<NativeDropdown<*>>().filter {
                        it !== trigger && it.isEnabled && it.isShown && it.isFocusable &&
                            it.importantForAccessibility == View.IMPORTANT_FOR_ACCESSIBILITY_YES
                    }.toList()
                    val actual = options.map { it.createAccessibilityNodeInfo().contentDescription?.toString() }
                    options.takeIf { actual.size == 3 && actual.toSet() == labels &&
                        options.singleOrNull { it.isSelected }?.createAccessibilityNodeInfo()?.contentDescription == selected &&
                        (!requireSettledCapture || settledPane(options) != null) }
                }
                if (rows != null) return rows
                SystemClock.sleep(16)
            } while (SystemClock.uptimeMillis() < deadline)
            error("Three actionable Theme options and one committed selection did not appear")
        }
        fun awaitDismissal(stale: View) {
            val deadline = SystemClock.uptimeMillis() + 8_000
            while (capture.onMain { stale.isAttachedToWindow }) {
                check(SystemClock.uptimeMillis() < deadline) { "Theme popup did not close" }
                SystemClock.sleep(16)
            }
        }
        val firstOptions = open(requireSettledCapture = true)
        captureOpenMenu()
        capture.onMain {
            guard()
            val pane = checkNotNull(settledPane(firstOptions)) { "Theme popup changed during its owned-window capture" }
            for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
                check(pane.dispatchKeyEvent(KeyEvent(action, KeyEvent.KEYCODE_BACK)))
            }
        }
        awaitDismissal(firstOptions.first())
        capture.onMain { check(fixture.requestedModes.isEmpty()) }

        val dismissOptions = open(requireSettledCapture = true)
        val dismissedPane = capture.onMain {
            guard()
            val pane = checkNotNull(settledPane(dismissOptions))
            val picker = views(pane).single {
                it.isShown && it.createAccessibilityNodeInfo().className == "android.widget.NumberPicker"
            }
            val node = picker.createAccessibilityNodeInfo()
            check(node.isDismissable && AccessibilityNodeInfo.AccessibilityAction.ACTION_DISMISS in node.actionList)
            check(picker.performAccessibilityAction(AccessibilityNodeInfo.ACTION_DISMISS, null))
            pane
        }
        awaitDismissal(dismissedPane)
        capture.onMain { check(fixture.requestedModes.isEmpty()) }
        fixture.assertUnchanged()

        val options = open()
        val attempted = capture.onMain {
            guard()
            options.single { it.createAccessibilityNodeInfo().contentDescription == alternative }.also {
                check(it.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null))
            }
        }
        awaitDismissal(attempted)
        capture.onMain {
            guard()
            check(fixture.requestedModes == listOf(if (dark) "light" else "dark"))
            check(!attempted.performClick())
            check(views(trigger).filterIsInstance<ParagraphView>().any { it.getText().toString() == selected })
        }
        fixture.assertUnchanged()
    }

    private fun views(root: View): Sequence<View> = sequence {
        yield(root)
        if (root is ViewGroup) for (index in 0 until root.childCount) yieldAll(views(root.getChildAt(index)))
    }
}
