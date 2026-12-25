package app.smallthings.email.legacy.preferences.upgrader

import app.smallthings.email.core.android.account.FolderMode
import app.smallthings.email.core.android.account.MessageFormat
import app.smallthings.email.core.preference.AnimationPreference
import app.smallthings.email.feature.account.storage.LegacyAccountStorageHandler
import app.smallthings.email.feature.account.storage.LegacyAccountStorageHandler.Companion.INCOMING_SERVER_SETTINGS_KEY
import app.smallthings.email.feature.account.storage.serializer.ServerSettingsDtoSerializer
import app.smallthings.email.feature.mail.folder.api.FOLDER_DEFAULT_PATH_DELIMITER
import app.smallthings.email.feature.mail.folder.api.FolderPathDelimiter
import app.smallthings.email.legacy.preferences.BackupEdits
import app.smallthings.email.legacy.preferences.BackupPolicy
import app.smallthings.email.legacy.preferences.InternalSettingsMap
import app.smallthings.email.legacy.preferences.ValidatedSettings
import app.smallthings.email.legacy.preferences.legacy.FolderClass
import assertk.assertThat
import assertk.assertions.containsExactlyInAnyOrder
import assertk.assertions.doesNotContainKey
import assertk.assertions.isEqualTo
import assertk.assertions.isNull
import kotlin.test.Test

class AccountSettingsUpgraderTo106Test {
    @Test
    fun `should set default folderPathDelimiter when incoming server settings are null`() {
        // Arrange
        val settings = createSettingsMap(incomingServerSettings = null).toMutableMap()
        val testSubject = createTestSubject()
        val expected = createSettingsMap(
            incomingServerSettings = null,
            folderPathDelimiter = FOLDER_DEFAULT_PATH_DELIMITER,
        )
        // Act
        testSubject.upgrade(settings)

        // Assert
        assertThat(settings).isEqualTo(expected)
    }

    @Test
    fun `should set default folderPathDelimiter when incoming server settings path prefix is null`() {
        // Arrange
        val settings = createSettingsMap(incomingServerSettingsPathPrefix = null).toMutableMap()
        val testSubject = createTestSubject()
        val expected = createSettingsMap(
            incomingServerSettingsPathPrefix = null,
            folderPathDelimiter = FOLDER_DEFAULT_PATH_DELIMITER,
        )

        // Act
        testSubject.upgrade(settings)

        // Assert
        assertThat(settings).isEqualTo(expected)
    }

    @Test
    fun `should set default folderPathDelimiter when incoming server settings path prefix is empty`() {
        // Arrange
        val settings = createSettingsMap(incomingServerSettingsPathPrefix = "\"\"").toMutableMap()
        val testSubject = createTestSubject()
        val expected = createSettingsMap(
            incomingServerSettingsPathPrefix = "\"\"",
            folderPathDelimiter = FOLDER_DEFAULT_PATH_DELIMITER,
        )

        // Act
        testSubject.upgrade(settings)

        // Assert
        assertThat(settings).isEqualTo(expected)
    }

    @Test
    fun `should set folderPathDelimiter when incoming server settings path prefix is set`() {
        // Arrange
        val settings = createSettingsMap(incomingServerSettingsPathPrefix = "\".\"").toMutableMap()
        val testSubject = createTestSubject()
        val expected = createSettingsMap(
            incomingServerSettingsPathPrefix = "\".\"",
            folderPathDelimiter = ".",
        )

        // Act
        testSubject.upgrade(settings)

        // Assert
        assertThat(settings).isEqualTo(expected)
    }

    private fun createTestSubject() = BackupEdits.bind(
        106,
        serializer = ServerSettingsDtoSerializer(),
    )

    private fun createSettingsMap(
        incomingServerSettingsPathPrefix: String? = null,
        incomingServerSettings: String? =
            """{
            |  "type":"imap","host":"host","port":993,"connectionSecurity":"SSL_TLS_REQUIRED",
            |  "authenticationType":"PLAIN","username":"user","password":"pwd","clientCertificateAlias":null,
            |  "autoDetectNamespace":"true","pathPrefix":$incomingServerSettingsPathPrefix
            |}
            """.trimMargin(),
        folderPathDelimiter: FolderPathDelimiter? = null,
    ): Map<String, Any?> = buildMap {
        incomingServerSettings?.let {
            put(INCOMING_SERVER_SETTINGS_KEY, incomingServerSettings)
        }
        folderPathDelimiter?.let { put(LegacyAccountStorageHandler.FOLDER_PATH_DELIMITER_KEY, it) }
    }
}

