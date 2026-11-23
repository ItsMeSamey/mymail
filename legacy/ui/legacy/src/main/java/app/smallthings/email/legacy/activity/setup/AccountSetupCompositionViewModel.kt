package app.smallthings.email.legacy.activity.setup

import app.smallthings.email.legacy.EmailAddressValidator
import app.smallthings.email.legacy.activity.account.identity.LegacyIdentitySignatureWebViewConfigurator
import app.smallthings.email.legacy.activity.setup.AccountSetupCompositionContract.Effect
import app.smallthings.email.legacy.activity.setup.AccountSetupCompositionContract.Effect.Back
import app.smallthings.email.legacy.activity.setup.AccountSetupCompositionContract.Effect.DoneUpdatingAccount
import app.smallthings.email.legacy.activity.setup.AccountSetupCompositionContract.Effect.ToggleSaveButtonEnabled
import app.smallthings.email.legacy.activity.setup.AccountSetupCompositionContract.Event
import app.smallthings.email.legacy.activity.setup.AccountSetupCompositionContract.State
import app.smallthings.email.legacy.ui.R
import kotlinx.collections.immutable.persistentListOf
import app.smallthings.email.core.android.account.Identity
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.common.resources.StringsResourceManager
import app.smallthings.email.core.ui.contract.mvi.BaseViewModel
import app.smallthings.email.feature.account.AccountIdFactory

internal class AccountSetupCompositionViewModel(
    private val legacyAccountManager: LegacyAccountManager,
    private val resources: StringsResourceManager,
    private val emailAddressValidator: EmailAddressValidator,
    private val legacyIdentitySignatureWebViewConfigurator: LegacyIdentitySignatureWebViewConfigurator,
    accountUuid: String,
) : BaseViewModel<State, Event, Effect>(initialState = State.EMPTY, durableEffects = true) {
    private val signatureLocations = persistentListOf(
        Pair(1, resources.stringResource(R.string.account_settings_signature__location_before_quoted_text)),
        Pair(2, resources.stringResource(R.string.account_settings_signature__location_after_quoted_text)),
    )

    private var account: LegacyAccount = legacyAccountManager.findById(AccountIdFactory.of(accountUuid))
        ?: error("Couldn't find account")

    init {
        loadState()
    }

    override fun event(event: Event) {
        when (event) {
            is Event.SenderNameChange -> updateState { state ->
                account = account.copy(senderName = event.name)
                state.copy(senderName = account.senderName ?: "")
            }

            is Event.SenderEmailChange -> updateState { state ->
                account = account.copy(email = event.email)
                if (emailAddressValidator.isValidAddressOnly(event.email)) {
                    emitEffect(ToggleSaveButtonEnabled(true))
                } else {
                    emitEffect(ToggleSaveButtonEnabled(false))
                }
                state.copy(senderEmail = account.email)
            }

            is Event.BccEmailChange -> updateState { state ->
                account = account.copy(alwaysBcc = event.bccEmail.takeUnless { it.isBlank() })
                state.copy(bccEmail = account.alwaysBcc ?: "")
            }

            is Event.UseSignatureChange -> updateState { state ->
                account = account.copy(signatureUse = event.useSignature)
                state.copy(useSignature = account.signatureUse)
            }

            is Event.SignatureLocationChange -> updateState { state ->
                account = account.copy(isSignatureBeforeQuotedText = event.signatureLocation.first == 1)
                state.copy(selectedSignatureLocations = event.signatureLocation)
            }

            is Event.SignatureChange -> updateState { state ->
                account = account.copy(signature = event.signature)
                state.copy(
                    signature = account.signature ?: "",
                    signaturePreviewHtmlText = account.signature.buildSignatureHtmlPreviewText(),
                )
            }

            is Event.SavePressed -> {
                saveAccount()
                emitEffect(DoneUpdatingAccount)
            }

            is Event.BackPressed -> {
                emitEffect(Back)
            }

            is Event.OnFormatSignatureAsHtmlCheck -> handleOnFormatSignatureAsHtmlCheck(event)

            Event.AppearanceChanged -> updateState { state ->
                state.copy(
                    webViewConfig = legacyIdentitySignatureWebViewConfigurator.buildWebConfig(),
                    signaturePreviewHtmlText = state.signature.buildSignatureHtmlPreviewText(),
                )
            }
        }
    }

    private fun loadState() {
        updateState { state ->
            state.copy(
                senderName = account.senderName ?: "",
                senderEmail = account.email,
                bccEmail = account.alwaysBcc ?: "",
                useSignature = account.signatureUse,
                signature = account.signature ?: "",
                signatureLocations = signatureLocations,
                selectedSignatureLocations = if (account.isSignatureBeforeQuotedText) {
                    Pair(1, resources.stringResource(R.string.account_settings_signature__location_before_quoted_text))
                } else {
                    Pair(2, resources.stringResource(R.string.account_settings_signature__location_after_quoted_text))
                },
                saveSignatureAsHtml = account.signatureIsHtml,
                signaturePreviewHtmlText = account.signature.buildSignatureHtmlPreviewText(),
                webViewConfig = legacyIdentitySignatureWebViewConfigurator.buildWebConfig(),
            )
        }
    }

    private fun saveAccount() {
        val editedAccount = account
        legacyAccountManager.updateSync(editedAccount.id) { latestAccount ->
            latestAccount.withCompositionSettingsFrom(editedAccount)
        }
    }

    /**
     * Copies the settings edited on this screen onto the latest version of the account.
     *
     * Sender name, email and signature are stored in the first identity, so they are written there.
     */
    private fun LegacyAccount.withCompositionSettingsFrom(editedAccount: LegacyAccount): LegacyAccount {
        val firstIdentity = (identities.firstOrNull() ?: Identity()).copy(
            name = editedAccount.senderName,
            email = editedAccount.email,
            signatureUse = editedAccount.signatureUse,
            signature = editedAccount.signature,
            signatureIsHtml = editedAccount.signatureIsHtml,
        )
        return copy(
            identities = listOf(firstIdentity) + identities.drop(1),
            email = editedAccount.email,
            senderName = editedAccount.senderName,
            signatureUse = editedAccount.signatureUse,
            signature = editedAccount.signature,
            signatureIsHtml = editedAccount.signatureIsHtml,
            alwaysBcc = editedAccount.alwaysBcc,
            isSignatureBeforeQuotedText = editedAccount.isSignatureBeforeQuotedText,
        )
    }

    private fun handleOnFormatSignatureAsHtmlCheck(event: Event.OnFormatSignatureAsHtmlCheck) {
        account = account.copy(signatureIsHtml = event.checked)
        updateState { it.copy(saveSignatureAsHtml = event.checked) }
    }

    private fun String?.buildSignatureHtmlPreviewText(): String? {
        val previewContent = takeUnless { it.isNullOrBlank() }
            ?: resources.stringResource(R.string.account_settings_signature_preview_empty)

        return legacyIdentitySignatureWebViewConfigurator.buildSignatureHtmlPreviewText(signature = previewContent)
    }
}
