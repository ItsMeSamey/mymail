package app.smallthings.email.compat.feature.account.oauth.data.loopback

import android.app.Activity
import android.app.ActivityManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.util.TypedValue
import androidx.core.widget.TextViewCompat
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
import app.smallthings.email.core.ui.theme.api.nativeColorScheme
import smallthingz.ui.components.NativeMaterialButtonStyle
import smallthingz.ui.components.NativeMaterialButtonView
import smallthingz.ui.text.TextStyle
import smallthingz.ui.text.font.FontWeight
import smallthingz.ui.text.font.createFontFamilyResolver
import smallthingz.ui.unit.Density
import smallthingz.ui.unit.sp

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
        val colors = nativeColorScheme()
        val density = Density(this)
        val resolver = createFontFamilyResolver(this)
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(24), dp(24), dp(24), dp(24))
            setBackgroundColor(colors.surface)
        }
        content.addView(ProgressBar(this), LinearLayout.LayoutParams(dp(48), dp(48)))
        content.addView(View(this), LinearLayout.LayoutParams(1, dp(16)))
        content.addView(
            TextView(this).apply {
                text = getString(R.string.account_oauth_browser_sign_in)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                includeFontPadding = false
                setPadding(0, 0, 0, 0)
                TextViewCompat.setLineHeight(this, TypedValue.applyDimension(
                    TypedValue.COMPLEX_UNIT_SP, 24f, resources.displayMetrics,
                ).roundToInt())
                setTextColor(colors.onSurface)
                gravity = Gravity.CENTER
            },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT),
        )
        content.addView(View(this), LinearLayout.LayoutParams(1, dp(16)))
        cancelButton = NativeMaterialButtonView(
            this, true, TextStyle(fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium),
            density, resolver, NativeMaterialButtonStyle(horizontalPaddingDp = 24, radiusDp = 20f),
            onClick = { session?.cancel() },
        ).apply { bind(getString(android.R.string.cancel), true, colors.primary, colors.onPrimary) }
        content.addView(cancelButton, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(48)))
        setContentView(content)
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
