package app.smallthings.email.legacy.activity.compose

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.AsyncTask
import android.os.Bundle
import android.view.Menu
import androidx.core.content.ContextCompat
import androidx.loader.app.LoaderManager
import androidx.loader.content.Loader
import app.smallthings.email.legacy.LegacyMail
import app.smallthings.email.legacy.activity.compose.ComposeCryptoStatus.AttachErrorState
import app.smallthings.email.legacy.activity.compose.ComposeCryptoStatus.SendErrorState
import app.smallthings.email.legacy.autocrypt.AutocryptDraftStateHeader
import app.smallthings.email.legacy.autocrypt.AutocryptDraftStateHeaderParser
import app.smallthings.email.legacy.helper.MailTo
import app.smallthings.email.legacy.helper.ReplyToParser
import app.smallthings.email.legacy.mail.Address
import app.smallthings.email.legacy.mail.Message
import app.smallthings.email.legacy.mail.Message.RecipientType
import app.smallthings.email.legacy.message.AutocryptStatusInteractor
import app.smallthings.email.legacy.message.AutocryptStatusInteractor.RecipientAutocryptStatus
import app.smallthings.email.legacy.message.ComposePgpEnableByDefaultDecider
import app.smallthings.email.legacy.message.ComposePgpInlineDecider
import app.smallthings.email.legacy.message.MessageBuilder
import app.smallthings.email.legacy.message.PgpMessageBuilder
import app.smallthings.email.android.R
import app.smallthings.email.legacy.view.RecipientSelectView.Recipient
import app.smallthings.email.core.android.account.AccountDefaultsProvider.Companion.NO_OPENPGP_KEY
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.contact.ContactIntentHelper
import app.smallthings.email.core.common.mail.Flag
import app.smallthings.email.legacy.logging.Log
import org.smallthingz.ui.NativeComposer
import org.openintents.openpgp.OpenPgpApiManager
import org.openintents.openpgp.OpenPgpApiManager.OpenPgpApiManagerCallback
import org.openintents.openpgp.OpenPgpApiManager.OpenPgpProviderError
import org.openintents.openpgp.OpenPgpApiManager.OpenPgpProviderState
import org.openintents.openpgp.util.OpenPgpApi

private val nativeMenuItems = arrayOf(
    NativeComposer.Action.ATTACH to R.id.add_attachment,
    NativeComposer.Action.SEND to R.id.send,
    NativeComposer.Action.CONTACTS to R.id.add_from_contacts,
    NativeComposer.Action.SAVE to R.id.save,
    NativeComposer.Action.DISCARD to R.id.discard,
    NativeComposer.Action.RECEIPT to R.id.read_receipt,
    NativeComposer.Action.ENABLE_ENCRYPTION to R.id.openpgp_encrypt_enable,
    NativeComposer.Action.DISABLE_ENCRYPTION to R.id.openpgp_encrypt_disable,
    NativeComposer.Action.ENABLE_SIGN_ONLY to R.id.openpgp_sign_only,
    NativeComposer.Action.DISABLE_SIGN_ONLY to R.id.openpgp_sign_only_disable,
    NativeComposer.Action.ENABLE_INLINE to R.id.openpgp_inline_enable,
    NativeComposer.Action.DISABLE_INLINE to R.id.openpgp_inline_disable,
)

private const val TAG = "RecipientPresenter"

private const val STATE_KEY_CC_SHOWN = "state:ccShown"
private const val STATE_KEY_BCC_SHOWN = "state:bccShown"
private const val STATE_KEY_AUTOMATIC_BCC = "state:automaticBcc"
private const val STATE_KEY_REMOVED_BCC_DEFAULTS = "state:removedBccDefaults"
private const val STATE_KEY_LAST_FOCUSED_TYPE = "state:lastFocusedType"
private const val STATE_KEY_CURRENT_CRYPTO_MODE = "state:currentCryptoMode"
private const val STATE_KEY_CRYPTO_ENABLE_PGP_INLINE = "state:cryptoEnablePgpInline"

private const val CONTACT_PICKER_TO = 1
private const val CONTACT_PICKER_CC = 2
private const val CONTACT_PICKER_BCC = 3
private const val OPENPGP_USER_INTERACTION = 4
private const val REQUEST_CODE_AUTOCRYPT = 5

private const val PGP_DIALOG_DISPLAY_THRESHOLD = 2

