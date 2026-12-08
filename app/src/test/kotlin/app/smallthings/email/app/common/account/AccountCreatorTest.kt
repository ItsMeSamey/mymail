package app.smallthings.email.app.common.account

import app.smallthings.email.compat.feature.account.common.domain.entity.Account
import app.smallthings.email.compat.feature.account.common.domain.entity.AccountOptions
import app.smallthings.email.compat.feature.account.setup.AccountSetupExternalContract.AccountCreator.AccountCreatorResult
import assertk.assertThat
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isGreaterThan
import assertk.assertions.isInstanceOf
import assertk.assertions.isNull
import app.smallthings.email.legacy.CoreResourceProvider
import app.smallthings.email.legacy.backend.BackendManager
import app.smallthings.email.legacy.backend.api.Backend
import app.smallthings.email.legacy.controller.MessagingController
import app.smallthings.email.legacy.mail.AuthType
import app.smallthings.email.legacy.mail.ConnectionSecurity
import app.smallthings.email.legacy.mail.ServerSettings
import app.smallthings.email.legacy.mailstore.SpecialLocalFoldersCreator
import kotlin.test.Test
import kotlin.test.assertIs
import app.smallthings.email.legacy.logging.Log
import net.thunderbird.components.core.logging.testing.TestLogger
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import app.smallthings.email.app.common.account.data.FakeAccountProfileRepository
import app.smallthings.email.core.android.account.AccountDefaultsProvider.Companion.UNASSIGNED_ACCOUNT_NUMBER
import app.smallthings.email.core.android.account.DeletePolicy
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.fake.FakeLegacyAccountManager
import app.smallthings.email.core.common.mail.Protocols
import app.smallthings.email.core.featureflag.FeatureFlagResult
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.account.storage.profile.AvatarTypeDto
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever

class AccountCreatorTest {
    private val accountManager = FakeLegacyAccountManager()
    private val accountDefaultsProvider = DefaultAccountDefaultsProvider(
        resourceProvider = mock<CoreResourceProvider> {
            on { defaultIdentityDescription() } doReturn "Default identity"
        },
        featureFlagProvider = { FeatureFlagResult.Disabled },
    )
    private val localFoldersCreator = mock<SpecialLocalFoldersCreator>()
    private val backend = mock<Backend>()
    private val backendManager = mock<BackendManager>()

    @OptIn(ExperimentalCoroutinesApi::class)
    private val testSubject = AccountCreator(
        accountColorPicker = AccountColorPicker(
            repository = FakeAccountProfileRepository(),
            accountColors = persistentListOf(0x123456),
        ),
        localFoldersCreator = localFoldersCreator,
        accountManager = accountManager,
        context = mock(),
        messagingController = mock<MessagingController>(),
        backendManager = backendManager,
        avatarMonogramCreator = { _, _ -> "AB" },
        accountDefaultsProvider = accountDefaultsProvider,
        featureFlagProvider = { FeatureFlagResult.Disabled },
        getFolderIdsForTypeUseCase = mock(),
        setPushForFolderUseCase = mock(),
        coroutineDispatcher = UnconfinedTestDispatcher(),
        enableServices = {},
    )

