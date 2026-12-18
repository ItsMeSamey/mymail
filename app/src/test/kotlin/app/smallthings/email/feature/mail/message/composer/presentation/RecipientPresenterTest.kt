package app.smallthings.email.legacy.activity.compose

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.loader.content.Loader
import androidx.test.core.app.ApplicationProvider
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isNotEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isNotNull
import assertk.assertions.isNull
import assertk.assertions.isTrue
import app.smallthings.email.legacy.LegacyUiRobolectricTest
import app.smallthings.email.legacy.activity.compose.ComposeCryptoStatus.SendErrorState
import app.smallthings.email.legacy.activity.compose.RecipientMvpView.CryptoSpecialModeDisplayType
import app.smallthings.email.legacy.activity.compose.RecipientMvpView.CryptoStatusDisplayType
import app.smallthings.email.legacy.activity.compose.RecipientPresenter.CryptoMode
import app.smallthings.email.legacy.helper.MailTo
import app.smallthings.email.legacy.helper.ReplyToParser
import app.smallthings.email.legacy.helper.ReplyToParser.ReplyToAddresses
import app.smallthings.email.legacy.mail.Address
import app.smallthings.email.legacy.mail.Message
import app.smallthings.email.legacy.mail.Message.RecipientType
import app.smallthings.email.legacy.message.AutocryptStatusInteractor
import app.smallthings.email.legacy.message.AutocryptStatusInteractor.RecipientAutocryptStatus
import app.smallthings.email.legacy.message.AutocryptStatusInteractor.RecipientAutocryptStatusType
import app.smallthings.email.legacy.message.ComposePgpEnableByDefaultDecider
import app.smallthings.email.legacy.message.ComposePgpInlineDecider
import app.smallthings.email.legacy.message.MessageBuilder
import app.smallthings.email.legacy.view.RecipientSelectView.Recipient
import app.smallthings.email.legacy.view.RecipientSelectView.RecipientCryptoStatus
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.testing.RobolectricPendingWorkRule
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.mockito.ArgumentMatchers.eq
import org.mockito.Mockito.verify
import org.mockito.kotlin.any
import org.mockito.kotlin.anyVararg
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.refEq
import org.mockito.kotlin.stubbing
import org.openintents.openpgp.OpenPgpApiManager
import org.openintents.openpgp.OpenPgpApiManager.OpenPgpApiManagerCallback
import org.openintents.openpgp.OpenPgpApiManager.OpenPgpProviderState
import org.openintents.openpgp.util.OpenPgpApi

private val TO_ADDRESS = Address("to@domain.example")
private val CC_ADDRESS = Address("cc@domain.example")
private const val CRYPTO_PROVIDER = "crypto_provider"
private const val CRYPTO_KEY_ID = 123L

class RecipientPresenterTest : LegacyUiRobolectricTest() {
    @get:Rule
    val pendingWork = RobolectricPendingWorkRule()

    private val openPgpApiManager = mock<OpenPgpApiManager> {
        on { openPgpProviderState } doReturn OpenPgpProviderState.UNCONFIGURED
        on { setOpenPgpProvider(any(), any()) } doAnswer { invocation ->
            openPgpApiManagerCallback = invocation.getArgument(1)
        }
    }
    private val recipientMvpView = mock<RecipientMvpView>()
    private val account = mock<LegacyAccount>()
    private val composePgpInlineDecider = mock<ComposePgpInlineDecider>()
    private val composePgpEnableByDefaultDecider = mock<ComposePgpEnableByDefaultDecider>()
    private val autocryptStatusInteractor = mock<AutocryptStatusInteractor>()
    private val replyToParser = mock<ReplyToParser>()
    private lateinit var recipientPresenter: RecipientPresenter
    private val alwaysBccLoaders = mutableListOf<RecipientLoader>()
    private val picks = mutableListOf<RecipientLoader>()
    private var preparePick: (RecipientLoader) -> Unit = {}

    private val noRecipientsAutocryptResult = RecipientAutocryptStatus(RecipientAutocryptStatusType.NO_RECIPIENTS, null)
    private var openPgpApiManagerCallback: OpenPgpApiManagerCallback? = null

    @Before
    fun setUp() {
        recipientPresenter = newPresenter()
    }

