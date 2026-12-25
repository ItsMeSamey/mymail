package app.smallthings.email.feature.mcp.ui

import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.text.BidiFormatter
import android.text.format.DateFormat
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.activity.BackEventCompat
import androidx.activity.OnBackPressedCallback
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.doOnNextLayout
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import app.smallthings.email.android.R
import app.smallthings.email.core.ui.nativeui.MailParagraph
import app.smallthings.email.core.ui.nativeui.MailParagraphRole
import app.smallthings.email.core.ui.navigation.NativeRouteMotion
import app.smallthings.email.core.ui.theme.api.nativePageBackground
import app.smallthings.email.feature.mcp.api.McpSettingsNavigation
import app.smallthings.email.legacy.ui.base.BaseActivity
import java.util.Date
import kotlin.math.roundToInt
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import org.koin.android.ext.android.inject
import org.smallthingz.ui.ToolbarIconAction

/** Acknowledges one uncertain result. This sheet never prepares, replays or executes mail work. */
internal class McpRecoverySheet(
    anchor: View,
    initial: McpUiRecoveryRequest,
    private val vm: McpUiViewModel,
) : AutoCloseable {
    private val owned = initial
    private var closed = false
    private val sheet = McpNativeSheet(anchor, anchor.context.getString(R.string.mcp_uncertain_result)) { dismissOwned() }
    private val context = sheet.context
    private val warning = sheet.paragraph(sheet.body)
    private val connection = sheet.paragraph(sheet.body, MailParagraphRole.LABEL_LARGE)
    private val action = sheet.paragraph(sheet.body)
    private val created = sheet.paragraph(sheet.body)
    private val operation = sheet.paragraph(sheet.body)
    private val status = sheet.paragraph(sheet.body)
    private val cancel = sheet.button(sheet.actions, context.getString(R.string.mcp_cancel)) { dismissOwned() }
    private val allow = sheet.button(sheet.actions, context.getString(R.string.mcp_allow_new_attempt), filled = true) {
        if (canAcknowledge(vm.snapshots.value, vm.state.value)) {
            vm.allowNewAttempt(owned.id, owned.revision, owned.fingerprint)
        } else bind(vm.snapshots.value, vm.state.value)
    }

    init {
        sheet.setDismissalAdmission { owned.id !in vm.state.value.busy }
        bind(vm.snapshots.value, vm.state.value)
        sheet.show()
    }

    fun bind(snapshot: McpUiSnapshot, state: McpUiViewState) {
        if (closed) return
        sheet.rebindAppearance()
        connection.setPlainText(context.getString(R.string.mcp_recovery_connection, isolate(owned.connectionName)))
        action.setPlainText(context.getString(R.string.mcp_recovery_action, context.getString(owned.capability.labelResource())))
        val date = Date(owned.createdAtMillis)
        val time = context.getString(R.string.mcp_recovery_datetime,
            DateFormat.getDateFormat(context).format(date), DateFormat.getTimeFormat(context).format(date))
        created.setPlainText(context.getString(R.string.mcp_recovery_created, time))
        operation.setPlainText(context.getString(R.string.mcp_recovery_operation, isolate(owned.clientOperationId)))
        warning.setPlainText(context.getString(R.string.mcp_recovery_warning))
        val busy = owned.id in state.busy
        val available = canAcknowledge(snapshot, state)
        cancel.bind(enabled = !busy && owns(state.recovery))
        allow.bind(enabled = available)
        status.visibility = if (available) View.GONE else View.VISIBLE
        status.setPlainText(context.getString(when {
            busy -> R.string.mcp_loading
            !snapshot.available -> R.string.mcp_unavailable
            else -> R.string.mcp_stale
        }))
        sheet.refreshDismissalAdmission()
    }

    private fun owns(value: McpUiRecoveryRequest?): Boolean = value == owned

    // Global disable and connection revocation do not hide an unresolved result.
    // The coordinator revalidates this exact record and only records acknowledgement.
    private fun canAcknowledge(snapshot: McpUiSnapshot, state: McpUiViewState): Boolean =
        !closed && snapshot.available && owns(state.recovery) && owned.id !in state.busy &&
            snapshot.recoveryRequests.any { it == owned }

    private fun dismissOwned() {
        if (!closed && owns(vm.state.value.recovery) && owned.id !in vm.state.value.busy) vm.closeRecovery()
    }

    override fun close() {
        if (closed) return
        closed = true
        // Configuration/route retirement must not clear a newer or retained ViewModel selection.
        sheet.close()
    }

    private fun isolate(value: String): String = BidiFormatter.getInstance().unicodeWrap(value)
}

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
    private lateinit var notice: MailParagraph
    private lateinit var topBar: McpSettingsToolbar
    private lateinit var scroll: ScrollView
    private lateinit var retry: McpButton
    private lateinit var style: McpNativeStyle
    private var listScrollY = 0
    private lateinit var environment: McpAppearance
    private var page: View? = null
    private val pageMotion = NativeRouteMotion()
    private val pageBack = object : OnBackPressedCallback(false) {
        private var preview: View? = null
        private var originalX = 0f
        private var retired = false

        override fun handleOnBackStarted(backEvent: BackEventCompat) {
            handleOnBackCancelled()
            pageMotion.finish()
            preview = page
            originalX = preview?.translationX ?: 0f
        }

        override fun handleOnBackProgressed(backEvent: BackEventCompat) {
            val view = preview ?: return
            if (!android.animation.ValueAnimator.areAnimatorsEnabled()) return
            val direction = if (backEvent.swipeEdge == BackEventCompat.EDGE_LEFT) 1 else -1
            view.translationX = originalX + direction * 32 * environment.density * backEvent.progress.coerceIn(0f, 1f)
        }

        override fun handleOnBackCancelled() {
            preview?.translationX = originalX
            preview = null
            retired = false
        }

        fun retirePreview() {
            if (preview != null) {
                handleOnBackCancelled()
                retired = true
            }
        }

        override fun handleOnBackPressed() {
            val deliver = !retired
            handleOnBackCancelled()
            if (deliver) vm.home()
        }
    }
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
        environment = McpAppearance(this)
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
            val inset = (16 * env.density).roundToInt()
            setPadding(inset, inset, inset, inset)
        }
        notice = style.body("", secondary = true)
        body.addView(notice, LinearLayout.LayoutParams(-1, -2).apply {
            bottomMargin = (12 * env.density).roundToInt()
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
        environment = McpAppearance(this)
        root.background = nativePageBackground(environment.darkTheme)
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
        val message = when {
            state.loading -> R.string.mcp_loading
            !snapshot.available -> R.string.mcp_unavailable
            state.notice != null -> state.notice
            state.reviewLoadingId != null -> R.string.mcp_loading
            else -> null
        }
        notice.visibility = if (message == null) View.GONE else View.VISIBLE
        notice.setPlainText(message?.let(::getString).orEmpty())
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

internal class McpSettingsToolbar(context: Context, env: McpAppearance, private val onBack: () -> Unit) {
    private val title = MailParagraph(context, MailParagraphRole.TITLE_LARGE, env.colors.onSurface).apply {
        ViewCompat.setAccessibilityHeading(this, true)
        maxLines = 2
        ellipsize = android.text.TextUtils.TruncateAt.END
    }
    private val back = ToolbarIconAction(context, requireNotNull(context.getDrawable(R.drawable.mcp_arrow_back)),
        context.getString(R.string.mcp_back), androidx.appcompat.R.attr.isLightTheme).apply {
        filterTouchesWhenObscured = true
    }
    val view = LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        fun dp(value: Int) = (value * env.density).roundToInt()
        minimumHeight = dp(64)
        setPaddingRelative(dp(4), 0, dp(16), 0)
        addView(back, LinearLayout.LayoutParams(dp(48), dp(48)))
        addView(title, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(8) })
    }

    fun bind(env: McpAppearance, label: String, backEnabled: Boolean) {
        title.animateTextColor(env.colors.onSurface)
        title.setPlainText(label)
        back.bindInk(env.colors.onSurface)
        back.bindAction(backEnabled, onBack)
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