@Suppress("LongParameterList")
class RecipientPresenter @JvmOverloads constructor(
    private val context: Context,
    loaderManager: LoaderManager,
    private val openPgpApiManager: OpenPgpApiManager,
    private val recipientMvpView: RecipientMvpView,
    account: LegacyAccount,
    private val composePgpInlineDecider: ComposePgpInlineDecider,
    private val composePgpEnableByDefaultDecider: ComposePgpEnableByDefaultDecider,
    private val autocryptStatusInteractor: AutocryptStatusInteractor,
    private val replyToParser: ReplyToParser,
    private val draftStateHeaderParser: AutocryptDraftStateHeaderParser,
    private val recipientMetadataLoaderFactory: (String?, Array<Address>) -> RecipientLoader = { provider, addresses ->
        RecipientLoader(context, provider, *addresses)
    },
) {
    private var isToAddressAdded: Boolean = false
    private lateinit var account: LegacyAccount
    private val automaticBccAddresses = mutableSetOf<Address>()
    private val removedBccDefaults = mutableSetOf<String>()
    private var alwaysBccLookupStarted = false
    private var metadataLookup: RecipientLoader? = null
    private var metadataTargets: List<Pair<Recipient, Address>> = emptyList()
    private var replyNeedsDestination = false
    private var cryptoStatusGeneration = 0L
    private var deferringCryptoUpdate = false
    private var closed = false
    private var hasContactPicker: Boolean? = null
    private var isReplyToEncryptedMessage = false

    private var lastFocusedType = RecipientType.TO
    private var currentCryptoMode = CryptoMode.NO_CHOICE
    private var forceShowCcBcc: Boolean = false

    var isForceTextMessageFormat = false
        private set

    private var cachedCryptoStatus: ComposeCryptoStatus? = null
    private var cachedCryptoProviderState: OpenPgpProviderState? = null
    private var cachedCryptoApi: OpenPgpApi? = null

    val currentCachedCryptoStatus: ComposeCryptoStatus?
        get() {
            val status = cachedCryptoStatus ?: return null
            val state = openPgpApiManager.openPgpProviderState
            if (state != cachedCryptoProviderState ||
                (state == OpenPgpProviderState.OK && openPgpApiManager.openPgpApi !== cachedCryptoApi)
            ) {
                asyncUpdateCryptoStatus()
                return null
            }
            return status
        }

    val toAddresses: List<Address>
        get() = recipientMvpView.toAddresses

    val ccAddresses: List<Address>
        get() = recipientMvpView.ccAddresses

    val bccAddresses: List<Address>
        get() = recipientMvpView.bccAddresses

    private val allRecipients: List<Recipient>
        get() = with(recipientMvpView) { toRecipients + ccRecipients + bccRecipients }

    val isRecipientExpanderExpanded: Boolean get() = recipientMvpView.isCcVisible && recipientMvpView.isBccVisible

    private val openPgpCallback = object : OpenPgpApiManagerCallback {
        override fun onOpenPgpProviderStatusChanged() {
            if (closed) return
            if (openPgpApiManager.openPgpProviderState == OpenPgpProviderState.UI_REQUIRED) {
                recipientMvpView.showErrorOpenPgpUserInteractionRequired()
            }
            asyncUpdateCryptoStatus()
        }

        override fun onOpenPgpProviderError(error: OpenPgpProviderError) {
            if (closed) return
            when (error) {
                OpenPgpProviderError.ConnectionLost -> openPgpApiManager.refreshConnection()
                OpenPgpProviderError.VersionIncompatible -> recipientMvpView.showErrorOpenPgpIncompatible()
                OpenPgpProviderError.ConnectionFailed -> recipientMvpView.showErrorOpenPgpConnection()
                else -> recipientMvpView.showErrorOpenPgpConnection()
            }
        }
    }

    init {
        recipientMvpView.setPresenter(this)
        recipientMvpView.setLoaderManager(loaderManager)

        onSwitchAccount(account)
    }

    fun checkRecipientsOkForSending(): Boolean {
        recipientMvpView.recipientToTryPerformCompletion()
        recipientMvpView.recipientCcTryPerformCompletion()
        recipientMvpView.recipientBccTryPerformCompletion()

        if (recipientMvpView.recipientToHasUncompletedText() || toAddresses.any { isUnresolved(it, true) }) {
            recipientMvpView.showToUncompletedError()
            return true
        }

        if (recipientMvpView.recipientCcHasUncompletedText() || ccAddresses.any { isUnresolved(it, true) }) {
            recipientMvpView.showCcUncompletedError()
            return true
        }

        if (recipientMvpView.recipientBccHasUncompletedText()) {
            recipientMvpView.showBccUncompletedError()
            return true
        }

        if (replyNeedsDestination && toAddresses.isEmpty() && ccAddresses.isEmpty()) {
            recipientMvpView.showToUncompletedError()
            return true
        }

        if (toAddresses.isEmpty() && ccAddresses.isEmpty() && bccAddresses.isEmpty()) {
            recipientMvpView.showNoRecipientsError()
            return true
        }

        return false
    }

    fun initFromReplyToMessage(message: Message?, isReplyAll: Boolean) {
        val replyToAddresses = if (isReplyAll) {
            forceShowCcBcc = true
            replyToParser.getRecipientsToReplyAllTo(message, account)
        } else {
            replyToParser.getRecipientsToReplyTo(message, account)
        }

        replyNeedsDestination = replyToAddresses.to.isEmpty() && replyToAddresses.cc.isEmpty()
        changeCryptoInputs {
            addToAddresses(*replyToAddresses.to)
            addCcAddresses(*replyToAddresses.cc)
            if (composePgpInlineDecider.shouldReplyInline(message)) {
                isForceTextMessageFormat = true
            }
            isReplyToEncryptedMessage = composePgpEnableByDefaultDecider.shouldEncryptByDefault(message)
        }
        if (alwaysBccLookupStarted) refreshRecipientMetadata()
    }

    fun initFromTrustIdAction(trustId: String?) {
        addToAddresses(*Address.parse(trustId))
        currentCryptoMode = CryptoMode.CHOICE_ENABLED
        asyncUpdateCryptoStatus()
    }

    fun initFromMailto(mailTo: MailTo) {
        addToAddresses(*mailTo.to)
        addCcAddresses(*mailTo.cc)
        addBccAddresses(*mailTo.bcc)
    }

    fun initFromSendOrViewIntent(intent: Intent) {
        val toAddresses = intent.getStringArrayExtra(Intent.EXTRA_EMAIL)?.toAddressArray()
        val ccAddresses = intent.getStringArrayExtra(Intent.EXTRA_CC)?.toAddressArray()
        val bccAddresses = intent.getStringArrayExtra(Intent.EXTRA_BCC)?.toAddressArray()

        if (toAddresses != null) {
            addToAddresses(*toAddresses)
        }

        if (ccAddresses != null) {
            addCcAddresses(*ccAddresses)
        }

        if (bccAddresses != null) {
            addBccAddresses(*bccAddresses)
        }
    }

    fun onRestoreInstanceState(savedInstanceState: Bundle) {
        replyNeedsDestination = savedInstanceState.getBoolean("replyNeedsDestination")
        recipientMvpView.setCcVisibility(savedInstanceState.getBoolean(STATE_KEY_CC_SHOWN))
        recipientMvpView.setBccVisibility(savedInstanceState.getBoolean(STATE_KEY_BCC_SHOWN))
        automaticBccAddresses.addAll(Address.unpack(savedInstanceState.getString(STATE_KEY_AUTOMATIC_BCC)))
        removedBccDefaults.addAll(savedInstanceState.getStringArrayList(STATE_KEY_REMOVED_BCC_DEFAULTS).orEmpty())
        lastFocusedType = RecipientType.valueOf(savedInstanceState.getString(STATE_KEY_LAST_FOCUSED_TYPE)!!)
        currentCryptoMode = CryptoMode.valueOf(savedInstanceState.getString(STATE_KEY_CURRENT_CRYPTO_MODE)!!)
        isForceTextMessageFormat = savedInstanceState.getBoolean(STATE_KEY_CRYPTO_ENABLE_PGP_INLINE)

        updateRecipientExpanderVisibility()
        asyncUpdateCryptoStatus()
    }

    fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("replyNeedsDestination", replyNeedsDestination)
        outState.putBoolean(STATE_KEY_CC_SHOWN, recipientMvpView.isCcVisible)
        outState.putBoolean(STATE_KEY_BCC_SHOWN, recipientMvpView.isBccVisible)
        outState.putString(STATE_KEY_AUTOMATIC_BCC, Address.pack(automaticBccAddresses.toTypedArray()))
        outState.putStringArrayList(STATE_KEY_REMOVED_BCC_DEFAULTS, ArrayList(removedBccDefaults))
        outState.putString(STATE_KEY_LAST_FOCUSED_TYPE, lastFocusedType.toString())
        outState.putString(STATE_KEY_CURRENT_CRYPTO_MODE, currentCryptoMode.toString())
        outState.putBoolean(STATE_KEY_CRYPTO_ENABLE_PGP_INLINE, isForceTextMessageFormat)
    }

    fun initFromDraftMessage(message: Message) {
        initRecipientsFromDraftMessage(message)

        val draftStateHeader = message.getHeader(AutocryptDraftStateHeader.AUTOCRYPT_DRAFT_STATE_HEADER)
        if (draftStateHeader.size == 1) {
            initEncryptionStateFromDraftStateHeader(draftStateHeader.first())
        } else {
            initPgpInlineFromDraftMessage(message)
        }
        asyncUpdateCryptoStatus()
    }

    private fun initEncryptionStateFromDraftStateHeader(headerValue: String) {
        val autocryptDraftStateHeader = draftStateHeaderParser.parseAutocryptDraftStateHeader(headerValue)
        if (autocryptDraftStateHeader != null) {
            initEncryptionStateFromDraftStateHeader(autocryptDraftStateHeader)
        }
    }

    private fun initRecipientsFromDraftMessage(message: Message) {
        addToAddresses(*message.getRecipients(RecipientType.TO))
        addCcAddresses(*message.getRecipients(RecipientType.CC))
        addBccAddresses(*message.getRecipients(RecipientType.BCC))
    }

    private fun initEncryptionStateFromDraftStateHeader(draftState: AutocryptDraftStateHeader) {
        isForceTextMessageFormat = draftState.isPgpInline
        isReplyToEncryptedMessage = draftState.isReply

        if (!draftState.isByChoice) {
            // TODO if it's not by choice, we're going with our defaults. should we do something here if those differ?
            return
        }

        currentCryptoMode = when {
            draftState.isSignOnly -> CryptoMode.SIGN_ONLY
            draftState.isEncrypt -> CryptoMode.CHOICE_ENABLED
            else -> CryptoMode.CHOICE_DISABLED
        }
    }

    private fun initPgpInlineFromDraftMessage(message: Message) {
        isForceTextMessageFormat = message.isSet(Flag.X_DRAFT_OPENPGP_INLINE)
    }

    private fun addToAddresses(vararg toAddresses: Address) {
        addRecipientsFromAddresses(RecipientType.TO, *toAddresses)
        isToAddressAdded = true
    }

    fun isToAddressAdded() = isToAddressAdded

    private fun addCcAddresses(vararg ccAddresses: Address) {
        if (ccAddresses.isNotEmpty()) {
            addRecipientsFromAddresses(RecipientType.CC, *ccAddresses)
            recipientMvpView.setCcVisibility(true)
            updateRecipientExpanderVisibility()
        }
    }

    private fun addBccAddresses(vararg addresses: Address) {
        if (addresses.isEmpty()) return
        val explicit = addresses.mapTo(mutableSetOf()) { it.address }
        automaticBccAddresses.removeAll { it.address in explicit }
        admitBccTokens(addresses, automatic = false)
        recipientMvpView.setBccVisibility(true)
        updateRecipientExpanderVisibility()
        if (alwaysBccLookupStarted) refreshRecipientMetadata()
    }

    private fun admitBccTokens(addresses: Array<out Address>, automatic: Boolean) {
        val existing = recipientMvpView.bccAddresses.mapTo(mutableSetOf()) { it.address }
        val added = addresses.filter { address ->
            RecipientLoader.isSupportedEmailAddress(address.address) &&
                (!automatic || address.address !in removedBccDefaults) &&
                existing.add(address.address)
        }
        if (added.isEmpty()) return
        if (automatic) automaticBccAddresses.addAll(added)

        changeCryptoInputs {
            recipientMvpView.silentlyAddBccAddresses(*added.map { Recipient(it) }.toTypedArray())
        }
    }

    /** Initialize defaults after Activity view restoration. Recipient membership never waits for metadata. */
    fun startAlwaysBccLookup() {
        if (alwaysBccLookupStarted || closed) return
        alwaysBccLookupStarted = true
        addAlwaysBcc()
        refreshRecipientMetadata()
    }

    private fun addAlwaysBcc() {
        admitBccTokens(Address.parse(account.alwaysBcc), automatic = true)
    }

    private fun refreshRecipientMetadata() {
        cancelRecipientMetadataLookup()
        val provider = account.openPgpProvider ?: return
        val targets = allRecipients.filter { RecipientLoader.isSupportedEmailAddress(it.address.address) }
        if (targets.isEmpty()) return

        val loader = recipientMetadataLoaderFactory(provider, targets.map { it.address }.toTypedArray())
        metadataTargets = targets.map { it to it.address }
        metadataLookup = loader
        loader.registerListener(0, metadataListener)
        loader.startLoading()
    }

    private val metadataListener = Loader.OnLoadCompleteListener<List<Recipient>> { loader, recipients ->
        if (loader === metadataLookup) {
            val targets = metadataTargets
            cancelRecipientMetadataLookup()
            val loaded = recipients.orEmpty().associateBy { it.address }
            val currentTokens = allRecipients
            for ((target, address) in targets) {
                if (target.address == address && currentTokens.any { it === target }) {
                    loaded[address]?.let { target.cryptoStatus = it.cryptoStatus }
                }
            }
            currentCachedCryptoStatus?.let {
                recipientMvpView.setRecipientTokensShowCryptoEnabled(it.isEncryptionEnabled)
            }
        }
    }

    private fun cancelRecipientMetadataLookup() {
        val lookup = metadataLookup ?: return
        metadataLookup = null
        metadataTargets = emptyList()
        lookup.unregisterListener(metadataListener)
        lookup.cancelLoad()
        lookup.stopLoading()
        lookup.abandon()
    }

    fun close() {
        closed = true
        invalidateCryptoStatus()
        cancelRecipientMetadataLookup()
    }

    fun bindNativeMenu(menu: Menu, busy: Boolean): Boolean {
        if (!NativeComposer.isAvailable()) return false
        val status = currentCachedCryptoStatus
        val plan = NativeComposer.menu(
            account.hasDraftsFolder(), busy, hasContactPermission() && hasContactPicker(),
            status?.isProviderStateOk() == true, status?.isEncryptionEnabled == true, status?.isSignOnly == true,
            status?.isPgpInlineModeEnabled == true, account.isOpenPgpHideSignOnly,
        )
        for ((action, id) in nativeMenuItems) {
            val item = menu.findItem(id) ?: continue
            item.isVisible = plan.visible(action)
            item.isEnabled = plan.enabled(action)
        }
        return true
    }

    fun onPrepareOptionsMenu(menu: Menu) {
        val currentCryptoStatus = currentCachedCryptoStatus

        if (currentCryptoStatus != null && currentCryptoStatus.isProviderStateOk()) {
            val isEncrypting = currentCryptoStatus.isEncryptionEnabled
            menu.findItem(R.id.openpgp_encrypt_enable).isVisible = !isEncrypting
            menu.findItem(R.id.openpgp_encrypt_disable).isVisible = isEncrypting

            val showSignOnly = !account.isOpenPgpHideSignOnly
            val isSignOnly = currentCryptoStatus.isSignOnly
            menu.findItem(R.id.openpgp_sign_only).isVisible = showSignOnly && !isSignOnly
            menu.findItem(R.id.openpgp_sign_only_disable).isVisible = showSignOnly && isSignOnly

            val pgpInlineModeEnabled = currentCryptoStatus.isPgpInlineModeEnabled
            val showPgpInlineEnable = (isEncrypting || isSignOnly) && !pgpInlineModeEnabled
            menu.findItem(R.id.openpgp_inline_enable).isVisible = showPgpInlineEnable
            menu.findItem(R.id.openpgp_inline_disable).isVisible = pgpInlineModeEnabled
        } else {
            menu.findItem(R.id.openpgp_inline_enable).isVisible = false
            menu.findItem(R.id.openpgp_inline_disable).isVisible = false
            menu.findItem(R.id.openpgp_encrypt_enable).isVisible = false
            menu.findItem(R.id.openpgp_encrypt_disable).isVisible = false
            menu.findItem(R.id.openpgp_sign_only).isVisible = false
            menu.findItem(R.id.openpgp_sign_only_disable).isVisible = false
        }

        menu.findItem(R.id.add_from_contacts).isVisible = hasContactPermission() && hasContactPicker()
    }

    fun onSwitchAccount(account: LegacyAccount) = changeCryptoInputs {
        cancelRecipientMetadataLookup()
        if (this::account.isInitialized && (this.account.id != account.id ||
                this.account.openPgpProvider != account.openPgpProvider)) {
            allRecipients.forEach { it.cryptoStatus = app.smallthings.email.legacy.view.RecipientSelectView.RecipientCryptoStatus.UNDEFINED }
        }
        val previousAutomaticRecipients = automaticBccAddresses.toTypedArray()
        automaticBccAddresses.clear()
        if (previousAutomaticRecipients.isNotEmpty()) {
            recipientMvpView.silentlyRemoveBccAddresses(previousAutomaticRecipients)
        }
        removedBccDefaults.clear()
        this.account = account

        if (isAlwaysShowCcBcc()) {
            recipientMvpView.setCcVisibility(true)
            recipientMvpView.setBccVisibility(true)
            updateRecipientExpanderVisibility()
        }

        val openPgpProvider = account.openPgpProvider
        recipientMvpView.setCryptoProvider(openPgpProvider)
        openPgpApiManager.setOpenPgpProvider(openPgpProvider, openPgpCallback)
        if (alwaysBccLookupStarted) {
            addAlwaysBcc()
            refreshRecipientMetadata()
        }
    }

    fun onSwitchIdentity() {
        // TODO decide what actually to do on identity switch?
        asyncUpdateCryptoStatus()
    }

    fun onClickToLabel() {
        recipientMvpView.requestFocusOnToField()
    }

    fun onClickCcLabel() {
        recipientMvpView.requestFocusOnCcField()
    }

    fun onClickBccLabel() {
        recipientMvpView.requestFocusOnBccField()
    }

    fun onClickRecipientExpander() {
        if (bindNativeRecipientFields(expand = true)) return
        recipientMvpView.setCcVisibility(true)
        recipientMvpView.setBccVisibility(true)
        updateRecipientExpanderVisibility()
    }

    private fun bindNativeRecipientFields(expand: Boolean): Boolean {
        if (!NativeComposer.isAvailable()) return false
        val ccContent = !expand && (recipientMvpView.ccAddresses.isNotEmpty() || !recipientMvpView.isCcTextEmpty)
        val bccContent = !expand && (recipientMvpView.bccAddresses.isNotEmpty() || !recipientMvpView.isBccTextEmpty)
        val event = if (expand) NativeComposer.RecipientEvent.EXPAND else NativeComposer.RecipientEvent.LEAVE
        val fields = NativeComposer.fields(event, recipientMvpView.isCcVisible, recipientMvpView.isBccVisible, ccContent, bccContent)
        if (expand || !ccContent) recipientMvpView.setCcVisibility(fields.cc)
        if (expand || !bccContent) recipientMvpView.setBccVisibility(fields.bcc)
        recipientMvpView.setRecipientExpanderVisibility(fields.expander)
        if (!expand && ((lastFocusedType == RecipientType.CC && !ccContent) ||
                (lastFocusedType == RecipientType.BCC && !bccContent))) {
            lastFocusedType = RecipientType.TO
        }
        return true
    }

    private fun hideEmptyExtendedRecipientFields() {
        if (bindNativeRecipientFields(expand = false)) return
        if (recipientMvpView.ccAddresses.isEmpty() && recipientMvpView.isCcTextEmpty) {
            recipientMvpView.setCcVisibility(false)
            if (lastFocusedType == RecipientType.CC) {
                lastFocusedType = RecipientType.TO
            }
        }

        if (recipientMvpView.bccAddresses.isEmpty() && recipientMvpView.isBccTextEmpty) {
            recipientMvpView.setBccVisibility(false)
            if (lastFocusedType == RecipientType.BCC) {
                lastFocusedType = RecipientType.TO
            }
        }

        updateRecipientExpanderVisibility()
    }

    private fun updateRecipientExpanderVisibility() {
        val notBothAreVisible = !isRecipientExpanderExpanded
        recipientMvpView.setRecipientExpanderVisibility(notBothAreVisible)
    }

    private fun invalidateCryptoStatus() {
        cryptoStatusGeneration++
        cachedCryptoStatus = null
        cachedCryptoProviderState = null
        cachedCryptoApi = null
    }

    private fun changeCryptoInputs(update: () -> Unit) {
        val wasDeferred = deferringCryptoUpdate
        deferringCryptoUpdate = true
        invalidateCryptoStatus()
        try {
            update()
        } finally {
            deferringCryptoUpdate = wasDeferred
        }
        asyncUpdateCryptoStatus()
    }

    fun asyncUpdateCryptoStatus() {
        if (closed || deferringCryptoUpdate) return
        invalidateCryptoStatus()
        val generation = cryptoStatusGeneration

        val openPgpProviderState = openPgpApiManager.openPgpProviderState
        var accountCryptoKey: Long? = account.openPgpKey
        if (accountCryptoKey == NO_OPENPGP_KEY) {
            accountCryptoKey = null
        }

        val composeCryptoStatus = ComposeCryptoStatus(
            openPgpProviderState = openPgpProviderState,
            openPgpKeyId = accountCryptoKey,
            recipientAddresses = allRecipients,
            isPgpInlineModeEnabled = isForceTextMessageFormat,
            isSenderPreferEncryptMutual = account.autocryptPreferEncryptMutual,
            isReplyToEncrypted = isReplyToEncryptedMessage,
            isEncryptAllDrafts = account.isOpenPgpEncryptAllDrafts,
            isEncryptSubject = account.isOpenPgpEncryptSubject,
            cryptoMode = currentCryptoMode,
        )

        if (openPgpProviderState != OpenPgpProviderState.OK) {
            publishCryptoStatus(composeCryptoStatus, openPgpProviderState, api = null)
            return
        }

        val recipientAddresses = composeCryptoStatus.recipientAddressesAsArray
        val openPgpApi = openPgpApiManager.openPgpApi
        object : AsyncTask<Void?, Void?, RecipientAutocryptStatus?>() {
            override fun doInBackground(vararg params: Void?): RecipientAutocryptStatus? {
                val api = openPgpApi ?: return null
                return autocryptStatusInteractor.retrieveCryptoProviderRecipientStatus(api, recipientAddresses)
            }

            override fun onPostExecute(recipientAutocryptStatus: RecipientAutocryptStatus?) {
                if (generation != cryptoStatusGeneration || closed) return
                if (openPgpApiManager.openPgpProviderState != openPgpProviderState ||
                    openPgpApiManager.openPgpApi !== openPgpApi
                ) {
                    asyncUpdateCryptoStatus()
                    return
                }
                val status = if (recipientAutocryptStatus != null) {
                    composeCryptoStatus.withRecipientAutocryptStatus(recipientAutocryptStatus)
                } else {
                    composeCryptoStatus
                }

                publishCryptoStatus(status, openPgpProviderState, openPgpApi)
            }
        }.execute()
    }

    private fun publishCryptoStatus(
        cryptoStatus: ComposeCryptoStatus,
        providerState: OpenPgpProviderState,
        api: OpenPgpApi?,
    ) {
        cachedCryptoStatus = cryptoStatus
        cachedCryptoProviderState = providerState
        cachedCryptoApi = api
        recipientMvpView.setRecipientTokensShowCryptoEnabled(cryptoStatus.isEncryptionEnabled)
        recipientMvpView.showCryptoStatus(cryptoStatus.displayType)
        recipientMvpView.showCryptoSpecialMode(cryptoStatus.specialModeDisplayType)
    }

    fun onToTokenAdded() {
        asyncUpdateCryptoStatus()
    }

    fun onToTokenRemoved() {
        asyncUpdateCryptoStatus()
    }

    fun onToTokenChanged() {
        asyncUpdateCryptoStatus()
    }

    fun onCcTokenAdded() {
        asyncUpdateCryptoStatus()
    }

    fun onCcTokenRemoved() {
        asyncUpdateCryptoStatus()
    }

    fun onCcTokenChanged() {
        asyncUpdateCryptoStatus()
    }

    fun onBccTokenAdded() {
        asyncUpdateCryptoStatus()
    }

    fun onBccTokenRemoved(recipient: Recipient) {
        automaticBccAddresses.remove(recipient.address)
        metadataTargets = metadataTargets.filterNot { it.first === recipient }
        if (Address.parse(account.alwaysBcc).any { it.address == recipient.address.address }) {
            removedBccDefaults.add(recipient.address.address)
        }
        asyncUpdateCryptoStatus()
    }

    fun onBccTokenChanged() {
        asyncUpdateCryptoStatus()
    }

    fun onCryptoModeChanged(cryptoMode: CryptoMode) {
        currentCryptoMode = cryptoMode
        asyncUpdateCryptoStatus()
    }

    fun onCryptoPgpInlineChanged(enablePgpInline: Boolean) {
        isForceTextMessageFormat = enablePgpInline
        asyncUpdateCryptoStatus()
    }

    private fun addRecipientsFromAddresses(recipientType: RecipientType, vararg addresses: Address) {
        if (addresses.isEmpty()) return
        changeCryptoInputs {
            recipientMvpView.silentlyAddRecipients(recipientType, *addresses.map { Recipient(it) }.toTypedArray())
        }
        if (alwaysBccLookupStarted && !deferringCryptoUpdate) refreshRecipientMetadata()
    }

    fun requireExplicitDestination() {
        replyNeedsDestination = true
    }

    fun hasUnresolvedDraftRecipients(isReply: Boolean, showError: Boolean): Boolean =
        hasUnresolvedRecipients(showError, requireComplete = isReply || replyNeedsDestination)

    fun hasUnresolvedRecipients(showError: Boolean): Boolean = hasUnresolvedRecipients(showError, requireComplete = true)

    private fun hasUnresolvedRecipients(showError: Boolean, requireComplete: Boolean): Boolean {
        if (toAddresses.any { isUnresolved(it, requireComplete) } ||
            (replyNeedsDestination && toAddresses.isEmpty() && ccAddresses.isEmpty())
        ) {
            if (showError) recipientMvpView.showToUncompletedError()
            return true
        }
        if (ccAddresses.any { isUnresolved(it, requireComplete) }) {
            if (showError) recipientMvpView.showCcUncompletedError()
            return true
        }
        return false
    }


    private fun isUnresolved(address: Address, requireComplete: Boolean): Boolean =
        !RecipientLoader.isSupportedEmailAddress(address.address) ||
            (requireComplete && (address.hostname.isNullOrBlank() || address.address.substringBeforeLast('@').isBlank()))

    private fun addRecipientFromContactUri(recipientType: RecipientType, uri: Uri?) {
        object : RecipientLoader(context, account.openPgpProvider, uri, false) {
            override fun deliverResult(result: List<Recipient>?) {
                // TODO handle multiple available mail addresses for a contact?
                if (result!!.isEmpty()) {
                    recipientMvpView.showErrorContactNoAddress()
                    return
                }

                val recipient = result[0]
                recipientMvpView.addRecipients(recipientType, recipient)

                stopLoading()
                abandon()
            }
        }.startLoading()
    }

    fun onToFocused() {
        lastFocusedType = RecipientType.TO
    }

    fun onCcFocused() {
        lastFocusedType = RecipientType.CC
    }

    fun onBccFocused() {
        lastFocusedType = RecipientType.BCC
    }

    fun onMenuAddFromContacts() {
        val requestCode = lastFocusedType.toRequestCode()
        recipientMvpView.showContactPicker(requestCode)
    }

    fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        when (requestCode) {
            CONTACT_PICKER_TO, CONTACT_PICKER_CC, CONTACT_PICKER_BCC -> {
                if (resultCode != Activity.RESULT_OK || data == null) return

                val recipientType = requestCode.toRecipientType()
                addRecipientFromContactUri(recipientType, data.data)
            }

            OPENPGP_USER_INTERACTION -> {
                openPgpApiManager.onUserInteractionResult()
            }

            REQUEST_CODE_AUTOCRYPT -> {
                asyncUpdateCryptoStatus()
            }
        }
    }

    fun onNonRecipientFieldFocused() {
        if (isAlwaysShowCcBcc().not()) {
            hideEmptyExtendedRecipientFields()
        }
    }

    fun onClickCryptoStatus() {
        when (openPgpApiManager.openPgpProviderState) {
            OpenPgpProviderState.UNCONFIGURED -> {
                Log.e(TAG, "click on crypto status while unconfigured - this should not really happen?!")
            }

            OpenPgpProviderState.OK -> {
                toggleEncryptionState(false)
            }

            OpenPgpProviderState.UI_REQUIRED -> {
                // TODO show openpgp settings
                val pendingIntent = openPgpApiManager.userInteractionPendingIntent
                recipientMvpView.launchUserInteractionPendingIntent(pendingIntent, OPENPGP_USER_INTERACTION)
            }

            OpenPgpProviderState.UNINITIALIZED, OpenPgpProviderState.ERROR -> {
                openPgpApiManager.refreshConnection()
            }
        }
    }

    private fun toggleEncryptionState(showGotIt: Boolean) {
        val currentCryptoStatus = currentCachedCryptoStatus
        if (currentCryptoStatus == null) {
            Log.e(TAG, "click on crypto status while crypto status not available - should not really happen?!")
            return
        }

        if (currentCryptoStatus.isEncryptionEnabled && !currentCryptoStatus.allRecipientsCanEncrypt()) {
            recipientMvpView.showOpenPgpEnabledErrorDialog(false)
            return
        }

        if (currentCryptoMode == CryptoMode.SIGN_ONLY) {
            recipientMvpView.showErrorIsSignOnly()
            return
        }

        val isEncryptOnNoChoice = currentCryptoStatus.canEncryptAndIsMutualDefault() ||
            currentCryptoStatus.isReplyToEncrypted

        if (currentCryptoMode == CryptoMode.NO_CHOICE) {
            if (currentCryptoStatus.hasAutocryptPendingIntent()) {
                recipientMvpView.launchUserInteractionPendingIntent(
                    currentCryptoStatus.autocryptPendingIntent,
                    REQUEST_CODE_AUTOCRYPT,
                )
            } else if (isEncryptOnNoChoice) {
                // TODO warning dialog if we override, especially from reply!
                onCryptoModeChanged(CryptoMode.CHOICE_DISABLED)
            } else {
                onCryptoModeChanged(CryptoMode.CHOICE_ENABLED)
                if (showGotIt) {
                    recipientMvpView.showOpenPgpEncryptExplanationDialog()
                }
            }
        } else if (currentCryptoMode == CryptoMode.CHOICE_DISABLED && !isEncryptOnNoChoice) {
            onCryptoModeChanged(CryptoMode.CHOICE_ENABLED)
        } else {
            onCryptoModeChanged(CryptoMode.NO_CHOICE)
        }
    }

    /**
     * Does the device actually have a Contacts application suitable for picking a contact.
     * As hard as it is to believe, some vendors ship without it.
     */
    private fun hasContactPicker(): Boolean {
        return hasContactPicker ?: isContactPickerAvailable().also { hasContactPicker = it }
    }

    private fun isContactPickerAvailable(): Boolean {
        val resolveInfoList =
            context.packageManager.queryIntentActivities(
                ContactIntentHelper.getContactPickerIntent(),
                0,
            )
        return resolveInfoList.isNotEmpty()
    }

    private fun hasContactPermission(): Boolean {
        val permissionState = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS)
        return permissionState == PackageManager.PERMISSION_GRANTED
    }

    fun showPgpSendError(sendErrorState: SendErrorState) {
        when (sendErrorState) {
            SendErrorState.ENABLED_ERROR -> recipientMvpView.showOpenPgpEnabledErrorDialog(false)
            SendErrorState.PROVIDER_ERROR -> recipientMvpView.showErrorOpenPgpConnection()
            SendErrorState.KEY_CONFIG_ERROR -> recipientMvpView.showErrorNoKeyConfigured()
        }
    }

    fun showPgpAttachError(attachErrorState: AttachErrorState) {
        when (attachErrorState) {
            AttachErrorState.IS_INLINE -> recipientMvpView.showErrorInlineAttach()
        }
    }

    fun builderSetProperties(messageBuilder: MessageBuilder) {
        require(messageBuilder !is PgpMessageBuilder) {
            "PpgMessageBuilder must be called with ComposeCryptoStatus argument!"
        }

        messageBuilder.setTo(toAddresses)
        messageBuilder.setCc(ccAddresses)
        messageBuilder.setBcc(bccAddresses)
    }

    fun builderSetProperties(pgpMessageBuilder: PgpMessageBuilder, cryptoStatus: ComposeCryptoStatus) {
        pgpMessageBuilder.setTo(toAddresses)
        pgpMessageBuilder.setCc(ccAddresses)
        pgpMessageBuilder.setBcc(bccAddresses)
        pgpMessageBuilder.setOpenPgpApi(openPgpApiManager.openPgpApi)
        pgpMessageBuilder.setCryptoStatus(cryptoStatus)
    }

    fun onMenuSetPgpInline(enablePgpInline: Boolean) {
        onCryptoPgpInlineChanged(enablePgpInline)

        if (enablePgpInline) {
            val shouldShowPgpInlineDialog = checkAndIncrementPgpInlineDialogCounter()
            if (shouldShowPgpInlineDialog) {
                recipientMvpView.showOpenPgpInlineDialog(true)
            }
        }
    }

    fun onMenuSetSignOnly(enableSignOnly: Boolean) {
        if (enableSignOnly) {
            onCryptoModeChanged(CryptoMode.SIGN_ONLY)

            val shouldShowPgpSignOnlyDialog = checkAndIncrementPgpSignOnlyDialogCounter()
            if (shouldShowPgpSignOnlyDialog) {
                recipientMvpView.showOpenPgpSignOnlyDialog(true)
            }
        } else {
            onCryptoModeChanged(CryptoMode.NO_CHOICE)
        }
    }

    fun onMenuToggleEncryption() {
        toggleEncryptionState(true)
    }

    fun onCryptoPgpClickDisable() {
        onCryptoModeChanged(CryptoMode.CHOICE_DISABLED)
    }

    fun onCryptoPgpSignOnlyDisabled() {
        onCryptoPgpInlineChanged(false)
        onCryptoModeChanged(CryptoMode.NO_CHOICE)
    }

    private fun checkAndIncrementPgpInlineDialogCounter(): Boolean {
        val pgpInlineDialogCounter = LegacyMail.pgpInlineDialogCounter
        if (pgpInlineDialogCounter < PGP_DIALOG_DISPLAY_THRESHOLD) {
            LegacyMail.pgpInlineDialogCounter = pgpInlineDialogCounter + 1
            LegacyMail.saveSettingsAsync()
            return true
        }

        return false
    }

    private fun checkAndIncrementPgpSignOnlyDialogCounter(): Boolean {
        val pgpSignOnlyDialogCounter = LegacyMail.pgpSignOnlyDialogCounter
        if (pgpSignOnlyDialogCounter < PGP_DIALOG_DISPLAY_THRESHOLD) {
            LegacyMail.pgpSignOnlyDialogCounter = pgpSignOnlyDialogCounter + 1
            LegacyMail.saveSettingsAsync()
            return true
        }

        return false
    }

    fun onClickCryptoSpecialModeIndicator() {
        when {
            currentCryptoMode == CryptoMode.SIGN_ONLY -> {
                recipientMvpView.showOpenPgpSignOnlyDialog(false)
            }

            isForceTextMessageFormat -> {
                recipientMvpView.showOpenPgpInlineDialog(false)
            }

            else -> {
                error("This icon should not be clickable while no special mode is active!")
            }
        }
    }

    private fun isAlwaysShowCcBcc(): Boolean {
        return forceShowCcBcc || account.isAlwaysShowCcBcc
    }

    private fun Array<String>.toAddressArray(): Array<Address> {
        return flatMap { addressString ->
            Address.parseUnencoded(addressString).toList()
        }.toTypedArray()
    }

    private fun RecipientType.toRequestCode(): Int = when (this) {
        RecipientType.TO -> CONTACT_PICKER_TO
        RecipientType.CC -> CONTACT_PICKER_CC
        RecipientType.BCC -> CONTACT_PICKER_BCC
        else -> throw AssertionError("Unhandled case: $this")
    }

    private fun Int.toRecipientType(): RecipientType = when (this) {
        CONTACT_PICKER_TO -> RecipientType.TO
        CONTACT_PICKER_CC -> RecipientType.CC
        CONTACT_PICKER_BCC -> RecipientType.BCC
        else -> throw AssertionError("Unhandled case: $this")
    }

    enum class CryptoMode {
        SIGN_ONLY,
        NO_CHOICE,
        CHOICE_DISABLED,
        CHOICE_ENABLED,
    }
}