    @Test
    fun protectedDraftAndReplyErrorsKeepTheirOwnPrecedence() {
        val trusted = ComposeCryptoStatus(
            OpenPgpProviderState.OK, CRYPTO_KEY_ID, listOf("user@example.invalid"), true, true,
            false, true, true, CryptoMode.NO_CHOICE,
            RecipientAutocryptStatus(RecipientAutocryptStatusType.RECOMMENDED_CONFIRMED, null),
        )
        assertThat(trusted.displayType).isEqualTo(CryptoStatusDisplayType.ENABLED_TRUSTED)
        assertThat(trusted.specialModeDisplayType).isEqualTo(CryptoSpecialModeDisplayType.PGP_INLINE)
        assertThat(trusted.toggle).isEqualTo(ComposeCryptoStatus.Toggle.Disable)
        val explicit = trusted.copy(cryptoMode = CryptoMode.CHOICE_DISABLED, openPgpKeyId = null)
        assertThat(explicit.getBuildErrorStateOrNull(false)).isNull()
        assertThat(explicit.getBuildErrorStateOrNull(true)).isEqualTo(SendErrorState.KEY_CONFIG_ERROR)
        val pending = trusted.copy(isReplyToEncrypted = true, recipientAutocryptStatus = null)
        assertThat(pending.getBuildErrorStateOrNull(false)).isEqualTo(SendErrorState.ENABLED_ERROR)
        val failed = pending.copy(openPgpProviderState = OpenPgpProviderState.UI_REQUIRED, openPgpKeyId = null)
        assertThat(failed.getBuildErrorStateOrNull(true)).isEqualTo(SendErrorState.PROVIDER_ERROR)
    }

    private fun newPresenter(): RecipientPresenter =
        RecipientPresenter(
            ApplicationProvider.getApplicationContext(),
            mock(),
            openPgpApiManager,
            recipientMvpView,
            account,
            composePgpInlineDecider,
            composePgpEnableByDefaultDecider,
            autocryptStatusInteractor,
            replyToParser,
            recipientMetadataLoaderFactory = { _, _ -> mock<RecipientLoader>().also(alwaysBccLoaders::add) },
            pickedLoaderFactory = { _, _ -> mock<RecipientLoader>().also(picks::add).also(preparePick) },
        )

    private fun pickResult(code: Int, status: Int = Activity.RESULT_OK) {
        recipientPresenter.onActivityResult(code, status, Intent().setData(Uri.parse("content://example.invalid/pick")))
    }

    @Test
    fun pickerActivityResultUsesItsOriginalFieldAfterRecreation() {
        stubbing(recipientMvpView) { on { contactPickerOwner(account) } doReturn "session-a" }
        recipientPresenter.onBccFocused()
        recipientPresenter.onMenuAddFromContacts()
        verify(recipientMvpView).showContactPicker(3)
        recipientPresenter.onCcFocused()
        val waiting = Bundle()
        recipientPresenter.onSaveInstanceState(waiting)
        assertThat(waiting.getString("state:lastFocusedType")).isEqualTo("CC")
        recipientPresenter.close()
        recipientPresenter = newPresenter()
        recipientPresenter.onRestoreInstanceState(waiting)
        pickResult(3)
        val loader = picks.single()
        val complete = lookupCallback(loader)
        val first = Recipient(CC_ADDRESS)
        recipientPresenter.onMenuAddFromContacts()
        verify(recipientMvpView).showContactPicker(2)
        complete.onLoadComplete(loader, listOf(first, Recipient(TO_ADDRESS)))
        complete.onLoadComplete(loader, listOf(first))
        verify(recipientMvpView).addRecipients(RecipientType.BCC, first)
    }

    @Test
    fun pickerIgnoresCancellationAndCallbacksAfterCloseOrSenderChange() {
        stubbing(recipientMvpView) { on { contactPickerOwner(account) } doReturn "session-a" }
        recipientPresenter.onMenuAddFromContacts()
        pickResult(1, Activity.RESULT_CANCELED)
        assertThat(picks.isEmpty()).isTrue()
        recipientPresenter.onMenuAddFromContacts()
        pickResult(1)
        val old = picks.single()
        val stale = lookupCallback(old)
        stubbing(old) { on { cancelLoad() } doAnswer { stale.onLoadComplete(old, listOf(Recipient(TO_ADDRESS))); true } }
        recipientPresenter.onSwitchIdentity()
        recipientPresenter.onMenuAddFromContacts()
        pickResult(1)
        val fresh = picks.last()
        val delivery = lookupCallback(fresh)
        stale.onLoadComplete(old, listOf(Recipient(TO_ADDRESS)))
        recipientPresenter.close()
        delivery.onLoadComplete(fresh, emptyList())
        verify(recipientMvpView, never()).addRecipients(any(), anyVararg<Recipient>())
        verify(recipientMvpView, never()).showErrorContactNoAddress()
    }

