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
import app.smallthings.email.backend.ComposerFields
import app.smallthings.email.backend.ComposerNavigation
import app.smallthings.email.legacy.LegacyMail
import app.smallthings.email.legacy.activity.compose.ComposeCryptoStatus.AttachErrorState
import app.smallthings.email.legacy.activity.compose.ComposeCryptoStatus.SendErrorState
import app.smallthings.email.legacy.activity.compose.ComposeCryptoStatus.Toggle
import app.smallthings.email.legacy.autocrypt.AutocryptDraftStateHeader
import app.smallthings.email.legacy.autocrypt.AutocryptGrammar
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

private val pickerFields = arrayOf(RecipientType.TO, RecipientType.CC, RecipientType.BCC)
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
    private val recipientMetadataLoaderFactory: (String?, Array<Address>) -> RecipientLoader = { provider, addresses ->
        RecipientLoader(context, provider, *addresses)
    },
    private val pickedLoaderFactory: (String?, Uri?) -> RecipientLoader = { provider, uri ->
        RecipientLoader(context, provider, uri, false)
    },
) {
    private lateinit var account: LegacyAccount
    private val automaticBccAddresses = mutableSetOf<Address>()
    private val removedBccDefaults = mutableSetOf<String>()
    private var alwaysBccLookupStarted = false
    private var metadataLookup: RecipientLoader? = null
    private var metadataTargets: java.util.IdentityHashMap<Recipient, Address>? = null
    private var replyNeedsDestination = false
    private var cryptoStatusGeneration = 0L
    private var deferringCryptoUpdate = false
    private var closed = false
    private var hasContactPicker: Boolean? = null
    private var isReplyToEncryptedMessage = false

    private var contactLoads: MutableList<ContactLoad>? = null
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
        get() = with(recipientMvpView) {
            val to = toRecipients
            val cc = ccRecipients
            val bcc = bccRecipients
            ArrayList<Recipient>(to.size + cc.size + bcc.size).apply { addAll(to); addAll(cc); addAll(bcc) }
        }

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
        return recipientError(sending = true, reply = false, showError = true)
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
        retireContactLoads()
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
        retireContactLoads()
        initRecipientsFromDraftMessage(message)

        val draftStateHeader = message.getHeader(AutocryptDraftStateHeader.AUTOCRYPT_DRAFT_STATE_HEADER)
        if (draftStateHeader.size == 1) {
            val plan = AutocryptGrammar.draftEditorV1(draftStateHeader.first())
            if (plan >= 0) {
                isForceTextMessageFormat = plan and 1 != 0
                isReplyToEncryptedMessage = plan and 2 != 0
                val choice = plan ushr 2
                if (choice != CryptoMode.NO_CHOICE.code) currentCryptoMode = CryptoMode.entries.first { it.code == choice }
            }
        } else {
            isForceTextMessageFormat = message.isSet(Flag.X_DRAFT_OPENPGP_INLINE)
        }
        asyncUpdateCryptoStatus()
    }

    private fun initRecipientsFromDraftMessage(message: Message) {
        addToAddresses(*message.getRecipients(RecipientType.TO))
        addCcAddresses(*message.getRecipients(RecipientType.CC))
        addBccAddresses(*message.getRecipients(RecipientType.BCC))
    }

    private fun addToAddresses(vararg toAddresses: Address) {
        addRecipientsFromAddresses(RecipientType.TO, *toAddresses)
    }

    private fun addCcAddresses(vararg ccAddresses: Address) {
        if (ccAddresses.isNotEmpty()) {
            addRecipientsFromAddresses(RecipientType.CC, *ccAddresses)
            recipientMvpView.setCcVisibility(true)
            updateRecipientExpanderVisibility()
        }
    }

    private fun addBccAddresses(vararg addresses: Address) {
        if (addresses.isEmpty()) return
        admitBccTokens(addresses, automatic = false)
        recipientMvpView.setBccVisibility(true)
        updateRecipientExpanderVisibility()
        if (alwaysBccLookupStarted) refreshRecipientMetadata()
    }

    private fun admitBccTokens(addresses: Array<out Address>, automatic: Boolean) {
        if (addresses.isEmpty()) return
        val current = recipientMvpView.bccAddresses
        val tracked = if (automatic) removedBccDefaults.size else automaticBccAddresses.size
        val start = Math.addExact(current.size, tracked)
        val rows = IntArray(Math.addExact(start, addresses.size))
        // Assign by exact String equality, not by display name, case folding or hash alone.
        val classes = HashMap<String, Int>()
        fun key(raw: String): Int = classes.getOrPut(raw) { classes.size }
        var index = 0
        for (entry in current) rows[index++] = key(entry.address)
        if (automatic) {
            for (raw in removedBccDefaults) rows[index++] = key(raw)
        } else {
            for (entry in automaticBccAddresses) rows[index++] = key(entry.address)
        }
        for (entry in addresses) {
            val raw = entry.address
            val id = key(raw)
            rows[index++] = if (RecipientLoader.isSupportedEmailAddress(raw)) id else id.inv()
        }
        val count = ComposerFields.bcc(rows, current.size, tracked, automatic)
        check(count in 0..addresses.size)
        if (!automatic) {
            var owner = current.size
            automaticBccAddresses.removeAll { rows[owner++] != 0 }
        }
        if (count == 0) return
        val added = ArrayList<Recipient>(count)
        for (i in addresses.indices) {
            if (rows[start + i] == 0) continue
            if (automatic) automaticBccAddresses.add(addresses[i])
            added.add(Recipient(addresses[i]))
        }
        changeCryptoInputs { recipientMvpView.silentlyAddBccAddresses(*added.toTypedArray()) }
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
        val snapshot = java.util.IdentityHashMap<Recipient, Address>(targets.size)
        val addresses = Array(targets.size) { i ->
            val token = targets[i]
            token.address.also { snapshot[token] = it }
        }
        val loader = recipientMetadataLoaderFactory(provider, addresses)
        metadataTargets = snapshot
        metadataLookup = loader
        loader.registerListener(0, metadataListener)
        loader.startLoading()
    }

    private val metadataListener = Loader.OnLoadCompleteListener<List<Recipient>> { loader, recipients ->
        if (loader === metadataLookup) {
            val targets = checkNotNull(metadataTargets)
            cancelRecipientMetadataLookup()
            val loaded = recipients.orEmpty().associateBy { it.address }
            for (target in allRecipients) {
                val address = targets[target] ?: continue
                if (target.address == address) loaded[address]?.let { target.cryptoStatus = it.cryptoStatus }
            }
            currentCachedCryptoStatus?.let {
                recipientMvpView.setRecipientTokensShowCryptoEnabled(it.isEncryptionEnabled)
            }
        }
    }

    private fun cancelRecipientMetadataLookup() {
        val lookup = metadataLookup ?: return
        metadataLookup = null
        metadataTargets = null
        lookup.unregisterListener(metadataListener)
        lookup.cancelLoad()
        lookup.stopLoading()
        lookup.abandon()
    }

    fun close() {
        closed = true
        retireContactLoads()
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

    fun onSwitchAccount(account: LegacyAccount) = changeCryptoInputs {
        retireContactLoads()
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

        if (forceShowCcBcc) expandRecipientFields()

        val openPgpProvider = account.openPgpProvider
        recipientMvpView.setCryptoProvider(openPgpProvider)
        openPgpApiManager.setOpenPgpProvider(openPgpProvider, openPgpCallback)
        if (alwaysBccLookupStarted) {
            addAlwaysBcc()
            refreshRecipientMetadata()
        }
    }

    fun onSwitchIdentity() {
        retireContactLoads()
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

    fun expandRecipientFields() = bindRecipientFields(expand = true)

    private fun bindRecipientFields(expand: Boolean) {
        check(NativeComposer.isAvailable()) { "Packaged composer component is missing" }
        val ccContent = !expand && (recipientMvpView.ccAddresses.isNotEmpty() || !recipientMvpView.isCcTextEmpty)
        val bccContent = !expand && (recipientMvpView.bccAddresses.isNotEmpty() || !recipientMvpView.isBccTextEmpty)
        val event = if (expand) NativeComposer.RecipientEvent.EXPAND else NativeComposer.RecipientEvent.LEAVE
        val fields = NativeComposer.fields(event, recipientMvpView.isCcVisible, recipientMvpView.isBccVisible, ccContent, bccContent)
        if (expand || !ccContent) recipientMvpView.setCcVisibility(fields.cc)
        if (expand || !bccContent) recipientMvpView.setBccVisibility(fields.bcc)
        recipientMvpView.setRecipientExpanderVisibility(fields.expander)
        if (!expand && lastFocusedType != RecipientType.TO) {
            lastFocusedType = ComposerFields.retainedField(lastFocusedType.toRequestCode(), ccContent, bccContent).toRecipientType()
        }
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
        val accountCryptoKey = account.openPgpKey.takeUnless { it == NO_OPENPGP_KEY }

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
                val status = recipientAutocryptStatus?.let(composeCryptoStatus::withRecipientAutocryptStatus) ?: composeCryptoStatus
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

    fun onRecipientChanged(removedBcc: Recipient? = null) {
        if (removedBcc != null) {
            val address = removedBcc.address
            automaticBccAddresses.remove(address)
            metadataTargets?.remove(removedBcc)
            if (Address.parse(account.alwaysBcc).any { it.address == address.address }) {
                removedBccDefaults.add(address.address)
            }
        }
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
        retireContactLoads()
        replyNeedsDestination = true
    }

    fun hasUnresolvedDraftRecipients(isReply: Boolean, showError: Boolean): Boolean =
        recipientError(sending = false, reply = isReply, showError = showError)

    fun hasUnresolvedRecipients(showError: Boolean): Boolean =
        recipientError(sending = false, reply = true, showError = showError)

    private fun recipientError(sending: Boolean, reply: Boolean, showError: Boolean): Boolean {
        fun List<Address>.mailboxes() = Array(size) { this[it].address }
        val error = ComposerFields.recipients(
            sending, reply, replyNeedsDestination, toAddresses.mailboxes(), ccAddresses.mailboxes(),
            sending && bccAddresses.isNotEmpty(),
            sending && recipientMvpView.recipientToHasUncompletedText(),
            sending && recipientMvpView.recipientCcHasUncompletedText(),
            sending && recipientMvpView.recipientBccHasUncompletedText(),
        )
        if (showError) when (error) {
            ComposerFields.TO -> recipientMvpView.showToUncompletedError()
            ComposerFields.CC -> recipientMvpView.showCcUncompletedError()
            ComposerFields.BCC -> recipientMvpView.showBccUncompletedError()
            ComposerFields.EMPTY -> recipientMvpView.showNoRecipientsError()
        }
        return error != ComposerFields.OK
    }

    // Independent picker results may finish in any order. No loader or URI
    // survives a presenter change; focus never retargets an admitted pick.
    private inner class ContactLoad(val loader: RecipientLoader, val field: RecipientType, val owner: String) {
        val listener = Loader.OnLoadCompleteListener<List<Recipient>> { source, rows ->
            if (source !== loader || contactLoads?.remove(this) != true) return@OnLoadCompleteListener
            try {
                val current = !closed && owner == recipientMvpView.contactPickerOwner(account)
                when (val row = ComposerFields.pickedRow(current, rows?.size ?: 0)) {
                    -1 -> recipientMvpView.showErrorContactNoAddress()
                    in 0..Int.MAX_VALUE -> recipientMvpView.addRecipients(field, checkNotNull(rows)[row])
                }
            } finally {
                release(cancel = false)
            }
        }

        fun release(cancel: Boolean) {
            try {
                loader.unregisterListener(listener)
            } finally {
                try {
                    if (cancel) loader.cancelLoad()
                } finally {
                    try { loader.stopLoading() } finally { loader.abandon() }
                }
            }
        }
    }

    private fun retireContactLoads() {
        val old = contactLoads ?: return
        contactLoads = null
        var first: RuntimeException? = null
        for (load in old) {
            try { load.release(cancel = true) } catch (failure: RuntimeException) {
                if (first == null) first = failure else if (first !== failure) first.addSuppressed(failure)
            }
        }
        first?.let { throw it }
    }

    private fun addRecipientFromContactUri(recipientType: RecipientType, uri: Uri?) {
        if (closed) return
        val owner = recipientMvpView.contactPickerOwner(account) ?: return
        val loader = pickedLoaderFactory(account.openPgpProvider, uri)
        val load = ContactLoad(loader, recipientType, owner)
        val active = contactLoads ?: mutableListOf<ContactLoad>().also { contactLoads = it }
        active.add(load)
        try {
            loader.registerListener(0, load.listener)
            if (contactLoads === active && load in active) loader.startLoading()
        } catch (failure: Throwable) {
            // Registration itself can fail before or after installing its listener.
            if (contactLoads === active && active.remove(load)) {
                try { load.release(cancel = true) } catch (cleanup: RuntimeException) {
                    if (cleanup !== failure) failure.addSuppressed(cleanup)
                }
            }
            throw failure
        }
    }

    fun onToFocused() { lastFocusedType = RecipientType.TO }
    fun onCcFocused() { lastFocusedType = RecipientType.CC }
    fun onBccFocused() { lastFocusedType = RecipientType.BCC }

    fun onMenuAddFromContacts() {
        val requestCode = lastFocusedType.toRequestCode()
        recipientMvpView.showContactPicker(requestCode)
    }

    fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        when (val route = ComposerNavigation.pickerResultV1(requestCode, false, resultCode == Activity.RESULT_OK && data != null)) {
            in ComposerFields.TO..ComposerFields.BCC -> addRecipientFromContactUri(route.toRecipientType(), requireNotNull(data).data)
            OPENPGP_USER_INTERACTION -> openPgpApiManager.onUserInteractionResult()
            REQUEST_CODE_AUTOCRYPT -> asyncUpdateCryptoStatus()
        }
    }

    fun onNonRecipientFieldFocused() {
        if (!forceShowCcBcc) {
            bindRecipientFields(expand = false)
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
        val status = currentCachedCryptoStatus ?: return
        when (status.toggle) {
            Toggle.Missing -> recipientMvpView.showOpenPgpEnabledErrorDialog(false)
            Toggle.Signed -> recipientMvpView.showErrorIsSignOnly()
            Toggle.Prompt -> recipientMvpView.launchUserInteractionPendingIntent(status.autocryptPendingIntent, REQUEST_CODE_AUTOCRYPT)
            Toggle.Disable -> onCryptoModeChanged(CryptoMode.CHOICE_DISABLED)
            Toggle.Explain, Toggle.Enable -> {
                onCryptoModeChanged(CryptoMode.CHOICE_ENABLED)
                if (showGotIt && status.toggle == Toggle.Explain) recipientMvpView.showOpenPgpEncryptExplanationDialog()
            }
            Toggle.Default -> onCryptoModeChanged(CryptoMode.NO_CHOICE)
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
        if (enablePgpInline && admitDialog(legacyInline = true)) recipientMvpView.showOpenPgpInlineDialog(true)
    }

    fun onMenuSetSignOnly(enableSignOnly: Boolean) {
        onCryptoModeChanged(if (enableSignOnly) CryptoMode.SIGN_ONLY else CryptoMode.NO_CHOICE)
        if (enableSignOnly && admitDialog(legacyInline = false)) recipientMvpView.showOpenPgpSignOnlyDialog(true)
    }

    fun onMenuToggleEncryption() = toggleEncryptionState(true)
    fun onCryptoPgpClickDisable() = onCryptoModeChanged(CryptoMode.CHOICE_DISABLED)

    fun onCryptoPgpSignOnlyDisabled() = changeCryptoInputs {
        isForceTextMessageFormat = false
        currentCryptoMode = CryptoMode.NO_CHOICE
    }

    private fun admitDialog(legacyInline: Boolean): Boolean {
        val count = if (legacyInline) LegacyMail.pgpInlineDialogCounter else LegacyMail.pgpSignOnlyDialogCounter
        if (count >= PGP_DIALOG_DISPLAY_THRESHOLD) return false
        if (legacyInline) LegacyMail.pgpInlineDialogCounter = count + 1 else LegacyMail.pgpSignOnlyDialogCounter = count + 1
        LegacyMail.saveSettingsAsync()
        return true
    }

    fun onClickCryptoSpecialModeIndicator() {
        when {
            currentCryptoMode == CryptoMode.SIGN_ONLY -> recipientMvpView.showOpenPgpSignOnlyDialog(false)
            isForceTextMessageFormat -> recipientMvpView.showOpenPgpInlineDialog(false)
            else -> error("This icon should not be clickable while no special mode is active!")
        }
    }

    private fun Array<String>.toAddressArray(): Array<Address> {
        return flatMap { addressString ->
            Address.parseUnencoded(addressString).toList()
        }.toTypedArray()
    }

    private fun RecipientType.toRequestCode() = (pickerFields.indexOf(this) + 1).also { check(it != 0) }
    private fun Int.toRecipientType() = pickerFields[this - 1]

    enum class CryptoMode(val code: Int) {
        SIGN_ONLY(0), NO_CHOICE(1), CHOICE_DISABLED(2), CHOICE_ENABLED(3),
    }
}
