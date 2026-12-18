package app.smallthings.email.legacy.activity.compose

import app.smallthings.email.backend.ComposerFields
import app.smallthings.email.legacy.activity.compose.RecipientMvpView.CryptoSpecialModeDisplayType
import app.smallthings.email.legacy.activity.compose.RecipientMvpView.CryptoStatusDisplayType
import app.smallthings.email.legacy.activity.compose.RecipientPresenter.CryptoMode
import app.smallthings.email.legacy.message.AutocryptStatusInteractor
import app.smallthings.email.legacy.message.AutocryptStatusInteractor.RecipientAutocryptStatus
import app.smallthings.email.legacy.message.CryptoStatus
import app.smallthings.email.legacy.view.RecipientSelectView.Recipient
import org.openintents.openpgp.OpenPgpApiManager.OpenPgpProviderState

/** This is an immutable object which contains all relevant metadata entered
 * during email composition to apply cryptographic operations before sending
 * or saving as draft.
 */
data class ComposeCryptoStatus(
    private val openPgpProviderState: OpenPgpProviderState,
    override val openPgpKeyId: Long?,
    val recipientAddresses: List<String>,
    override val isPgpInlineModeEnabled: Boolean,
    override val isSenderPreferEncryptMutual: Boolean,
    override val isReplyToEncrypted: Boolean,
    override val isEncryptAllDrafts: Boolean,
    override val isEncryptSubject: Boolean,
    private val cryptoMode: CryptoMode,
    private val recipientAutocryptStatus: RecipientAutocryptStatus? = null,
) : CryptoStatus {

    constructor(
        openPgpProviderState: OpenPgpProviderState,
        openPgpKeyId: Long?,
        recipientAddresses: List<Recipient>,
        isPgpInlineModeEnabled: Boolean,
        isSenderPreferEncryptMutual: Boolean,
        isReplyToEncrypted: Boolean,
        isEncryptAllDrafts: Boolean,
        isEncryptSubject: Boolean,
        cryptoMode: CryptoMode,
    ) : this(
        openPgpProviderState,
        openPgpKeyId,
        recipientAddresses.map { it.address.address },
        isPgpInlineModeEnabled,
        isSenderPreferEncryptMutual,
        isReplyToEncrypted,
        isEncryptAllDrafts,
        isEncryptSubject,
        cryptoMode,
    )

    private val plan = recipientAutocryptStatus?.type.let { type ->
        val provider = when (openPgpProviderState) {
            OpenPgpProviderState.UNCONFIGURED -> 0
            OpenPgpProviderState.UNINITIALIZED -> 1
            OpenPgpProviderState.ERROR, OpenPgpProviderState.UI_REQUIRED -> 2
            OpenPgpProviderState.OK -> 3
        }
        ComposerFields.protectionV2(
            provider, cryptoMode.code, openPgpKeyId != null, isPgpInlineModeEnabled, isEncryptAllDrafts,
            isReplyToEncrypted, isSenderPreferEncryptMutual, type?.isMutual == true,
            type?.canEncrypt == true, type?.isConfirmed == true,
            type == null || type == AutocryptStatusInteractor.RecipientAutocryptStatusType.ERROR,
            recipientAutocryptStatus?.hasPendingIntent() == true, isEncryptSubject,
        ).also { check(it >= 0) }
    }

    internal enum class Toggle { Missing, Signed, Prompt, Disable, Explain, Enable, Default }
    internal val toggle get() = Toggle.entries[(plan ushr 10) and 7]
    val displayType get() = CryptoStatusDisplayType.entries[plan and 15]
    val specialModeDisplayType get() = CryptoSpecialModeDisplayType.entries[(plan ushr 4) and 3]
    val attachErrorStateOrNull get() = if ((plan and 0x4000) != 0) AttachErrorState.IS_INLINE else null
    val autocryptPendingIntent get() = recipientAutocryptStatus?.intent
    val isOpenPgpConfigured get() = openPgpProviderState != OpenPgpProviderState.UNCONFIGURED
    val recipientAddressesAsArray get() = recipientAddresses.toTypedArray()
    override val isSignOnly get() = cryptoMode == CryptoMode.SIGN_ONLY
    override val isEncryptionEnabled get() = (plan and 0x2000) != 0
    override fun isProviderStateOk() = openPgpProviderState == OpenPgpProviderState.OK
    override fun isUserChoice() = cryptoMode != CryptoMode.NO_CHOICE
    override fun isSigningEnabled() = (payloadPlan(false) and 1) != 0
    override fun payloadPlan(draft: Boolean) = (plan ushr (if (draft) 23 else 15)) and 0xff
    override fun hasRecipients() = recipientAddresses.isNotEmpty()
    override fun getRecipientAddresses() = recipientAddressesAsArray

    fun getBuildErrorStateOrNull(isDraft: Boolean): SendErrorState? {
        val code = (plan ushr (if (isDraft) 8 else 6)) and 3
        return if (code == 0) null else SendErrorState.entries[code - 1]
    }

    fun withRecipientAutocryptStatus(recipientAutocryptStatusType: RecipientAutocryptStatus) =
        copy(recipientAutocryptStatus = recipientAutocryptStatusType)

    enum class SendErrorState {
        PROVIDER_ERROR,
        KEY_CONFIG_ERROR,
        ENABLED_ERROR,
    }

    enum class AttachErrorState {
        IS_INLINE,
    }
}
