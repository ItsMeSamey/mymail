package app.smallthings.email.legacy

import app.smallthings.email.core.common.appConfig.PlatformConfigProvider
import app.smallthings.email.core.preference.FixedSettingsPolicy
import app.smallthings.email.legacy.mail.LegacyMailLib
import app.smallthings.email.legacy.preferences.DefaultGeneralSettingsManager
import net.thunderbird.components.core.logging.Logger
import app.smallthings.email.core.android.account.AccountDefaultsProvider
import app.smallthings.email.core.android.account.SortType
import app.smallthings.email.core.preference.storage.Storage
import app.smallthings.email.core.preference.storage.StorageEditor
import app.smallthings.email.core.preference.storage.getEnumOrDefault
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject

private const val TAG = "Email"

// TODO "Use GeneralSettingsManager and GeneralSettings instead"
object LegacyMail : KoinComponent {
    private val generalSettingsManager: DefaultGeneralSettingsManager by inject()
    private val logger: Logger by inject()
    private val platformConfigProvider: PlatformConfigProvider by inject()
    private val policyStorageProvider: app.smallthings.email.core.preference.storage.StorageProvider by inject()

    @JvmStatic
    val fontSizes = FontSizes()

    @get:Synchronized
    @set:Synchronized
    @JvmStatic
    var sortType: SortType = AccountDefaultsProvider.DEFAULT_SORT_TYPE
    private val sortAscending = mutableMapOf<SortType, Boolean>()

    @JvmStatic
    var pgpInlineDialogCounter: Int = 0

    @JvmStatic
    var pgpSignOnlyDialogCounter: Int = 0


    @Synchronized
    @JvmStatic
    fun isSortAscending(sortType: SortType): Boolean {
        if (sortAscending[sortType] == null) {
            sortAscending[sortType] = sortType.isDefaultAscending
        }
        return sortAscending[sortType]!!
    }

    @Synchronized
    @JvmStatic
    fun setSortAscending(sortType: SortType, sortAscending: Boolean) {
        LegacyMail.sortAscending[sortType] = sortAscending
    }

    fun init() {
        LegacyMailLib.setDebugStatus(
            object : LegacyMailLib.DebugStatus {
                override fun enabled(): Boolean = app.smallthings.email.legacy.core.BuildConfig.DEBUG &&
                    generalSettingsManager.getConfig().debugging.isDebugLoggingEnabled

                override fun debugSensitive(): Boolean = app.smallthings.email.legacy.core.BuildConfig.DEBUG && generalSettingsManager
                    .getConfig().debugging.isSensitiveLoggingEnabled
            },
        )

        loadPrefs(generalSettingsManager.storage)
    }

    @JvmStatic
    @Suppress("LongMethod")
    fun loadPrefs(storage: Storage) {
        val fixedValues = FixedSettingsPolicy.storageValues(platformConfigProvider.isDebug)
        val changedValues = fixedValues.filter { (key, value) -> storage.getStringOrNull(key) != value }
        if (changedValues.isNotEmpty()) {
            val editor = policyStorageProvider.createStorageEditor()
            changedValues.forEach { (key, value) -> editor.putString(key, value) }
            editor.commit()
        }

        sortType = storage.getEnum("sortTypeEnum", AccountDefaultsProvider.DEFAULT_SORT_TYPE)

        val sortAscendingSetting = storage.getBoolean("sortAscending", AccountDefaultsProvider.DEFAULT_SORT_ASCENDING)
        sortAscending[sortType] = sortAscendingSetting

        pgpInlineDialogCounter = storage.getInt("pgpInlineDialogCounter", 0)
        pgpSignOnlyDialogCounter = storage.getInt("pgpSignOnlyDialogCounter", 0)

    }

    @Suppress("LongMethod")
    internal fun save(editor: StorageEditor) {
        editor.putEnum("sortTypeEnum", sortType)
        editor.putBoolean("sortAscending", sortAscending[sortType] ?: false)

        editor.putInt("pgpInlineDialogCounter", pgpInlineDialogCounter)
        editor.putInt("pgpSignOnlyDialogCounter", pgpSignOnlyDialogCounter)


        fontSizes.save(editor)
    }

    @JvmStatic
    fun saveSettingsAsync() {
        generalSettingsManager.saveSettingsAsync()
    }

    private inline fun <reified T : Enum<T>> Storage.getEnum(key: String, defaultValue: T): T {
        return try {
            getEnumOrDefault(key, defaultValue)
        } catch (e: Exception) {
            logger.error(tag = TAG, throwable = e) { "Couldn't read setting '$key'. Using default value instead." }
            defaultValue
        }
    }

    private fun <T : Enum<T>> StorageEditor.putEnum(key: String, value: T) {
        putString(key, value.name)
    }

    const val IDENTITY_HEADER = LegacyMailLib.IDENTITY_HEADER

    /**
     * The maximum size of an attachment we're willing to download (either View or Save)
     * Attachments that are base64 encoded (most) will be about 1.375x their actual size
     * so we should probably factor that in. A 5MB attachment will generally be around
     * 6.8MB downloaded but only 5MB saved.
     */
    const val MAX_ATTACHMENT_DOWNLOAD_SIZE = 128 * 1024 * 1024

    /**
     * How many times should Email try to deliver a message before giving up until the app is killed and restarted
     */
    const val MAX_SEND_ATTEMPTS = 5

    const val MANUAL_WAKE_LOCK_TIMEOUT = 120000
}
