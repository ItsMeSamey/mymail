package app.smallthings.email.compat.feature.account.edit.ui.server.settings

import android.content.Context
import android.content.ContextWrapper
import android.view.View
import android.widget.FrameLayout
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.smallthings.email.compat.feature.account.edit.ui.server.settings.modify.ModifyIncomingServerSettingsViewModel
import app.smallthings.email.compat.feature.account.edit.ui.server.settings.modify.ModifyOutgoingServerSettingsViewModel
import app.smallthings.email.compat.feature.account.edit.ui.server.settings.save.SaveIncomingServerSettingsViewModel
import app.smallthings.email.compat.feature.account.edit.ui.server.settings.save.SaveOutgoingServerSettingsViewModel
import app.smallthings.email.compat.feature.account.edit.ui.server.settings.save.SaveServerSettingsScreen
import app.smallthings.email.compat.feature.account.server.settings.R
import app.smallthings.email.compat.feature.account.server.settings.ui.incoming.IncomingServerSettingsScreen
import app.smallthings.email.compat.feature.account.server.settings.ui.outgoing.OutgoingServerSettingsScreen
import app.smallthings.email.compat.feature.account.server.validation.ui.IncomingServerValidationViewModel
import app.smallthings.email.compat.feature.account.server.validation.ui.OutgoingServerValidationViewModel
import app.smallthings.email.compat.feature.account.server.validation.ui.ServerValidationScreen
import app.smallthings.email.core.ui.navigation.NativeRouteMotion
import kotlinx.coroutines.Job
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import org.koin.mp.KoinPlatform
import org.koin.core.parameter.parametersOf

internal fun Context.requireViewModelStoreOwner(lifecycleOwner: LifecycleOwner): ViewModelStoreOwner {
    if (lifecycleOwner is ViewModelStoreOwner) return lifecycleOwner
    var candidate = this
    while (candidate is ContextWrapper) {
        if (candidate is ViewModelStoreOwner) return candidate
        candidate = candidate.baseContext
    }
    return requireNotNull(candidate as? ViewModelStoreOwner) {
        "Account editing requires a ViewModelStoreOwner"
    }
}

internal class EditServerSettingsView(
    context: Context,
    private val lifecycleOwner: LifecycleOwner,
    private val viewModelStoreOwner: ViewModelStoreOwner,
    private val accountUuid: String,
    private val incoming: Boolean,
    private val onFinish: () -> Unit,
    private val onBack: () -> Unit,
    private val clientIdentityOnly: Boolean = false,
) : FrameLayout(context) {
    private val prefix = if (clientIdentityOnly) "client-identity:$accountUuid" else "server-edit:$accountUuid:$incoming"
    private val navigation = ViewModelProvider(
        viewModelStoreOwner,
        viewModelFactory { initializer { ServerEditNavigationState(createSavedStateHandle()) } },
    )["$prefix:navigation", ServerEditNavigationState::class.java]
    private val motion = NativeRouteMotion()
    private val motionLifecycle = LifecycleEventObserver { _, event ->
        if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP) motion.finish()
    }
    private var collection: Job? = null
    private var renderedStage: String? = null
    private val title = context.getString(
        when {
            clientIdentityOnly -> R.string.account_server_settings_client_identity_title
            incoming -> R.string.account_server_settings_incoming_top_bar_title
            else -> R.string.account_server_settings_outgoing_top_bar_title
        },
    )

    init {
        layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        lifecycleOwner.lifecycle.addObserver(motionLifecycle)
        collection?.cancel()
        val attachedCollection = lifecycleOwner.lifecycleScope.launch(start = CoroutineStart.LAZY) {
            lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                navigation.stage.collect { stage ->
                    if (renderedStage != stage) {
                        val activeTransition = renderedStage != null &&
                            lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
                        motion.finish()
                        removeAllViews()
                        renderedStage = stage
                        val page = render(stage)
                        addView(page, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
                        if (activeTransition && isAttachedToWindow && page.parent === this@EditServerSettingsView) {
                            motion.enter(page, forward = stage != "modify", layoutDirection = layoutDirection)
                        }
                    }
                }
            }
        }
        // Publish before starting: a queued terminal effect may synchronously detach this view.
        collection = attachedCollection
        attachedCollection.start()
    }

    override fun onDetachedFromWindow() {
        collection?.cancel()
        collection = null
        motion.finish()
        lifecycleOwner.lifecycle.removeObserver(motionLifecycle)
        super.onDetachedFromWindow()
    }

    private fun render(stage: String): View = when (stage) {
        "validate" -> ServerValidationScreen(
            context = context,
            lifecycleOwner = lifecycleOwner,
            title = title,
            onBack = { navigation.go("modify") },
            onNext = { navigation.go("save") },
            viewModel = if (incoming) model<IncomingServerValidationViewModel>("validation")
            else model<OutgoingServerValidationViewModel>("validation"),
            brandNameProvider = KoinPlatform.getKoin().get(),
        )
        "save" -> SaveServerSettingsScreen(
            context = context,
            lifecycleOwner = lifecycleOwner,
            title = title,
            onNext = onFinish,
            onBack = { navigation.go("modify") },
            viewModel = if (incoming) model<SaveIncomingServerSettingsViewModel>("save")
            else model<SaveOutgoingServerSettingsViewModel>("save"),
        )
        else -> if (incoming) {
            IncomingServerSettingsScreen(
                context = context,
                lifecycleOwner = lifecycleOwner,
                onBack = { if (stage == "connection") navigation.go("modify") else onBack() },
                onNext = { navigation.go("validate") },
                viewModel = model<ModifyIncomingServerSettingsViewModel>("modify"),
                onConnectionInvalid = if (clientIdentityOnly && stage != "connection") {
                    { navigation.go("connection") }
                } else null,
            )
        } else {
            OutgoingServerSettingsScreen(
                context = context,
                lifecycleOwner = lifecycleOwner,
                onBack = onBack,
                onNext = { navigation.go("validate") },
                viewModel = model<ModifyOutgoingServerSettingsViewModel>("modify"),
            )
        }
    }

    private inline fun <reified T : ViewModel> model(stage: String): T =
        ViewModelProvider(viewModelStoreOwner, object : ViewModelProvider.Factory {
            override fun <VM : ViewModel> create(modelClass: Class<VM>): VM {
                @Suppress("UNCHECKED_CAST")
                return KoinPlatform.getKoin().get<T> { parametersOf(accountUuid) } as VM
            }
        })["$prefix:$stage:${if (stage == "modify") 0 else navigation.generation}", T::class.java]
}

internal class ServerEditNavigationState(private val savedStateHandle: SavedStateHandle) : ViewModel() {
    val stage = savedStateHandle.getStateFlow("stage", "modify")
    val generation: Int get() = savedStateHandle["generation"] ?: 0
    fun go(stage: String) {
        savedStateHandle["generation"] = generation + 1
        savedStateHandle["stage"] = stage
    }
}
