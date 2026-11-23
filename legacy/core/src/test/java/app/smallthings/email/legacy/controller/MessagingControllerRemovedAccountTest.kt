package app.smallthings.email.legacy.controller

import assertk.assertThat
import assertk.assertions.isFalse
import app.smallthings.email.legacy.LegacyMailRobolectricTest
import app.smallthings.email.legacy.backend.BackendManager
import net.thunderbird.components.core.logging.testing.TestLogger
import app.smallthings.email.core.android.account.fake.FakeLegacyAccountManager
import app.smallthings.email.core.featureflag.FeatureFlagResult
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.notification.testing.fake.FakeNotificationManager
import app.smallthings.email.legacy.core.StubLocalDeleteOperationDecider
import app.smallthings.email.legacy.core.mailstore.folder.FakeLocalMessageUidPrefixProvider
import app.smallthings.email.legacy.core.mailstore.folder.FakeOutboxFolderManager
import org.junit.After
import org.junit.Test
import org.mockito.kotlin.mock
import org.robolectric.RuntimeEnvironment

class MessagingControllerRemovedAccountTest : LegacyMailRobolectricTest() {
    private val removedAccountId = AccountIdFactory.create()
    private val accountManager = FakeLegacyAccountManager()

    private val testSubject = MessagingController(
        RuntimeEnvironment.getApplication(),
        mock(),
        mock(),
        mock(),
        BackendManager(backendFactories = emptyMap(), accountManager = accountManager),
        mock(),
        mock(),
        StubLocalDeleteOperationDecider(),
        FakeLocalMessageUidPrefixProvider(),
        emptyList(),
        { FeatureFlagResult.Disabled },
        TestLogger(),
        TestLogger(),
        FakeNotificationManager(
            emitOnSend = { error("Unexpected notification") },
            emitOnDismissNotification = { error("Unexpected notification dismissal") },
            emitOnDismissId = { error("Unexpected notification dismissal") },
        ),
        FakeOutboxFolderManager(OUTBOX_FOLDER_ID),
        accountManager,
    )

    @After
    fun tearDown() {
        testSubject.stop()
    }

    @Test
    fun `capability checks should return false for a removed account`() {
        assertThat(testSubject.isMoveCapable(removedAccountId)).isFalse()
        assertThat(testSubject.isCopyCapable(removedAccountId)).isFalse()
        assertThat(testSubject.isPushCapable(removedAccountId)).isFalse()
        assertThat(testSubject.supportsExpunge(removedAccountId)).isFalse()
    }

    private companion object {
        const val OUTBOX_FOLDER_ID = 1L
    }
}