    @Test
    fun pickerTwoIndependentLoadsCanFinishInReverseWithoutChangingDestinations() {
        stubbing(recipientMvpView) { on { contactPickerOwner(account) } doReturn "session-a" }
        recipientPresenter.onMenuAddFromContacts()
        pickResult(1)
        recipientPresenter.onCcFocused()
        recipientPresenter.onMenuAddFromContacts()
        pickResult(2)
        val to = Recipient(TO_ADDRESS)
        val cc = Recipient(CC_ADDRESS)
        lookupCallback(picks[1]).onLoadComplete(picks[1], listOf(cc))
        lookupCallback(picks[0]).onLoadComplete(picks[0], listOf(to))
        verify(recipientMvpView).addRecipients(RecipientType.CC, cc)
        verify(recipientMvpView).addRecipients(RecipientType.TO, to)
    }

    @Test
    fun pickerSessionChangeDropsStaleErrorsAndFreshEmptyPickReportsOnce() {
        stubbing(recipientMvpView) { on { contactPickerOwner(account) } doReturn "session-a" }
        pickResult(1)
        val old = picks.single()
        stubbing(recipientMvpView) { on { contactPickerOwner(account) } doReturn "session-b" }
        lookupCallback(old).onLoadComplete(old, emptyList())
        verify(recipientMvpView, never()).showErrorContactNoAddress()
        pickResult(1)
        val fresh = picks.last()
        val delivery = lookupCallback(fresh)
        delivery.onLoadComplete(fresh, emptyList())
        delivery.onLoadComplete(fresh, emptyList())
        verify(recipientMvpView).showErrorContactNoAddress()
    }

    @Test
    fun pickerImmediateDeliveryCannotRestartAndFailedStartupRetiresItsListener() {
        stubbing(recipientMvpView) { on { contactPickerOwner(account) } doReturn "session-a" }
        val first = Recipient(CC_ADDRESS)
        preparePick = { loader ->
            stubbing(loader) {
                on { registerListener(eq(0), any()) } doAnswer { call ->
                    val callback = call.getArgument<Loader.OnLoadCompleteListener<List<Recipient>>>(1)
                    callback.onLoadComplete(loader, listOf(first))
                }
            }
        }
        pickResult(2)
        verify(picks.single(), never()).startLoading()
        verify(recipientMvpView).addRecipients(RecipientType.CC, first)
        for (register in listOf(true, false)) {
            val failure = IllegalStateException("synthetic picker failure")
            preparePick = { loader ->
                stubbing(loader) {
                    if (register) on { registerListener(eq(0), any()) } doAnswer { throw failure }
                    else on { startLoading() } doAnswer { throw failure }
                }
            }
            assertThat(runCatching { pickResult(1) }.exceptionOrNull()).isEqualTo(failure)
            val failed = picks.last()
            val callback = lookupCallback(failed)
            verify(failed).unregisterListener(callback)
            verify(failed).cancelLoad()
            verify(failed).stopLoading()
            verify(failed).abandon()
            callback.onLoadComplete(failed, emptyList())
        }
        verify(recipientMvpView, never()).showErrorContactNoAddress()
    }

    @Test
    fun replyIncludesParsedToAlongsideDefaultBccBeforeMetadata() {
        checkReplyMembership(replyAll = false)
    }

    @Test
    fun replyAllIncludesParsedToAndCcBeforeMetadataAndLateResultsCannotRestoreRemovedTokens() {
        checkReplyMembership(replyAll = true)
    }

