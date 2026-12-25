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
import androidx.activity.ComponentActivity
import androidx.activity.addCallback
import androidx.appcompat.R as AppCompatR
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import app.smallthings.email.android.R
import app.smallthings.email.core.ui.theme.api.NativeIndeterminateProgressView
import app.smallthings.email.core.ui.theme.api.nativeProgressInk
import java.net.URI
import java.net.URLDecoder
import java.security.MessageDigest
import kotlinx.coroutines.launch
import net.openid.appauth.AuthorizationException
import net.openid.appauth.AuthorizationRequest
import net.openid.appauth.browser.AnyBrowserMatcher
import net.openid.appauth.browser.BrowserSelector
import org.smallthingz.ui.MaterialActionButton
import org.smallthingz.ui.NativeReaderPalette
import org.smallthingz.ui.NativeRichTextView
import org.smallthingz.ui.NativeSurfaceMaterial
import org.smallthingz.ui.NativeWindowBackdrop

/** Validates the HTTP callback before any AppAuth response is constructed. */
internal class LoopbackCallbackValidator(redirect: String, private val expectedState: String) {
    private val expected = URI(redirect)

    init {
        require(expected.scheme == "http")
        require(expected.host == "localhost" || expected.host == "127.0.0.1")
        require(expected.port in 1..65535)
        require(expected.rawUserInfo == null && expected.rawQuery == null && expected.rawFragment == null)
        require(expectedState.isNotEmpty())
    }

    fun validate(requestLine: String, host: String?): URI? = runCatching {
        require(requestLine.length <= MAX_REQUEST_LINE)
        val parts = requestLine.split(' ')
        require(parts.size == 3 && parts[0] == "GET")
        require(parts[2] == "HTTP/1.1" || parts[2] == "HTTP/1.0")
        require(host.equals(expected.rawAuthority, ignoreCase = true))
        val target = parts[1]
        require(target.startsWith("/") && !target.startsWith("//"))
        val relative = URI(target)
        require(!relative.isAbsolute && relative.rawAuthority == null && relative.rawFragment == null)
        require(relative.rawPath == expected.rawPath.ifEmpty { "/" })
        val parameters = linkedMapOf<String, String>()
        require(!relative.rawQuery.isNullOrEmpty())
        relative.rawQuery.split('&').forEach { field ->
            val pair = field.split('=', limit = 2)
            require(pair.size == 2)
            val key = URLDecoder.decode(pair[0], "UTF-8")
            val value = URLDecoder.decode(pair[1], "UTF-8")
            require(key.isNotEmpty() && key !in parameters)
            require(key.none(Char::isISOControl) && value.none(Char::isISOControl))
            parameters[key] = value
        }
        val state = parameters["state"] ?: error("Missing state")
        require(MessageDigest.isEqual(state.toByteArray(Charsets.UTF_8), expectedState.toByteArray(Charsets.UTF_8)))
        require(parameters.keys.none { it in setOf("access_token", "id_token", "token_type") })
        val code = parameters["code"]
        val error = parameters["error"]
        require((!code.isNullOrEmpty() && error == null) || (!error.isNullOrEmpty() && code == null))
        URI("http://${expected.rawAuthority}$target")
    }.getOrNull()

    private companion object {
        const val MAX_REQUEST_LINE = 8192
    }
}


/** Replaces only the port, retaining the exact registered raw path, including escaped separators. */
internal fun URI.withLoopbackPort(port: Int): URI {
    require(scheme == "http" && host in setOf("localhost", "127.0.0.1"))
    require(rawUserInfo == null && rawQuery == null && rawFragment == null)
    require(port in 1..65535)
    return URI("http://$host:$port${rawPath.orEmpty()}")
}

/** Internal activity returning the same response Intent as AppAuth's authorization activity. */
class LoopbackOAuthActivity : ComponentActivity() {
    private var session: LoopbackOAuthSession? = null
    private var cancelButton: MaterialActionButton? = null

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
        val dark = NativeSurfaceMaterial.isDark(this, AppCompatR.attr.isLightTheme)
        val palette = NativeReaderPalette.resolve(this, dark)
        val inset = dp(16)
        val gap = dp(8)
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPaddingRelative(inset, inset, inset, inset)
        }
        val progress = NativeIndeterminateProgressView(this).apply {
            bindOwner(this@LoopbackOAuthActivity)
            setProgressColor(nativeProgressInk())
        }
        content.addView(progress, LinearLayout.LayoutParams(dp(48), dp(48)))
        val label = NativeRichTextView(this).apply {
            setTextAppearance(R.style.TextAppearance_Email_BodyMedium)
            setTextColor(palette.onSurface)
            text = getString(R.string.account_oauth_browser_sign_in)
            gravity = Gravity.CENTER
        }
        content.addView(label, LinearLayout.LayoutParams(-1, -2).apply { topMargin = gap })
        val cancel = MaterialActionButton(
            this, MaterialActionButton.Role.NEUTRAL_TEXT, { session?.cancel() },
        ).apply { bind(getString(android.R.string.cancel), true, dark) }
        cancelButton = cancel
        content.addView(cancel, LinearLayout.LayoutParams(-2, -2).apply { topMargin = gap })
        val page = ScrollView(this).apply {
            isFillViewport = true
            addView(content)
        }
        page.background = NativeWindowBackdrop(palette.background, dark)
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
