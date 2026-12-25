package app.smallthings.email.core.android.account

import android.os.Parcelable
import app.smallthings.email.core.preference.clientid.ClientIdPreference
import app.smallthings.email.core.preference.storage.Storage
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.mail.folder.api.SpecialFolderSelection
import app.smallthings.email.feature.notification.NotificationLight
import app.smallthings.email.legacy.backend.api.SyncConfig.ExpungePolicy
import app.smallthings.email.legacy.mail.ServerSettings
import app.smallthings.email.legacy.preferences.BackupPolicy
import app.smallthings.email.legacy.ui.settings.general.SettingsSearchNative
import kotlinx.coroutines.flow.Flow
import kotlinx.parcelize.Parcelize

/** Materializes a former inherited profile without changing explicit or custom client settings. */
fun ServerSettings.withConcreteClientIdentity(
    inheritedPresetKey: String = ClientIdPreference.EMAIL_MOBILE_KEY,
): ServerSettings = copy(extra = concreteClientIdentityExtras(extra, inheritedPresetKey))

fun concreteClientIdentityExtras(
    extras: Map<String, String?>,
    inheritedPresetKey: String = ClientIdPreference.EMAIL_MOBILE_KEY,
): Map<String, String?> {
    val selected = extras["clientIdPresetKey"]
    if (!selected.isNullOrBlank() && selected != "default") return extras
    val concrete = if (inheritedPresetKey == ClientIdPreference.EMAIL_DESKTOP_KEY) {
        ClientIdPreference.EMAIL_DESKTOP_KEY
    } else {
        ClientIdPreference.EMAIL_MOBILE_KEY
    }
    return extras + ("clientIdPresetKey" to concrete)
}

interface AccountDefaultsProvider {
    /**
     * Apply default values to the account and return the updated account.
     *
     * This method should only be called when creating a new account.
     */
    fun applyDefaults(account: LegacyAccount): LegacyAccount

    /**
     * Apply any additional default values to the account and return the updated account.
     *
     * This method should be called when updating an existing account.
     */
    fun applyOverwrites(account: LegacyAccount, storage: Storage): LegacyAccount

    companion object {
        const val DEFAULT_MAXIMUM_AUTO_DOWNLOAD_MESSAGE_SIZE = 131072

        @JvmStatic
        val DEFAULT_MESSAGE_FORMAT = MessageFormat.HTML

        const val DEFAULT_MESSAGE_FORMAT_AUTO = false
        const val DEFAULT_MESSAGE_READ_RECEIPT = false
        const val DEFAULT_QUOTED_TEXT_SHOWN = true
        const val DEFAULT_QUOTE_PREFIX = ">"

        @JvmStatic
        val DEFAULT_QUOTE_STYLE = QuoteStyle.PREFIX

        const val DEFAULT_REMOTE_SEARCH_NUM_RESULTS = 25
        const val DEFAULT_REPLY_AFTER_QUOTE = false
        const val DEFAULT_RINGTONE_URI = "content://settings/system/notification_sound"
        const val DEFAULT_SORT_ASCENDING = false

        @JvmStatic
        val DEFAULT_SORT_TYPE = SortType.SORT_DATE

        const val DEFAULT_STRIP_SIGNATURE = true

        const val DEFAULT_SYNC_INTERVAL = 15

        /**
         * Specifies how many messages will be shown in a folder by default. This number is set
         * on each new folder and can be incremented with "Load more messages..." by the
         * VISIBLE_LIMIT_INCREMENT
         */
        const val DEFAULT_VISIBLE_LIMIT = 25

        const val NO_OPENPGP_KEY: Long = 0

        const val UNASSIGNED_ACCOUNT_NUMBER = -1

        // TODO : Remove once storage is migrated to new format
        const val COLOR = 0x0099CC
    }
}

/** Reconciles periodic mail work with an account's committed polling settings. */
fun interface AccountMailSyncScheduler {
    suspend fun reconcile(account: LegacyAccount)
}

/** Identity changes only when this field changes or the account is replaced. */
class AccountOverviewChoice internal constructor(val value: String)

enum class AccountOverviewChoiceField {
    SHOW_PICTURES,
    REMOTE_SEARCH_LIMIT,
    ;

    private fun read(account: LegacyAccount): String = when (this) {
        SHOW_PICTURES -> account.showPictures.name
        REMOTE_SEARCH_LIMIT -> account.remoteSearchNumResults.toString()
    }

    fun update(account: LegacyAccount, value: String): LegacyAccount = when (this) {
        SHOW_PICTURES -> account.copy(showPictures = ShowPictures.valueOf(value))
        REMOTE_SEARCH_LIMIT -> account.copy(remoteSearchNumResults = value.toInt())
    }

    internal fun bind(account: LegacyAccount, previous: AccountOverviewChoice?): AccountOverviewChoice {
        val value = read(account)
        return previous?.takeIf { it.value == value } ?: AccountOverviewChoice(value)
    }
}

data class AccountOverviewChoices(
    val showPictures: AccountOverviewChoice,
    val remoteSearchLimit: AccountOverviewChoice,
) {
    operator fun get(field: AccountOverviewChoiceField): AccountOverviewChoice = when (field) {
        AccountOverviewChoiceField.SHOW_PICTURES -> showPictures
        AccountOverviewChoiceField.REMOTE_SEARCH_LIMIT -> remoteSearchLimit
    }

    companion object {
        fun bind(account: LegacyAccount, previous: AccountOverviewChoices? = null) = AccountOverviewChoices(
            showPictures = AccountOverviewChoiceField.SHOW_PICTURES.bind(account, previous?.showPictures),
            remoteSearchLimit = AccountOverviewChoiceField.REMOTE_SEARCH_LIMIT.bind(account, previous?.remoteSearchLimit),
        )
    }
}

