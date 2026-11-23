package app.smallthings.email.compat.feature.settings.import.ui

import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import app.smallthings.email.compat.feature.settings.importing.R
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.ui.theme.api.nativeBackIcon
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.legacy.ui.base.BaseActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.launch
import org.koin.android.ext.android.inject
import org.koin.androidx.viewmodel.ext.android.viewModel
import smallthingz.ui.components.NativeButtonTouchTarget
import smallthingz.ui.components.NativeCenteredTopBarLayout
import smallthingz.ui.components.NativeCircularProgress
import smallthingz.ui.components.NativeMaterialButtonView
import smallthingz.ui.platform.AndroidUiDispatcher
import smallthingz.ui.runtime.MonotonicFrameClock
import smallthingz.ui.text.NativeTypographyRole
import smallthingz.ui.text.view.ParagraphView

@Deprecated("Remove once import used the new oauth flow")
class OAuthFlowActivity : BaseActivity() {
    private val authViewModel: AuthViewModel by viewModel()
    private val accountManager: LegacyAccountManager by inject()
    private lateinit var content: NativeOAuthContent

    public override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setTitle(R.string.settings_import_oauth_sign_in)

        val accountUUid = intent.getStringExtra(EXTRA_ACCOUNT_UUID) ?: error("Missing account UUID")
        val account = accountManager.findById(AccountIdFactory.of(accountUUid)) ?: error("Account not found")

        content = NativeOAuthContent(this, authViewModel.isUsingGoogle(account),
            onSignIn = ::startOAuthFlow,
            onBack = { onBackPressedDispatcher.onBackPressed() })
        setContentView(content)
        ViewCompat.setOnApplyWindowInsetsListener(content) { view, insets ->
            val safe = insets.getInsets(WindowInsetsCompat.Type.systemBars() or
                WindowInsetsCompat.Type.displayCutout() or WindowInsetsCompat.Type.ime())
            view.setPadding(safe.left, safe.top, safe.right, safe.bottom)
            WindowInsetsCompat.CONSUMED
        }
        ViewCompat.requestApplyInsets(content)

        savedInstanceState?.let {
            content.setRunning(it.getBoolean(STATE_PROGRESS))
        }

        authViewModel.init(activityResultRegistry, lifecycle, account)

        authViewModel.uiState.observe(this) { state ->
            handleUiUpdates(state)
        }
    }

    private fun handleUiUpdates(state: AuthFlowState) {
        when (state) {
            AuthFlowState.Idle -> {
                return
            }

            AuthFlowState.Success -> {
                setResult(RESULT_OK)
                finish()
            }

            AuthFlowState.Canceled -> {
                displayErrorText(R.string.settings_import_oauth_error_oauth_flow_canceled)
            }

            is AuthFlowState.Failed -> {
                displayErrorText(R.string.settings_import_oauth_error_oauth_flow_failed, state)
            }

            AuthFlowState.NotSupported -> {
                displayErrorText(R.string.settings_import_oauth_error_oauth_not_supported)
            }

            AuthFlowState.BrowserNotFound -> {
                displayErrorText(R.string.settings_import_oauth_error_browser_not_found)
            }
        }

        authViewModel.authResultConsumed()
    }

    private fun displayErrorText(errorTextResId: Int, vararg args: Any?) {
        content.setRunning(false)
        content.setError(getString(errorTextResId, *args))
    }

    private fun startOAuthFlow() {
        content.setRunning(true)
        content.setError("")

        authViewModel.login()
    }

    override fun onStart() {
        super.onStart()
        content.setPresentationActive(true)
    }

    override fun onResume() {
        super.onResume()
        content.rebindAppearance()
    }

    override fun onStop() {
        content.setPresentationActive(false)
        super.onStop()
    }

    override fun onDestroy() {
        if (::content.isInitialized) content.close()
        super.onDestroy()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(STATE_PROGRESS, content.isRunning)
    }

    companion object {
        private const val EXTRA_ACCOUNT_UUID = "accountUuid"

        private const val STATE_PROGRESS = "signInProgress"

        fun buildLaunchIntent(context: Context, accountUuid: String): Intent {
            return Intent(context, OAuthFlowActivity::class.java).apply {
                putExtra(EXTRA_ACCOUNT_UUID, accountUuid)
            }
        }
    }
}

