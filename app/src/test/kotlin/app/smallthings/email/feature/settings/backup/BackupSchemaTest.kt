package app.smallthings.email.legacy.preferences

import app.smallthings.email.legacy.LegacyMailRobolectricTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupSchemaTest : LegacyMailRobolectricTest() {
    @Test
    fun selectedDefaultsMatchTheDeclaredFloorAcrossEveryVersion() {
        val scopes: List<SettingsDescriptions> = listOf(
            GeneralSettingsDescriptions.SETTINGS, AccountSettingsDescriptions.SETTINGS,
            FolderSettingsDescriptions.SETTINGS, IdentitySettingsDescriptions.SETTINGS,
            ServerSettingsDescriptions.SETTINGS,
        )
        assertEquals(listOf(88, 75, 10, 4, 7), scopes.map { it.size })
        for (scope in scopes) {
            for (version in 1..Settings.VERSION + 1) {
                val expected = mutableMapOf<String, Any?>()
                for ((name, history) in scope) {
                    val live = history.floorEntry(version)?.value ?: continue
                    expected[name] = live.getDefaultValue()
                }
                assertEquals(expected, Settings.validate(version, scope, emptyMap(), true))
            }
        }
    }

    @Test
    fun typedStorageAndBackupTextStayDistinct() {
        fun account(version: Int, key: String, value: String) =
            AccountSettingsDescriptions.validate(version, mapOf(key to value), false)
        fun general(key: String, value: String) =
            GeneralSettingsDescriptions.validate(Settings.VERSION, mapOf(key to value))
        assertEquals(true, account(7, "markMessageAsReadOnView", "false")["markMessageAsReadOnView"])
        assertTrue(account(7, "markMessageAsReadOnView", "FALSE").isEmpty())
        assertEquals(24, account(73, "idleRefreshMinutes", "+24")["idleRefreshMinutes"])
        assertTrue(account(74, "idleRefreshMinutes", "+24").isEmpty())
        assertEquals(2, account(119, "deletePolicy", "DELETE")["deletePolicy"])
        assertTrue(account(119, "deletePolicy", "ON_DELETE").isEmpty())
        assertEquals(0xff00ff00.toInt(), general("registeredNameColor", "!00ff00")["registeredNameColor"])
        assertEquals(6, general("messageListPreviewLines", "６")["messageListPreviewLines"])
        assertTrue(general("renderedMessageCacheSizeMiB", "65").isEmpty())
        assertEquals("reply,spam", general("messageActionsOrder", " reply,\tspam ")["messageActionsOrder"])
        val identity = IdentitySettingsDescriptions.validate(119, mapOf("replyTo" to ""), false)
        assertTrue(identity.containsKey("replyTo"))
        assertEquals(null, identity["replyTo"])
        assertFalse(identity.containsKey("signature"))
    }

    @Test
    fun oldServerChoicesRetainTheirVersionSpecificFallbacks() {
        fun read(version: Int, key: String, raw: String) =
            Settings.validate(version, ServerSettingsDescriptions.SETTINGS, mapOf(key to raw), false)
        val security = ServerSettingsDescriptions.CONNECTION_SECURITY
        val auth = ServerSettingsDescriptions.AUTHENTICATION_TYPE
        assertEquals("SSL_TLS_REQUIRED", read(91, security, "invalid")[security])
        assertTrue(read(92, security, "invalid").isEmpty())
        assertEquals("LOGIN", read(93, auth, "LOGIN")[auth])
        assertTrue(read(94, auth, "LOGIN").isEmpty())
        assertTrue(read(94, auth, "NONE").isEmpty())
        assertEquals("NONE", read(95, auth, "NONE")[auth])
    }
}