    @Test
    fun `createLegacyAccount should map onboarding details and retain defaults`() = runTest {
        // Arrange
        val accountId = AccountIdFactory.create()
        val incomingServerSettings = createServerSettings("imap")
        val outgoingServerSettings = createServerSettings("smtp")
        val account = Account(
            id = accountId,
            emailAddress = "user@example.com",
            incomingServerSettings = incomingServerSettings,
            outgoingServerSettings = outgoingServerSettings,
            authorizationState = "authorization-state",
            specialFolderSettings = null,
            options = AccountOptions(
                accountName = "Personal",
                displayName = "User",
                emailSignature = "Signature",
                checkFrequencyInMinutes = 30,
                showNotification = false,
            ),
        )

        // Act
        val result = testSubject.createLegacyAccount(account)

        // Assert
        assertThat(result.id).isEqualTo(accountId)
        assertThat(result.name).isEqualTo("Personal")
        assertThat(result.email).isEqualTo("user@example.com")
        assertThat(result.profile.id).isEqualTo(accountId)
        assertThat(result.profile.name).isEqualTo("Personal")
        assertThat(result.profile.color).isEqualTo(0x123456)
        assertThat(result.profile.avatar.accountId).isEqualTo(accountId)
        assertThat(result.profile.avatar.avatarType).isEqualTo(AvatarTypeDto.MONOGRAM)
        assertThat(result.profile.avatar.avatarMonogram).isEqualTo("AB")
        assertThat(result.identities.single().description).isEqualTo("Default identity")
        assertThat(result.identities.single().name).isEqualTo("User")
        assertThat(result.identities.single().email).isEqualTo("user@example.com")
        assertThat(result.identities.single().signature).isEqualTo("Signature")
        assertThat(result.identities.single().signatureUse).isEqualTo(true)
        assertThat(result.incomingServerSettings.type).isEqualTo("imap")
        assertThat(result.outgoingServerSettings).isEqualTo(outgoingServerSettings)
        assertThat(result.oAuthState).isEqualTo("authorization-state")
        assertThat(result.automaticCheckIntervalMinutes).isEqualTo(30)
        assertThat(result.displayCount).isEqualTo(0)
        assertThat(result.isNotifyNewMail).isFalse()
        assertThat(result.accountNumber).isEqualTo(UNASSIGNED_ACCOUNT_NUMBER)
        assertThat(result.deletePolicy).isEqualTo(DeletePolicy.ON_DELETE)
        assertThat(result.isFinishedSetup).isFalse()
    }

    @Test
    fun `createLegacyAccount should not use the sender name when the account name is empty`() = runTest {
        // Arrange
        val account = Account(
            id = AccountIdFactory.create(),
            emailAddress = "user@example.com",
            incomingServerSettings = createServerSettings("imap"),
            outgoingServerSettings = createServerSettings("smtp"),
            authorizationState = null,
            specialFolderSettings = null,
            options = AccountOptions(
                accountName = "",
                displayName = "User",
                emailSignature = null,
                checkFrequencyInMinutes = 30,
                showNotification = true,
            ),
        )

        // Act
        val result = testSubject.createLegacyAccount(account)

        // Assert
        assertThat(result.name).isNull()
        assertThat(result.profile.name).isEmpty()
        assertThat(result.identities.single().name).isEqualTo("User")
    }

    @Test
    fun `initial folder refresh retains folder IDs assigned by the backend`() = runTest {
        // Arrange
        val accountId = AccountIdFactory.create()
        val initialAccount = testSubject.createLegacyAccount(
            Account(
                id = accountId,
                emailAddress = "user@example.com",
                incomingServerSettings = createServerSettings("imap"),
                outgoingServerSettings = createServerSettings("smtp"),
                authorizationState = null,
                specialFolderSettings = null,
                options = AccountOptions(
                    accountName = "Personal",
                    displayName = "User",
                    emailSignature = null,
                    checkFrequencyInMinutes = 30,
                    showNotification = true,
                ),
            ),
        )
        accountManager.createSync(initialAccount)
        whenever(backendManager.getBackend(accountId)).thenReturn(backend)
        whenever(backend.refreshFolderList()).doAnswer {
            accountManager.updateSync(accountId) { it.copy(inboxFolderId = 42L, sentFolderId = 43L) }
            "/"
        }

        // Act
        testSubject.refreshInitialFolderList(accountId)

        // Assert
        val savedAccount = requireNotNull(accountManager.findById(accountId))
        assertThat(savedAccount.inboxFolderId).isEqualTo(42L)
        assertThat(savedAccount.sentFolderId).isEqualTo(43L)
        assertThat(savedAccount.lastFolderListRefreshTime).isGreaterThan(0L)
    }