class AccountSettingsUpgraderTo107Test {

    @Test
    fun `should set automaticCheckIntervalMinutes when missing`() {
        val settings = mutableMapOf<String, Any?>()

        BackupEdits.bind(107).upgrade(settings)

        assertThat(settings[AUTOMATIC_CHECK_INTERVAL_MINUTES_KEY]).isEqualTo(NEW_CHECK_INTERVAL_MINUTES)
    }

    @Test
    fun `should change automaticCheckIntervalMinutes from old default to new default value`() {
        val settings = mutableMapOf<String, Any?>(
            AUTOMATIC_CHECK_INTERVAL_MINUTES_KEY to OLD_DEFAULT_CHECK_INTERVAL_MINUTES,
        )

        BackupEdits.bind(107).upgrade(settings)

        assertThat(settings[AUTOMATIC_CHECK_INTERVAL_MINUTES_KEY]).isEqualTo(NEW_CHECK_INTERVAL_MINUTES)
    }

    @Test
    fun `should keep custom automaticCheckIntervalMinutes for all allowed values`() {
        val customValues = listOf(-1, 15, 30, 120, 180, 360, 720, 1440)

        customValues.forEach { value ->
            val settings = mutableMapOf<String, Any?>(AUTOMATIC_CHECK_INTERVAL_MINUTES_KEY to value)

            BackupEdits.bind(107).upgrade(settings)

            assertThat(settings[AUTOMATIC_CHECK_INTERVAL_MINUTES_KEY]).isEqualTo(value)
        }
    }

    private companion object {
        const val AUTOMATIC_CHECK_INTERVAL_MINUTES_KEY = "automaticCheckIntervalMinutes"
        const val OLD_DEFAULT_CHECK_INTERVAL_MINUTES = 60
        const val NEW_CHECK_INTERVAL_MINUTES = 15
    }
}

class AccountSettingsUpgraderTo112Test {

    @Test
    fun `should migrate messageFormatAuto true to messageFormat AUTO and remove messageFormatAuto`() {
        val settings = mutableMapOf<String, Any?>(
            "messageFormatAuto" to true,
            "messageFormat" to "TEXT",
        )

        BackupEdits.bind(112).upgrade(settings)

        assertThat(settings["messageFormat"]).isEqualTo(MessageFormat.AUTO.name)
        assertThat(settings["messageFormatAuto"]).isNull()
    }

    @Test
    fun `should leave messageFormat unchanged when messageFormatAuto is false`() {
        val settings = mutableMapOf<String, Any?>(
            "messageFormatAuto" to false,
            "messageFormat" to "HTML",
        )

        BackupEdits.bind(112).upgrade(settings)

        assertThat(settings["messageFormat"]).isEqualTo("HTML")
        assertThat(settings["messageFormatAuto"]).isNull()
    }

    @Test
    fun `should leave messageFormat unchanged when messageFormatAuto is missing`() {
        val settings = mutableMapOf<String, Any?>(
            "messageFormat" to "TEXT",
        )

        BackupEdits.bind(112).upgrade(settings)

        assertThat(settings["messageFormat"]).isEqualTo("TEXT")
        assertThat(settings["messageFormatAuto"]).isNull()
    }
}

class CombinedSettingsUpgraderTo100Test {
    private val upgrader = BackupPolicy.combinedHook(100)

