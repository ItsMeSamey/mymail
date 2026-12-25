package app.smallthings.email.legacy.notification

import android.app.Notification
import androidx.core.app.NotificationCompat
import app.smallthings.email.backend.MailNativeLibrary
import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.preference.LockScreenNotificationVisibility
import app.smallthings.email.core.preference.NotificationQuickDelete
import app.smallthings.email.core.preference.interaction.InteractionSettingsPreferenceManager
import app.smallthings.email.core.preference.notification.NotificationPreferenceManager
import app.smallthings.email.feature.account.AccountId

internal val MAX_NUMBER_OF_NEW_MESSAGE_NOTIFICATIONS: Int get() = NotificationIds.maxActive

/**
 * Stores information about new message notifications for all accounts.
 *
 * We only use a limited number of system notifications per account (see [MAX_NUMBER_OF_NEW_MESSAGE_NOTIFICATIONS]);
 * those are called active notifications. The rest are called inactive notifications. When an active notification is
 * removed, the latest inactive notification is promoted to an active notification.
 */
internal class NotificationDataStore(
    private val accountManager: LegacyAccountManager,
    private val notificationIdRegistry: AccountNotificationIdRegistry,
) {
    // A null entry means restoration was rejected. Retry the read on the
    // next request; never replace damaged durable rows with an empty snapshot.
    private val notificationDataMap = mutableMapOf<AccountId, NotificationData?>()

    @Synchronized
    fun isAccountInitialized(accountId: AccountId): Boolean {
        return notificationDataMap[accountId] != null
    }

    @Synchronized
    fun initializeAccount(
        accountId: AccountId,
        activeNotifications: List<NotificationHolder>,
        inactiveNotifications: List<InactiveNotificationHolder>,
        lockScreenNotificationVisibility: LockScreenNotificationVisibility,
    ): NotificationData? {
        if (notificationDataMap[accountId] != null) return null
        notificationDataMap[accountId] = null
        val account = accountManager.findById(accountId)?.takeIf { it.id == accountId } ?: return null
        if (activeNotifications.size > MAX_NUMBER_OF_NEW_MESSAGE_NOTIFICATIONS) return null
        val seen = HashSet<MessageReference>()
        val slots = HashSet<Int>()
        fun accept(ref: MessageReference) = ref.accountId == accountId && seen.add(ref)
        val active = buildList<NotificationHolder> {
            for (row in activeNotifications) {
                if (!accept(row.content.messageReference) || !slots.add(row.notificationId)) return null
                add(row)
            }
        }
        val inactive = buildList<InactiveNotificationHolder> {
            for (row in inactiveNotifications) {
                if (!accept(row.content.messageReference)) return null
                add(row)
            }
        }
        return NotificationData(
            account,
            active,
            inactive,
            lockScreenNotificationVisibility,
        ).also { notificationData ->
            notificationDataMap[accountId] = notificationData
        }
    }

    @Synchronized
    fun addNotification(
        accountId: AccountId,
        content: NotificationContent,
        timestamp: Long,
    ): AddNotificationResult? {
        val data = getNotificationData(accountId) ?: return null
        val reference = content.messageReference
        if (reference.accountId != accountId) return null
        val active = data.activeNotifications
        val inactive = data.inactiveNotifications
        val hit = active.indexOfFirst { it.content.messageReference == reference }
        val hidden = if (hit >= 0) -1 else inactive.indexOfFirst { it.content.messageReference == reference }
        MailNativeLibrary.load()
        val slot = arrivalV1(active.size, hit, hidden >= 0)
        if (slot >= 0) {
            val holder = active[slot].copy(content = content)
            val next = data.copy(activeNotifications = active.toMutableList().apply { set(slot, holder) })
            notificationDataMap[accountId] = next
            return AddNotificationResult.newNotification(next, emptyList(), holder)
        }
        if (slot == REFRESH_INACTIVE) {
            notificationDataMap[accountId] = data.copy(
                inactiveNotifications = inactive.toMutableList().apply { set(hidden, get(hidden).copy(content = content)) },
            )
            return null
        }

        val displaced = when (slot) {
            REUSE_ID -> active.last()
            NEW_ID -> null
            else -> error("Invalid notification slot")
        }
        val id = displaced?.notificationId ?: data.getNewNotificationId()
        if (notificationDataMap[accountId] !== data) return null
        val holder = NotificationHolder(id, timestamp, content)
        val operations = buildList<NotificationStoreOperation> {
            if (displaced != null) {
                add(NotificationStoreOperation.ChangeToInactive(
                    displaced.content.messageReference, displaced.notificationId, displaced.timestamp,
                ))
            }
            add(NotificationStoreOperation.Add(reference, id, timestamp))
        }
        val next = data.copy(
            activeNotifications = listOf(holder) + if (displaced == null) active else active.dropLast(1),
            inactiveNotifications = if (displaced == null) {
                inactive
            } else {
                listOf(InactiveNotificationHolder(displaced.timestamp, displaced.content)) + inactive
            },
        )
        notificationDataMap[accountId] = next
        return if (displaced == null) {
            AddNotificationResult.newNotification(next, operations, holder)
        } else {
            AddNotificationResult.replaceNotification(next, operations, holder)
        }
    }

    @Suppress("LongMethod", "ReturnCount")
    @Synchronized
    fun removeNotifications(
        accountId: AccountId,
        persist: (RemovalPlan) -> Boolean,
        selector: (List<MessageReference>) -> List<MessageReference>,
    ): RemoveNotificationsResult? {
        val data = getNotificationData(accountId) ?: return null
        if (data.isEmpty()) return null
        val references = data.messageReferences
        val selected = selector(references)
        if (selected.isEmpty()) return null

        // Resolve the caller's message identities once. Native receives only
        // positions in this account snapshot, never a persistent handle.
        val positions = HashMap<MessageReference, Int>(references.size)
        references.forEachIndexed { index, ref ->
            if (ref.accountId == accountId) positions.putIfAbsent(ref, index)
        }
        val active = data.activeNotifications
        val inactive = data.inactiveNotifications
        val words = IntArray(Math.addExact(references.size, active.size + 2))
        var count = 0
        for (ref in selected) {
            val index = positions.remove(ref) ?: continue
            words[count++] = index
        }
        if (count == 0 || notificationDataMap[accountId] !== data) return null
        // The selector ran once, outside SQL. Only the fixed snapshot and the
        // Rust promotion probe run inside the same writer as the resulting batch.
        var result: RemoveNotificationsResult? = null
        val committed = persist { stale ->
            var vacancies = (0 until count).count { words[it] < active.size }
            val discarded = mutableSetOf<MessageReference>()
            for (candidate in inactive) {
                if (vacancies == 0) break
                val ref = candidate.content.messageReference
                val index = positions[ref] ?: continue
                if (stale(ref, candidate.timestamp)) {
                    discarded.add(ref)
                    words[count++] = index
                } else {
                    vacancies--
                }
            }
            val next = planRemoval(data, words, count, discarded)
            result = next
            next.notificationStoreOperations
        }
        if (!committed) return null
        val removal = checkNotNull(result)
        notificationDataMap[accountId] = removal.notificationData
        return removal
    }

    private fun planRemoval(
        data: NotificationData,
        words: IntArray,
        count: Int,
        discarded: Set<MessageReference>,
    ): RemoveNotificationsResult {
        val active = data.activeNotifications
        val inactive = data.inactiveNotifications
        MailNativeLibrary.load()
        val end = removalV1(active.size, count, words)
        check(end in 2..words.size)
        val operations = mutableListOf<NotificationStoreOperation>()
        val promoted = mutableListOf<NotificationHolder>()
        val canceled = mutableListOf<Int>()
        val remaining = active.toMutableList()
        var cursor = 2
        repeat(words[0]) {
            val old = inactive[words[cursor++]]
            val ref = old.content.messageReference
            operations.add(NotificationStoreOperation.Remove(ref, null, old.timestamp, stale = ref in discarded))
        }
        repeat(words[1]) {
            val old = active[words[cursor++]]
            val replacement = words[cursor++]
            remaining.remove(old)
            canceled.add(old.notificationId)
            operations.add(NotificationStoreOperation.Remove(old.content.messageReference, old.notificationId, old.timestamp))
            if (replacement >= 0) {
                val source = inactive[replacement]
                val holder = NotificationHolder(old.notificationId, source.timestamp, source.content)
                remaining.add(holder)
                promoted.add(holder)
                operations.add(NotificationStoreOperation.ChangeToActive(
                    source.content.messageReference, old.notificationId, source.timestamp,
                ))
            }
        }
        val next = data.copy(
            activeNotifications = remaining,
            inactiveNotifications = List(end - cursor) { inactive[words[cursor + it]] },
        )
        return RemoveNotificationsResult(next, operations, promoted, canceled)
    }

    @Synchronized
    fun clearNotifications(accountId: AccountId) {
        notificationDataMap.remove(accountId)
    }

    /**
     * Returns the notification data with the latest version of the account.
     *
     * The account can change while notifications are shown (e.g. a new notification channel version after changing the
     * ringtone), so the cached copy is refreshed. Returns `null` when the account no longer exists, e.g. when it was
     * removed while new mail was being processed.
     */
    private fun getNotificationData(accountId: AccountId): NotificationData? {
        val account = accountManager.findById(accountId)?.takeIf { it.id == accountId } ?: return null
        val saved = notificationDataMap[accountId]
        if (saved == null && notificationDataMap.containsKey(accountId)) return null
        val notificationData = saved?.copy(account = account) ?: NotificationData.create(account)
        notificationDataMap[accountId] = notificationData
        return notificationData
    }

    private fun NotificationData.getNewNotificationId(): Int {
        val notificationIdsInUse = activeNotifications.map { it.notificationId }.toSet()
        for (index in 0 until MAX_NUMBER_OF_NEW_MESSAGE_NOTIFICATIONS) {
            val notificationId = notificationIdRegistry.getOrAllocate(
                account.id,
                AccountNotificationKind.SingleMessage,
                index,
            ).value
            if (notificationId !in notificationIdsInUse) {
                return notificationId
            }
        }

        throw AssertionError("getNewNotificationId() called with no free notification ID")
    }

    private external fun arrivalV1(active: Int, hit: Int, overflowHit: Boolean): Int
    private external fun removalV1(active: Int, count: Int, words: IntArray): Int

    private companion object {
        const val REFRESH_INACTIVE = -1
        const val NEW_ID = -2
        const val REUSE_ID = -3
    }
}