    @Test
    fun `setup persists the canonical delete policy for each supported incoming protocol`() = runTest {
        whenever(localFoldersCreator.prepareNewAccount(any())).thenAnswer {
            it.getArgument<LegacyAccount>(0).also { prepared ->
                assertThat(prepared.deletePolicy).isEqualTo(DeletePolicy.ON_DELETE)
            }
        }

        for (protocol in listOf(Protocols.IMAP, Protocols.POP3, "demo")) {
            val account = setupAccount(protocol)
            whenever(backendManager.getBackend(account.id)).thenReturn(backend)

            assertThat(testSubject.createAccount(account)).isEqualTo(AccountCreatorResult.Success(account.id))
            val saved = requireNotNull(accountManager.findById(account.id))
            assertThat(saved.incomingServerSettings.type).isEqualTo(protocol)
            assertThat(saved.deletePolicy).isEqualTo(DeletePolicy.ON_DELETE)
        }
    }

    @Test
    fun `setup rejects unsupported incoming protocols before preparing folders or persisting an account`() = runTest {
        for (protocol in listOf(Protocols.SMTP, "unsupported")) {
            val account = setupAccount(protocol)

            val failure = runCatching { testSubject.createAccount(account) }.exceptionOrNull()

            assertThat(failure).isInstanceOf<AssertionError>()
            assertThat(failure?.message).isEqualTo("Unhandled case: $protocol")
            assertThat(accountManager.findById(account.id)).isNull()
        }
        verifyNoInteractions(localFoldersCreator, backendManager)
    }

    @Test
    fun `local folder failure does not publish unfinished account and setup can retry`() = runTest {
        ensureLogger()
        val firstAttempt = setupAccount()
        whenever(localFoldersCreator.prepareNewAccount(any()))
            .thenThrow(IllegalStateException("Synthetic DB failure"))
            .thenAnswer { it.getArgument<LegacyAccount>(0) }

        assertIs<AccountCreatorResult.Error>(testSubject.createAccount(firstAttempt))
        assertThat(accountManager.findById(firstAttempt.id)).isNull()

        val retry = setupAccount()
        whenever(backendManager.getBackend(retry.id)).thenReturn(backend)
        assertThat(testSubject.createAccount(retry)).isEqualTo(AccountCreatorResult.Success(retry.id))
        assertThat(requireNotNull(accountManager.findById(retry.id)).isFinishedSetup).isEqualTo(true)
        assertThat(accountManager.findById(firstAttempt.id)).isNull()
    }

    @Test
    fun `folder refresh failure returns success for the durable configured account`() = runTest {
        ensureLogger()
        val account = setupAccount()
        whenever(localFoldersCreator.prepareNewAccount(any())).thenAnswer {
            assertThat(accountManager.findById(account.id)).isNull()
            it.getArgument<LegacyAccount>(0).copy(sentFolderId = 43L)
        }
        whenever(backendManager.getBackend(account.id)).thenReturn(backend)
        whenever(backend.refreshFolderList()).thenAnswer {
            val persisted = requireNotNull(accountManager.findById(account.id))
            assertThat(persisted.isFinishedSetup).isEqualTo(true)
            assertThat(persisted.sentFolderId).isEqualTo(43L)
            error("Synthetic folder refresh failure")
        }

        assertThat(testSubject.createAccount(account)).isEqualTo(AccountCreatorResult.Success(account.id))
        verify(backend).refreshFolderList()
        assertThat(requireNotNull(accountManager.findById(account.id)).sentFolderId).isEqualTo(43L)
    }

    private fun setupAccount(incomingProtocol: String = Protocols.IMAP) = Account(
        id = AccountIdFactory.create(),
        emailAddress = "setup@example.invalid",
        incomingServerSettings = createServerSettings(incomingProtocol),
        outgoingServerSettings = createServerSettings("smtp"),
        authorizationState = null,
        specialFolderSettings = null,
        options = AccountOptions(
            accountName = "Fixture",
            displayName = "Fixture",
            emailSignature = null,
            checkFrequencyInMinutes = 30,
            showNotification = false,
        ),
    )

    private fun ensureLogger() {
        try {
            Log.logger
        } catch (_: UninitializedPropertyAccessException) {
            Log.logger = TestLogger()
        }
    }

    private fun createServerSettings(type: String) = ServerSettings(
        type = type,
        host = "example.com",
        port = 993,
        connectionSecurity = ConnectionSecurity.SSL_TLS_REQUIRED,
        authenticationType = AuthType.PLAIN,
        username = "user",
        password = "password",
        clientCertificateAlias = null,
    )
}