    @Test
    fun `display folders = FolderMode_NONE`() {
        val folderOne = createFolder("One", displayMode = FolderClass.FIRST_CLASS)
        val folderTwo = createFolder("Two", displayMode = FolderClass.SECOND_CLASS)
        val folderThree = createFolder("Three", displayMode = FolderClass.NO_CLASS)
        val folderFour = createFolder("Four", displayMode = FolderClass.INHERITED)
        val account = createAccount(
            accountSettings = mapOf(
                "folderDisplayMode" to FolderMode.NONE,
            ),
            folders = listOf(
                folderOne,
                folderTwo,
                folderThree,
                folderFour,
            ),
        )

        val result = upgrader.upgrade(account)

        assertThat(result.folders).containsExactlyInAnyOrder(
            folderOne.withVisible(false),
            folderTwo.withVisible(false),
            folderThree.withVisible(false),
            folderFour.withVisible(false),
        )
    }

    @Test
    fun `display folders = FolderMode_ALL`() {
        val folderOne = createFolder("One", displayMode = FolderClass.FIRST_CLASS)
        val folderTwo = createFolder("Two", displayMode = FolderClass.SECOND_CLASS)
        val folderThree = createFolder("Three", displayMode = FolderClass.NO_CLASS)
        val folderFour = createFolder("Four", displayMode = FolderClass.INHERITED)
        val account = createAccount(
            accountSettings = mapOf(
                "folderDisplayMode" to FolderMode.ALL,
            ),
            folders = listOf(
                folderOne,
                folderTwo,
                folderThree,
                folderFour,
            ),
        )

        val result = upgrader.upgrade(account)

        assertThat(result.folders).containsExactlyInAnyOrder(
            folderOne.withVisible(true),
            folderTwo.withVisible(true),
            folderThree.withVisible(true),
            folderFour.withVisible(true),
        )
    }

    @Test
    fun `display folders = FolderMode_FIRST_CLASS`() {
        val folderOne = createFolder("One", displayMode = FolderClass.FIRST_CLASS)
        val folderTwo = createFolder("Two", displayMode = FolderClass.SECOND_CLASS)
        val folderThree = createFolder("Three", displayMode = FolderClass.NO_CLASS)
        val folderFour = createFolder("Four", displayMode = FolderClass.INHERITED)
        val account = createAccount(
            accountSettings = mapOf(
                "folderDisplayMode" to FolderMode.FIRST_CLASS,
            ),
            folders = listOf(
                folderOne,
                folderTwo,
                folderThree,
                folderFour,
            ),
        )

        val result = upgrader.upgrade(account)

        assertThat(result.folders).containsExactlyInAnyOrder(
            folderOne.withVisible(true),
            folderTwo.withVisible(false),
            folderThree.withVisible(false),
            folderFour.withVisible(false),
        )
    }

    @Test
    fun `display folders = FolderMode_FIRST_AND_SECOND_CLASS`() {
        val folderOne = createFolder("One", displayMode = FolderClass.FIRST_CLASS)
        val folderTwo = createFolder("Two", displayMode = FolderClass.SECOND_CLASS)
        val folderThree = createFolder("Three", displayMode = FolderClass.NO_CLASS)
        val folderFour = createFolder("Four", displayMode = FolderClass.INHERITED)
        val account = createAccount(
            accountSettings = mapOf(
                "folderDisplayMode" to FolderMode.FIRST_AND_SECOND_CLASS,
            ),
            folders = listOf(
                folderOne,
                folderTwo,
                folderThree,
                folderFour,
            ),
        )

        val result = upgrader.upgrade(account)

        assertThat(result.folders).containsExactlyInAnyOrder(
            folderOne.withVisible(true),
            folderTwo.withVisible(true),
            folderThree.withVisible(false),
            folderFour.withVisible(false),
        )
    }

    @Test
    fun `display folders = FolderMode_NOT_SECOND_CLASS`() {
        val folderOne = createFolder("One", displayMode = FolderClass.FIRST_CLASS)
        val folderTwo = createFolder("Two", displayMode = FolderClass.SECOND_CLASS)
        val folderThree = createFolder("Three", displayMode = FolderClass.NO_CLASS)
        val folderFour = createFolder("Four", displayMode = FolderClass.INHERITED)
        val account = createAccount(
            accountSettings = mapOf(
                "folderDisplayMode" to FolderMode.NOT_SECOND_CLASS,
            ),
            folders = listOf(
                folderOne,
                folderTwo,
                folderThree,
                folderFour,
            ),
        )

        val result = upgrader.upgrade(account)

        assertThat(result.folders).containsExactlyInAnyOrder(
            folderOne.withVisible(true),
            folderTwo.withVisible(false),
            folderThree.withVisible(true),
            folderFour.withVisible(true),
        )
    }