    private fun checkReplyMembership(replyAll: Boolean) {
        val to = mutableListOf<Recipient>()
        val cc = mutableListOf<Recipient>()
        trackReplyTokens(to, cc)
        trackBccTokens()
        val automatic = Address("archive@example.invalid")
        stubbing(account) {
            on { alwaysBcc } doReturn automatic.address
            on { openPgpProvider } doReturn CRYPTO_PROVIDER
        }
        val message = mock<Message>()
        stubbing(replyToParser) {
            on { getRecipientsToReplyTo(message, account) } doReturn ReplyToAddresses(arrayOf(TO_ADDRESS))
            on { getRecipientsToReplyAllTo(message, account) } doReturn ReplyToAddresses(listOf(TO_ADDRESS), listOf(CC_ADDRESS))
        }
        recipientPresenter.startAlwaysBccLookup()
        recipientPresenter.initFromReplyToMessage(message, replyAll)
        val loader = alwaysBccLoaders.last()
        val callback = lookupCallback(loader)
        assertThat(recipientPresenter.checkRecipientsOkForSending()).isFalse()
        val builder = mock<app.smallthings.email.legacy.message.SimpleMessageBuilder>(defaultAnswer = org.mockito.Mockito.CALLS_REAL_METHODS)
        recipientPresenter.builderSetProperties(builder)
        fun addresses(field: String) =
            org.robolectric.util.ReflectionHelpers.getField<Array<Address>>(builder, field).toList()
        assertThat(addresses("to")).isEqualTo(listOf(TO_ADDRESS))
        assertThat(addresses("cc")).isEqualTo(if (replyAll) listOf(CC_ADDRESS) else emptyList())
        assertThat(addresses("bcc")).isEqualTo(listOf(automatic))

        if (replyAll) {
            to.single().address = Address("changed@example.invalid")
            cc.clear()
            recipientPresenter.onRecipientChanged()
        }
        callback.onLoadComplete(loader, listOf(trustedRecipient(TO_ADDRESS), trustedRecipient(CC_ADDRESS)))
        if (replyAll) {
            assertThat(to.single().cryptoStatus).isNotEqualTo(RecipientCryptoStatus.AVAILABLE_TRUSTED)
        } else {
            assertThat(to.single().cryptoStatus).isEqualTo(RecipientCryptoStatus.AVAILABLE_TRUSTED)
        }
        assertThat(cc.isEmpty()).isTrue()
    }

    @Test
    fun invalidReplyTokenBlocksUntilItIsCorrectedEvenWithDefaultBcc() {
        val to = mutableListOf<Recipient>()
        trackReplyTokens(to, mutableListOf())
        val bcc = trackBccTokens()
        bcc += Recipient(Address("archive@example.invalid"))
        val message = mock<Message>()
        stubbing(replyToParser) {
            on { getRecipientsToReplyTo(message, account) } doReturn ReplyToAddresses(arrayOf(Address("é@example.invalid")))
        }
        recipientPresenter.initFromReplyToMessage(message, false)
        assertThat(recipientPresenter.checkRecipientsOkForSending()).isTrue()
        verify(recipientMvpView).showToUncompletedError()
        to.single().address = Address("author@[192.0.2.1]")
        assertThat(recipientPresenter.checkRecipientsOkForSending()).isFalse()
    }

    @Test
    fun reportsInvalidToTokenBeforeIncompleteCcText() {
        val to = mutableListOf<Recipient>()
        trackReplyTokens(to, mutableListOf())
        to += Recipient(Address("é@example.invalid"))
        stubbing(recipientMvpView) {
            on { recipientCcHasUncompletedText() } doReturn true
        }

        assertThat(recipientPresenter.checkRecipientsOkForSending()).isTrue()

        verify(recipientMvpView).showToUncompletedError()
        verify(recipientMvpView, never()).showCcUncompletedError()
    }

    private fun trackReplyTokens(to: MutableList<Recipient>, cc: MutableList<Recipient>) {
        stubbing(recipientMvpView) {
            on { toRecipients } doAnswer { to.toList() }
            on { ccRecipients } doAnswer { cc.toList() }
            on { toAddresses } doAnswer { to.map { it.address } }
            on { ccAddresses } doAnswer { cc.map { it.address } }
            on { silentlyAddRecipients(any(), anyVararg<Recipient>()) } doAnswer { invocation ->
                val tokens = if (invocation.getArgument<RecipientType>(0) == RecipientType.TO) to else cc
                tokens.addAll(invocation.arguments.filterIsInstance<Recipient>())
                Unit
            }
        }
    }

    @Test
    fun initFromReplyToMessage_shouldCallComposePgpInlineDecider() {
        val message = mock<Message>()
        stubbing(replyToParser) {
            on { getRecipientsToReplyTo(message, account) } doReturn ReplyToAddresses(arrayOf(TO_ADDRESS))
        }

        recipientPresenter.initFromReplyToMessage(message, false)

        verify(composePgpInlineDecider).shouldReplyInline(message)
    }

    @Test
    fun getCurrentCryptoStatus_withoutCryptoProvider() {
        stubbing(openPgpApiManager) {
            on { openPgpProviderState } doReturn OpenPgpProviderState.UNCONFIGURED
        }

        recipientPresenter.asyncUpdateCryptoStatus()

        assertThat(recipientPresenter.currentCachedCryptoStatus).isNotNull().given { status ->
            assertThat(status.displayType).isEqualTo(CryptoStatusDisplayType.UNCONFIGURED)
            assertThat(status.specialModeDisplayType).isEqualTo(CryptoSpecialModeDisplayType.NONE)
            assertThat(status.attachErrorStateOrNull).isNull()
            assertThat(status.isProviderStateOk()).isFalse()
            assertThat(status.isOpenPgpConfigured).isFalse()
        }
    }