/** Presentation only: provider requests, browser callbacks and account activation stay in AuthViewModel. */
private class NativeOAuthContent(
    context: Context,
    usingGoogle: Boolean,
    onSignIn: () -> Unit,
    onBack: () -> Unit,
) : LinearLayout(context), AutoCloseable {
    private var ui = context.reverbUiEnvironment()
    private val appearance = ui.appearance
    private val frames = AndroidUiDispatcher.Main
    private val scope = CoroutineScope(SupervisorJob() + frames)
    private val backdrop = appearance.backdrops.attachPage(this, ui.colors)
    private val signInLabel = if (usingGoogle) R.string.settings_import_oauth_sign_in_with_google
        else R.string.settings_import_oauth_sign_in
    private val title = paragraph(NativeTypographyRole.TITLE_LARGE).apply {
        setText(context.getString(R.string.settings_import_oauth_sign_in))
    }
    private val description = paragraph(NativeTypographyRole.BODY_LARGE).apply {
        setText(context.getString(R.string.settings_import_oauth_description))
    }
    private val error = paragraph(NativeTypographyRole.BODY_LARGE).apply {
        id = R.id.settings_import_error_text
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        visibility = GONE
    }
    private val back = NativeMaterialButtonView(context, appearance.buttons.raisedIcon,
        ui.textDensity, ui.fontResolver, onClick = onBack).apply {
        contentDescription = context.getString(androidx.appcompat.R.string.abc_action_bar_up_description)
        setLeadingIcon(context.nativeBackIcon())
        bind("", true, ui.colors.buttonPalette)
    }
    private val signIn = NativeMaterialButtonView(context, appearance.buttons.filled,
        ui.textDensity, ui.fontResolver, onClick = onSignIn).apply {
        id = if (usingGoogle) R.id.settings_import_google_sign_in_button else R.id.settings_import_oauth_sign_in_button
        bind(context.getString(signInLabel), true, ui.colors.buttonPalette)
    }
    private val signInTarget = NativeButtonTouchTarget(signIn)
    private val progress = NativeCircularProgress(context, ui.colors.primary,
        checkNotNull(frames[MonotonicFrameClock]), scope,
        { Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) }).apply {
        id = R.id.settings_import_sign_in_progress
        visibility = GONE
    }
    private val toolbar = NativeCenteredTopBarLayout(context, ui.textDensity.density,
        NativeButtonTouchTarget(back), title, View(context), appearance.toolbars)
    private var closed = false
    val isRunning get() = progress.isVisible

    init {
        orientation = VERTICAL
        toolbar.setBackgroundColor(appearance.toolbars.backgroundColor(ui.colors))
        addView(toolbar, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(ScrollView(context).apply {
            isFillViewport = true
            addView(LinearLayout(context).apply {
                orientation = VERTICAL
                gravity = Gravity.CENTER_VERTICAL or Gravity.CENTER_HORIZONTAL
                setPadding(dp(24), dp(24), dp(24), dp(24))
                addView(description, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = dp(24)
                })
                addView(signInTarget)
                addView(progress, LayoutParams(dp(32), dp(32)))
                addView(error, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(24)
                })
            }, android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        rebindAppearance()
    }

    fun setRunning(running: Boolean) {
        signInTarget.isVisible = !running
        progress.isVisible = running
    }

    fun setError(message: String) {
        error.setText(message)
        error.isVisible = message.isNotEmpty()
    }

    fun setPresentationActive(active: Boolean) = progress.setPresentationActive(active && !closed)

    fun rebindAppearance() {
        if (closed) return
        ui = context.reverbUiEnvironment()
        appearance.backdrops.bindPage(backdrop, ui.colors)
        toolbar.bindStyle(ui.textDensity.density, appearance.toolbars)
        toolbar.setBackgroundColor(appearance.toolbars.backgroundColor(ui.colors))
        title.setTypography(appearance.typography[NativeTypographyRole.TITLE_LARGE], ui.textDensity, ui.fontResolver)
        title.animateTextColor(appearance.toolbars.contentColor(ui.colors))
        description.setTypography(appearance.typography[NativeTypographyRole.BODY_LARGE], ui.textDensity, ui.fontResolver)
        description.animateTextColor(ui.colors.onSurface)
        error.setTypography(appearance.typography[NativeTypographyRole.BODY_LARGE], ui.textDensity, ui.fontResolver)
        error.animateTextColor(ui.colors.error)
        progress.setColor(ui.colors.primary)
        back.bindTypography(ui.textDensity, ui.fontResolver)
        back.bind("", true, ui.colors.buttonPalette)
        signIn.bindTypography(ui.textDensity, ui.fontResolver)
        signIn.bind(context.getString(signInLabel), true, ui.colors.buttonPalette)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        rebindAppearance()
    }

    override fun close() {
        if (closed) return
        closed = true
        back.close()
        signIn.close()
        progress.setPresentationActive(false)
        scope.cancel()
    }

    private fun paragraph(role: NativeTypographyRole) = ParagraphView(context,
        appearance.typography[role], ui.textDensity, ui.fontResolver, ui.colors.onSurface)

    private fun dp(value: Int) = (value * ui.textDensity.density + 0.5f).toInt()
}

private fun <T> Flow<T>.observe(lifecycleOwner: LifecycleOwner, collector: FlowCollector<T>) {
    lifecycleOwner.lifecycleScope.launch {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            collect(collector)
        }
    }
}
