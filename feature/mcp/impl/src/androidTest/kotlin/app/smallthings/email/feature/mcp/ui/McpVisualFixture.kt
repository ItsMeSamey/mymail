package app.smallthings.email.feature.mcp.ui

import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.os.Build
import android.os.Looper
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.activity.enableEdgeToEdge
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import app.smallthings.email.feature.mcp.impl.R
import kotlinx.coroutines.Dispatchers
import org.json.JSONArray
import org.json.JSONObject
import smallthingz.ui.components.NativeButtonTouchTarget
import smallthingz.ui.components.NativeMaterialButtonView
import smallthingz.ui.components.NativeSegmentedControl
import smallthingz.ui.scroll.NativeVerticalViewport
import smallthingz.ui.text.view.ParagraphView
import kotlin.math.roundToInt

/** Retains actual production renderers in the existing private test Activity. */
internal class McpVisualFixture private constructor(
    val host: McpApprovalTestActivity,
    val fixtureId: String,
) : AutoCloseable {
    private val expectedNightMode = nightMode(fixtureId)
    private val darkTheme = expectedNightMode == Configuration.UI_MODE_NIGHT_YES
    private val layoutId = if (darkTheme) fixtureId.removeSuffix("-dark") + "-light" else fixtureId
    val showsPreviewBottom = layoutId == SEND_PREVIEW_BOTTOM
    val isSend = layoutId == SEND_PREVIEW || showsPreviewBottom
    val renderer: String get() = if (isSend) "McpOperationReviewSheet/McpNativeSheet"
        else "McpConnectionFormView"
    val window: Window get() = nativeSheet?.dialog?.window ?: host.window
    private val controller = McpVisualController(withPreview = isSend)
    private val models = ViewModelStore()
    private val vm = ViewModelProvider(models, object : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            check(modelClass == McpUiViewModel::class.java)
            return McpUiViewModel(controller, Dispatchers.Main.immediate) as T
        }
    })[McpUiViewModel::class.java]
    private val environment = host.reverbUiEnvironment()
    private val expectedForm = McpUiForm(controller.connection.id, controller.connection.revision, false,
        controller.connection.broker, controller.connection.name, controller.connection.policy)
    private lateinit var root: LinearLayout
    private lateinit var scroll: ScrollView
    private var page: View? = null
    private var toolbar: McpSettingsToolbar? = null
    private var reviewOwner: McpOperationReviewSheet? = null
    private var nativeSheet: McpNativeSheet? = null
    private val inputBlocks = mutableListOf<AutoCloseable>()
    private var openedPreview = false
    private var closed = false

    private fun install() {
        requireMain()
        check(fixtureId in IDS)
        check(environment.darkTheme == darkTheme) { "Native palette must match the requested fixture theme." }
        check((host.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            expectedNightMode) { "The fixture Activity must own its local night configuration." }
        host.enableEdgeToEdge()
        WindowCompat.getInsetsController(host.window, host.window.decorView).apply {
            isAppearanceLightStatusBars = !darkTheme
            isAppearanceLightNavigationBars = !darkTheme
        }
        root = McpSettingsRoot(host).apply {
            orientation = LinearLayout.VERTICAL
            background = environment.appearance.backdrops.pageBackground(environment.colors)
            isFocusableInTouchMode = true
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        }
        val header = McpSettingsToolbar(host, environment) {}
        header.bind(environment, host.getString(if (isSend) app.smallthings.email.feature.mcp.api.R.string.mcp_agent_access
            else R.string.mcp_connection_settings), backEnabled = true)
        toolbar = header
        root.addView(header.view,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        val body = LinearLayout(host).apply {
            orientation = LinearLayout.VERTICAL
            val inset = (16 * environment.textDensity.density).roundToInt()
            setPadding(inset, inset, inset, inset)
        }
        page = if (isSend) {
            McpConnectionsView(host, environment, vm) { error("No broker consent in visual fixture") }.also {
                it.bind(controller.expected, vm.state.value, environment)
            }
        } else {
            vm.openConnection(controller.connection)
            McpConnectionFormView(host, environment, expectedForm, vm).also {
                it.bind(expectedForm, controller.expected, vm.state.value, environment)
            }
        }
        body.addView(page, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        scroll = ScrollView(host).apply {
            isFillViewport = true
            clipToPadding = false
            addView(body)
        }
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        host.setContentView(root)
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            view.setPadding(bars.left, bars.top, bars.right, maxOf(bars.bottom, ime.bottom))
            WindowInsetsCompat.CONSUMED
        }
        ViewCompat.requestApplyInsets(root)
        root.requestFocus()
        inputBlocks += blockUserInput(host.window)
        assertUnchanged()
    }

    fun activityReady(): Boolean {
        requireMain()
        return root.isAttachedToWindow && root.isLaidOut && root.width > 0 && root.height > 0 &&
            host.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) && host.window.decorView.hasWindowFocus()
    }

    fun preparePositionOrPreview() {
        requireMain()
        check(activityReady())
        val header = checkNotNull(toolbar).view
        check(header.titleView.width > 0 && header.titleView.height > 0)
        check(header.titleView.height <= header.height)
        if (layoutId == POLICY_BOTTOM) {
            scroll.scrollTo(0, scroll.getChildAt(0).height)
        }
        if (isSend) {
            check(!openedPreview)
            vm.review(controller.review.request)
            check(vm.state.value.review == controller.review)
            val owner = McpOperationReviewSheet(root, controller.review, vm)
            reviewOwner = owner
            // Reflect only this project's private ownership field, never Android framework internals.
            val field = McpOperationReviewSheet::class.java.getDeclaredField("sheet").apply { isAccessible = true }
            val actual = field.get(owner) as McpNativeSheet
            check(actual.dialog.isShowing)
            nativeSheet = actual
            inputBlocks += blockUserInput(requireNotNull(actual.dialog.window))
            owner.bind(controller.expected, vm.state.value)
            openedPreview = true
        }
        assertUnchanged()
    }

    private fun previewViewport(): NativeVerticalViewport =
        descendants(window.decorView).filterIsInstance<NativeVerticalViewport>().single()

    fun requestPreviewBottom() {
        requireMain()
        check(showsPreviewBottom && openedPreview)
        assertUnchanged()
        val decor = window.decorView
        checkNotNull(IsolatedVisualDisplay.snapshot(host, decor))
        IsolatedVisualDisplay.beforeLocalInput(host, decor)
        val viewport = previewViewport()
        check(viewport.saveScrollPosition() == 0 && viewport.canScrollVertically(1))
        check(viewport.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, null))
    }

    fun previewBottomReady(): Boolean {
        requireMain()
        val viewport = previewViewport()
        val position = viewport.saveScrollPosition()
        return position > 0 && !viewport.canScrollVertically(1) && viewport.getChildAt(0).top == -position
    }

    private fun previewFooterTargets(): JSONArray {
        check(previewBottomReady())
        val viewport = previewViewport()
        val location = IntArray(2).also(viewport::getLocationOnScreen)
        val viewportBounds = Rect(location[0], location[1], location[0] + viewport.width, location[1] + viewport.height)
        val sheet = checkNotNull(nativeSheet)
        val buttons = descendants(sheet.actions).filterIsInstance<NativeMaterialButtonView>().toList()
        check(buttons.map { it.label.getText() } == listOf(
            sheet.context.getString(R.string.mcp_deny),
            sheet.context.getString(controller.review.request.kind.actionLabel()),
        ))
        return JSONArray(buttons.map { button ->
            val bounds = requireMcpTouchTarget(button.parent as NativeButtonTouchTarget)
            check(viewportBounds.contains(bounds)) { "The operation footer target is outside the scrolled viewport." }
            requireMcpLabelFits(button.label)
            val bottomGap = viewportBounds.bottom - bounds.bottom
            check(bottomGap > 0)
            JSONObject()
                .put("label", button.label.getText())
                .put("boundsPx", JSONArray(listOf(bounds.left, bounds.top, bounds.right, bounds.bottom)))
                .put("bottomGapPx", bottomGap)
        })
    }

    fun assertUnchanged() {
        requireMain()
        check(!closed)
        check((host.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            expectedNightMode)
        check(host.reverbUiEnvironment().darkTheme == darkTheme)
        if (openedPreview) {
            val actual = checkNotNull(nativeSheet)
            check((actual.context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                expectedNightMode) { "The production sheet must inherit the fixture theme." }
            check(actual.context.reverbUiEnvironment().darkTheme == darkTheme)
        }
        controller.assertUnchanged(if (openedPreview) 1 else 0)
        val state = vm.state.value
        check(!state.loading && state.busy.isEmpty() && state.notice == null && !state.bodyLoading)
        check(state.recovery == null)
        if (isSend) {
            check(state.form == null)
            check(state.review == if (openedPreview) controller.review else null)
        } else {
            check(state.form == expectedForm && state.review == null)
        }
        check(!root.findFocus().let { it is android.widget.EditText })
        if (!isSend) {
            check(descendants(checkNotNull(page)).filterIsInstance<NativeSegmentedControl>().count() == 6)
        } else if (openedPreview) {
            val body = checkNotNull(nativeSheet).body
            val text = descendants(body).filterIsInstance<ParagraphView>().map { it.getText().toString() }.toList()
            check(text.any { it.contains("pat@example.test") })
            check(text.any { it.contains("lee@example.test") })
            check(text.any { it.contains("morgan@example.test") })
            check(text.any { it.contains("dana@example.test") })
            check(text.any { it == controller.review.body!!.text })
            check(text.any { it.contains("agenda.pdf") })
        }
    }

    private fun descendants(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (index in 0 until view.childCount) yieldAll(descendants(view.getChildAt(index)))
    }

    fun metadata(sourceRevision: String): JSONObject {
        requireMain()
        assertUnchanged()
        val largeText = mcpFontScaleOverride()?.let {
            requireLargeMcpFont(host)
            requireLargeMcpFont(window.context)
            mcpLargeTextMetrics(window.decorView)
        }
        val header = checkNotNull(toolbar).view
        val location = IntArray(2).also(header::getLocationInWindow)
        // The outermost toolbar gutter is unobstructed by the inset Back action in either direction.
        val x = location[0] + 1
        val y = location[1] + header.height / 2
        return JSONObject()
            .put("backdropSampleX", x)
            .put("backdropSampleY", y)
            .put("backdropDiagnostic", if (isSend) JSONObject.NULL else backdropDiagnostic(x, y))
            .put("largeTextMetrics", largeText ?: JSONObject.NULL)
            .put("sourceRevision", sourceRevision)
            .put("fixtureVersion", 2)
            .put("windowKind", if (isSend) "dialog" else "activity")
            .put("synthetic", true)
            .put("intentionalRedesign", true)
            .put("productionRenderer", renderer)
            .put("activityShell", "synthetic native shell; production content renderer")
            .put("effectiveRendererTheme", if (environment.darkTheme) "dark" else "light")
            .put("layoutFixture", layoutId)
            .put("activityNightMode", host.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK)
            .put("windowNightMode", window.context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK)
            .put("windowLightStatusBars", WindowCompat.getInsetsController(window, window.decorView).isAppearanceLightStatusBars)
            .put("windowLightNavigationBars", WindowCompat.getInsetsController(window, window.decorView).isAppearanceLightNavigationBars)
            .put("themeOverrideScope", "fixture-activity")
            .put("storedSettingsModified", false)
            .put("backendReads", 0)
            .put("backendWrites", 0)
            .put("mcpGrantsCreated", 0)
            .put("syntheticAccountDescriptors", 2)
            .put("persistedFixtureAccountsCreated", 0)
            .put("scrollY", if (isSend) previewViewport().saveScrollPosition() else scroll.scrollY)
            .apply {
                if (showsPreviewBottom) {
                    put("scrollMode", "owned-viewport-accessibility-forward")
                    put("fullyVisibleFooterTargets", previewFooterTargets())
                }
            }
            .put("palette", JSONObject().put("surface", environment.colors.surface)
                .put("onSurface", environment.colors.onSurface)
                .put("primary", environment.colors.primary))
    }

    private fun backdropDiagnostic(x: Int, y: Int): JSONObject {
        val origin = IntArray(2).also(root::getLocationInWindow)
        val bitmap = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
        val pixel = try {
            val canvas = Canvas(bitmap)
            canvas.translate((origin[0] - x).toFloat(), (origin[1] - y).toFloat())
            root.background.draw(canvas)
            bitmap.getPixel(0, 0)
        } finally {
            bitmap.recycle()
        }
        return JSONObject()
            .put("x", x).put("y", y)
            .put("rootX", origin[0]).put("rootY", origin[1])
            .put("rootWidth", root.width).put("rootHeight", root.height)
            .put("windowWidth", window.decorView.width).put("windowHeight", window.decorView.height)
            .put("drawableARGB", Integer.toHexString(pixel))
            .put("activityNight", host.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK)
            .put("windowNight", window.context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK)
            .apply {
                if (Build.VERSION.SDK_INT >= 29) {
                    put("rootForceDarkAllowed", root.isForceDarkAllowed)
                    put("decorForceDarkAllowed", window.decorView.isForceDarkAllowed)
                    val attributes = window.context.obtainStyledAttributes(intArrayOf(android.R.attr.forceDarkAllowed))
                    try {
                        put("windowThemeForceDarkAllowed", if (attributes.hasValue(0)) attributes.getBoolean(0, false) else JSONObject.NULL)
                    } finally { attributes.recycle() }
                }
            }
    }

    private fun blockUserInput(window: Window): AutoCloseable {
        val prior = window.callback
        val owned = object : Window.Callback by prior {
            override fun dispatchTouchEvent(event: MotionEvent) = true
            override fun dispatchKeyEvent(event: KeyEvent) = true
            override fun dispatchGenericMotionEvent(event: MotionEvent) = true
        }
        window.callback = owned
        return AutoCloseable { if (window.callback === owned) window.callback = prior }
    }

    override fun close() {
        requireMain()
        if (closed) return
        closed = true
        // Restore our wrapper before the production sheet retires its own callback.
        inputBlocks.asReversed().forEach { it.close() }
        inputBlocks.clear()
        try { reviewOwner?.close() } finally {
            try { (page as? AutoCloseable)?.close() } finally {
                toolbar?.cancelInput()
                models.clear()
                if (!host.isDestroyed) host.setContentView(FrameLayout(host))
            }
        }
    }

    private fun requireMain() { check(Looper.myLooper() == Looper.getMainLooper()) }

    companion object {
        const val POLICY_TOP = "mcp-policy-top-light"
        const val POLICY_BOTTOM = "mcp-policy-bottom-light"
        const val SEND_PREVIEW = "mcp-send-preview-light"
        const val SEND_PREVIEW_BOTTOM = "mcp-send-preview-bottom-light"
        private val LIGHT_IDS = setOf(POLICY_TOP, POLICY_BOTTOM, SEND_PREVIEW, SEND_PREVIEW_BOTTOM)
        val IDS = LIGHT_IDS + LIGHT_IDS.map { it.removeSuffix("-light") + "-dark" }

        fun nightMode(fixtureId: String): Int {
            require(fixtureId in IDS)
            return if (fixtureId.endsWith("-dark")) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
        }

        fun create(host: McpApprovalTestActivity, fixtureId: String): McpVisualFixture {
            val value = McpVisualFixture(host, fixtureId)
            return try { value.install(); value } catch (failure: Throwable) {
                try { value.close() } catch (cleanup: Throwable) { failure.addSuppressed(cleanup) }
                throw failure
            }
        }
    }
}