internal class ServerErrorNotificationController(
    private val notificationHelper: NotificationHelper,
    private val actionCreator: NotificationActionCreator,
    private val resourceProvider: NotificationResourceProvider,
    private val accountManager: LegacyAccountManager,
    private val notificationIdRegistry: AccountNotificationIdRegistry,
) {
    fun showCertificateErrorNotification(accountId: AccountId, incoming: Boolean) {
        val account = accountManager.findById(accountId) ?: return

        val id = notificationIdRegistry.getOrAllocate(accountId, certificateKind(incoming)).value
        post(
            account, incoming, id,
            title = resourceProvider.certificateErrorTitle(account.profile.name),
            text = resourceProvider.certificateErrorBody(),
            publicTitle = resourceProvider.certificateErrorTitle(),
        )
    }

    fun showAuthenticationErrorNotification(accountId: AccountId, incoming: Boolean) {
        val account = accountManager.findById(accountId) ?: return
        val id = notificationIdRegistry.getOrAllocate(accountId, authenticationKind(incoming)).value
        val title = resourceProvider.authenticationErrorTitle()
        post(account, incoming, id, title, resourceProvider.authenticationErrorBody(account.profile.name), publicTitle = title)
    }

    fun clearCertificateErrorNotifications(accountId: AccountId, incoming: Boolean) {
        clear(accountId, certificateKind(incoming))
    }

    fun clearAuthenticationErrorNotification(accountId: AccountId, incoming: Boolean) {
        clear(accountId, authenticationKind(incoming))
    }

    private fun certificateKind(incoming: Boolean) =
        if (incoming) AccountNotificationKind.CertificateErrorIncoming else AccountNotificationKind.CertificateErrorOutgoing

    private fun authenticationKind(incoming: Boolean) =
        if (incoming) AccountNotificationKind.AuthenticationErrorIncoming else AccountNotificationKind.AuthenticationErrorOutgoing

    private fun clear(accountId: AccountId, kind: AccountNotificationKind) {
        val id = notificationIdRegistry.getOrAllocate(accountId, kind).value
        notificationHelper.getNotificationManager().cancel(id)
    }

    private fun post(
        account: LegacyAccount,
        incoming: Boolean,
        notificationId: Int,
        title: String,
        text: String,
        publicTitle: String,
    ) {
        val editServerSettingsPendingIntent = if (incoming) {
            actionCreator.getEditIncomingServerSettingsIntent(account)
        } else {
            actionCreator.getEditOutgoingServerSettingsIntent(account)
        }

        val notificationBuilder = notificationHelper
            .createNotificationBuilder(
                account.id,
                NotificationChannelManager.ChannelType.MISCELLANEOUS,
                account.messagesNotificationChannelVersion,
            )
            .setSmallIcon(resourceProvider.iconWarning)
            .setColor(account.profile.color)
            .setWhen(System.currentTimeMillis())
            .setAutoCancel(true)
            .setTicker(title)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(editServerSettingsPendingIntent)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setPublicVersion(createLockScreenNotification(account, publicTitle))
            .setCategory(NotificationCompat.CATEGORY_ERROR)
            .setErrorAppearance()

        notificationHelper.notify(notificationId, notificationBuilder.build())
    }

    private fun createLockScreenNotification(account: LegacyAccount, title: String): Notification {
        return notificationHelper
            .createNotificationBuilder(
                account.id,
                NotificationChannelManager.ChannelType.MISCELLANEOUS,
                account.messagesNotificationChannelVersion,
            )
            .setSmallIcon(resourceProvider.iconWarning)
            .setColor(account.profile.color)
            .setWhen(System.currentTimeMillis())
            .setContentTitle(title)
            .build()
    }
}

