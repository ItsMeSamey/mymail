package app.smallthings.email.compat.feature.settings.import.ui

import app.smallthings.email.legacy.mail.store.imap.ImapStoreSettings.clientIdPresetKey
import app.smallthings.email.legacy.mail.store.imap.ImapStoreSettings.clientIdOauthClientId
import app.smallthings.email.legacy.mail.store.imap.ImapStoreSettings.clientIdOauthRedirectUri
import android.app.Activity
import android.app.Application
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.contract.ActivityResultContract
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.viewModelScope
import app.smallthings.email.compat.feature.account.oauth.domain.AccountOAuthDomainContract.UseCase.GetOAuthRequestIntent
import app.smallthings.email.compat.feature.account.oauth.domain.entity.AuthorizationIntentResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import app.smallthings.email.compat.feature.settings.importing.R
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.openid.appauth.AuthState
import net.openid.appauth.ClientAuthentication
import net.openid.appauth.ClientSecretPost
import net.openid.appauth.NoClientAuthentication
import app.smallthings.email.core.common.oauth.OAuthClientAuthentication
import net.openid.appauth.AuthorizationException
import net.openid.appauth.AuthorizationResponse
import net.openid.appauth.AuthorizationService
import net.thunderbird.components.core.logging.Logger
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager

private const val KEY_AUTHORIZATION = "app.compat_auth"
private const val TAG = "AuthViewModel"

