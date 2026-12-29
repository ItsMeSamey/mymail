package app.smallthingz.bettermail

import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MailPreferenceSyncTest {
    @Test fun firstReadThenIndependentEditsAndInvalidRemoteValue() {
        val app = RuntimeEnvironment.getApplication()
        val account = MailAccountPreferences(app, "IMAP.EXAMPLE", "User")
        val key = "refresh.${account.id}"
        val remote = mutableMapOf("theme" to "2", key to "15", "names" to "false")
        val local = app.getSharedPreferences("appearance", 0)
        local.edit().putInt("theme", 1).putInt("font", 110).apply()
        fun sync() = syncMailPreferences(app, "fixture", listOf("imap.example" to "User"), remote::get) { k,v -> remote[k] = v }
        assertTrue(sync())
        assertEquals(2, local.getInt("theme", 0))
        assertEquals(0, local.getInt("names", 1))
        assertEquals(15, account.refreshMinutes)
        assertEquals("110", remote["textSize"])
        account.refreshMinutes = 0
        remote["textSize"] = "140"
        remote["theme"] = "9"
        assertTrue(sync())
        assertEquals("0", remote[key])
        assertEquals(140, local.getInt("font", 0))
        assertEquals(2, local.getInt("theme", 0))
        assertFalse(sync())
    }
    @Test fun folderVisibilityMergesOfflineEdits() {
        val app = RuntimeEnvironment.getApplication()
        val account = MailAccountPreferences(app, "example.org", "A")
        val key = "folders.${account.id}"
        val first = "a".repeat(64)
        val second = "b".repeat(64)
        val third = "c".repeat(64)
        val remote = mutableMapOf(key to org.json.JSONArray(listOf(first)).toString(), "lines" to "3")
        fun sync() = syncMailPreferences(app, "diverged", listOf("example.org" to "A"), remote::get) { k,v -> remote[k] = v }
        assertTrue(sync())
        assertEquals(setOf(first), account.hiddenFolders)
        account.hiddenFolders = setOf(second)
        remote[key] = org.json.JSONArray(listOf(first, third)).toString()
        assertTrue(sync())
        assertEquals(setOf(second, third), account.hiddenFolders)
        assertEquals(org.json.JSONArray(listOf(second,third)).toString(), remote[key])
        remote[key] = "[\"bad\"]"
        assertFalse(sync())
        assertEquals(setOf(second,third), account.hiddenFolders)
    }
}