    @Test
    fun getCurrentCryptoStatus_withCryptoProvider() {
        setupCryptoProvider(noRecipientsAutocryptResult)

        assertThat(recipientPresenter.currentCachedCryptoStatus).isNotNull().given { status ->
            assertThat(status.displayType).isEqualTo(CryptoStatusDisplayType.UNAVAILABLE)
            assertThat(status.isProviderStateOk()).isTrue()
            assertThat(status.isOpenPgpConfigured).isTrue()
        }
    }

    @Test
    fun getCurrentCryptoStatus_withOpportunistic() {
        val recipientAutocryptStatus = RecipientAutocryptStatus(
            RecipientAutocryptStatusType.AVAILABLE_UNCONFIRMED,
            null,
        )

        setupCryptoProvider(recipientAutocryptStatus)

        assertThat(recipientPresenter.currentCachedCryptoStatus).isNotNull().given { status ->
            assertThat(status.displayType).isEqualTo(CryptoStatusDisplayType.AVAILABLE)
            assertThat(status.isProviderStateOk()).isTrue()
            assertThat(status.isOpenPgpConfigured).isTrue()
        }
    }

    @Test
    fun getCurrentCryptoStatus_withOpportunistic__confirmed() {
        val recipientAutocryptStatus = RecipientAutocryptStatus(
            RecipientAutocryptStatusType.AVAILABLE_CONFIRMED,
            null,
        )

        setupCryptoProvider(recipientAutocryptStatus)

        assertThat(recipientPresenter.currentCachedCryptoStatus).isNotNull().given { status ->
            assertThat(status.displayType).isEqualTo(CryptoStatusDisplayType.AVAILABLE)
            assertThat(status.isProviderStateOk()).isTrue()
            assertThat(status.isOpenPgpConfigured).isTrue()
        }
    }

    @Test
    fun getCurrentCryptoStatus_withOpportunistic__missingKeys() {
        val recipientAutocryptStatus = RecipientAutocryptStatus(
            RecipientAutocryptStatusType.UNAVAILABLE,
            null,
        )

        setupCryptoProvider(recipientAutocryptStatus)

        assertThat(recipientPresenter.currentCachedCryptoStatus).isNotNull().given { status ->
            assertThat(status.displayType).isEqualTo(CryptoStatusDisplayType.UNAVAILABLE)
            assertThat(status.isProviderStateOk()).isTrue()
            assertThat(status.isOpenPgpConfigured).isTrue()
        }
    }

    @Test
    fun getCurrentCryptoStatus_withOpportunistic__privateMissingKeys() {
        val recipientAutocryptStatus = RecipientAutocryptStatus(
            RecipientAutocryptStatusType.UNAVAILABLE,
            null,
        )

        setupCryptoProvider(recipientAutocryptStatus)
        recipientPresenter.onCryptoModeChanged(CryptoMode.CHOICE_ENABLED)
        pendingWork.runNextTask()

        assertThat(recipientPresenter.currentCachedCryptoStatus).isNotNull().given { status ->
            assertThat(status.displayType).isEqualTo(CryptoStatusDisplayType.ENABLED_ERROR)
            assertThat(status.isProviderStateOk()).isTrue()
            assertThat(status.isOpenPgpConfigured).isTrue()
        }
    }

    @Test
    fun getCurrentCryptoStatus_withModeDisabled() {
        val recipientAutocryptStatus = RecipientAutocryptStatus(
            RecipientAutocryptStatusType.AVAILABLE_UNCONFIRMED,
            null,
        )

        setupCryptoProvider(recipientAutocryptStatus)
        recipientPresenter.onCryptoModeChanged(CryptoMode.CHOICE_DISABLED)
        pendingWork.runNextTask()

        assertThat(recipientPresenter.currentCachedCryptoStatus).isNotNull().given { status ->
            assertThat(status.displayType).isEqualTo(CryptoStatusDisplayType.AVAILABLE)
            assertThat(status.isProviderStateOk()).isTrue()
            assertThat(status.isOpenPgpConfigured).isTrue()
        }
    }

    @Test
    fun getCurrentCryptoStatus_withModePrivate() {
        val recipientAutocryptStatus = RecipientAutocryptStatus(
            RecipientAutocryptStatusType.AVAILABLE_UNCONFIRMED,
            null,
        )

        setupCryptoProvider(recipientAutocryptStatus)
        recipientPresenter.onCryptoModeChanged(CryptoMode.CHOICE_ENABLED)
        pendingWork.runNextTask()

        assertThat(recipientPresenter.currentCachedCryptoStatus).isNotNull().given { status ->
            assertThat(status.displayType).isEqualTo(CryptoStatusDisplayType.ENABLED)
            assertThat(status.isProviderStateOk()).isTrue()
            assertThat(status.isOpenPgpConfigured).isTrue()
        }
    }

