package app.smallthings.email.legacy.preferences

import app.smallthings.email.core.android.account.FolderMode
import app.smallthings.email.core.preference.AppTheme
import app.smallthings.email.core.preference.SubTheme
import app.smallthings.email.legacy.notification.NotificationLightDecoder
import app.smallthings.email.legacy.preferences.legacy.FolderClass
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class BackupPolicyTest {
    @Test
    fun nativeFolderAndThemeWireMatchesTypedEnums() {
        assertEquals(listOf("NO_CLASS", "INHERITED", "FIRST_CLASS", "SECOND_CLASS"), FolderClass.entries.map { it.name })
        assertEquals(
            listOf("NONE", "ALL", "FIRST_CLASS", "FIRST_AND_SECOND_CLASS", "NOT_SECOND_CLASS"),
            FolderMode.entries.map { it.name },
        )
        assertEquals(listOf("LIGHT", "DARK", "FOLLOW_SYSTEM"), AppTheme.entries.map { it.name })
        val map = mutableMapOf<String, Any?>("theme" to AppTheme.DARK, "messageViewTheme" to AppTheme.DARK)
        BackupEdits.bind(24).upgrade(map)
        assertEquals(SubTheme.USE_GLOBAL, map["messageViewTheme"])
        map["messageViewTheme"] = AppTheme.LIGHT
        BackupEdits.bind(24).upgrade(map)
        assertEquals(SubTheme.LIGHT, map["messageViewTheme"])
    }

    @Test
    fun typedReadFailureStopsTheSequenceAtTheOldBoundary() {
        val map = mutableMapOf<String, Any?>(
            "archiveFolderName" to "-NONE-",
            "autoExpandFolderName" to 42,
            "draftsFolderName" to "-NONE-",
        )
        assertFailsWith<ClassCastException> { BackupEdits.bind(53).upgrade(map) }
        assertTrue(map.containsKey("archiveFolderName"))
        assertEquals(null, map["archiveFolderName"])
        assertEquals("-NONE-", map["draftsFolderName"])
        assertFailsWith<NullPointerException> { BackupEdits.bind(74).upgrade(map) }
        BackupEdits.bind(91).upgrade(map)
        assertTrue(map.containsKey("sendClientInfo"))
        assertEquals(null, map["sendClientInfo"])
    }

    @Test
    fun primitiveAndPlatformBindingsKeepTheirOriginalTypes() {
        val map = mutableMapOf<String, Any?>(
            "led" to true, "ledColor" to -65536, "chipColor" to 0xff0000,
            "registeredNameColor" to 0xff00008f.toInt(), "fontSizeMessageViewContent" to 2,
        )
        BackupEdits.bind(80, NotificationLightDecoder()).upgrade(map)
        assertEquals("AccountColor", map["notificationLight"])
        BackupEdits.bind(79).upgrade(map)
        assertEquals(0xff1093f5.toInt(), map["registeredNameColor"])
        BackupEdits.bind(31).upgrade(map)
        assertEquals(75, map["fontSizeMessageViewContentPercent"])
        BackupEdits.bind(81).upgrade(map)
        assertEquals(false, map["useCompression"])
        BackupEdits.bind(54).upgrade(map)
        assertEquals("MANUAL", map["spamFolderSelection"])
        BackupEdits.bind(89).upgrade(map)
        assertEquals("ShowPreviousMessage", map["messageViewPostDeleteAction"])
    }

    @Test
    fun selectionKeepsDuplicateFileRowsAndNeverWidensARequest() {
        val rows = intArrayOf(4, 0, 0, 2, 3, -1, 3, 0, 0, -1)
        assertEquals(listOf(-1, 2, 0, 1, 3), BackupPolicy.project(1, 1, rows).toList())
        assertEquals(listOf(0, 0), BackupPolicy.project(1, 2, intArrayOf(1, 0)).toList())
        assertFalse("enableDebugLogging" in BackupPolicy.debug)
        assertEquals("false", BackupPolicy.release["enableDebugLogging"])
        assertEquals("", BackupPolicy.release["language"])
        assertEquals("role", BackupPolicy.accounts["autoExpandFolderName"])
        assertEquals("retired", BackupPolicy.folders["integrate"])
        assertEquals(1, Settings.promptsV1(2, 1, 7))
        assertEquals(6, Settings.promptsV1(0, 0, 7))
    }
}
