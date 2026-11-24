package app.smallthings.email.legacy.activity.compose

import android.net.Uri
import android.os.Bundle
import androidx.loader.content.Loader
import androidx.test.core.app.ApplicationProvider
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isNotNull
import assertk.assertions.isNull
import assertk.assertions.isTrue
import app.smallthings.email.legacy.LegacyMailRobolectricTest
import app.smallthings.email.legacy.activity.compose.RecipientMvpView.CryptoSpecialModeDisplayType
import app.smallthings.email.legacy.activity.compose.RecipientMvpView.CryptoStatusDisplayType
import app.smallthings.email.legacy.activity.compose.RecipientPresenter.CryptoMode
import app.smallthings.email.legacy.autocrypt.AutocryptDraftStateHeaderParser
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
import app.smallthings.email.legacy.view.RecipientSelectView.Recipient
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.testing.RobolectricPendingWorkRule
import org.junit.Before
import org.junit.Ignore
import org.junit.Rule
import org.junit.Test
import org.koin.test.inject
import org.mockito.ArgumentMatchers.eq
import org.mockito.Mockito.verify
import org.mockito.kotlin.any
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

class RecipientPresenterTest : LegacyMailRobolectricTest() {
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
    private val autocryptDraftStateHeaderParser: AutocryptDraftStateHeaderParser by inject()
    private lateinit var recipientPresenter: RecipientPresenter
    private val alwaysBccLoaders = mutableListOf<RecipientLoader>()

    private val noRecipientsAutocryptResult = RecipientAutocryptStatus(RecipientAutocryptStatusType.NO_RECIPIENTS, null)
    private var openPgpApiManagerCallback: OpenPgpApiManagerCallback? = null

    @Before
    fun setUp() {
        recipientPresenter = newPresenter()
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
            autocryptDraftStateHeaderParser,
            alwaysBccLoaderFactory = { _, _ -> mock<RecipientLoader>().also(alwaysBccLoaders::add) },
        )

    @Test
    @Ignore("It looks like the support version of AsyncTaskLoader handles background tasks differently")
    fun testInitFromReplyToMessage() {
        val message = mock<Message>()
        stubbing(replyToParser) {
            on { getRecipientsToReplyTo(message, account) } doReturn ReplyToAddresses(arrayOf(TO_ADDRESS))
        }

        recipientPresenter.initFromReplyToMessage(message, false)
        pendingWork.runNextTask()

        verify(recipientMvpView).addRecipients(eq(RecipientType.TO), eq(Recipient(TO_ADDRESS)))
    }