    @Test
    fun getCurrentCryptoStatus_withModeSignOnly() {
        setupCryptoProvider(noRecipientsAutocryptResult)

        recipientPresenter.onMenuSetSignOnly(true)
        pendingWork.runNextTask()

        assertThat(recipientPresenter.currentCachedCryptoStatus).isNotNull().given { status ->
            assertThat(status.displayType).isEqualTo(CryptoStatusDisplayType.SIGN_ONLY)
            assertThat(status.isProviderStateOk()).isTrue()
            assertThat(status.isOpenPgpConfigured).isTrue()
            assertThat(status.isSignOnly).isTrue()
        }
    }

    @Test
    fun getCurrentCryptoStatus_withModeInline() {
        setupCryptoProvider(noRecipientsAutocryptResult)

        recipientPresenter.onMenuSetPgpInline(true)
        pendingWork.runNextTask()

        assertThat(recipientPresenter.currentCachedCryptoStatus).isNotNull().given { status ->
            assertThat(status.displayType).isEqualTo(CryptoStatusDisplayType.UNAVAILABLE)
            assertThat(status.isProviderStateOk()).isTrue()
            assertThat(status.isPgpInlineModeEnabled).isTrue()
        }
    }

    @Test
    fun priorAccountMetadataCannotReplaceCurrentBccTokens() {
        val old = Address("previous@example.invalid")
        val current = Address("current@example.invalid")
        val tokens = trackBccTokens()
        stubbing(account) {
            on { alwaysBcc } doReturn old.address
            on { openPgpProvider } doReturn CRYPTO_PROVIDER
        }
        recipientPresenter.startAlwaysBccLookup()
        val previousToken = tokens.single()
        val oldLoader = alwaysBccLoaders.single()
        val previousCallback = lookupCallback(oldLoader)

        val nextAccount = mock<LegacyAccount> {
            on { alwaysBcc } doReturn current.address
            on { openPgpProvider } doReturn CRYPTO_PROVIDER
        }
        recipientPresenter.onSwitchAccount(nextAccount)
        val currentToken = tokens.single()
        val currentLoader = alwaysBccLoaders.last()
        val currentCallback = lookupCallback(currentLoader)
        verify(oldLoader).cancelLoad()

        previousCallback.onLoadComplete(oldLoader, listOf(trustedRecipient(old)))
        currentCallback.onLoadComplete(currentLoader, listOf(trustedRecipient(current)))

        assertThat(tokens.map { it.address }).isEqualTo(listOf(current))
        assertThat(previousToken.cryptoStatus).isEqualTo(RecipientCryptoStatus.UNDEFINED)
        assertThat(currentToken.cryptoStatus).isEqualTo(RecipientCryptoStatus.AVAILABLE_TRUSTED)
        verify(currentLoader).unregisterListener(currentCallback)
    }

    @Test
    fun retiredPresenterRejectsLateBccMetadata() {
        val automatic = Address("automatic@example.invalid")
        val tokens = trackBccTokens()
        stubbing(account) {
            on { alwaysBcc } doReturn automatic.address
            on { openPgpProvider } doReturn CRYPTO_PROVIDER
        }
        recipientPresenter.startAlwaysBccLookup()
        val token = tokens.single()
        val loader = alwaysBccLoaders.single()
        val callback = lookupCallback(loader)

        recipientPresenter.close()
        callback.onLoadComplete(loader, listOf(trustedRecipient(automatic)))

        verify(loader).unregisterListener(callback)
        verify(loader).cancelLoad()
        assertThat(token.cryptoStatus).isEqualTo(RecipientCryptoStatus.UNDEFINED)
    }

    @Test
    fun metadataForRemovedTokenDoesNotAffectAnExplicitReplacement() {
        val automatic = Address("automatic@example.invalid")
        val tokens = trackBccTokens()
        stubbing(account) {
            on { alwaysBcc } doReturn automatic.address
            on { openPgpProvider } doReturn CRYPTO_PROVIDER
        }
        recipientPresenter.startAlwaysBccLookup()
        val loader = alwaysBccLoaders.single()
        val removed = tokens.removeAt(0)
        recipientPresenter.onRecipientChanged(removed)
        val replacement = Recipient(automatic).also(tokens::add)
        recipientPresenter.onRecipientChanged()

        lookupCallback(loader).onLoadComplete(loader, listOf(trustedRecipient(automatic)))
        recipientPresenter.onSwitchAccount(mock())

        assertThat(tokens.single()).isEqualTo(replacement)
        assertThat(replacement.cryptoStatus).isEqualTo(RecipientCryptoStatus.UNDEFINED)
    }

