package app.smallthings.email.legacy.preferences.upgrader

import app.smallthings.email.core.android.account.FolderMode
import app.smallthings.email.legacy.preferences.BackupEdits
import app.smallthings.email.legacy.preferences.BackupPolicy
import app.smallthings.email.legacy.preferences.InternalSettingsMap
import app.smallthings.email.legacy.preferences.ValidatedSettings
import app.smallthings.email.legacy.preferences.legacy.FolderClass
import assertk.assertThat
import assertk.assertions.containsExactlyInAnyOrder
import assertk.assertions.isEqualTo
import kotlin.test.Test

class CombinedSettingsUpgraderTo98Test {
    private val upgrader = BackupPolicy.combinedHook(98)

    @Test
    fun `push folders = FolderMode_NONE`() {
        val folderOne = createFolder("One", pushMode = FolderClass.FIRST_CLASS)
        val folderTwo = createFolder("Two", pushMode = FolderClass.SECOND_CLASS)
        val folderThree = createFolder("Three", pushMode = FolderClass.NO_CLASS)
        val folderFour = createFolder("Four", pushMode = FolderClass.INHERITED, displayMode = FolderClass.NO_CLASS)
        val account = createAccount(
            accountSettings = mapOf(
                "folderPushMode" to FolderMode.NONE,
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
            folderOne.withPushEnabled(false),
            folderTwo.withPushEnabled(false),
            folderThree.withPushEnabled(false),
            folderFour.withPushEnabled(false),
        )
    }

    @Test
    fun `push folders = FolderMode_ALL`() {
        val folderOne = createFolder("One", pushMode = FolderClass.FIRST_CLASS)
        val folderTwo = createFolder("Two", pushMode = FolderClass.SECOND_CLASS)
        val folderThree = createFolder("Three", pushMode = FolderClass.NO_CLASS)
        val folderFour = createFolder("Four", pushMode = FolderClass.INHERITED, displayMode = FolderClass.NO_CLASS)
        val account = createAccount(
            accountSettings = mapOf(
                "folderPushMode" to FolderMode.ALL,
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
            folderOne.withPushEnabled(true),
            folderTwo.withPushEnabled(true),
            folderThree.withPushEnabled(true),
            folderFour.withPushEnabled(true),
        )
    }

    @Test
    fun `push folders = FolderMode_FIRST_CLASS`() {
        val folderOne = createFolder("One", pushMode = FolderClass.FIRST_CLASS)
        val folderTwo = createFolder("Two", pushMode = FolderClass.SECOND_CLASS)
        val folderThree = createFolder("Three", pushMode = FolderClass.NO_CLASS)
        val folderFour = createFolder("Four", pushMode = FolderClass.INHERITED, displayMode = FolderClass.NO_CLASS)
        val folderFive = createFolder("Five", pushMode = FolderClass.INHERITED, displayMode = FolderClass.FIRST_CLASS)
        val account = createAccount(
            accountSettings = mapOf(
                "folderPushMode" to FolderMode.FIRST_CLASS,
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
            folderOne.withPushEnabled(true),
            folderTwo.withPushEnabled(false),
            folderThree.withPushEnabled(false),
            folderFour.withPushEnabled(false),
            folderFive.withPushEnabled(true),
        )
    }

    @Test
    fun `push folders = FolderMode_FIRST_AND_SECOND_CLASS`() {
        val folderOne = createFolder("One", pushMode = FolderClass.FIRST_CLASS)
        val folderTwo = createFolder("Two", pushMode = FolderClass.SECOND_CLASS)
        val folderThree = createFolder("Three", pushMode = FolderClass.NO_CLASS)
        val folderFour = createFolder("Four", pushMode = FolderClass.INHERITED, displayMode = FolderClass.NO_CLASS)
        val folderFive = createFolder("Five", pushMode = FolderClass.INHERITED, displayMode = FolderClass.FIRST_CLASS)
        val folderSix = createFolder("Six", pushMode = FolderClass.INHERITED, displayMode = FolderClass.SECOND_CLASS)
        val account = createAccount(
            accountSettings = mapOf(
                "folderPushMode" to FolderMode.FIRST_AND_SECOND_CLASS,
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
            folderOne.withPushEnabled(true),
            folderTwo.withPushEnabled(true),
            folderThree.withPushEnabled(false),
            folderFour.withPushEnabled(false),
            folderFive.withPushEnabled(true),
            folderSix.withPushEnabled(true),
        )
    }

    @Test
    fun `push folders = FolderMode_NOT_SECOND_CLASS`() {
        val folderOne = createFolder("One", pushMode = FolderClass.FIRST_CLASS)
        val folderTwo = createFolder("Two", pushMode = FolderClass.SECOND_CLASS)
        val folderThree = createFolder("Three", pushMode = FolderClass.NO_CLASS)
        val folderFour = createFolder("Four", pushMode = FolderClass.INHERITED, displayMode = FolderClass.NO_CLASS)
        val folderFive = createFolder("Five", pushMode = FolderClass.INHERITED, displayMode = FolderClass.FIRST_CLASS)
        val folderSix = createFolder("Six", pushMode = FolderClass.INHERITED, displayMode = FolderClass.SECOND_CLASS)
        val account = createAccount(
            accountSettings = mapOf(
                "folderPushMode" to FolderMode.NOT_SECOND_CLASS,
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
            folderOne.withPushEnabled(true),
            folderTwo.withPushEnabled(false),
            folderThree.withPushEnabled(true),
            folderFour.withPushEnabled(true),
            folderFive.withPushEnabled(true),
            folderSix.withPushEnabled(false),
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
        pushMode: FolderClass = FolderClass.INHERITED,
        displayMode: FolderClass = FolderClass.NO_CLASS,
    ): ValidatedSettings.Folder {
        return ValidatedSettings.Folder(
            name = name,
            settings = mapOf(
                "displayMode" to displayMode,
                "notificationsEnabled" to false,
                "syncMode" to FolderClass.INHERITED,
                "pushMode" to pushMode,
                "inTopGroup" to false,
                "integrate" to false,
            ),
        )
    }

    private fun ValidatedSettings.Folder.withPushEnabled(pushEnabled: Boolean): ValidatedSettings.Folder {
        return this.copy(
            settings = this.settings.toMutableMap().apply {
                this["pushEnabled"] = pushEnabled
            },
        )
    }
}

class CombinedSettingsUpgraderTo99Test {
    private val upgrader = BackupPolicy.combinedHook(99)

    @Test
    fun `sync folders = FolderMode_NONE`() {
        val folderOne = createFolder("One", syncMode = FolderClass.FIRST_CLASS)
        val folderTwo = createFolder("Two", syncMode = FolderClass.SECOND_CLASS)
        val folderThree = createFolder("Three", syncMode = FolderClass.NO_CLASS)
        val folderFour = createFolder("Four", syncMode = FolderClass.INHERITED, displayMode = FolderClass.NO_CLASS)
        val account = createAccount(
            accountSettings = mapOf(
                "folderSyncMode" to FolderMode.NONE,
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
            folderOne.withSyncEnabled(false),
            folderTwo.withSyncEnabled(false),
            folderThree.withSyncEnabled(false),
            folderFour.withSyncEnabled(false),
        )
    }

    @Test
    fun `sync folders = FolderMode_ALL`() {
        val folderOne = createFolder("One", syncMode = FolderClass.FIRST_CLASS)
        val folderTwo = createFolder("Two", syncMode = FolderClass.SECOND_CLASS)
        val folderThree = createFolder("Three", syncMode = FolderClass.NO_CLASS)
        val folderFour = createFolder("Four", syncMode = FolderClass.INHERITED, displayMode = FolderClass.NO_CLASS)
        val account = createAccount(
            accountSettings = mapOf(
                "folderSyncMode" to FolderMode.ALL,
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
            folderOne.withSyncEnabled(true),
            folderTwo.withSyncEnabled(true),
            folderThree.withSyncEnabled(true),
            folderFour.withSyncEnabled(true),
        )
    }

    @Test
    fun `sync folders = FolderMode_FIRST_CLASS`() {
        val folderOne = createFolder("One", syncMode = FolderClass.FIRST_CLASS)
        val folderTwo = createFolder("Two", syncMode = FolderClass.SECOND_CLASS)
        val folderThree = createFolder("Three", syncMode = FolderClass.NO_CLASS)
        val folderFour = createFolder("Four", syncMode = FolderClass.INHERITED, displayMode = FolderClass.NO_CLASS)
        val folderFive = createFolder("Five", syncMode = FolderClass.INHERITED, displayMode = FolderClass.FIRST_CLASS)
        val account = createAccount(
            accountSettings = mapOf(
                "folderSyncMode" to FolderMode.FIRST_CLASS,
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
            folderOne.withSyncEnabled(true),
            folderTwo.withSyncEnabled(false),
            folderThree.withSyncEnabled(false),
            folderFour.withSyncEnabled(false),
            folderFive.withSyncEnabled(true),
        )
    }

    @Test
    fun `sync folders = FolderMode_FIRST_AND_SECOND_CLASS`() {
        val folderOne = createFolder("One", syncMode = FolderClass.FIRST_CLASS)
        val folderTwo = createFolder("Two", syncMode = FolderClass.SECOND_CLASS)
        val folderThree = createFolder("Three", syncMode = FolderClass.NO_CLASS)
        val folderFour = createFolder("Four", syncMode = FolderClass.INHERITED, displayMode = FolderClass.NO_CLASS)
        val folderFive = createFolder("Five", syncMode = FolderClass.INHERITED, displayMode = FolderClass.FIRST_CLASS)
        val folderSix = createFolder("Six", syncMode = FolderClass.INHERITED, displayMode = FolderClass.SECOND_CLASS)
        val account = createAccount(
            accountSettings = mapOf(
                "folderSyncMode" to FolderMode.FIRST_AND_SECOND_CLASS,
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
            folderOne.withSyncEnabled(true),
            folderTwo.withSyncEnabled(true),
            folderThree.withSyncEnabled(false),
            folderFour.withSyncEnabled(false),
            folderFive.withSyncEnabled(true),
            folderSix.withSyncEnabled(true),
        )
    }

    @Test
    fun `sync folders = FolderMode_NOT_SECOND_CLASS`() {
        val folderOne = createFolder("One", syncMode = FolderClass.FIRST_CLASS)
        val folderTwo = createFolder("Two", syncMode = FolderClass.SECOND_CLASS)
        val folderThree = createFolder("Three", syncMode = FolderClass.NO_CLASS)
        val folderFour = createFolder("Four", syncMode = FolderClass.INHERITED, displayMode = FolderClass.NO_CLASS)
        val folderFive = createFolder("Five", syncMode = FolderClass.INHERITED, displayMode = FolderClass.FIRST_CLASS)
        val folderSix = createFolder("Six", syncMode = FolderClass.INHERITED, displayMode = FolderClass.SECOND_CLASS)
        val account = createAccount(
            accountSettings = mapOf(
                "folderSyncMode" to FolderMode.NOT_SECOND_CLASS,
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
            folderOne.withSyncEnabled(true),
            folderTwo.withSyncEnabled(false),
            folderThree.withSyncEnabled(true),
            folderFour.withSyncEnabled(true),
            folderFive.withSyncEnabled(true),
            folderSix.withSyncEnabled(false),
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
        syncMode: FolderClass = FolderClass.INHERITED,
        displayMode: FolderClass = FolderClass.NO_CLASS,
    ): ValidatedSettings.Folder {
        return ValidatedSettings.Folder(
            name = name,
            settings = mapOf(
                "displayMode" to displayMode,
                "notificationsEnabled" to false,
                "syncMode" to syncMode,
                "pushEnabled" to false,
                "inTopGroup" to false,
                "integrate" to false,
            ),
        )
    }

    private fun ValidatedSettings.Folder.withSyncEnabled(syncEnabled: Boolean): ValidatedSettings.Folder {
        return this.copy(
            settings = this.settings.toMutableMap().apply {
                this["syncEnabled"] = syncEnabled
            },
        )
    }
}

class ServerSettingsUpgraderTo94Test {
    private val upgrader = BackupEdits.bind(94)

    @Test
    fun `AUTOMATIC with STARTTLS_REQUIRED should be rewritten to PLAIN`() {
        val mutableSettings = mutableMapOf<String, Any?>(
            "authenticationType" to "AUTOMATIC",
            "connectionSecurity" to "STARTTLS_REQUIRED",
        )

        upgrader.upgrade(mutableSettings)

        assertThat(mutableSettings).isEqualTo(
            mapOf<String, Any?>(
                "authenticationType" to "PLAIN",
                "connectionSecurity" to "STARTTLS_REQUIRED",
            ),
        )
    }

    @Test
    fun `AUTOMATIC with SSL_TLS_REQUIRED should be rewritten to PLAIN`() {
        val mutableSettings = mutableMapOf<String, Any?>(
            "authenticationType" to "AUTOMATIC",
            "connectionSecurity" to "SSL_TLS_REQUIRED",
        )

        upgrader.upgrade(mutableSettings)

        assertThat(mutableSettings).isEqualTo(
            mapOf<String, Any?>(
                "authenticationType" to "PLAIN",
                "connectionSecurity" to "SSL_TLS_REQUIRED",
            ),
        )
    }

    @Test
    fun `AUTOMATIC with NONE should be rewritten to CRAM_MD5`() {
        val mutableSettings = mutableMapOf<String, Any?>(
            "authenticationType" to "AUTOMATIC",
            "connectionSecurity" to "NONE",
        )

        upgrader.upgrade(mutableSettings)

        assertThat(mutableSettings).isEqualTo(
            mapOf<String, Any?>(
                "authenticationType" to "CRAM_MD5",
                "connectionSecurity" to "NONE",
            ),
        )
    }

    @Test
    fun `LOGIN should be rewritten to PLAIN`() {
        val mutableSettings = mutableMapOf<String, Any?>(
            "authenticationType" to "LOGIN",
            "connectionSecurity" to "SSL_TLS_REQUIRED",
        )

        upgrader.upgrade(mutableSettings)

        assertThat(mutableSettings).isEqualTo(
            mapOf<String, Any?>(
                "authenticationType" to "PLAIN",
                "connectionSecurity" to "SSL_TLS_REQUIRED",
            ),
        )
    }

    @Test
    fun `PLAIN should not be rewritten`() {
        val settings = mapOf<String, Any?>(
            "authenticationType" to "PLAIN",
            "connectionSecurity" to "SSL_TLS_REQUIRED",
        )
        val mutableSettings = settings.toMutableMap()

        upgrader.upgrade(mutableSettings)

        assertThat(mutableSettings).isEqualTo(settings)
    }

    @Test
    fun `EXTERNAL should not be rewritten`() {
        val settings = mapOf<String, Any?>(
            "authenticationType" to "EXTERNAL",
            "connectionSecurity" to "NONE",
        )
        val mutableSettings = settings.toMutableMap()

        upgrader.upgrade(mutableSettings)

        assertThat(mutableSettings).isEqualTo(settings)
    }

    @Test
    fun `XOAUTH2 should not be rewritten`() {
        val settings = mapOf<String, Any?>(
            "authenticationType" to "XOAUTH2",
            "connectionSecurity" to "STARTTLS_REQUIRED",
        )
        val mutableSettings = settings.toMutableMap()

        upgrader.upgrade(mutableSettings)

        assertThat(mutableSettings).isEqualTo(settings)
    }
}
