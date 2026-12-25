package app.smallthings.email.legacy.notification

import android.text.SpannableStringBuilder
import androidx.core.app.NotificationManagerCompat
import app.smallthings.email.compat.core.android.common.contact.ContactRepository
import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.compat.legacy.message.extractors.PreviewResult.PreviewType
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.preference.LockScreenNotificationVisibility
import app.smallthings.email.core.preference.display.visualSettings.message.list.MessageListPreferencesManager
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.legacy.helper.MessageHelper
import app.smallthings.email.legacy.mail.Address
import app.smallthings.email.legacy.mail.Message
import app.smallthings.email.legacy.mailstore.LocalMessage
import app.smallthings.email.legacy.mailstore.NotificationMessage
import kotlin.time.Clock
import kotlin.time.ExperimentalTime
import org.koin.dsl.module

val notificationModule = module {
    single<NotificationActionCreator> {
        LegacyMailNotificationActionCreator(
            context = get(),
            defaultFolderProvider = get(),
            accountManager = get(),
            generalSettingsManager = get(),
        )
    }
    single<NotificationResourceProvider> { LegacyMailNotificationResourceProvider(get()) }
    single<NotificationStrategy> {
        LegacyMailNotificationStrategy(
            generalSettingsManager = get(),
            accountManager = get(),
        )
    }
}

/**
 * Handle notifications for new messages.
 */
internal class NewMailNotificationController(
    private val notificationManager: NotificationManagerCompat,
    private val newMailNotificationManager: NewMailNotificationManager,
    private val summaryNotificationCreator: SummaryNotificationCreator,
    private val singleMessageNotificationCreator: SingleMessageNotificationCreator,
) {
    @Synchronized
    fun restoreNewMailNotifications(accounts: List<AccountId>) = NotificationPublication.publish {
        for (account in accounts) {
            val notificationData = newMailNotificationManager.restoreNewMailNotifications(account)

            if (notificationData != null) {
                processNewMailNotificationData(notificationData)
            }
        }
    }

    @Synchronized
    fun addNewMailNotification(accountId: AccountId, message: LocalMessage, silent: Boolean) = NotificationPublication.publish {
        val notificationData = newMailNotificationManager.addNewMailNotification(accountId, message, silent)

        if (notificationData != null) {
            processNewMailNotificationData(notificationData)
        }
    }

    @Synchronized
    fun removeNewMailNotifications(
        accountId: AccountId,
        clearNewMessageState: Boolean,
        selector: (List<MessageReference>) -> List<MessageReference>,
    ) = NotificationPublication.publish {
        val notificationData = newMailNotificationManager.removeNewMailNotifications(
            accountId,
            clearNewMessageState,
            selector,
        )

        if (notificationData != null) {
            processNewMailNotificationData(notificationData)
        }
    }

    @Synchronized
    fun clearNewMailNotifications(accountId: AccountId, clearNewMessageState: Boolean) = NotificationPublication.publish {
        val cancelNotificationIds =
            newMailNotificationManager.clearNewMailNotifications(accountId, clearNewMessageState)

        cancelNotifications(cancelNotificationIds)
    }

    private fun processNewMailNotificationData(notificationData: NewMailNotificationData) {
        cancelNotifications(notificationData.cancelNotificationIds)

        for (singleNotificationData in notificationData.singleNotificationData) {
            createSingleNotification(notificationData.baseNotificationData, singleNotificationData)
        }

        notificationData.summaryNotificationData?.let { summaryNotificationData ->
            createSummaryNotification(notificationData.baseNotificationData, summaryNotificationData)
        }
    }

    private fun cancelNotifications(notificationIds: List<Int>) {
        for (notificationId in notificationIds) {
            notificationManager.cancel(notificationId)
        }
    }

    private fun createSingleNotification(
        baseNotificationData: BaseNotificationData,
        singleNotificationData: SingleNotificationData,
    ) {
        singleMessageNotificationCreator.createSingleNotification(baseNotificationData, singleNotificationData)
    }

    private fun createSummaryNotification(
        baseNotificationData: BaseNotificationData,
        summaryNotificationData: SummaryNotificationData,
    ) {
        summaryNotificationCreator.createSummaryNotification(baseNotificationData, summaryNotificationData)
    }
}

