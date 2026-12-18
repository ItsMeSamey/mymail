package app.smallthings.email.compat.feature.settings.import.ui

import app.smallthings.email.core.ui.nativeui.MailParagraph
import app.smallthings.email.core.ui.nativeui.MailParagraphRole
import app.smallthings.email.core.ui.nativeui.mailParagraphColors
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.view.Gravity
import android.view.View
import org.smallthingz.ui.NativeReaderPalette
import org.smallthingz.ui.NativeWindowBackdrop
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
import app.smallthings.email.android.R
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.legacy.ui.base.BaseActivity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.launch
import org.koin.android.ext.android.inject
import org.koin.androidx.viewmodel.ext.android.viewModel
import app.smallthings.email.core.ui.theme.api.mailCircularProgress
import app.smallthings.email.core.ui.theme.api.nativeProgressInk
import org.smallthingz.ui.MaterialActionButton

@Deprecated("Remove once import used the new oauth flow")
class OAuthFlowActivity : BaseActivity() {
    private val authViewModel: AuthViewModel by viewModel()
    private val accountManager: LegacyAccountManager by inject()
    private lateinit var content: NativeOAuthContent

    public override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setTitle(R.string.settings_import_oauth_sign_in)

        val accountId = intent.getStringExtra(EXTRA_ACCOUNT_UUID)?.let(AccountIdFactory::of)
        val account = accountId?.let(accountManager::findById)
        if (account == null) {
            finish()
            return
        }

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

        authViewModel.init(activityResultRegistry, lifecycle, account)
        content.setRunning(authViewModel.isSigningIn)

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
        if (::content.isInitialized) content.setPresentationActive(true)
    }

    override fun onResume() {
        super.onResume()
        if (::content.isInitialized) content.rebindAppearance()
    }

    override fun onStop() {
        if (::content.isInitialized) content.setPresentationActive(false)
        super.onStop()
    }

    override fun onDestroy() {
        if (::content.isInitialized) content.close()
        super.onDestroy()
    }

    companion object {
        private const val EXTRA_ACCOUNT_UUID = "accountUuid"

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
    private val onBack: () -> Unit,
) : LinearLayout(context), AutoCloseable {
    private var paragraphColors = context.mailParagraphColors()
    private val backdrop = NativeWindowBackdrop(0, context.importDark)
    private val signInLabel = if (usingGoogle) R.string.settings_import_oauth_sign_in_with_google
        else R.string.settings_import_oauth_sign_in
    private val description = MailParagraph(
        context, MailParagraphRole.BODY_LARGE, paragraphColors.onSurface,
    ).apply {
        setText(context.getString(R.string.settings_import_oauth_description))
    }
    private val error = MailParagraph(context, MailParagraphRole.BODY_LARGE, paragraphColors.error).apply {
        id = R.id.settings_import_error_text
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        visibility = GONE
    }
    private val signIn = MaterialActionButton(context, MaterialActionButton.Role.FILLED, onSignIn).apply {
        id = if (usingGoogle) R.id.settings_import_google_sign_in_button else R.id.settings_import_oauth_sign_in_button
        bind(context.getString(signInLabel), true, context.importDark)
    }
    private val progress = context.mailCircularProgress().apply {
        id = R.id.settings_import_sign_in_progress
        visibility = GONE
    }
    private val toolbar = ImportToolbar(context, context.getString(R.string.settings_import_oauth_sign_in), onBack)
    private var closed = false

    init {
        orientation = VERTICAL
        background = backdrop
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
                addView(signIn)
                addView(progress, LayoutParams(dp(32), dp(32)))
                addView(error, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(24)
                })
            }, android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        rebindAppearance()
    }

    fun setRunning(running: Boolean) {
        signIn.isVisible = !running
        progress.isVisible = running
    }

    fun setError(message: String) {
        error.setPlainText(message)
        error.isVisible = message.isNotEmpty()
    }

    fun setPresentationActive(active: Boolean) = progress.setPresentationActive(active && !closed)

    fun rebindAppearance() {
        if (closed) return
        paragraphColors = context.mailParagraphColors()
        val dark = context.importDark
        val palette = NativeReaderPalette.resolve(context, dark)
        backdrop.bind(palette.background, dark)
        toolbar.bind(palette, dark)
        description.animateTextColor(paragraphColors.onSurface)
        error.animateTextColor(paragraphColors.error)
        progress.setColor(context.nativeProgressInk())
        signIn.bind(context.getString(signInLabel), true, context.importDark)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        rebindAppearance()
    }

    override fun close() {
        if (closed) return
        closed = true
        toolbar.cancelInput()
        signIn.close()
        progress.setPresentationActive(false)
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density + 0.5f).toInt()
}

private fun <T> Flow<T>.observe(lifecycleOwner: LifecycleOwner, collector: FlowCollector<T>) {
    lifecycleOwner.lifecycleScope.launch {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            collect(collector)
        }
    }
}