    @Test
    @Ignore("It looks like the support version of AsyncTaskLoader handles background tasks differently")
    fun testInitFromReplyToAllMessage() {
        val message = mock<Message>()
        val replyToAddresses = ReplyToAddresses(listOf(TO_ADDRESS), listOf(CC_ADDRESS))
        stubbing(replyToParser) {
            on { getRecipientsToReplyAllTo(message, account) } doReturn replyToAddresses
        }

        recipientPresenter.initFromReplyToMessage(message, true)
        pendingWork.runNextTask()
        pendingWork.runNextTask()

        verify(recipientMvpView).addRecipients(eq(RecipientType.TO), eq(Recipient(TO_ADDRESS)))
        verify(recipientMvpView).addRecipients(eq(RecipientType.CC), eq(Recipient(CC_ADDRESS)))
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
    fun lateAutomaticBccFromPriorAccountIsIgnoredWhileCurrentResultApplies() {
        val old = Address("previous@example.invalid")
        val current = Address("current@example.invalid")
        stubbing(account) { on { alwaysBcc } doReturn old.address }
        recipientPresenter.startAlwaysBccLookup()
        val oldLoader = alwaysBccLoaders.single()
        val previousCallback = lookupCallback(oldLoader)

        val nextAccount = mock<LegacyAccount> { on { alwaysBcc } doReturn current.address }
        recipientPresenter.onSwitchAccount(nextAccount)
        val currentLoader = alwaysBccLoaders.last()
        val currentCallback = lookupCallback(currentLoader)
        verify(oldLoader).cancelLoad()
        verify(oldLoader).stopLoading()
        verify(oldLoader).abandon()

        previousCallback.onLoadComplete(oldLoader, listOf(Recipient(old)))
        currentCallback.onLoadComplete(currentLoader, listOf(Recipient(current)))

        verify(recipientMvpView, never()).silentlyAddBccAddresses(Recipient(old))
        verify(recipientMvpView).silentlyAddBccAddresses(Recipient(current))
        verify(currentLoader).unregisterListener(currentCallback)
    }

    @Test
    fun lateAutomaticBccAfterRetirementIsIgnored() {
        val automatic = Address("automatic@example.invalid")
        stubbing(account) { on { alwaysBcc } doReturn automatic.address }
        recipientPresenter.startAlwaysBccLookup()
        val loader = alwaysBccLoaders.single()
        val callback = lookupCallback(loader)

        recipientPresenter.closeAlwaysBccLookup()
        callback.onLoadComplete(loader, listOf(Recipient(automatic)))

        verify(loader).unregisterListener(callback)
        verify(loader).cancelLoad()
        verify(recipientMvpView, never()).silentlyAddBccAddresses(Recipient(automatic))
    }

    @Test
    fun explicitlyRemovedAndReaddedBccRemainUserControlled() {
        val automatic = Address("automatic@example.invalid")
        val alreadyPresent = Address("explicit@example.invalid")
        stubbing(account) { on { alwaysBcc } doReturn "${automatic.address}, ${alreadyPresent.address}" }
        stubbing(recipientMvpView) { on { bccAddresses } doReturn listOf(alreadyPresent) }
        recipientPresenter.startAlwaysBccLookup()
        val loader = alwaysBccLoaders.single()

        recipientPresenter.onBccTokenRemoved(Recipient(automatic))
        lookupCallback(loader).onLoadComplete(loader, listOf(Recipient(automatic), Recipient(alreadyPresent)))
        verify(recipientMvpView, never()).silentlyAddBccAddresses(Recipient(automatic))
        verify(recipientMvpView, never()).silentlyAddBccAddresses(Recipient(alreadyPresent))

        stubbing(recipientMvpView) { on { bccAddresses } doReturn listOf(alreadyPresent, automatic) }
        recipientPresenter.onBccTokenAdded()
        recipientPresenter.onSwitchAccount(mock())

        verify(recipientMvpView, never()).silentlyRemoveBccAddresses(any())
    }

    @Test
    fun replacingAnAppliedAutomaticTokenMakesItsReplacementExplicit() {
        val automatic = Address("automatic@example.invalid")
        stubbing(account) { on { alwaysBcc } doReturn automatic.address }
        recipientPresenter.startAlwaysBccLookup()
        val loader = alwaysBccLoaders.single()
        lookupCallback(loader).onLoadComplete(loader, listOf(Recipient(automatic)))
        verify(recipientMvpView).silentlyAddBccAddresses(Recipient(automatic))

        recipientPresenter.onBccTokenRemoved(Recipient(automatic))
        stubbing(recipientMvpView) { on { bccAddresses } doReturn listOf(automatic) }
        recipientPresenter.onBccTokenAdded()
        recipientPresenter.onSwitchAccount(mock())

        verify(recipientMvpView, never()).silentlyRemoveBccAddresses(any())
    }

    @Test
    fun pendingExplicitAddressPreventsAutomaticOwnershipOfTheSameMailbox() {
        val address = Address("explicit@example.invalid")
        stubbing(account) { on { alwaysBcc } doReturn address.address }
        recipientPresenter.startAlwaysBccLookup()
        val loader = alwaysBccLoaders.single()

        recipientPresenter.initFromMailto(MailTo.parse(Uri.parse("mailto:?bcc=${address.address}")))
        lookupCallback(loader).onLoadComplete(loader, listOf(Recipient(address)))
        recipientPresenter.onSwitchAccount(mock())

        verify(recipientMvpView, never()).silentlyAddBccAddresses(Recipient(address))
        verify(recipientMvpView, never()).silentlyRemoveBccAddresses(any())
    }

    @Test
    fun explicitAddressTakesPrecedenceOverAnAlreadyAppliedAutomaticAddress() {
        val address = Address("explicit@example.invalid")
        stubbing(account) { on { alwaysBcc } doReturn address.address }
        recipientPresenter.startAlwaysBccLookup()
        val loader = alwaysBccLoaders.single()

        lookupCallback(loader).onLoadComplete(loader, listOf(Recipient(address)))
        verify(recipientMvpView).silentlyAddBccAddresses(Recipient(address))
        recipientPresenter.initFromMailto(MailTo.parse(Uri.parse("mailto:?bcc=${address.address}")))
        recipientPresenter.onSwitchAccount(mock())

        verify(recipientMvpView, never()).silentlyRemoveBccAddresses(any())
    }

    @Test
    fun restoredAutomaticBccRemainsOwnedByItsAccount() {
        val automatic = Address("automatic@example.invalid")
        stubbing(account) { on { alwaysBcc } doReturn automatic.address }
        recipientPresenter.startAlwaysBccLookup()
        val loader = alwaysBccLoaders.single()
        lookupCallback(loader).onLoadComplete(loader, listOf(Recipient(automatic)))
        val state = Bundle()
        recipientPresenter.onSaveInstanceState(state)
        recipientPresenter.closeAlwaysBccLookup()

        recipientPresenter = newPresenter()
        stubbing(recipientMvpView) { on { bccAddresses } doReturn listOf(automatic) }
        recipientPresenter.onRestoreInstanceState(state)
        recipientPresenter.startAlwaysBccLookup()
        recipientPresenter.onSwitchAccount(mock())

        verify(recipientMvpView).silentlyRemoveBccAddresses(arrayOf(automatic))
    }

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
