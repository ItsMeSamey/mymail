package app.smallthings.email.compat.feature.account.edit.ui.server.settings

import android.content.Context
import android.view.View
import android.widget.FrameLayout
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.smallthings.email.android.R
import app.smallthings.email.compat.feature.account.common.domain.AccountDomainContract
import app.smallthings.email.compat.feature.account.common.domain.entity.AccountState
import app.smallthings.email.compat.feature.account.edit.AccountEditExternalContract.AccountServerSettingsUpdater
import app.smallthings.email.compat.feature.account.edit.AccountEditExternalContract.AccountUpdaterFailure
import app.smallthings.email.compat.feature.account.edit.domain.usecase.MailboxChangeRequiresNewAccountException
import app.smallthings.email.compat.feature.account.edit.ui.server.settings.modify.ModifyIncomingServerSettingsViewModel
import app.smallthings.email.compat.feature.account.edit.ui.server.settings.modify.ModifyOutgoingServerSettingsViewModel
import app.smallthings.email.compat.feature.account.edit.ui.server.settings.save.SaveIncomingServerSettingsViewModel
import app.smallthings.email.compat.feature.account.edit.ui.server.settings.save.SaveOutgoingServerSettingsViewModel
import app.smallthings.email.compat.feature.account.edit.ui.server.settings.save.SaveServerSettingsContract
import app.smallthings.email.compat.feature.account.edit.ui.server.settings.save.SaveServerSettingsScreen
import app.smallthings.email.compat.feature.account.server.settings.ui.incoming.IncomingServerSettingsScreen
import app.smallthings.email.compat.feature.account.server.settings.ui.outgoing.OutgoingServerSettingsScreen
import app.smallthings.email.compat.feature.account.server.validation.ui.IncomingServerValidationViewModel
import app.smallthings.email.compat.feature.account.server.validation.ui.NativeServerValidationView
import app.smallthings.email.compat.feature.account.server.validation.ui.OutgoingServerValidationViewModel
import app.smallthings.email.compat.feature.launcher.FeatureLauncherActivity
import app.smallthings.email.core.ui.navigation.NativeRouteMotion
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.account.settings.impl.ui.nativeAccountActivity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import org.koin.core.parameter.parametersOf
import org.koin.mp.KoinPlatform

/** Opens the validation page only after the current incoming edit is known to target its original mailbox. */
internal suspend fun <T> createIncomingMailboxValidationPage(
    accountId: AccountId,
    getStagedState: () -> AccountState,
    updater: AccountServerSettingsUpdater,
    renderFailure: (AccountUpdaterFailure) -> T,
    renderValidation: (AccountState) -> T,
): T {
    val staged = getStagedState()
    val settings = staged.incomingServerSettings
    if (staged.id != accountId || settings == null) {
        return renderFailure(AccountUpdaterFailure.AccountNotFound(accountId))
    }

    val snapshot = settings.copy(extra = settings.extra.toMap())
    val failure = try {
        updater.checkIncomingMailboxScope(accountId, snapshot)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        AccountUpdaterFailure.UnknownError(e)
    }
    currentCoroutineContext().ensureActive()
    val current = getStagedState()
    if (current.id != accountId || current.incomingServerSettings != snapshot || current.emailAddress != staged.emailAddress) {
        val error = IllegalStateException("Incoming settings changed during preflight")
        return renderFailure(AccountUpdaterFailure.UnknownError(error))
    }

    if (failure != null) return renderFailure(failure)
    val checked = AccountState(
        id = accountId,
        emailAddress = staged.emailAddress,
        incomingServerSettings = snapshot,
    )
    return renderValidation(checked)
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
                navigation.stage.collectLatest { stage ->
                    if (renderedStage != stage) {
                        val activeTransition = renderedStage != null &&
                            lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
                        val page = render(stage)
                        currentCoroutineContext().ensureActive()
                        motion.finish()
                        removeAllViews()
                        renderedStage = stage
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

    private suspend fun render(stage: String): View = when (stage) {
        "validate" -> renderValidation()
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
                viewModel = model<ModifyIncomingServerSettingsViewModel>("modify").also { editor ->
                    if (clientIdentityOnly) {
                        editor.initialClientProfile = context.nativeAccountActivity().intent
                            .getStringExtra(FeatureLauncherActivity.EXTRA_INITIAL_CLIENT_PROFILE)
                    }
                },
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

    private suspend fun renderValidation(): View {
        if (!incoming) return renderServerValidation()
        val koin = KoinPlatform.getKoin()
        val repository = koin.get<AccountDomainContract.AccountStateRepository>()
        return createIncomingMailboxValidationPage(
            accountId = AccountIdFactory.of(accountUuid),
            getStagedState = repository::getState,
            updater = koin.get<AccountServerSettingsUpdater>(),
            renderFailure = ::renderIncomingScopeFailure,
            renderValidation = { checked -> renderServerValidation(checked) },
        )
    }

    private fun renderServerValidation(checkedIncomingEdit: AccountState? = null): View = NativeServerValidationView(
        context = context,
        owner = lifecycleOwner,
        title = title,
        onBack = { navigation.go("modify") },
        onNext = { navigation.go("save") },
        viewModel = if (incoming) {
            model<IncomingServerValidationViewModel>("validation", requireNotNull(checkedIncomingEdit))
        } else {
            model<OutgoingServerValidationViewModel>("validation")
        },
    )

    private fun renderIncomingScopeFailure(failure: AccountUpdaterFailure): View {
        val mailboxChanged = failure == AccountUpdaterFailure.MailboxChangeRequiresNewAccount
        val uiFailure = if (mailboxChanged) {
            SaveServerSettingsContract.Failure.MailboxChangeRequiresNewAccount
        } else {
            SaveServerSettingsContract.Failure.SaveServerSettingsFailed("Could not check the incoming mailbox")
        }
        val viewModel = ViewModelProvider(viewModelStoreOwner, viewModelFactory {
            initializer {
                SaveIncomingServerSettingsViewModel(
                    accountId = AccountIdFactory.of(accountUuid),
                    // This terminal screen uses the existing error renderer and Back action only.
                    saveServerSettings = { _, _ ->
                        if (mailboxChanged) throw MailboxChangeRequiresNewAccountException()
                        error("Could not check the incoming mailbox")
                    },
                    initialState = SaveServerSettingsContract.State(error = uiFailure, isLoading = false),
                )
            }
        })["$prefix:scope-failure:${navigation.generation}", SaveIncomingServerSettingsViewModel::class.java]

        return SaveServerSettingsScreen(
            context = context,
            lifecycleOwner = lifecycleOwner,
            title = title,
            onNext = { navigation.go("modify") },
            onBack = { navigation.go("modify") },
            viewModel = viewModel,
        )
    }

    private inline fun <reified T : ViewModel> model(stage: String, parameter: Any = accountUuid): T =
        ViewModelProvider(viewModelStoreOwner, object : ViewModelProvider.Factory {
            override fun <VM : ViewModel> create(modelClass: Class<VM>): VM {
                @Suppress("UNCHECKED_CAST")
                return KoinPlatform.getKoin().get<T> { parametersOf(parameter) } as VM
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