    private fun createAccount(
        accountSettings: InternalSettingsMap,
        folders: List<ValidatedSettings.Folder>,
    ): ValidatedSettings.Account {
        return ValidatedSettings.Account(
            uuid = "irrelevant",
            name = "irrelevant",
            incoming = irrelevantServer(),
            outgoing = irrelevantServer(),
            settings = accountSettings,
            identities = emptyList(),
            folders = folders,
        )
    }

    private fun irrelevantServer(): ValidatedSettings.Server {
        return ValidatedSettings.Server(
            type = "irrelevant",
            settings = emptyMap(),
            extras = emptyMap(),
        )
    }

    private fun createFolder(
        name: String,
        displayMode: FolderClass = FolderClass.NO_CLASS,
    ): ValidatedSettings.Folder {
        return ValidatedSettings.Folder(
            name = name,
            settings = mapOf(
                "displayMode" to displayMode,
                "notificationsEnabled" to false,
                "syncEnabled" to false,
                "pushEnabled" to false,
                "inTopGroup" to false,
                "integrate" to false,
            ),
        )
    }

    private fun ValidatedSettings.Folder.withVisible(visible: Boolean): ValidatedSettings.Folder {
        return this.copy(
            settings = this.settings.toMutableMap().apply {
                this["visible"] = visible
            },
        )
    }
}

class CombinedSettingsUpgraderTo104Test {

    private val testSubject = BackupPolicy.combinedHook(104)

    @Test
    fun `should set avatar monogram from name when available`() {
        // Arrange
        val name = "John Doe"
        val account = createAccount(
            name = name,
        )

        // Act
        val result = testSubject.upgrade(account)

        // Assert
        assertThat(result.settings[AVATAR_MONOGRAM_KEY]).isEqualTo("JO")
    }

    @Test
    fun `should set avatar monogram from name with removed spaces when available`() {
        // Arrange
        val name = "J Doe"
        val account = createAccount(
            name = name,
        )

        // Act
        val result = testSubject.upgrade(account)

        // Assert
        assertThat(result.settings[AVATAR_MONOGRAM_KEY]).isEqualTo("JD")
    }

    @Test
    fun `should set avatar monogram from email when name is not available`() {
        // Arrange
        val email = "test@example.com"
        val account = createAccount(
            email = email,
        )

        // Act
        val result = testSubject.upgrade(account)

        // Assert
        assertThat(result.settings[AVATAR_MONOGRAM_KEY]).isEqualTo("TE")
    }

    @Test
    fun `should set avatar monogram to default when no name or email found`() {
        // Arrange
        val account = createAccount(email = null)

        // Act
        val result = testSubject.upgrade(account)

        // Assert
        assertThat(result.settings[AVATAR_MONOGRAM_KEY]).isEqualTo(AVATAR_MONOGRAM_DEFAULT)
    }

    @Test
    fun `should set avatar monogram to default when name and email are empty`() {
        // Arrange
        val account = createAccount(
            name = "",
            email = "",
        )

        // Act
        val result = testSubject.upgrade(account)

        // Assert
        assertThat(result.settings[AVATAR_MONOGRAM_KEY]).isEqualTo(AVATAR_MONOGRAM_DEFAULT)
    }

    @Test
    fun `should not override existing custom monogram`() {
        // Arrange
        val account = createAccount(
            name = "John Doe",
            settings = mapOf(AVATAR_MONOGRAM_KEY to "JD"),
        )

        // Act
        val result = testSubject.upgrade(account)

        // Assert
        assertThat(result.settings[AVATAR_MONOGRAM_KEY]).isEqualTo("JD")
    }

    @Test
    fun `should override default monogram`() {
        // Arrange
        val account = createAccount(
            name = "John Doe",
            settings = mapOf(AVATAR_MONOGRAM_KEY to AVATAR_MONOGRAM_DEFAULT),
        )

        // Act
        val result = testSubject.upgrade(account)

        // Assert
        assertThat(result.settings[AVATAR_MONOGRAM_KEY]).isEqualTo("JO")
    }

