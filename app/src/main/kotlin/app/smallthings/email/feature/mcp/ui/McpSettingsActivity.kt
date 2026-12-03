package app.smallthings.email.feature.mcp.ui

import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.MotionEvent
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Space
import smallthingz.ui.components.NativeBackPreview
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.doOnNextLayout
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import app.smallthings.email.core.ui.navigation.NativeRouteMotion
import app.smallthings.email.core.ui.theme.api.ReverbStartTopBarLayout
import app.smallthings.email.core.ui.theme.api.ReverbUiEnvironment
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import app.smallthings.email.feature.mcp.api.McpSettingsNavigation
import app.smallthings.email.android.R
import app.smallthings.email.legacy.ui.base.BaseActivity
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import org.koin.android.ext.android.inject
import smallthingz.ui.components.NativeTopBarAction
import smallthingz.ui.text.NativeTypographyRole
import smallthingz.ui.text.view.ParagraphView
import kotlin.math.roundToInt

internal class DefaultMcpSettingsNavigation : McpSettingsNavigation {
    override fun open(context: Context) {
        var current: Context = context
        val visited = mutableSetOf<Context>()
        while (current is ContextWrapper && current !is android.app.Activity && visited.add(current)) {
            current = current.baseContext
        }
        context.startActivity(Intent(context, McpSettingsActivity::class.java).apply {
            if (current !is android.app.Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        })
    }
}

/** Private settings entry; protocol calls never open this Activity in the background. */
internal class McpSettingsActivity : BaseActivity() {
    private val controller: McpUiController by inject()
    private lateinit var vm: McpUiViewModel
    private lateinit var root: McpSettingsRoot
    private lateinit var body: LinearLayout
    private lateinit var notice: ParagraphView
    private lateinit var topBar: McpSettingsToolbar
    private lateinit var scroll: ScrollView
    private lateinit var retry: McpButton
    private lateinit var style: McpNativeStyle
    private var listScrollY = 0
    private lateinit var environment: ReverbUiEnvironment
    private var page: View? = null
    private val pageMotion = NativeRouteMotion()
    private val pageBack = NativeBackPreview(
        false, target = { page }, owner = { pageKey }, prepare = pageMotion::finish,
    ) { vm.home() }
    private var pageKey: Pair<String, Boolean>? = null
    private var review: McpOperationReviewSheet? = null
    private var reviewKey: Triple<String, Long, String>? = null
    private var recoverySheet: McpRecoverySheet? = null
    private var recoveryKey: Triple<String, Long, String>? = null
    private var expiry: Job? = null
    private var restoredId: String? = null
    private var restoredRequest = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        vm = ViewModelProvider(this, McpUiViewModel.Factory(controller))[McpUiViewModel::class.java]
        environment = reverbUiEnvironment()
        restoredId = savedInstanceState?.getString(ROUTE_ID)
        restoredRequest = savedInstanceState?.getBoolean(ROUTE_REQUEST) ?: false
        root = McpSettingsRoot(this).apply {
            orientation = LinearLayout.VERTICAL
            isFocusableInTouchMode = true
        }
        val env = environment
        style = McpNativeStyle(this, env)
        topBar = McpSettingsToolbar(this, env) { onBackPressedDispatcher.onBackPressed() }
        root.addView(topBar.view, LinearLayout.LayoutParams(-1, -2))
        body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val inset = (16 * env.textDensity.density).roundToInt()
            setPadding(inset, inset, inset, inset)
        }
        notice = ParagraphView(this, env.appearance.typography[NativeTypographyRole.BODY_MEDIUM],
            env.textDensity, env.fontResolver, env.colors.onSurfaceVariant)
        body.addView(notice, LinearLayout.LayoutParams(-1, -2).apply {
            bottomMargin = (12 * env.textDensity.density).roundToInt()
        })
        notice.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        retry = style.button(getString(R.string.mcp_reload), false) { vm.refresh() }
        body.addView(retry.view, LinearLayout.LayoutParams(-2, -2))
        scroll = ScrollView(this).apply {
            isFillViewport = true
            clipToPadding = false
            addView(body)
        }
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            view.setPadding(bars.left, bars.top, bars.right, maxOf(bars.bottom, ime.bottom))
            WindowInsetsCompat.CONSUMED
        }
        ViewCompat.requestApplyInsets(root)
        onBackPressedDispatcher.addCallback(this, pageBack)
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                combine(vm.snapshots, vm.state) { snapshot, state -> snapshot to state }.collect { (snapshot, state) ->
                    val id = restoredId
                    if (id != null && !state.loading && snapshot.available) {
                        restoredId = null
                        if (state.form == null) {
                            if (restoredRequest) snapshot.connectionRequests.find { it.id == id }?.let(vm::openConnectionRequest)
                            else snapshot.connections.find { it.id == id }?.let(vm::openConnection)
                        }
                    }
                    render(snapshot, state)
                    scheduleExpiry(snapshot)
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (!::root.isInitialized) return
        setTheme(themeManager.appThemeResourceId)
        environment = reverbUiEnvironment()
        root.background = environment.appearance.backdrops.pageBackground(environment.colors)
        WindowCompat.getInsetsController(window, root).apply {
            isAppearanceLightStatusBars = !environment.darkTheme
            isAppearanceLightNavigationBars = !environment.darkTheme
        }
        render(vm.snapshots.value, vm.state.value)
        vm.refresh()
    }

    private fun render(snapshot: McpUiSnapshot, state: McpUiViewState) {
        val env = environment
        topBar.bind(env, getString(if (state.form == null) R.string.mcp_connected_apps
            else R.string.mcp_connection_settings), state.form?.id !in state.busy)
        style.bind(env)
        notice.setTypography(env.appearance.typography[NativeTypographyRole.BODY_MEDIUM], env.textDensity, env.fontResolver)
        notice.animateTextColor(env.colors.onSurfaceVariant)
        val message = when {
            state.loading -> R.string.mcp_loading
            !snapshot.available -> R.string.mcp_unavailable
            state.notice != null -> state.notice
            state.reviewLoadingId != null -> R.string.mcp_loading
            else -> null
        }
        notice.visibility = if (message == null) View.GONE else View.VISIBLE
        notice.setText(message?.let(::getString).orEmpty())
        retry.view.visibility = if (!snapshot.available && !state.loading) View.VISIBLE else View.GONE
        val form = state.form
        val key = form?.let { it.id to it.request }
        pageBack.isEnabled = form != null
        if (key != pageKey) pageBack.retirePreview()
        if (page == null || key != pageKey) {
            val animate = page != null && root.hasWindowFocus() && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
            pageMotion.finish()
            if (page is McpConnectionsView) listScrollY = scroll.scrollY
            if (page is McpConnectionFormView) WindowCompat.getInsetsController(window, root).hide(WindowInsetsCompat.Type.ime())
            root.requestFocus()
            (page as? AutoCloseable)?.close()
            page?.let(body::removeView)
            val next = if (form == null) McpConnectionsView(this, env, vm, ::openAvailableBroker, ::openBrokerConsent)
                else McpConnectionFormView(this, env, form, vm)
            page = next
            pageKey = key
            body.addView(next, LinearLayout.LayoutParams(-1, -2))
            if (animate) pageMotion.enter(next, forward = form != null, layoutDirection = body.layoutDirection)
            val scrollY = if (form == null) listScrollY else 0
            scroll.doOnNextLayout { if (pageKey == key) scroll.scrollTo(0, scrollY) }
        }
        when (val current = page) {
            is McpConnectionsView -> current.bind(snapshot, state, env)
            is McpConnectionFormView -> if (form != null) current.bind(form, snapshot, state, env)
        }
        val selected = state.review
        val selectedKey = selected?.let { Triple(it.request.id, it.request.revision, it.fingerprint) }
        if (selectedKey != reviewKey) {
            review?.close()
            review = null
            reviewKey = null
        }
        if (selected != null && root.isAttachedToWindow && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            val current = review ?: McpOperationReviewSheet(root, selected, vm).also {
                review = it
                reviewKey = selectedKey
            }
            current.bind(snapshot, state)
        }
        val uncertain = state.recovery
        val uncertainKey = uncertain?.let { Triple(it.id, it.revision, it.fingerprint) }
        if (uncertainKey != recoveryKey) {
            recoverySheet?.close()
            recoverySheet = null
            recoveryKey = null
        }
        if (uncertain != null && root.isAttachedToWindow && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            val current = recoverySheet ?: McpRecoverySheet(root, uncertain, vm).also {
                recoverySheet = it
                recoveryKey = uncertainKey
            }
            current.bind(snapshot, state)
        }
    }

    private fun openAvailableBroker(choice: McpUiAvailableBroker) {
        if (!lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) || !root.hasWindowFocus()) return
        if (choice.expiresAtMillis <= System.currentTimeMillis()) return
        startActivity(Intent(this, McpConsentActivity::class.java)
            .putExtra(McpConsentActivity.EXTRA_AVAILABLE_BROKER, choice.selector))
    }

    private fun openBrokerConsent(request: McpUiBrokerConsent) {
        if (!lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) || !root.hasWindowFocus()) return
        if (request.expiresAtMillis <= System.currentTimeMillis()) return
        startActivity(Intent(this, McpConsentActivity::class.java)
            .putExtra(McpConsentActivity.EXTRA_BROKER_NONCE, request.nonce))
    }

    private fun scheduleExpiry(snapshot: McpUiSnapshot) {
        expiry?.cancel()
        val now = System.currentTimeMillis()
        val next = (snapshot.availableBrokers.map { it.expiresAtMillis } + snapshot.savedPairings.mapNotNull { it.available?.expiresAtMillis } +
            snapshot.pendingBrokers.map { it.expiresAtMillis } +
            snapshot.connectionRequests.map { it.expiresAtMillis } +
            snapshot.operationRequests.map { it.expiresAtMillis }).filter { it > now }.minOrNull() ?: return
        expiry = lifecycleScope.launch {
            delay((next - now + 1).coerceAtLeast(1))
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) render(vm.snapshots.value, vm.state.value)
            scheduleExpiry(vm.snapshots.value)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        vm.state.value.form?.let {
            outState.putString(ROUTE_ID, it.id)
            outState.putBoolean(ROUTE_REQUEST, it.request)
        }
        super.onSaveInstanceState(outState)
    }

    private fun cancelSettingsInput() {
        if (::topBar.isInitialized) topBar.cancelInput()
        if (::style.isInitialized) style.cancelInput()
        when (val current = page) {
            is McpConnectionsView -> current.cancelInput()
            is McpConnectionFormView -> current.cancelInput()
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        if (!hasFocus) cancelSettingsInput()
        super.onWindowFocusChanged(hasFocus)
    }

    override fun onPause() {
        pageBack.retirePreview()
        pageMotion.finish()
        cancelSettingsInput()
        super.onPause()
    }

    override fun onStop() {
        expiry?.cancel()
        super.onStop()
    }

    override fun onDestroy() {
        expiry?.cancel()
        review?.close()
        review = null
        recoverySheet?.close()
        recoverySheet = null
        (page as? AutoCloseable)?.close()
        page = null
        if (::topBar.isInitialized) topBar.cancelInput()
        if (::style.isInitialized) style.close()
        super.onDestroy()
    }

    private companion object {
        const val ROUTE_ID = "mcp.route.id"
        const val ROUTE_REQUEST = "mcp.route.request"
    }
}