internal class SingleMessageNotificationDataCreator(
    private val interactionPreferences: InteractionSettingsPreferenceManager,
    private val notificationPreference: NotificationPreferenceManager,
    private val accountManager: LegacyAccountManager,
    private val notificationIdRegistry: AccountNotificationIdRegistry,
) {

    private val interactionSettings get() = interactionPreferences.getConfig()
    private val notificationSettings get() = notificationPreference.getConfig()

    fun createSingleNotificationData(
        accountId: AccountId,
        notificationId: Int,
        content: NotificationContent,
        timestamp: Long,
        addLockScreenNotification: Boolean,
    ): SingleNotificationData {
        val account = accountManager.findById(accountId)
            ?: throw IllegalArgumentException("Account not found")

        val plan = actionPlan(account)
        return SingleNotificationData(
            notificationId = notificationId,
            isSilent = true,
            timestamp = timestamp,
            content = content,
            actionPlan = plan,
            addLockScreenNotification = addLockScreenNotification,
        )
    }

    fun createSummarySingleNotificationData(
        data: NotificationData,
        timestamp: Long,
        silent: Boolean,
    ): SummarySingleNotificationData {
        val plan = actionPlan(data.account)
        return SummarySingleNotificationData(
            SingleNotificationData(
                notificationId = getNotificationId(data.account.id),
                isSilent = silent,
                timestamp = timestamp,
                content = data.activeNotifications.first().content,
                actionPlan = plan,
                addLockScreenNotification = false,
            ),
        )
    }

    private fun actionPlan(account: LegacyAccount): NotificationActionPlan {
        val notification = notificationSettings
        val interaction = interactionSettings
        return NotificationActionPlan.single(
            order = notification.messageActionsOrder,
            cutoff = notification.messageActionsCutoff,
            hasArchive = account.hasArchiveFolder(),
            hasSpam = account.hasSpamFolder(),
            phoneDelete = notification.notificationQuickDeleteBehaviour != NotificationQuickDelete.NEVER,
            confirmDelete = interaction.isConfirmDeleteFromNotification,
            confirmSpam = interaction.isConfirmSpam,
        )
    }

    private fun getNotificationId(accountId: AccountId) = notificationIdRegistry
        .getOrAllocate(accountId, AccountNotificationKind.NewMailSummary).value
}