/**
 * LocalStore.notifyChange can synchronously reenter this controller. Finish Android
 * cancellation, singles and summary before publishing the list refresh. Nested
 * commits append to this thread's drain; no account or database handles outlive it.
 */
internal object NotificationPublication {
    private val pending = ThreadLocal<ArrayDeque<() -> Unit>>()

    fun committed(refresh: () -> Unit) {
        val queue = pending.get()
        if (queue == null) refresh() else queue.addLast(refresh)
    }

    fun publish(post: () -> Unit) {
        if (pending.get() != null) return post()
        val queue = ArrayDeque<() -> Unit>()
        pending.set(queue)
        try {
            var failure: Throwable? = null
            fun attempt(action: () -> Unit) {
                try {
                    action()
                } catch (error: Throwable) {
                    if (error is InterruptedException) Thread.currentThread().interrupt()
                    val first = failure
                    if (first == null) failure = error else if (first !== error) first.addSuppressed(error)
                }
            }
            attempt(post)
            while (queue.isNotEmpty()) attempt(queue.removeFirst())
            failure?.let { throw it }
        } finally {
            pending.remove()
        }
    }
}

/**
 * Manages notifications for new messages
 */
internal class NewMailNotificationManager
@OptIn(ExperimentalTime::class)
constructor(
    private val contentCreator: NotificationContentCreator,
    private val notificationRepository: NotificationRepository,
    private val baseNotificationDataCreator: BaseNotificationDataCreator,
    private val singleMessageNotificationDataCreator: SingleMessageNotificationDataCreator,
    private val summaryNotificationDataCreator: SummaryNotificationDataCreator,
    private val accountManager: LegacyAccountManager,
    private val notificationIdRegistry: AccountNotificationIdRegistry,
    private val clock: Clock,
) {
    fun restoreNewMailNotifications(accountId: AccountId): NewMailNotificationData? {
        val notificationData = notificationRepository.restoreNotifications(accountId) ?: return null

        val addLockScreenNotification = notificationData.isSingleMessageNotification
        val singleNotificationDataList = notificationData.activeNotifications.map { notificationHolder ->
            createSingleNotificationData(
                accountId = accountId,
                notificationId = notificationHolder.notificationId,
                content = notificationHolder.content,
                timestamp = notificationHolder.timestamp,
                addLockScreenNotification = addLockScreenNotification,
            )
        }

        return NewMailNotificationData(
            cancelNotificationIds = emptyList(),
            baseNotificationData = createBaseNotificationData(notificationData),
            singleNotificationData = singleNotificationDataList,
            summaryNotificationData = createSummaryNotificationData(notificationData, silent = true),
        )
    }

    fun addNewMailNotification(
        accountId: AccountId,
        message: LocalMessage,
        silent: Boolean,
    ): NewMailNotificationData? {
        val account = accountManager.findById(accountId) ?: return null
        val isFromSelf = account.isAnIdentity(message.from)
        val content = contentCreator.createFromMessage(message, isFromSelf)

        return notificationRepository.addNotification(accountId, content, timestamp = now())?.let { result ->
            val singleNotificationData = createSingleNotificationData(
                accountId = accountId,
                notificationId = result.notificationHolder.notificationId,
                content = result.notificationHolder.content,
                timestamp = result.notificationHolder.timestamp,
                addLockScreenNotification = result.notificationData.isSingleMessageNotification,
            )

            NewMailNotificationData(
                cancelNotificationIds = if (result.shouldCancelNotification) {
                    listOf(result.cancelNotificationId)
                } else {
                    emptyList()
                },
                baseNotificationData = createBaseNotificationData(result.notificationData),
                singleNotificationData = listOf(singleNotificationData),
                summaryNotificationData = createSummaryNotificationData(result.notificationData, silent),
            )
        }
    }

    fun removeNewMailNotifications(
        accountId: AccountId,
        clearNewMessageState: Boolean,
        selector: (List<MessageReference>) -> List<MessageReference>,
    ): NewMailNotificationData? {
        val result = notificationRepository.removeNotifications(accountId, clearNewMessageState, selector)
            ?: return null

        val cancelNotificationIds = when {
            result.notificationData.isEmpty() -> {
                result.cancelNotificationIds + getNewMailSummaryNotificationId(accountId)
            }
            else -> {
                result.cancelNotificationIds
            }
        }

        val singleNotificationData = result.notificationHolders.map { notificationHolder ->
            createSingleNotificationData(
                accountId = accountId,
                notificationId = notificationHolder.notificationId,
                content = notificationHolder.content,
                timestamp = notificationHolder.timestamp,
                addLockScreenNotification = result.notificationData.isSingleMessageNotification,
            )
        }

        return NewMailNotificationData(
            cancelNotificationIds = cancelNotificationIds,
            baseNotificationData = createBaseNotificationData(result.notificationData),
            singleNotificationData = singleNotificationData,
            summaryNotificationData = createSummaryNotificationData(result.notificationData, silent = true),
        )
    }

    fun clearNewMailNotifications(accountId: AccountId, clearNewMessageState: Boolean): List<Int> {
        if (!notificationRepository.clearNotifications(accountId, clearNewMessageState)) return emptyList()
        return notificationIdRegistry.getAllNewMailNotificationIds(accountId).map { it.value }
    }

    private fun getNewMailSummaryNotificationId(accountId: AccountId): Int {
        return notificationIdRegistry.getOrAllocate(accountId, AccountNotificationKind.NewMailSummary).value
    }

    private fun createBaseNotificationData(notificationData: NotificationData): BaseNotificationData {
        return baseNotificationDataCreator.createBaseNotificationData(notificationData)
    }

    private fun createSingleNotificationData(
        accountId: AccountId,
        notificationId: Int,
        content: NotificationContent,
        timestamp: Long,
        addLockScreenNotification: Boolean,
    ): SingleNotificationData {
        return singleMessageNotificationDataCreator.createSingleNotificationData(
            accountId,
            notificationId,
            content,
            timestamp,
            addLockScreenNotification,
        )
    }

    private fun createSummaryNotificationData(data: NotificationData, silent: Boolean): SummaryNotificationData? {
        return if (data.isEmpty()) {
            null
        } else {
            summaryNotificationDataCreator.createSummaryNotificationData(data, silent)
        }
    }

    @OptIn(ExperimentalTime::class)
    private fun now(): Long = clock.now().toEpochMilliseconds()
}

