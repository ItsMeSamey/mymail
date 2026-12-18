package app.smallthings.email.legacy.activity.setup

import app.smallthings.email.core.common.mail.MailboxNative
import app.smallthings.email.legacy.activity.account.identity.LegacyIdentitySignatureWebViewConfigurator
import app.smallthings.email.legacy.activity.setup.AccountSetupCompositionContract.Effect
import app.smallthings.email.legacy.activity.setup.AccountSetupCompositionContract.Effect.Back
import app.smallthings.email.legacy.activity.setup.AccountSetupCompositionContract.Effect.DoneUpdatingAccount
import app.smallthings.email.legacy.activity.setup.AccountSetupCompositionContract.Event
import app.smallthings.email.legacy.activity.setup.AccountSetupCompositionContract.State
import app.smallthings.email.android.R
import kotlinx.collections.immutable.persistentListOf
import app.smallthings.email.core.android.account.Identity
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.common.resources.StringsResourceManager
import app.smallthings.email.core.ui.contract.mvi.BaseViewModel
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.AccountIdFactory

internal class AccountSetupCompositionViewModel(
    private val legacyAccountManager: LegacyAccountManager,
    private val resources: StringsResourceManager,
    private val legacyIdentitySignatureWebViewConfigurator: LegacyIdentitySignatureWebViewConfigurator,
    accountUuid: String,
) : BaseViewModel<State, Event, Effect>(initialState = State.EMPTY, durableEffects = true) {
    private val signatureLocations = persistentListOf(
        Pair(1, resources.stringResource(R.string.account_settings_signature__location_before_quoted_text)),
        Pair(2, resources.stringResource(R.string.account_settings_signature__location_after_quoted_text)),
    )

    // Retain only the fields this editor can commit, not a full LegacyAccount
    // containing provider preferences and credentials on every keystroke.
    private var draft = Draft(legacyAccountManager.findById(AccountIdFactory.of(accountUuid))
        ?: error("Couldn't find account"))

    init { loadState() }

    override fun event(event: Event) {
        val policy = CompositionEditorPolicy
        when (event) {
            is Event.SenderNameChange -> edit(policy.NAME) {
                draft = draft.copy(senderName = event.name)
                copy(senderName = event.name)
            }
            is Event.SenderEmailChange -> edit(policy.ADDRESS) { plan ->
                draft = draft.copy(email = event.email)
                copy(senderEmail = event.email, isSenderEmailValid =
                    plan and policy.VALIDATE_ADDRESS != 0 && MailboxNative.isValidAddressOnly(event.email))
            }
            is Event.BccEmailChange -> edit(policy.BCC, event.bccEmail.isBlank()) { plan ->
                val value = if (plan and policy.DROP_BLANK != 0) null else event.bccEmail
                draft = draft.copy(alwaysBcc = value)
                copy(bccEmail = value.orEmpty())
            }
            is Event.UseSignatureChange -> edit(policy.ENABLED) {
                draft = draft.copy(signatureUse = event.useSignature)
                copy(useSignature = event.useSignature)
            }
            is Event.SignatureLocationChange -> edit(policy.POSITION, event.signatureLocation.first == 1) { plan ->
                draft = draft.copy(isSignatureBeforeQuotedText = plan and policy.BEFORE_QUOTE != 0)
                copy(selectedSignatureLocations = event.signatureLocation)
            }
            is Event.SignatureChange -> edit(policy.SIGNATURE) {
                draft = draft.copy(signature = event.signature)
                copy(signature = event.signature)
            }
            is Event.OnFormatSignatureAsHtmlCheck -> {
                draft = draft.copy(signatureIsHtml = event.checked)
                edit(policy.FORMAT) { copy(saveSignatureAsHtml = event.checked) }
            }
            Event.AppearanceChanged -> edit(policy.APPEARANCE) { this }
            Event.SavePressed -> {
                if (policy.edit(policy.SAVE, state.value.isSenderEmailValid) and policy.SAVE_ACCOUNT != 0) {
                    val edited = draft
                    legacyAccountManager.updateSync(edited.id) { latest -> edited.mergeInto(latest) }
                    emitEffect(DoneUpdatingAccount)
                }
            }
            Event.BackPressed -> if (policy.edit(policy.BACK) and policy.EXIT != 0) emitEffect(Back)
        }
    }

    private inline fun edit(event: Int, fact: Boolean = false, crossinline apply: State.(Int) -> State) {
        val plan = CompositionEditorPolicy.edit(event, fact)
        updateState { state ->
            val next = apply(state, plan)
            if (plan and CompositionEditorPolicy.REFRESH_PREVIEW != 0) next.withSignaturePreview() else next
        }
    }

    private fun loadState() {
        val loaded = draft
        edit(CompositionEditorPolicy.APPEARANCE) {
            copy(
                senderName = loaded.senderName.orEmpty(),
                senderEmail = loaded.email,
                isSenderEmailValid = MailboxNative.isValidAddressOnly(loaded.email),
                bccEmail = loaded.alwaysBcc.orEmpty(),
                useSignature = loaded.signatureUse,
                signature = loaded.signature.orEmpty(),
                signatureLocations = this@AccountSetupCompositionViewModel.signatureLocations,
                selectedSignatureLocations = if (loaded.isSignatureBeforeQuotedText) {
                    Pair(1, resources.stringResource(R.string.account_settings_signature__location_before_quoted_text))
                } else {
                    Pair(2, resources.stringResource(R.string.account_settings_signature__location_after_quoted_text))
                },
                saveSignatureAsHtml = loaded.signatureIsHtml,
            )
        }
    }

    private fun State.withSignaturePreview(): State {
        val preview = signature.ifBlank { resources.stringResource(R.string.account_settings_signature_preview_empty) }
        val config = legacyIdentitySignatureWebViewConfigurator.buildWebConfig()
        return copy(
            webViewConfig = config,
            signaturePreviewHtmlText = legacyIdentitySignatureWebViewConfigurator.buildSignatureHtmlPreviewText(preview, config),
        )
    }

    private data class Draft(
        val id: AccountId,
        val senderName: String?,
        val email: String,
        val alwaysBcc: String?,
        val signatureUse: Boolean,
        val signature: String?,
        val signatureIsHtml: Boolean,
        val isSignatureBeforeQuotedText: Boolean,
    ) {
        constructor(account: LegacyAccount) : this(
            account.id, account.senderName, account.email, account.alwaysBcc, account.signatureUse,
            account.signature, account.signatureIsHtml, account.isSignatureBeforeQuotedText,
        )

        override fun toString(): String = "CompositionDraft(redacted)"

        // Only the confirmed editor fields replace the newest account and
        // first identity. All remaining identity fields/rows stay current.
        fun mergeInto(latest: LegacyAccount): LegacyAccount {
            val identity = (latest.identities.firstOrNull() ?: Identity()).copy(
                name = senderName, email = email, signatureUse = signatureUse,
                signature = signature, signatureIsHtml = signatureIsHtml,
            )
            return latest.copy(
                identities = listOf(identity) + latest.identities.drop(1),
                email = email, senderName = senderName, signatureUse = signatureUse,
                signature = signature, signatureIsHtml = signatureIsHtml,
                alwaysBcc = alwaysBcc, isSignatureBeforeQuotedText = isSignatureBeforeQuotedText,
            )
        }
    }
}