@Suppress("TooManyFunctions")
internal class AuthViewModel(
    application: Application,
    private val accountManager: LegacyAccountManager,
    private val getOAuthRequestIntent: GetOAuthRequestIntent,
    private val logger: Logger,
) : AndroidViewModel(application) {
    private var authService: AuthorizationService? = null
    private var pendingAccount: LegacyAccount? = null
    @Volatile private var loginInProgress = false
    val isSigningIn: Boolean get() = loginInProgress

    @Volatile private var account: LegacyAccount? = null

    private lateinit var resultObserver: AppAuthResultObserver

    private val _uiState = MutableStateFlow<AuthFlowState>(AuthFlowState.Idle)
    val uiState: StateFlow<AuthFlowState> = _uiState.asStateFlow()

    @Synchronized
    private fun getAuthService(): AuthorizationService {
        return authService ?: AuthorizationService(getApplication()).also { authService = it }
    }

    fun init(activityResultRegistry: ActivityResultRegistry, lifecycle: Lifecycle, account: LegacyAccount) {
        if (this.account?.id != account.id) {
            pendingAccount = null
            loginInProgress = false
        }
        this.account = account
        resultObserver = AppAuthResultObserver(activityResultRegistry)
        lifecycle.addObserver(resultObserver)
    }

    fun authResultConsumed() {
        _uiState.update { AuthFlowState.Idle }
    }

    fun isUsingGoogle(account: LegacyAccount): Boolean {
        return GoogleOAuthHelper.isGoogle(account.incomingServerSettings.host)
    }

    fun login() {
        if (loginInProgress) return
        loginInProgress = true
        val account = account ?: run {
            loginInProgress = false
            _uiState.update {
                AuthFlowState.Failed(null, getApplication<Application>().getString(R.string.settings_import_authorization_changed))
            }
            return
        }

        viewModelScope.launch {
            try {
                startLogin(account)
            } catch (e: ActivityNotFoundException) {
                logger.error(TAG, e) { "No browser found to start OAuth login flow." }
                loginInProgress = false
                pendingAccount = null
                _uiState.update { AuthFlowState.BrowserNotFound }
            }
        }
    }

    private suspend fun startLogin(account: LegacyAccount) {
        val authRequestIntentResult = withContext(Dispatchers.IO) {
            getOAuthRequestIntent.execute(
                hostname = account.incomingServerSettings.host,
                emailAddress = account.email,
                perAccountPresetKey = account.incomingServerSettings.clientIdPresetKey,
                customOauthClientId = account.incomingServerSettings.clientIdOauthClientId,
                customOauthRedirectUri = account.incomingServerSettings.clientIdOauthRedirectUri,
            )
        }

        when (authRequestIntentResult) {
            AuthorizationIntentResult.NotSupported -> {
                loginInProgress = false
                _uiState.update { AuthFlowState.NotSupported }
            }

            AuthorizationIntentResult.BrowserNotAvailable -> {
                loginInProgress = false
                _uiState.update { AuthFlowState.BrowserNotFound }
            }

            is AuthorizationIntentResult.Success -> {
                pendingAccount = account
                resultObserver.login(authRequestIntentResult.intent)
            }
        }
    }

    private fun onLoginResult(authorizationResult: AuthorizationResult?) {
        val authorizedAccount = pendingAccount
        pendingAccount = null
        if (authorizationResult == null || authorizedAccount == null) {
            loginInProgress = false
            _uiState.update { AuthFlowState.Canceled }
            return
        }
        val exception = authorizationResult.exception
        val response = authorizationResult.response
        if (exception != null || response == null) {
            loginInProgress = false
            _uiState.update { AuthFlowState.Failed(exception?.error, exception?.errorDescription) }
            return
        }
        exchangeToken(response, authorizedAccount)
    }

    private fun exchangeToken(response: AuthorizationResponse, expectedAccount: LegacyAccount) {
        viewModelScope.launch(Dispatchers.IO) {
            val tokenRequest = response.createTokenExchangeRequest()
            val clientAuthentication: ClientAuthentication = OAuthClientAuthentication.publicClientSecret(
                tokenRequest.clientId, tokenRequest.configuration.tokenEndpoint.toString(),
            )?.let(::ClientSecretPost) ?: NoClientAuthentication.INSTANCE
            getAuthService().performTokenRequest(tokenRequest, clientAuthentication) { tokenResponse, exception ->
                if (exception != null || tokenResponse == null) {
                    if (account?.id == expectedAccount.id) {
                        loginInProgress = false
                        _uiState.update { AuthFlowState.Failed(exception?.error, exception?.errorDescription) }
                    }
                } else {
                    val newAuthState = AuthState(response, tokenResponse, null).jsonSerializeString()
                    viewModelScope.launch(Dispatchers.IO) {
                        val committed = try {
                            accountManager.saveImportedAuthorization(expectedAccount, newAuthState)
                        } catch (error: CancellationException) {
                            throw error
                        } catch (error: Exception) {
                            logger.error(TAG, error) { "Could not save authorization" }
                            false
                        }
                        if (account?.id == expectedAccount.id) {
                            loginInProgress = false
                            // Retry uses the latest snapshot, never the stale browser request.
                            account = accountManager.findById(expectedAccount.id)
                            _uiState.update {
                                if (committed) AuthFlowState.Success else AuthFlowState.Failed(
                                    null, getApplication<Application>().getString(R.string.settings_import_authorization_changed),
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    @Synchronized
    override fun onCleared() {
        authService?.dispose()
        authService = null
        pendingAccount = null
        super.onCleared()
    }

    inner class AppAuthResultObserver(private val registry: ActivityResultRegistry) : DefaultLifecycleObserver {
        private var authorizationLauncher: ActivityResultLauncher<Intent>? = null
        private var authRequestIntent: Intent? = null

        override fun onCreate(owner: LifecycleOwner) {
            authorizationLauncher = registry.register(KEY_AUTHORIZATION, AuthorizationContract(), ::onLoginResult)
            authRequestIntent?.let { intent ->
                authRequestIntent = null
                login(intent)
            }
        }

        override fun onDestroy(owner: LifecycleOwner) {
            authorizationLauncher = null
        }

        fun login(authRequestIntent: Intent) {
            val launcher = authorizationLauncher
            if (launcher != null) {
                launcher.launch(authRequestIntent)
            } else {
                this.authRequestIntent = authRequestIntent
            }
        }
    }
}

private class AuthorizationContract : ActivityResultContract<Intent, AuthorizationResult?>() {
    override fun createIntent(context: Context, input: Intent): Intent {
        return input
    }

    override fun parseResult(resultCode: Int, intent: Intent?): AuthorizationResult? {
        return if (resultCode == Activity.RESULT_OK && intent != null) {
            AuthorizationResult(
                response = AuthorizationResponse.fromIntent(intent),
                exception = AuthorizationException.fromIntent(intent),
            )
        } else {
            null
        }
    }
}

private data class AuthorizationResult(
    val response: AuthorizationResponse?,
    val exception: AuthorizationException?,
)

sealed interface AuthFlowState {
    object Idle : AuthFlowState

    object Success : AuthFlowState

    object NotSupported : AuthFlowState

    object BrowserNotFound : AuthFlowState

    object Canceled : AuthFlowState

    data class Failed(val errorCode: String?, val errorMessage: String?) : AuthFlowState {
        override fun toString(): String {
            return listOfNotNull(errorCode, errorMessage).joinToString(separator = " - ")
        }
    }
}
