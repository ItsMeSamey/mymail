package app.smallthings.email.legacy.notification

import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.common.mail.Flag
import app.smallthings.email.core.preference.GeneralSettingsManager
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.legacy.mail.Address
import app.smallthings.email.legacy.logging.Log
import app.smallthings.email.legacy.mailstore.LocalFolder
import app.smallthings.email.legacy.mailstore.LocalMessage
import net.thunderbird.components.core.logging.testing.TestLogger
import org.junit.Before
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.verifyNoInteractions

class LegacyMailNotificationStrategyTest {
    private val accountId = AccountIdFactory.create()
    private val account = mock<LegacyAccount> {
        on { isNotifyNewMail } doReturn true
        on { isNotifySelfNewMail } doReturn true
    }
    private val accountManager = mock<LegacyAccountManager> {
        on { findById(accountId) } doReturn account
    }
    private val generalSettings = mock<GeneralSettingsManager> {
        on { getConfig() } doAnswer { error("Legacy quiet periods must not control notification eligibility") }
    }
    private val strategy = LegacyMailNotificationStrategy(generalSettings, accountManager)

    @Before
    fun setUp() {
        Log.logger = TestLogger()
    }

    @Test
    fun `eligible mail reaches Android without consulting a custom quiet period`() {
        assertTrue(strategy.shouldNotifyForMessage(accountId, folder(), message(), isOldMessage = false))
        verifyNoInteractions(generalSettings)
    }

    @Test
    fun `folder notification choice and read status still suppress ineligible mail`() {
        assertFalse(strategy.shouldNotifyForMessage(accountId, folder(enabled = false), message(), false))
        assertFalse(strategy.shouldNotifyForMessage(accountId, folder(), message(read = true), false))
        verifyNoInteractions(generalSettings)
    }

    @Test
    fun `new unread chat mail from an unknown sender uses the ordinary notification policy`() {
        val chat = mock<LocalMessage> {
            on { getHeader("Chat-Version") } doReturn arrayOf("1.0")
            on { from } doReturn arrayOf(Address("unknown@example.invalid"))
        }

        assertTrue(strategy.shouldNotifyForMessage(accountId, folder(), chat, isOldMessage = false))
        assertFalse(strategy.shouldNotifyForMessage(accountId, folder(), chat, isOldMessage = true))
    }

    private fun folder(enabled: Boolean = true): LocalFolder = mock {
        on { isVisible } doReturn true
        on { isNotificationsEnabled } doReturn enabled
    }

    private fun message(read: Boolean = false): LocalMessage = mock {
        on { isSet(Flag.SEEN) } doReturn read
    }
}
