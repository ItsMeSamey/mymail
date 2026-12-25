package app.smallthings.email.legacy.notification

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import app.smallthings.email.android.R
import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.core.android.account.AccountDefaultsProvider.Companion.UNASSIGNED_ACCOUNT_NUMBER
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.common.notification.NotificationActionTokens as Tokens
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.notification.NotificationSettings
import app.smallthings.email.feature.notification.api.NotificationId
import app.smallthings.email.legacy.mailstore.LocalStoreProvider
import app.smallthings.email.legacy.mailstore.NotificationMessage
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import kotlin.time.ExperimentalTime
import org.koin.android.ext.koin.androidApplication
import org.koin.core.qualifier.named
import org.koin.dsl.module

val coreNotificationModule = module {
    single {
        NotificationController(
            serverErrorNotificationController = get(),
            syncNotificationController = get(),
            sendFailedNotificationController = get(),
            newMailNotificationController = get(),
            logger = get(),
        )
    }
    single { NotificationManagerCompat.from(get()) }
    single {
        NotificationHelper(
            context = get(),
            notificationManager = get(),
            notificationChannelManager = get(),
            resourceProvider = get(),
            generalSettingsManager = get(),
            notificationIdRegistry = get(),
            accountManager = get(),
            logger = get(),
        )
    }
    single {
        NotificationChannelManager(
            accountManager = get(),
            backgroundExecutor = Executors.newSingleThreadExecutor(),
            notificationManager = get<Context>().getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager,
            resourceProvider = get(),
            notificationLightDecoder = get(),
            coroutineScope = get(named("AppCoroutineScope")),
        )
    }
    single {
        ServerErrorNotificationController(
            notificationHelper = get(),
            actionCreator = get(),
            resourceProvider = get(),
            accountManager = get(),
            notificationIdRegistry = get(),
        )
    }
    single {
        SyncNotificationController(
            notificationHelper = get(),
            actionBuilder = get(),
            resourceProvider = get(),
            outboxFolderManager = get(),
            iconResourceProvider = get(),
            accountManager = get(),
            notificationIdRegistry = get(),
        )
    }
    single {
        SendFailedNotificationController(
            notificationHelper = get(),
            actionBuilder = get(),
            resourceProvider = get(),
            generalSettingsManager = get(),
            outboxFolderManager = get(),
            accountManager = get(),
            notificationIdRegistry = get(),
        )
    }
    single {
        NewMailNotificationController(
            notificationManager = get(),
            newMailNotificationManager = get(),
            summaryNotificationCreator = get(),
            singleMessageNotificationCreator = get(),
        )
    }
    single {
        @OptIn(ExperimentalTime::class)
        NewMailNotificationManager(
            contentCreator = get(),
            notificationRepository = get(),
            baseNotificationDataCreator = get(),
            singleMessageNotificationDataCreator = get(),
            summaryNotificationDataCreator = get(),
            accountManager = get(),
            notificationIdRegistry = get(),
            clock = get(),
        )
    }
    factory {
        NotificationContentCreator(
            resourceProvider = get(),
            contactRepository = get(),
            messageListPreferencesManager = get(),
        )
    }
    factory { BaseNotificationDataCreator() }
    factory {
        SingleMessageNotificationDataCreator(
            interactionPreferences = get(),
            notificationPreference = get(),
            accountManager = get(),
            notificationIdRegistry = get(),
        )
    }
    factory {
        SummaryNotificationDataCreator(
            singleMessageNotificationDataCreator = get(),
            generalSettingsManager = get(),
        )
    }
    factory {
        SingleMessageNotificationCreator(
            notificationHelper = get(),
            actionCreator = get(),
            resourceProvider = get(),
            lockScreenNotificationCreator = get(),
            notificationPreferenceManager = get(),
            application = androidApplication(),
        )
    }
    factory {
        SummaryNotificationCreator(
            notificationHelper = get(),
            actionCreator = get(),
            lockScreenNotificationCreator = get(),
            singleMessageNotificationCreator = get(),
            resourceProvider = get(),
        )
    }
    factory { LockScreenNotificationCreator(notificationHelper = get(), resourceProvider = get()) }
    single {
        PushNotificationManager(
            context = get(),
            resourceProvider = get(),
            notificationChannelManager = get(),
            notificationManager = get(),
            iconResourceProvider = get(),
            logger = get(),
        )
    }
    single {
        NotificationDataStore(
            accountManager = get(),
            notificationIdRegistry = get(),
        )
    }
    factory<NotificationMessageProvider> {
        LocalStoreNotificationMessageProvider(
            localStoreProvider = get(),
        )
    }
    single {
        NotificationRepository(
            notificationStoreProvider = get(),
            notificationMessageProvider = get(),
            notificationContentCreator = get(),
            generalSettingsManager = get(),
            notificationDataStore = get(),
            accountManager = get(),
        )
    }
    factory { NotificationLightDecoder() }
    factory { NotificationVibrationDecoder() }
    factory {
        NotificationConfigurationConverter(notificationLightDecoder = get(), notificationVibrationDecoder = get())
    }
    factory {
        NotificationSettingsUpdater(
            notificationChannelManager = get(),
            notificationConfigurationConverter = get(),
            accountManager = get(),
        )
    }
    factory<BackgroundWorkNotificationController> {
        RealBackgroundWorkNotificationController(
            context = get(),
            resourceProvider = get(),
            notificationChannelManager = get(),
        )
    }

    single<AccountNotificationIdRegistry> {
        DefaultAccountNotificationIdRegistry(
            accountManager = get(),
        )
    }
}