    @Test
    fun explicitBccBeforeDefaultInitializationIsNotOwnedByTheAccount() {
        val address = Address("explicit@example.invalid")
        val tokens = trackBccTokens()
        stubbing(account) { on { alwaysBcc } doReturn address.address }

        recipientPresenter.initFromMailto(MailTo.parse(Uri.parse("mailto:?bcc=${address.address}")))
        recipientPresenter.startAlwaysBccLookup()
        recipientPresenter.onSwitchAccount(mock())

        assertThat(tokens.map { it.address }).isEqualTo(listOf(address))
    }

    @Test
    fun explicitBccAfterDefaultInitializationReassignsTheSameToken() {
        val address = Address("explicit@example.invalid")
        val tokens = trackBccTokens()
        stubbing(account) { on { alwaysBcc } doReturn address.address }
        recipientPresenter.startAlwaysBccLookup()

        recipientPresenter.initFromMailto(MailTo.parse(Uri.parse("mailto:?bcc=${address.address}")))
        recipientPresenter.onSwitchAccount(mock())

        assertThat(tokens.map { it.address }).isEqualTo(listOf(address))
    }

    @Test
    fun bccOwnershipSurvivesHashCollisionsCaseAndRemovalOnRotation() {
        val tokens = trackBccTokens()
        // "Aa" and "BB" collide under JVM String.hashCode.
        val aa = "Aa@example.invalid"
        val bb = "BB@example.invalid"
        val lower = "aa@example.invalid"
        stubbing(account) { on { alwaysBcc } doReturn "First <$aa>, Second <$aa>, $bb, $lower" }
        recipientPresenter.startAlwaysBccLookup()
        assertThat(tokens.map { it.address.address }).isEqualTo(listOf(aa, bb, lower))
        assertThat(tokens.first().address.personal).isEqualTo("First")
        recipientPresenter.onRecipientChanged(tokens.removeAt(1))
        val state = Bundle()
        recipientPresenter.onSaveInstanceState(state)
        recipientPresenter.close()

        recipientPresenter = newPresenter()
        recipientPresenter.onRestoreInstanceState(state)
        recipientPresenter.startAlwaysBccLookup()
        assertThat(tokens.map { it.address.address }).isEqualTo(listOf(aa, lower))
        recipientPresenter.initFromMailto(MailTo.parse(Uri.parse("mailto:?bcc=$aa")))
        recipientPresenter.onSwitchAccount(mock())
        assertThat(tokens.map { it.address.address }).isEqualTo(listOf(aa))
    }

    @Test
    fun restoredAutomaticBccRemainsOwnedByItsAccount() {
        val automatic = Address("automatic@example.invalid")
        val tokens = trackBccTokens()
        stubbing(account) { on { alwaysBcc } doReturn automatic.address }
        recipientPresenter.startAlwaysBccLookup()
        val state = Bundle()
        recipientPresenter.onSaveInstanceState(state)
        recipientPresenter.close()

        recipientPresenter = newPresenter()
        recipientPresenter.onRestoreInstanceState(state)
        recipientPresenter.startAlwaysBccLookup()
        recipientPresenter.onSwitchAccount(mock())

        assertThat(tokens.isEmpty()).isTrue()
    }

    @Test
    fun localBuilderSeesDefaultAndExplicitBccWithoutWaitingForMetadata() {
        val automatic = Address("automatic@example.invalid")
        val explicit = Address("explicit@example.invalid")
        trackBccTokens()
        stubbing(account) {
            on { alwaysBcc } doReturn automatic.address
            on { openPgpProvider } doReturn CRYPTO_PROVIDER
        }
        recipientPresenter.startAlwaysBccLookup()
        recipientPresenter.initFromMailto(MailTo.parse(Uri.parse("mailto:?bcc=${explicit.address}")))
        assertThat(alwaysBccLoaders.size).isEqualTo(2)
        assertThat(recipientPresenter.bccAddresses).isEqualTo(listOf(automatic, explicit))

        val builder = mock<MessageBuilder>()
        recipientPresenter.builderSetProperties(builder)

        verify(builder).setBcc(listOf(automatic, explicit))
    }