internal data class NotificationContent(
    val messageReference: MessageReference,
    val sender: Address,
    val subject: String,
    val preview: CharSequence,
    val summary: CharSequence,
)

internal class NotificationContentCreator(
    private val resourceProvider: NotificationResourceProvider,
    private val contactRepository: ContactRepository,
    private val messageListPreferencesManager: MessageListPreferencesManager,
) {
    fun createFromMessage(message: LocalMessage, isFromSelf: Boolean): NotificationContent {
        val sender = getMessageSender(message, isFromSelf)

        return NotificationContent(
            messageReference = message.makeMessageReference(),
            sender = sender,
            subject = getMessageSubject(message),
            preview = getMessagePreview(message),
            summary = buildMessageSummary(sender.personal, getMessageSubject(message)),
        )
    }

    private fun getMessagePreview(message: LocalMessage): CharSequence {
        val snippet = getPreview(message)
        if (message.subject.isNullOrEmpty() && snippet != null) {
            return snippet
        }

        return SpannableStringBuilder().apply {
            val displaySubject = getMessageSubject(message)
            append(displaySubject)

            if (snippet != null) {
                append('\n')
                append(snippet)
            }
        }
    }

    private fun getPreview(message: LocalMessage): String? {
        val previewType = message.previewType ?: error("previewType == null")
        return when (previewType) {
            PreviewType.NONE, PreviewType.ERROR -> null
            PreviewType.TEXT -> message.preview
            PreviewType.ENCRYPTED -> resourceProvider.previewEncrypted()
        }
    }

    private fun buildMessageSummary(sender: String?, subject: String): CharSequence {
        return if (sender == null) {
            subject
        } else {
            SpannableStringBuilder().apply {
                append(sender)
                append(" ")
                append(subject)
            }
        }
    }

    private fun getMessageSubject(message: Message): String {
        val subject = message.subject.orEmpty()
        return subject.ifEmpty { resourceProvider.noSubject() }
    }

    @Suppress("ReturnCount")
    private fun getMessageSender(message: Message, isFromSelf: Boolean): Address {
        val messageListPreferences = messageListPreferencesManager.getConfig()
        val localContactRepository = if (messageListPreferences.isShowContactName) contactRepository else null

        val fromAddresses = message.from
        if (!fromAddresses.isNullOrEmpty()) {
            if (!isFromSelf) {
                val firstFrom = fromAddresses.first()
                val personal = MessageHelper.toFriendly(
                    firstFrom,
                    messageListPreferences.isShowCorrespondentNames,
                    localContactRepository,
                )
                return Address(firstFrom.address, personal)
            }
        }

        if (isFromSelf) {
            // show To: if the message was sent from me
            val recipients = message.getRecipients(Message.RecipientType.TO)
            if (!recipients.isNullOrEmpty()) {
                val firstRecipient = recipients.first()
                val recipientDisplayName = MessageHelper.toFriendly(
                    address = firstRecipient,
                    isShowCorrespondentNames = messageListPreferences.isShowCorrespondentNames,
                    contactRepository = localContactRepository,
                )
                val personal = resourceProvider.recipientDisplayName(recipientDisplayName)
                return Address(firstRecipient.address, personal)
            }
        }

        return Address("no.sender@example.com", resourceProvider.noSender())
    }
}

