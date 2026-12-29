package app.smallthingz.bettermail

import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MailAccountPreferencesTest {
    @Test fun manualAndAutomaticRefreshStayIndependentAcrossReconfiguration() {
        val schedule = MailRefreshSchedule()
        val a = "a" to "user"
        val b = "b" to "user"
        val c = "c" to "user"
        schedule.configure(mapOf(a to 1, b to 5, c to 0))
        assertEquals(setOf(a, b), schedule.due(0))
        schedule.checked(a, 100)
        schedule.checked(b, 100)
        assertTrue(schedule.due(60_099).isEmpty())
        assertEquals(setOf(a), schedule.due(60_100))
        schedule.configure(mapOf(b to 5, c to 0, a to 0))
        assertTrue(schedule.due(300_099).isEmpty())
        assertEquals(setOf(b), schedule.due(300_100))
    }

    @Test fun profilesAndRefreshFollowTheAccountAndForgetRestoresDefaults() {
        val app = RuntimeEnvironment.getApplication()
        val account = MailAccountPreferences(app, "imap.example", "User")
        val same = MailAccountPreferences(app, "IMAP.EXAMPLE", "User")
        val other = MailAccountPreferences(app, "other.example", "User")
        assertEquals(15, account.refreshMinutes)
        account.refreshMinutes = 0
        account.setProfile(initials = "AB")
        assertEquals(0, same.refreshMinutes)
        assertEquals("AB", same.monogram)
        assertNull(other.monogram)
        assertEquals(15, other.refreshMinutes)
        same.setProfile(thumbnail = "image")
        assertNull(account.monogram)
        assertEquals("image", account.photo)
        same.clear()
        assertNull(account.photo)
        assertEquals(15, account.refreshMinutes)
    }
}
