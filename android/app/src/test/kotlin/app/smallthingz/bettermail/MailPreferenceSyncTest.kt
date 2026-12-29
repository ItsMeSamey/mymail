package app.smallthingz.bettermail

import org.junit.Assert.*
import org.json.JSONObject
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
    @Test fun accountRefreshAllowsCustomMinutesAndDailyMaximum() {
        val app = RuntimeEnvironment.getApplication()
        val account = MailAccountPreferences(app, "mail.invalid", "Test")
        val key = "refresh.${account.id}"
        val remote = mutableMapOf(key to "1440")
        fun sync() = syncMailPreferences(app, "refresh-test", listOf("mail.invalid" to "Test"), remote::get) { k,v -> remote[k] = v }
        assertTrue(sync())
        assertEquals(1440, account.refreshMinutes)
        account.refreshMinutes = 47
        sync()
        assertEquals("47", remote[key])
        remote[key] = "1441"
        assertFalse(sync())
        assertEquals(47, account.refreshMinutes)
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

    @Test fun inFlightChangesToFoldersAndPageOrderSurviveTheNextSync() {
        val app = RuntimeEnvironment.getApplication()
        val account = MailAccountPreferences(app, "mail.invalid", "A")
        val appearance = app.getSharedPreferences("appearance", 0)
        val key = "folders.${account.id}"
        val one = "1".repeat(64)
        val two = "2".repeat(64)
        val three = "3".repeat(64)
        val four = "4".repeat(64)
        fun ids(vararg values: String) = org.json.JSONArray(values.toList()).toString()
        val remote = mutableMapOf(key to ids(one))
        var race = false
        fun sync() = syncMailPreferences(app, "overlap", listOf("mail.invalid" to "A"), read = {
            val value = remote[it]
            if (race && it == key) remote[key] = ids(one, three)
            value
        }) { name, value ->
            remote[name] = value
            if (race && name == key) {
                account.hiddenFolders = setOf(two, four)
                appearance.edit().putInt("pageOrder", 4).apply()
            }
        }
        sync()
        account.hiddenFolders = setOf(two)
        remote["pageOrder"] = "1"
        race = true
        sync()
        assertEquals(ids(two, three), remote[key])
        assertEquals(setOf(two, four), account.hiddenFolders)
        assertEquals(4, appearance.getInt("pageOrder", 0))
        race = false
        assertTrue(sync())
        assertEquals(setOf(two, three, four), account.hiddenFolders)
        assertEquals(ids(two, three, four), remote[key])
        assertEquals("4", remote["pageOrder"])
        assertFalse(sync())
    }

    @Test fun syncOnlyPublishesSupportedAccountPreferences() {
        val app = RuntimeEnvironment.getApplication()
        val account = MailAccountPreferences(app, "example.invalid", "A")
        account.setProfile("AB")
        account.refreshMinutes = 47
        val keys = mutableSetOf<String>()
        syncMailPreferences(app, "scope", listOf("example.invalid" to "A", "maildir" to "local"),
            read = { keys += it; null }) { key, _ -> keys += key }
        assertEquals(setOf("names", "theme", "textSize", "lines", "pageOrder", "swipeLeft", "swipeRight",
            "refresh.${account.id}", "folders.${account.id}", "label.${account.id}", "avatar.${account.id}"), keys)
    }

    @Test fun labelsAndAvatarsStayAbsentUntilChosenAndSyncExplicitClears() {
        val app = RuntimeEnvironment.getApplication()
        val account = MailAccountPreferences(app, "mail.invalid", "A")
        val label = "label.${account.id}"
        val avatar = "avatar.${account.id}"
        val remote = mutableMapOf<String, String>()
        fun sync() = syncMailPreferences(app, "profile", listOf("mail.invalid" to "A"), remote::get) { k,v -> remote[k] = v }
        assertFalse(sync())
        assertFalse(remote.containsKey(label) || remote.containsKey(avatar))
        remote[label] = JSONObject.quote("Lab \"北\"")
        remote[avatar] = JSONObject.quote("initials:🐈A")
        assertTrue(sync())
        assertEquals("Lab \"北\"", account.label)
        assertEquals("🐈A", account.monogram)
        account.label = ""
        account.setProfile()
        assertFalse(sync())
        assertEquals(JSONObject.quote(""), remote[label])
        assertEquals(JSONObject.quote(""), remote[avatar])
        remote[label] = JSONObject.quote("x".repeat(61))
        remote[avatar] = JSONObject.quote("initials:🐈XY")
        assertFalse(sync())
        assertEquals("", account.label)
        assertNull(account.monogram)
        remote[label] = JSONObject.quote("a\nb")
        remote[avatar] = JSONObject.quote("jpeg:YWJj")
        assertFalse(sync())
        assertEquals("", account.label)
        assertNull(account.photo)
        account.clear()
        assertNull(account.avatar)
        assertNull(account.label)
    }

    @Test fun firstContactAndInFlightWritesKeepNewerProfileEdits() {
        val app = RuntimeEnvironment.getApplication()
        val account = MailAccountPreferences(app, "mail.invalid", "A")
        val label = "label.${account.id}"
        val avatar = "avatar.${account.id}"
        val remote = mutableMapOf(label to JSONObject.quote("Remote"), avatar to JSONObject.quote("initials:AB"))
        var edit = true
        fun sync() = syncMailPreferences(app, "profile-edits", listOf("mail.invalid" to "A"), read = {
            if (edit && it == "theme") account.label = "Local"
            remote[it]
        }) { k,v ->
            remote[k] = v
            if (edit && k == avatar) account.setProfile("CD")
        }
        assertTrue(sync())
        assertEquals("Local", account.label)
        assertEquals("AB", account.monogram)
        account.setProfile("EF")
        assertFalse(sync())
        assertEquals("CD", account.monogram)
        edit = false
        assertFalse(sync())
        assertEquals(JSONObject.quote("Local"), remote[label])
        assertEquals(JSONObject.quote("initials:CD"), remote[avatar])
    }
    @Test @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun onlyCompleteBoundedJpegThumbnailsAreAdmitted() {
        val app = RuntimeEnvironment.getApplication()
        val account = MailAccountPreferences(app, "mail.invalid", "A")
        val key = "avatar.${account.id}"
        val remote = mutableMapOf<String, String>()
        fun sync() = syncMailPreferences(app, "profile-photo", listOf("mail.invalid" to "A"), remote::get) { k,v -> remote[k] = v }
        fun image(width: Int, type: android.graphics.Bitmap.CompressFormat): String {
            val bitmap = android.graphics.Bitmap.createBitmap(width, 144, android.graphics.Bitmap.Config.ARGB_8888)
            val out = java.io.ByteArrayOutputStream()
            assertTrue(bitmap.compress(type, 88, out))
            bitmap.recycle()
            return android.util.Base64.encodeToString(out.toByteArray(), android.util.Base64.NO_WRAP)
        }
        val good = image(144, android.graphics.Bitmap.CompressFormat.JPEG)
        remote[key] = JSONObject.quote("jpeg:$good")
        assertTrue(sync())
        assertEquals(good, account.photo)
        for (invalid in listOf(image(145, android.graphics.Bitmap.CompressFormat.JPEG),
            image(144, android.graphics.Bitmap.CompressFormat.PNG), good.dropLast(4), "A".repeat(32000), "%%%")) {
            remote[key] = JSONObject.quote("jpeg:$invalid")
            assertFalse(sync())
            assertEquals(good, account.photo)
        }
        remote[key] = JSONObject.quote("")
        assertTrue(sync())
        assertNull(account.photo)
    }
}