/**
 * Registry for managing and allocating unique notification IDs for specific account-related notifications.
 *
 * This interface provides methods to either retrieve an existing notification ID or allocate a new one
 * for a given combination of account ID and notification kind. It ensures unique notification IDs are
 * assigned for each account and notification type.
 */
internal interface AccountNotificationIdRegistry {
    fun getOrAllocate(accountId: AccountId, kind: AccountNotificationKind): NotificationId

    fun getOrAllocate(accountId: AccountId, kind: AccountNotificationKind, index: Int): NotificationId

    /**
     * Returns the IDs of all new mail notifications of the account, or an empty list when its account number is
     * unknown, e.g. for an account removed before the app was restarted.
     */
    fun getAllNewMailNotificationIds(accountId: AccountId): List<NotificationId>
}

internal class DefaultAccountNotificationIdRegistry(
    private val accountManager: LegacyAccountManager,
) : AccountNotificationIdRegistry {
    // Notifications of a removed account must still be cancellable, so remember the last known account numbers
    private val lastKnownAccountNumbers = ConcurrentHashMap<AccountId, Int>()

    override fun getOrAllocate(
        accountId: AccountId,
        kind: AccountNotificationKind,
    ): NotificationId = allocate(accountId, NotificationIds.offset(kind, null))

    override fun getOrAllocate(
        accountId: AccountId,
        kind: AccountNotificationKind,
        index: Int,
    ): NotificationId {
        require(kind == AccountNotificationKind.SingleMessage) { "Only SingleMessage notifications have an index" }
        return allocate(accountId, NotificationIds.offset(kind, index))
    }

    override fun getAllNewMailNotificationIds(accountId: AccountId): List<NotificationId> {
        val accountNumber = findAccountNumber(accountId) ?: return emptyList()
        return NotificationIds.getAllMessageNotificationIds(accountNumber).map(::NotificationId)
    }

    private fun allocate(accountId: AccountId, offset: Int): NotificationId =
        NotificationId(NotificationIds.signedId(getAccountNumber(accountId), offset))

    private fun getAccountNumber(accountId: AccountId): Int {
        return requireNotNull(findAccountNumber(accountId)) { "Account not found" }
    }

    private fun findAccountNumber(accountId: AccountId): Int? {
        val account = accountManager.findById(accountId) ?: return lastKnownAccountNumbers[accountId]
        require(account.accountNumber != UNASSIGNED_ACCOUNT_NUMBER) { "Account number not assigned" }
        lastKnownAccountNumbers[accountId] = account.accountNumber
        return account.accountNumber
    }
}