    private fun createAccount(
        name: String? = null,
        email: String? = "test@example.com",
        settings: Map<String, Any?> = emptyMap(),
    ): ValidatedSettings.Account {
        return ValidatedSettings.Account(
            uuid = "uuid",
            name = name,
            incoming = createServer(),
            outgoing = createServer(),
            settings = settings,
            identities = listOfNotNull(
                email?.let {
                    ValidatedSettings.Identity(
                        name = "Identity Name",
                        email = it,
                        description = "Primary",
                        settings = emptyMap(),
                    )
                },
            ),
            folders = emptyList(),
        )
    }

    private fun createServer(): ValidatedSettings.Server {
        return ValidatedSettings.Server(
            type = "irrelevant",
            settings = emptyMap(),
            extras = emptyMap(),
        )
    }

    private companion object {
        const val AVATAR_MONOGRAM_KEY = "avatarMonogram"
        const val AVATAR_MONOGRAM_DEFAULT = "XX"
    }
}

class CombinedSettingsUpgraderTo96Test {
    private val upgrader = BackupPolicy.combinedHook(96)

    @Test
    fun `notification folders = FolderMode_NONE`() {
        val folderOne = createFolder("One", notifyMode = FolderClass.FIRST_CLASS)
        val folderTwo = createFolder("Two", notifyMode = FolderClass.SECOND_CLASS)
        val folderThree = createFolder("Three", notifyMode = FolderClass.NO_CLASS)
        val folderFour = createFolder("Four", notifyMode = FolderClass.INHERITED, displayMode = FolderClass.NO_CLASS)
        val account = createAccount(
            accountSettings = mapOf(
                "folderNotifyNewMailMode" to FolderMode.NONE,
            ),
            folders = listOf(
                folderOne,
                folderTwo,
                folderThree,
                folderFour,
            ),
        )

        val result = upgrader.upgrade(account)

        assertThat(result.folders).containsExactlyInAnyOrder(
            folderOne.withNotificationsEnabled(false),
            folderTwo.withNotificationsEnabled(false),
            folderThree.withNotificationsEnabled(false),
            folderFour.withNotificationsEnabled(false),
        )
    }

    @Test
    fun `notification folders = FolderMode_ALL`() {
        val folderOne = createFolder("One", notifyMode = FolderClass.FIRST_CLASS)
        val folderTwo = createFolder("Two", notifyMode = FolderClass.SECOND_CLASS)
        val folderThree = createFolder("Three", notifyMode = FolderClass.NO_CLASS)
        val folderFour = createFolder("Four", notifyMode = FolderClass.INHERITED, displayMode = FolderClass.NO_CLASS)
        val account = createAccount(
            accountSettings = mapOf(
                "folderNotifyNewMailMode" to FolderMode.ALL,
            ),
            folders = listOf(
                folderOne,
                folderTwo,
                folderThree,
                folderFour,
            ),
        )

        val result = upgrader.upgrade(account)

        assertThat(result.folders).containsExactlyInAnyOrder(
            folderOne.withNotificationsEnabled(true),
            folderTwo.withNotificationsEnabled(true),
            folderThree.withNotificationsEnabled(true),
            folderFour.withNotificationsEnabled(true),
        )
    }

    @Test
    fun `notification folders = FolderMode_FIRST_CLASS`() {
        val folderOne = createFolder("One", notifyMode = FolderClass.FIRST_CLASS)
        val folderTwo = createFolder("Two", notifyMode = FolderClass.SECOND_CLASS)
        val folderThree = createFolder("Three", notifyMode = FolderClass.NO_CLASS)
        val folderFour = createFolder("Four", notifyMode = FolderClass.INHERITED, displayMode = FolderClass.NO_CLASS)
        val folderFive = createFolder("Five", notifyMode = FolderClass.INHERITED, displayMode = FolderClass.FIRST_CLASS)
        val account = createAccount(
            accountSettings = mapOf(
                "folderNotifyNewMailMode" to FolderMode.FIRST_CLASS,
            ),
            folders = listOf(
                folderOne,
                folderTwo,
                folderThree,
                folderFour,
                folderFive,
            ),
        )

        val result = upgrader.upgrade(account)

        assertThat(result.folders).containsExactlyInAnyOrder(
            folderOne.withNotificationsEnabled(true),
            folderTwo.withNotificationsEnabled(false),
            folderThree.withNotificationsEnabled(false),
            folderFour.withNotificationsEnabled(false),
            folderFive.withNotificationsEnabled(true),
        )
    }

