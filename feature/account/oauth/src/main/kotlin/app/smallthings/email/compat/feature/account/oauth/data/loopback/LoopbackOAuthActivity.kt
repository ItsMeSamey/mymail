package app.smallthings.email.compat.feature.account.oauth.data.loopback

import android.app.Activity
import android.app.ActivityManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import kotlin.math.roundToInt
import androidx.activity.ComponentActivity
import androidx.activity.addCallback
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import app.smallthings.email.compat.feature.account.oauth.R
import kotlinx.coroutines.launch
import net.openid.appauth.AuthorizationException
import net.openid.appauth.AuthorizationRequest
import net.openid.appauth.browser.AnyBrowserMatcher
import net.openid.appauth.browser.BrowserSelector
import app.smallthings.email.core.ui.theme.api.NativeIndeterminateProgressView
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import smallthingz.ui.components.NativeButtonTouchTarget
import smallthingz.ui.components.NativeMaterialButtonView
import smallthingz.ui.components.NativeText

/** Internal activity returning the same response Intent as AppAuth's authorization activity. */
class LoopbackOAuthActivity : ComponentActivity() {
    private var session: LoopbackOAuthSession? = null
    private var cancelButton: NativeMaterialButtonView? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setResult(Activity.RESULT_CANCELED, AuthorizationException.GeneralErrors.PROGRAM_CANCELED_AUTH_FLOW.toIntent())
        val sessionId = savedInstanceState?.getString(SESSION_KEY) ?: intent.getStringExtra(SESSION_KEY)
        // Neither the Intent nor saved state contains a request: process death always requires a fresh sign-in.
        session = LoopbackSessionRegistry.find(sessionId)
        val active = session ?: run { finish(); return }
        active.ownerTaskId = taskId
        showProgress()
        onBackPressedDispatcher.addCallback(this) { active.cancel() }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                active.state.collect { state ->
                    when (state) {
                        LoopbackOAuthSession.State.Preparing -> Unit
                        is LoopbackOAuthSession.State.Ready -> active.takeBrowserRequest()?.let { request ->
                            try {
                                val browser = BrowserSelector.select(this@LoopbackOAuthActivity, AnyBrowserMatcher.INSTANCE)
                                if (browser == null) {
                                    active.cancel()
                                } else {
                                    startActivity(Intent(Intent.ACTION_VIEW, request.toUri())
                                        .addCategory(Intent.CATEGORY_BROWSABLE).setPackage(browser.packageName))
                                }
                            } catch (_: ActivityNotFoundException) {
                                active.cancel()
                            } catch (_: SecurityException) {
                                active.cancel()
                            }
                        }
                        is LoopbackOAuthSession.State.Complete -> {
                            active.takeResult()?.let { setResult(Activity.RESULT_OK, it) }
                            finish()
                        }
                    }
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        session?.let { outState.putString(SESSION_KEY, it.capability) }
        super.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        cancelButton?.close()
        if (isFinishing) session?.let { LoopbackSessionRegistry.release(it.capability) }
        super.onDestroy()
    }

    private fun showProgress() {
        val ui = reverbUiEnvironment()
        val style = ui.appearance.statusContent
        val inset = (style.paddingDp * ui.textDensity.density).roundToInt()
        val gap = (ui.appearance.onboardingFooter.actionGapDp * ui.textDensity.density).roundToInt()
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPaddingRelative(inset, inset, inset, inset)
        }
        val progress = NativeIndeterminateProgressView(this).apply {
            bindOwner(this@LoopbackOAuthActivity)
            setProgressColor(ui.colors.primary)
        }
        content.addView(progress, LinearLayout.LayoutParams(dp(48), dp(48)))
        val label = NativeText(this, ui.colors.pageControls, style.text).apply {
            text = getString(R.string.account_oauth_browser_sign_in)
            gravity = Gravity.CENTER
        }
        content.addView(label, LinearLayout.LayoutParams(-1, -2).apply { topMargin = gap })
        val cancel = NativeMaterialButtonView(
            this, ui.appearance.buttons.neutralText, ui.textDensity, ui.fontResolver,
            onClick = { session?.cancel() },
        ).apply { bind(getString(android.R.string.cancel), true, ui.colors.buttonPalette) }
        cancelButton = cancel
        content.addView(NativeButtonTouchTarget(cancel), LinearLayout.LayoutParams(-2, -2).apply { topMargin = gap })
        val page = ScrollView(this).apply {
            isFillViewport = true
            addView(content)
        }
        ui.appearance.backdrops.attachPage(page, ui.colors)
        ViewCompat.setOnApplyWindowInsetsListener(page) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        setContentView(page)
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    companion object {
        private const val SESSION_KEY = "email.oauth.loopback.session"

        fun createIntent(context: Context, request: AuthorizationRequest): Intent {
            val session = LoopbackSessionRegistry.create(context.applicationContext, request)
            return Intent(context, LoopbackOAuthActivity::class.java).putExtra(SESSION_KEY, session.capability)
        }
    }
}

/** The browser supplies an opaque return capability, never a response or authorization request. */
class LoopbackOAuthReturnActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uri = intent.data
        if (intent.action == Intent.ACTION_VIEW && uri != null &&
            uri.scheme == "$packageName.oauth" && uri.host == "return" &&
            uri.port == -1 && uri.userInfo == null && uri.query == null && uri.fragment == null &&
            uri.pathSegments.size == 1
        ) {
            val active = LoopbackSessionRegistry.find(uri.pathSegments.single())
            if (active != null && active.hasResult()) {
                val task = runCatching {
                    getSystemService(ActivityManager::class.java).appTasks.firstOrNull {
                        val info = it.taskInfo
                        info != null &&
                            (if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                                info.taskId
                            } else {
                                info.persistentId
                            }) == active.ownerTaskId && info.numActivities > 0
                    }
                }.getOrNull()
                // OEM foreground restrictions must not lose a completed result. The original Activity can
                // consume it when the user returns manually; the registry still expires it after one minute.
                if (task != null) runCatching { task.moveToFront() }
            }
        }
        finish()
    }
}