internal enum class AccountNotificationKind {
    CertificateErrorIncoming,
    CertificateErrorOutgoing,
    AuthenticationErrorIncoming,
    AuthenticationErrorOutgoing,

    Sync,
    SendFailed,

    SingleMessage,

    NewMailSummary,
}

internal class AddNotificationResult private constructor(
    val notificationData: NotificationData,
    val notificationStoreOperations: List<NotificationStoreOperation>,
    val notificationHolder: NotificationHolder,
    val shouldCancelNotification: Boolean,
) {
    val cancelNotificationId: Int
        get() {
            check(shouldCancelNotification) { "shouldCancelNotification == false" }
            return notificationHolder.notificationId
        }

    companion object {
        fun newNotification(
            notificationData: NotificationData,
            notificationStoreOperations: List<NotificationStoreOperation>,
            notificationHolder: NotificationHolder,
        ): AddNotificationResult {
            return AddNotificationResult(
                notificationData,
                notificationStoreOperations,
                notificationHolder,
                shouldCancelNotification = false,
            )
        }

        fun replaceNotification(
            notificationData: NotificationData,
            notificationStoreOperations: List<NotificationStoreOperation>,
            notificationHolder: NotificationHolder,
        ): AddNotificationResult {
            return AddNotificationResult(
                notificationData,
                notificationStoreOperations,
                notificationHolder,
                shouldCancelNotification = true,
            )
        }
    }
}

interface BackgroundWorkNotificationController {
    val notificationId: Int

    fun createNotification(text: String): Notification
}

internal class BaseNotificationDataCreator {

    fun createBaseNotificationData(notificationData: NotificationData): BaseNotificationData {
        val account = notificationData.account
        return BaseNotificationData(
            accountId = account.id,
            messagesNotificationChannelVersion = account.messagesNotificationChannelVersion,
            groupKey = NotificationGroupKeys.getGroupKey(account),
            accountName = account.name?.takeIf { it.isNotBlank() } ?: account.email,
            color = account.profile.color,
            newMessagesCount = notificationData.newMessagesCount,
            lockScreenNotificationData = LockScreenNotificationData.MessageCount,
            appearance = createNotificationAppearance(account),
        )
    }

    private fun createNotificationAppearance(account: LegacyAccount): NotificationAppearance {
        return with(account.notificationSettings) {
            val vibrationPattern = vibration.systemPattern.takeIf { vibration.isEnabled }
            NotificationAppearance(
                ringtone = ringtone.takeIf { isRingEnabled },
                vibrationPattern = vibrationPattern,
                ledColor = account.notificationSettings.light.toColor(account.profile.color),
            )
        }
    }
}

internal class LocalStoreNotificationMessageProvider(
    private val localStoreProvider: LocalStoreProvider,
) : NotificationMessageProvider {
    override fun getNotificationMessages(accountId: AccountId): List<NotificationMessage> {
        return localStoreProvider.getInstance(accountId).notificationMessages
    }
}

internal class LockScreenNotificationCreator(
    private val notificationHelper: NotificationHelper,
    private val resourceProvider: NotificationResourceProvider,
) {
    fun configureLockScreenNotification(
        builder: NotificationCompat.Builder,
        baseNotificationData: BaseNotificationData,
    ) {
        // Android decides whether the private content or this count-only version is visible.
        // Build independently: never copy sender, account, picture, style, ticker, or actions.
        val count = baseNotificationData.newMessagesCount
        val publicNotification = notificationHelper.createNotificationBuilder(
            baseNotificationData.accountId,
            NotificationChannelManager.ChannelType.MESSAGES,
            baseNotificationData.messagesNotificationChannelVersion,
        )
            .setSmallIcon(resourceProvider.iconNewMail)
            .setNumber(count)
            .setContentTitle(resourceProvider.newMessagesTitle(count))
            .setCategory(NotificationCompat.CATEGORY_EMAIL)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setSilent(true)
            .build()

        builder.setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
        builder.setPublicVersion(publicNotification)
    }
}

internal data class NewMailNotificationData(
    val cancelNotificationIds: List<Int>,
    val baseNotificationData: BaseNotificationData,
    val singleNotificationData: List<SingleNotificationData>,
    val summaryNotificationData: SummaryNotificationData?,
)