    @Test
    fun `notification folders = FolderMode_FIRST_AND_SECOND_CLASS`() {
        val folderOne = createFolder("One", notifyMode = FolderClass.FIRST_CLASS)
        val folderTwo = createFolder("Two", notifyMode = FolderClass.SECOND_CLASS)
        val folderThree = createFolder("Three", notifyMode = FolderClass.NO_CLASS)
        val folderFour = createFolder("Four", notifyMode = FolderClass.INHERITED, displayMode = FolderClass.NO_CLASS)
        val folderFive = createFolder("Five", notifyMode = FolderClass.INHERITED, displayMode = FolderClass.FIRST_CLASS)
        val folderSix = createFolder("Six", notifyMode = FolderClass.INHERITED, displayMode = FolderClass.SECOND_CLASS)
        val account = createAccount(
            accountSettings = mapOf(
                "folderNotifyNewMailMode" to FolderMode.FIRST_AND_SECOND_CLASS,
            ),
            folders = listOf(
                folderOne,
                folderTwo,
                folderThree,
                folderFour,
                folderFive,
                folderSix,
            ),
        )

        val result = upgrader.upgrade(account)

        assertThat(result.folders).containsExactlyInAnyOrder(
            folderOne.withNotificationsEnabled(true),
            folderTwo.withNotificationsEnabled(true),
            folderThree.withNotificationsEnabled(false),
            folderFour.withNotificationsEnabled(false),
            folderFive.withNotificationsEnabled(true),
            folderSix.withNotificationsEnabled(true),
        )
    }

    @Test
    fun `notification folders = FolderMode_NOT_SECOND_CLASS`() {
        val folderOne = createFolder("One", notifyMode = FolderClass.FIRST_CLASS)
        val folderTwo = createFolder("Two", notifyMode = FolderClass.SECOND_CLASS)
        val folderThree = createFolder("Three", notifyMode = FolderClass.NO_CLASS)
        val folderFour = createFolder("Four", notifyMode = FolderClass.INHERITED, displayMode = FolderClass.NO_CLASS)
        val folderFive = createFolder("Five", notifyMode = FolderClass.INHERITED, displayMode = FolderClass.FIRST_CLASS)
        val folderSix = createFolder("Six", notifyMode = FolderClass.INHERITED, displayMode = FolderClass.SECOND_CLASS)
        val account = createAccount(
            accountSettings = mapOf(
                "folderNotifyNewMailMode" to FolderMode.NOT_SECOND_CLASS,
            ),
            folders = listOf(
                folderOne,
                folderTwo,
                folderThree,
                folderFour,
                folderFive,
                folderSix,
            ),
        )

        val result = upgrader.upgrade(account)

        assertThat(result.folders).containsExactlyInAnyOrder(
            folderOne.withNotificationsEnabled(true),
            folderTwo.withNotificationsEnabled(false),
            folderThree.withNotificationsEnabled(true),
            folderFour.withNotificationsEnabled(true),
            folderFive.withNotificationsEnabled(true),
            folderSix.withNotificationsEnabled(false),
        )
    }