/** Decoded once. No live account, identity or storage handle is cached. */
internal object AccountPreferences {
    private val values = buildMap<String, Any> {
        for (line in SettingsSearchNative.accountV1(0).lineSequence().filter(String::isNotEmpty)) {
            val (kind, key, raw) = line.split('\t')
            val value: Any = when (kind) {
                "b" -> raw.toBooleanStrict()
                "i" -> raw.toInt()
                "l" -> raw.toLong()
                "s" -> raw
                else -> error("Unknown account scalar")
            }
            check(put(key, value) == null)
        }
        check(size == 46)
    }
    fun flag(key: String) = values.getValue(key) as Boolean
    fun number(key: String) = values.getValue(key) as Int
    fun long(key: String) = values.getValue(key) as Long
    val ringtone = values.getValue("ringtone") as String
    val sort = SortType.entries[number("sortTypeEnum")]
    val pictures = ShowPictures.entries[number("showPicturesEnum")]
    val quote = QuoteStyle.entries[number("quoteStyle")]
    val expunge = Expunge.entries[number("expungePolicy")]
    val selection = SpecialFolderSelection.entries[number("folderSelection")]
    val light = NotificationLight.entries[number("notificationLight")]
    fun mode(key: String) = FolderMode.entries[number(key)]
}

@Suppress("MagicNumber")
enum class DeletePolicy(@JvmField val setting: Int) {
    NEVER(0),
    SEVEN_DAYS(1),
    ON_DELETE(2),
    MARK_AS_READ(3),
    ;

    companion object {
        fun fromInt(initialSetting: Int): DeletePolicy {
            return entries.find { it.setting == initialSetting } ?: error("DeletePolicy $initialSetting unknown")
        }
    }
}

/** Cached folders and pending commands still belong to this account's existing incoming mailbox. */
class ExistingMailboxScopeChangeException : IllegalStateException("Incoming mailbox requires a separate account")

enum class Expunge {
    EXPUNGE_IMMEDIATELY,
    EXPUNGE_MANUALLY,
    EXPUNGE_ON_POLL,
    ;

    fun toBackendExpungePolicy(): ExpungePolicy = when (this) {
        EXPUNGE_IMMEDIATELY -> ExpungePolicy.IMMEDIATELY
        EXPUNGE_MANUALLY -> ExpungePolicy.MANUALLY
        EXPUNGE_ON_POLL -> ExpungePolicy.ON_POLL
    }
}

internal object FixedAccountSettings {
    const val ALL_MESSAGES = 0
    val storageValues: Map<String, String> get() = BackupPolicy.account
    private val size = storageValues.getValue("maximumAutoDownloadMessageSize").toInt()
    private val idle = storageValues.getValue("idleRefreshMinutes").toInt()
    val DELETE_POLICY = DeletePolicy.fromInt(storageValues.getValue("deletePolicy").toInt())
    private val mark = storageValues.getValue("markMessageAsReadOnDelete").toBooleanStrict()
    private val format = MessageFormat.valueOf(storageValues.getValue("messageFormat"))
    private val sync = storageValues.getValue("notifyMailCheck").toBooleanStrict()

    fun applyTo(account: LegacyAccount): LegacyAccount = account.copy(
        maximumAutoDownloadMessageSize = size,
        idleRefreshMinutes = idle,
        deletePolicy = DELETE_POLICY,
        isMarkMessageAsReadOnDelete = mark,
        messageFormat = format,
        isMessageFormatAuto = AccountPreferences.flag("messageFormatAuto"),
        isNotifySync = sync,
    )
}

enum class FolderMode {
    NONE,
    ALL,
    FIRST_CLASS,
    FIRST_AND_SECOND_CLASS,
    NOT_SECOND_CLASS,
}

@Parcelize
data class Identity(
    val description: String? = null,
    val name: String? = null,
    val email: String? = null,
    val signature: String? = null,
    val signatureUse: Boolean = false,
    val signatureIsHtml: Boolean = false,
    val replyTo: String? = null,
) : Parcelable {
    // Display only: selection and persisted identity keep the original address.
    val senderAddressLabel: String get() = email.orEmpty().trim()
}

interface LegacyAccountRepository {
    /**
     * Returns a flow of the account with the specified [accountId].
     *
     * @param accountId The ID of the account.
     */
    fun observeById(accountId: AccountId): Flow<LegacyAccount?>

    /**
     * Atomically updates the account with the specified [accountId].
     *
     * [transform] receives the latest version of the account, and its result is saved, so no change made elsewhere in
     * the meantime is lost.
     *
     * @return The saved account, or `null` if no account with the specified [accountId] exists.
     */
    suspend fun update(accountId: AccountId, transform: (LegacyAccount) -> LegacyAccount): LegacyAccount?
}

enum class MessageFormat {
    TEXT,
    HTML,
    AUTO,
}

enum class QuoteStyle {
    PREFIX,
    HEADER,
}

enum class ShowPictures {
    NEVER,
    ALWAYS,
    ONLY_FROM_CONTACTS,
}

enum class SortType(val isDefaultAscending: Boolean) {
    SORT_DATE(false),
    SORT_ARRIVAL(false),
    SORT_SUBJECT(true),
    SORT_SENDER(true),
    SORT_UNREAD(true),
    SORT_FLAGGED(true),
    SORT_ATTACHMENT(true),
}