internal data class BaseNotificationData(
    val accountId: AccountId,
    val accountName: String,
    val messagesNotificationChannelVersion: Int,
    val groupKey: String,
    val color: Int,
    val newMessagesCount: Int,
    val lockScreenNotificationData: LockScreenNotificationData,
    val appearance: NotificationAppearance,
)

internal sealed interface LockScreenNotificationData {
    object None : LockScreenNotificationData
    object AppName : LockScreenNotificationData
    object Public : LockScreenNotificationData
    object MessageCount : LockScreenNotificationData
    data class SenderNames(val senderNames: String) : LockScreenNotificationData
}

internal data class NotificationAppearance(
    val ringtone: String?,
    val vibrationPattern: LongArray?,
    val ledColor: Int?,
)

internal data class SingleNotificationData(
    val notificationId: Int,
    val isSilent: Boolean,
    val timestamp: Long,
    val content: NotificationContent,
    val actionPlan: NotificationActionPlan,
    val addLockScreenNotification: Boolean,
)

internal sealed interface SummaryNotificationData

internal data class SummarySingleNotificationData(
    val singleNotificationData: SingleNotificationData,
) : SummaryNotificationData

internal data class SummaryInboxNotificationData(
    val notificationId: Int,
    val isSilent: Boolean,
    val timestamp: Long,
    val content: List<CharSequence>,
    val additionalMessagesCount: Int,
    val messageReferences: List<MessageReference>,
    val actionPlan: NotificationActionPlan,
) : SummaryNotificationData {
    init { actionPlan.validateSummary() }
}

/** The settings reorder controller uses stable numeric IDs. Preferences store tokens. */
internal enum class NotificationAction(
    val token: String,
    val nativeId: Int,
    @StringRes val labelRes: Int,
    @DrawableRes val iconRes: Int,
) {
    Reply(Tokens.REPLY, 1, R.string.notification_action_reply, R.drawable.ic_reply),
    MarkAsRead(Tokens.MARK_AS_READ, 2, R.string.notification_action_mark_as_read, R.drawable.ic_mark_email_read),
    Delete(Tokens.DELETE, 3, R.string.notification_action_delete, R.drawable.ic_delete),
    Archive(Tokens.ARCHIVE, 5, R.string.notification_action_archive, R.drawable.ic_archive),
    Spam(Tokens.SPAM, 6, R.string.notification_action_spam, R.drawable.ic_report),
    Star(Tokens.STAR, 4, R.string.notification_action_star, R.drawable.ic_star);

    companion object {
        fun fromToken(token: String) = entries.firstOrNull { it.token == token }
        fun fromNative(id: Int) = entries.first { it.nativeId == id }

        private val supported = Tokens.DEFAULT_ORDER.map { it to requireNotNull(fromToken(it)) }
        fun settingsOrder(tokens: List<String>) = Tokens.normalizeOrder(tokens, supported)
    }
}

/**
 * Converts the [NotificationConfiguration] read from a `NotificationChannel` into a [NotificationSettings] instance.
 */
class NotificationConfigurationConverter(
    private val notificationLightDecoder: NotificationLightDecoder,
    private val notificationVibrationDecoder: NotificationVibrationDecoder,
) {
    fun convert(
        account: LegacyAccount,
        notificationConfiguration: NotificationConfiguration,
    ): NotificationSettings {
        val light = notificationLightDecoder.decode(
            isBlinkLightsEnabled = notificationConfiguration.isBlinkLightsEnabled,
            lightColor = notificationConfiguration.lightColor,
            accountColor = account.profile.color,
        )

        val vibration = notificationVibrationDecoder.decode(
            isVibrationEnabled = notificationConfiguration.isVibrationEnabled,
            systemPattern = notificationConfiguration.vibrationPattern,
        )

        return NotificationSettings(
            isRingEnabled = notificationConfiguration.sound != null,
            ringtone = notificationConfiguration.sound?.toString(),
            light = light,
            vibration = vibration,
        )
    }
}