    @Test
    fun `notifications for special folders should be disabled`() {
        val trashFolder = createFolder("Trash", notifyMode = FolderClass.FIRST_CLASS)
        val draftsFolder = createFolder("Drafts", notifyMode = FolderClass.FIRST_CLASS)
        val spamFolder = createFolder("Spam", notifyMode = FolderClass.FIRST_CLASS)
        val sentFolder = createFolder("Sent", notifyMode = FolderClass.FIRST_CLASS)
        val otherFolder = createFolder("Other", notifyMode = FolderClass.FIRST_CLASS)
        val account = createAccount(
            accountSettings = mapOf(
                "folderNotifyNewMailMode" to FolderMode.ALL,
                "trashFolderName" to "Trash",
                "draftsFolderName" to "Drafts",
                "spamFolderName" to "Spam",
                "sentFolderName" to "Sent",
            ),
            folders = listOf(
                trashFolder,
                draftsFolder,
                spamFolder,
                sentFolder,
                otherFolder,
            ),
        )

        val result = upgrader.upgrade(account)

        assertThat(result.folders).containsExactlyInAnyOrder(
            trashFolder.withNotificationsEnabled(false),
            draftsFolder.withNotificationsEnabled(false),
            spamFolder.withNotificationsEnabled(false),
            sentFolder.withNotificationsEnabled(false),
            otherFolder.withNotificationsEnabled(true),
        )
    }

    @Test
    fun `notifications for special folders that point to the inbox should follow inbox notification class`() {
        val inboxFolder = createFolder("INBOX", notifyMode = FolderClass.FIRST_CLASS)
        val trashFolder = createFolder("Trash", notifyMode = FolderClass.FIRST_CLASS)
        val spamFolder = createFolder("Spam", notifyMode = FolderClass.FIRST_CLASS)
        val otherFolder = createFolder("Other", notifyMode = FolderClass.NO_CLASS)
        val account = createAccount(
            accountSettings = mapOf(
                "folderNotifyNewMailMode" to FolderMode.FIRST_CLASS,
                "trashFolderName" to "Trash",
                "draftsFolderName" to "INBOX",
                "spamFolderName" to "Spam",
                "sentFolderName" to "INBOX",
            ),
            folders = listOf(
                inboxFolder,
                trashFolder,
                spamFolder,
                otherFolder,
            ),
        )

        val result = upgrader.upgrade(account)

        assertThat(result.folders).containsExactlyInAnyOrder(
            inboxFolder.withNotificationsEnabled(true),
            trashFolder.withNotificationsEnabled(false),
            spamFolder.withNotificationsEnabled(false),
            otherFolder.withNotificationsEnabled(false),
        )
    }

    private fun createAccount(
        accountSettings: InternalSettingsMap,
        folders: List<ValidatedSettings.Folder>,
    ): ValidatedSettings.Account {
        return ValidatedSettings.Account(
            uuid = "irrelevant",
            name = "irrelevant",
            incoming = irrelevantServer(),
            outgoing = irrelevantServer(),
            settings = accountSettings,
            identities = emptyList(),
            folders = folders,
        )
    }

    private fun irrelevantServer(): ValidatedSettings.Server {
        return ValidatedSettings.Server(
            type = "irrelevant",
            settings = emptyMap(),
            extras = emptyMap(),
        )
    }

    private fun createFolder(
        name: String,
        notifyMode: FolderClass = FolderClass.INHERITED,
        displayMode: FolderClass = FolderClass.NO_CLASS,
    ): ValidatedSettings.Folder {
        return ValidatedSettings.Folder(
            name = name,
            settings = mapOf(
                "displayMode" to displayMode,
                "notifyMode" to notifyMode,
                "syncMode" to FolderClass.INHERITED,
                "pushMode" to FolderClass.INHERITED,
                "inTopGroup" to false,
                "integrate" to false,
            ),
        )
    }

    private fun ValidatedSettings.Folder.withNotificationsEnabled(
        notificationsEnabled: Boolean,
    ): ValidatedSettings.Folder {
        return this.copy(
            settings = this.settings.toMutableMap().apply {
                this["notificationsEnabled"] = notificationsEnabled
            },
        )
    }
}

class GeneralSettingsUpgraderTo111Test {

    private val upgrader = BackupEdits.bind(111)

    @Test
    fun `should convert animations=true to ON`() {
        val settings = mutableMapOf<String, Any?>(ANIMATIONS_KEY to true)

        upgrader.upgrade(settings)

        assertThat(settings[ANIMATIONS_KEY]).isEqualTo(AnimationPreference.ON)
    }

    @Test
    fun `should convert animations=false to OFF`() {
        val settings = mutableMapOf<String, Any?>(ANIMATIONS_KEY to false)

        upgrader.upgrade(settings)

        assertThat(settings[ANIMATIONS_KEY]).isEqualTo(AnimationPreference.OFF)
    }

