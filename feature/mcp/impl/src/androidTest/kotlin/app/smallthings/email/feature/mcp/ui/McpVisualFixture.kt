package app.smallthings.email.feature.mcp.ui

import android.content.res.Configuration
import android.os.Looper
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.activity.enableEdgeToEdge
import androidx.core.content.ContextCompat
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
import org.json.JSONObject
import smallthingz.ui.components.NativeCenteredTopBarLayout
import smallthingz.ui.components.NativeTopBarAction
import smallthingz.ui.components.NativeSegmentedControl
import smallthingz.ui.text.NativeTypographyRole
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
    val isSend = layoutId == SEND_PREVIEW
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
    private var back: NativeTopBarAction? = null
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
        root = LinearLayout(host).apply {
            orientation = LinearLayout.VERTICAL
            background = environment.appearance.backdrops.pageBackground(environment.colors)
            isFocusableInTouchMode = true
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        }
        val title = ParagraphView(host, environment.appearance.typography[NativeTypographyRole.TITLE_LARGE],
            environment.textDensity, environment.fontResolver, environment.colors.onSurface).apply {
            setText(host.getString(if (isSend) app.smallthings.email.feature.mcp.api.R.string.mcp_agent_access
                else R.string.mcp_connections))
        }
        val navigation = NativeTopBarAction(host, environment.textDensity.density, { null },
            host.getString(R.string.mcp_back), initialTint = environment.colors.onSurface).apply {
            setGlyph(requireNotNull(ContextCompat.getDrawable(host, R.drawable.mcp_arrow_back)), environment.colors.onSurface)
            bindAction(environment.textDensity.density, true, environment.colors.onSurface, environment.colors.onSurface) {}
        }
        back = navigation
        root.addView(NativeCenteredTopBarLayout(host, environment.textDensity.density, navigation, title, View(host)),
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
        return JSONObject()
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
            .put("scrollY", if (isSend) 0 else scroll.scrollY)
            .put("palette", JSONObject().put("surface", environment.colors.surface)
                .put("onSurface", environment.colors.onSurface)
                .put("primary", environment.colors.primary))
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
                back?.cancelInput()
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
        private val LIGHT_IDS = setOf(POLICY_TOP, POLICY_BOTTOM, SEND_PREVIEW)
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