    @Test
    fun staleCryptoResultCannotAuthorizeSendWhileCurrentBccIsBeingChecked() {
        val automatic = Address("automatic@example.invalid")
        trackBccTokens()
        stubbing(recipientMvpView) { on { toRecipients } doReturn listOf(Recipient(TO_ADDRESS)) }
        stubbing(account) {
            on { alwaysBcc } doReturn automatic.address
            on { openPgpProvider } doReturn CRYPTO_PROVIDER
            on { openPgpKey } doReturn CRYPTO_KEY_ID
        }

        val previousApi = mock<OpenPgpApi>()
        val currentApi = mock<OpenPgpApi>()
        stubbing(openPgpApiManager) {
            on { openPgpApi } doReturn previousApi
            on { openPgpProviderState } doReturn OpenPgpProviderState.OK
        }
        val queries = mutableListOf<Pair<OpenPgpApi, List<String>>>()
        stubbing(autocryptStatusInteractor) {
            on { retrieveCryptoProviderRecipientStatus(any(), any()) } doAnswer { invocation ->
                val api = invocation.getArgument<OpenPgpApi>(0)
                val addresses = invocation.getArgument<Array<String>>(1).toList()
                queries.add(api to addresses)
                val type = if (automatic.address in addresses) {
                    RecipientAutocryptStatusType.UNAVAILABLE
                } else {
                    RecipientAutocryptStatusType.AVAILABLE_CONFIRMED
                }
                RecipientAutocryptStatus(type, null)
            }
        }

        recipientPresenter.onCryptoModeChanged(CryptoMode.CHOICE_ENABLED)
        stubbing(openPgpApiManager) { on { openPgpApi } doReturn currentApi }
        recipientPresenter.startAlwaysBccLookup()

        assertThat(recipientPresenter.currentCachedCryptoStatus).isNull()
        pendingWork.runNextTask()
        assertThat(queries).isEqualTo(listOf(previousApi to listOf(TO_ADDRESS.address)))
        assertThat(recipientPresenter.currentCachedCryptoStatus).isNull()

        pendingWork.runNextTask()
        val expectedAddresses = listOf(TO_ADDRESS.address, automatic.address)
        assertThat(queries.last()).isEqualTo(currentApi to expectedAddresses)
        val latest = checkNotNull(recipientPresenter.currentCachedCryptoStatus)
        assertThat(latest.recipientAddresses).isEqualTo(expectedAddresses)
        assertThat(latest.isEncryptionEnabled).isTrue()
        assertThat(latest.getBuildErrorStateOrNull(isDraft = false)).isEqualTo(SendErrorState.ENABLED_ERROR)
    }

    private fun trackBccTokens(): MutableList<Recipient> {
        val tokens = mutableListOf<Recipient>()
        stubbing(recipientMvpView) {
            on { bccRecipients } doAnswer { tokens.toList() }
            on { bccAddresses } doAnswer { tokens.map { it.address } }
            on { silentlyAddBccAddresses(anyVararg<Recipient>()) } doAnswer { invocation ->
                tokens.addAll(invocation.arguments.filterIsInstance<Recipient>())
                Unit
            }
            on { silentlyRemoveBccAddresses(any()) } doAnswer { invocation ->
                val addresses = invocation.getArgument<Array<Address>>(0).toSet()
                tokens.removeAll { it.address in addresses }
                Unit
            }
        }
        return tokens
    }

    private fun trustedRecipient(address: Address) =
        Recipient(address).apply { cryptoStatus = RecipientCryptoStatus.AVAILABLE_TRUSTED }

    private fun lookupCallback(loader: RecipientLoader): Loader.OnLoadCompleteListener<List<Recipient>> {
        val listener = argumentCaptor<Loader.OnLoadCompleteListener<List<Recipient>>>()
        verify(loader).registerListener(eq(0), listener.capture())
        return listener.firstValue
    }

    private fun setupCryptoProvider(autocryptStatusResult: RecipientAutocryptStatus) {
        stubbing(account) {
            on { openPgpProvider } doReturn CRYPTO_PROVIDER
            on { isOpenPgpProviderConfigured() } doReturn true
            on { openPgpKey } doReturn CRYPTO_KEY_ID
        }

        recipientPresenter.onSwitchAccount(account)

        val openPgpApiMock = mock<OpenPgpApi>()

        stubbing(autocryptStatusInteractor) {
            on { retrieveCryptoProviderRecipientStatus(refEq(openPgpApiMock), any()) } doReturn autocryptStatusResult
        }

        stubbing(openPgpApiManager) {
            on { openPgpApi } doReturn openPgpApiMock
            on { openPgpProviderState } doReturn OpenPgpProviderState.OK
        }

        openPgpApiManagerCallback!!.onOpenPgpProviderStatusChanged()
        pendingWork.runNextTask()
    }
}