    @Test
    fun `should not insert animations key when missing`() {
        val settings = mutableMapOf<String, Any?>()

        upgrader.upgrade(settings)

        assertThat(settings).doesNotContainKey(ANIMATIONS_KEY)
    }

    @Test
    fun `should leave existing AnimationPreference value unchanged`() {
        val settings = mutableMapOf<String, Any?>(ANIMATIONS_KEY to AnimationPreference.FOLLOW_SYSTEM)

        upgrader.upgrade(settings)

        assertThat(settings[ANIMATIONS_KEY]).isEqualTo(AnimationPreference.FOLLOW_SYSTEM)
    }

    private companion object {
        const val ANIMATIONS_KEY = "animations"
    }
}

class ServerSettingsUpgraderTo92Test {
    private val upgrader = BackupEdits.bind(92)

    @Test
    fun `STARTTLS_OPTIONAL should be rewritten to STARTTLS_REQUIRED`() {
        val mutableSettings = mutableMapOf<String, Any?>("connectionSecurity" to "STARTTLS_OPTIONAL")

        upgrader.upgrade(mutableSettings)

        assertThat(mutableSettings).isEqualTo(mapOf<String, Any?>("connectionSecurity" to "STARTTLS_REQUIRED"))
    }

    @Test
    fun `SSL_TLS_OPTIONAL should be rewritten to SSL_TLS_REQUIRED`() {
        val mutableSettings = mutableMapOf<String, Any?>("connectionSecurity" to "SSL_TLS_OPTIONAL")

        upgrader.upgrade(mutableSettings)

        assertThat(mutableSettings).isEqualTo(mapOf<String, Any?>("connectionSecurity" to "SSL_TLS_REQUIRED"))
    }

    @Test
    fun `NONE should be left unchanged`() {
        val settings = mapOf<String, Any?>("connectionSecurity" to "NONE")
        val mutableSettings = settings.toMutableMap()

        upgrader.upgrade(mutableSettings)

        assertThat(mutableSettings).isEqualTo(settings)
    }

    @Test
    fun `STARTTLS_REQUIRED should be left unchanged`() {
        val settings = mapOf<String, Any?>("connectionSecurity" to "STARTTLS_REQUIRED")
        val mutableSettings = settings.toMutableMap()

        upgrader.upgrade(mutableSettings)

        assertThat(mutableSettings).isEqualTo(settings)
    }

    @Test
    fun `SSL_TLS_REQUIRED should be left unchanged`() {
        val settings = mapOf<String, Any?>("connectionSecurity" to "SSL_TLS_REQUIRED")
        val mutableSettings = settings.toMutableMap()

        upgrader.upgrade(mutableSettings)

        assertThat(mutableSettings).isEqualTo(settings)
    }

    @Test
    fun `Unsupported values should be changed to SSL_TLS_REQUIRED`() {
        val mutableSettings = mutableMapOf<String, Any?>("connectionSecurity" to "unsupported")

        upgrader.upgrade(mutableSettings)

        assertThat(mutableSettings).isEqualTo(mapOf<String, Any?>("connectionSecurity" to "SSL_TLS_REQUIRED"))
    }
}

class ServerSettingsUpgraderTo95Test {
    private val upgrader = BackupEdits.bind(95)

    @Test
    fun `server settings with empty username should be migrated to use authenticationType = NONE`() {
        val mutableSettings = mutableMapOf<String, Any?>(
            "authenticationType" to "PLAIN",
            "username" to "",
            "password" to "",
        )

        upgrader.upgrade(mutableSettings)

        assertThat(mutableSettings).isEqualTo(
            mapOf<String, Any?>(
                "authenticationType" to "NONE",
                "username" to "",
                "password" to null,
            ),
        )
    }

    @Test
    fun `server settings with username and no password should not be modified`() {
        val settings = mapOf<String, Any?>(
            "authenticationType" to "PLAIN",
            "username" to "user",
            "password" to null,
        )
        val mutableSettings = settings.toMutableMap()

        upgrader.upgrade(mutableSettings)

        assertThat(mutableSettings).isEqualTo(settings)
    }
}