internal class McpSettingsToolbar(context: Context, env: ReverbUiEnvironment, private val onBack: () -> Unit) {
    private val title = ParagraphView(context, env.appearance.typography[env.appearance.toolbars.centeredTitleRole],
        env.textDensity, env.fontResolver, env.colors.onSurface).also { ViewCompat.setAccessibilityHeading(it, true) }
    private val back = NativeTopBarAction(context, env.textDensity.density, inputRoot = { null },
        description = context.getString(R.string.mcp_back), selectionWrapper = true, sharedSurface = true,
        rolePresent = true, initialTint = env.colors.onSurface, actionStyle = env.appearance.toolbars.action).apply {
        val glyph = requireNotNull(ContextCompat.getDrawable(context, R.drawable.mcp_arrow_back)).mutate()
        glyph.setTint(env.colors.onSurface)
        setGlyph(glyph, env.colors.onSurface)
        filterTouchesWhenObscured = true
    }
    // The shared bar measures both slots with AT_MOST. An empty Space has zero intrinsic width.
    val view = ReverbStartTopBarLayout(context, env.textDensity.density, back, title, Space(context))

    fun bind(env: ReverbUiEnvironment, label: String, backEnabled: Boolean) {
        val recipe = env.appearance.toolbars
        val ink = recipe.contentColor(env.colors)
        view.bindStartStyle(env.textDensity.density, recipe)
        title.setTypography(env.appearance.typography[recipe.centeredTitleRole], env.textDensity, env.fontResolver)
        title.animateTextColor(ink)
        title.setText(label)
        back.bindStyle(recipe.action)
        back.bindAction(env.textDensity.density, backEnabled, ink, ink, onBack)
    }

    fun cancelInput() = back.cancelInput()
}

/** Blocks obscured input before descendants dispatch native actions. */
internal class McpSettingsRoot(context: Context) : LinearLayout(context) {
    init {
        // Native ink and backdrop already reflect the selected app theme.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) isForceDarkAllowed = false
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.flags and (MotionEvent.FLAG_WINDOW_IS_OBSCURED or MotionEvent.FLAG_WINDOW_IS_PARTIALLY_OBSCURED) != 0) {
            val cancel = MotionEvent.obtain(event)
            cancel.action = MotionEvent.ACTION_CANCEL
            try { super.dispatchTouchEvent(cancel) } finally { cancel.recycle() }
            return false
        }
        return super.dispatchTouchEvent(event)
    }
}
