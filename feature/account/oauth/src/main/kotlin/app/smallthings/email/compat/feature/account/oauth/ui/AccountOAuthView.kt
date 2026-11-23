package app.smallthings.email.compat.feature.account.oauth.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.view.View
import android.widget.LinearLayout
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import app.smallthings.email.compat.feature.account.oauth.domain.entity.OAuthResult
import app.smallthings.email.compat.feature.account.oauth.ui.AccountOAuthContract.Effect
import app.smallthings.email.compat.feature.account.oauth.ui.AccountOAuthContract.Event
import app.smallthings.email.compat.feature.account.oauth.ui.AccountOAuthContract.ViewModel
import java.security.MessageDigest
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Native OAuth renderer. The host retains the ViewModel and must provide an Activity-backed context. */
fun AccountOAuthView(
    context: Context,
    lifecycleOwner: LifecycleOwner,
    onOAuthResult: (OAuthResult) -> Unit,
    viewModel: ViewModel,
    isEnabled: Boolean = true,
): View = NativeOAuthView(context, lifecycleOwner, onOAuthResult, viewModel).apply { setEnabled(isEnabled) }

private class NativeOAuthView(
    context: Context,
    private val owner: LifecycleOwner,
    private val onResult: (OAuthResult) -> Unit,
    private val viewModel: ViewModel,
) : LinearLayout(context) {
    private val registry = requireNotNull(context.registryOwner()) {
        "OAuth requires an ActivityResultRegistryOwner context"
    }.activityResultRegistry
    private val registryKey = with(viewModel.state.value) {
        val identity = (hostname + "\u0000" + emailAddress).toByteArray(Charsets.UTF_8)
        "email.oauth." + MessageDigest.getInstance("SHA-256").digest(identity).joinToString("") { "%02x".format(it) }
    }
    private var launcher: ActivityResultLauncher<Intent>? = null
    private var collection: Job? = null
    private val content = NativeOAuthContent(context, viewModel::event)

    init {
        orientation = VERTICAL
        tag = "AccountOAuthContent"
        addView(content, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        content.render(viewModel.state.value, isEnabled)
    }

    override fun setEnabled(enabled: Boolean) {
        super.setEnabled(enabled)
        content.render(viewModel.state.value, enabled)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        // Register first so a pending LaunchOAuth always has a launcher.
        launcher = registry.register(registryKey, ActivityResultContracts.StartActivityForResult()) {
            viewModel.event(Event.OnOAuthResult(it.resultCode, it.data))
        }
        collection = owner.lifecycleScope.launch(start = CoroutineStart.LAZY) {
            owner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch(start = CoroutineStart.UNDISPATCHED) {
                    viewModel.collectEffects { effect ->
                        when (effect) {
                            is Effect.NavigateNext -> onResult(OAuthResult.Success(effect.state))
                            Effect.NavigateBack -> onResult(OAuthResult.Failure)
                            is Effect.LaunchOAuth -> try {
                                checkNotNull(launcher).launch(effect.intent)
                            } catch (_: ActivityNotFoundException) {
                                viewModel.event(Event.OnBrowserUnavailable)
                            }
                        }
                    }
                }
                if (!isAttachedToWindow) return@repeatOnLifecycle
                launch(start = CoroutineStart.UNDISPATCHED) {
                    viewModel.state.collect { content.render(it, isEnabled) }
                }
            }
        }
        collection?.start()
    }

    override fun onDetachedFromWindow() {
        collection?.cancel()
        collection = null
        launcher?.unregister()
        launcher = null
        super.onDetachedFromWindow()
    }
}

private fun Context.registryOwner(): ActivityResultRegistryOwner? =
    this as? ActivityResultRegistryOwner ?: (this as? ContextWrapper)?.baseContext?.registryOwner()