/**
 * Holds information about active and inactive new message notifications of an account.
 */
internal data class NotificationData(
    val account: LegacyAccount,
    val activeNotifications: List<NotificationHolder>,
    val inactiveNotifications: List<InactiveNotificationHolder>,
    val lockScreenNotificationVisibility: LockScreenNotificationVisibility,
) {
    val newMessagesCount: Int
        get() = activeNotifications.size + inactiveNotifications.size

    val isSingleMessageNotification: Boolean
        get() = activeNotifications.size == 1

    val messageReferences: List<MessageReference>
        get() {
            return buildList(capacity = newMessagesCount) {
                for (activeNotification in activeNotifications) {
                    add(activeNotification.content.messageReference)
                }
                for (inactiveNotification in inactiveNotifications) {
                    add(inactiveNotification.content.messageReference)
                }
            }
        }

    val activeMessageReferences: List<MessageReference>
        get() = activeNotifications.map { it.content.messageReference }

    fun isEmpty() = activeNotifications.isEmpty()

    companion object {
        fun create(account: LegacyAccount): NotificationData {
            return NotificationData(
                account = account,
                activeNotifications = emptyList(),
                inactiveNotifications = emptyList(),
                lockScreenNotificationVisibility = LockScreenNotificationVisibility.MESSAGE_COUNT,
            )
        }
    }
}

object NotificationGroupKeys {
    private const val NOTIFICATION_GROUP_KEY_PREFIX = "newMailNotifications-"

    fun getGroupKey(account: LegacyAccount): String {
        return NOTIFICATION_GROUP_KEY_PREFIX + account.accountNumber
    }
}

internal data class NotificationHolder(
    val notificationId: Int,
    val timestamp: Long,
    val content: NotificationContent,
)

internal data class InactiveNotificationHolder(
    val timestamp: Long,
    val content: NotificationContent,
)

/**
 * Provides the persisted new message notifications of an account.
 */
internal fun interface NotificationMessageProvider {
    fun getNotificationMessages(accountId: AccountId): List<NotificationMessage>
}

typealias RemovalPlan = ((MessageReference, Long) -> Boolean) -> List<NotificationStoreOperation>

interface NotificationStore {
    fun persistRemoval(updateNewMessageState: Boolean, plan: RemovalPlan): Boolean
    fun persistNotificationChanges(
        operations: List<NotificationStoreOperation>,
        updateNewMessageState: Boolean = false,
    ): Boolean
    fun clearNotifications(clearNewMessageState: Boolean): Boolean
}

interface NotificationStoreProvider {
    fun getNotificationStore(accountId: AccountId): NotificationStore
}

internal data class RemoveNotificationsResult(
    val notificationData: NotificationData,
    val notificationStoreOperations: List<NotificationStoreOperation>,
    val notificationHolders: List<NotificationHolder>,
    val cancelNotificationIds: List<Int>,
)
