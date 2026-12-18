package app.smallthings.email.legacy.notification

import app.smallthings.email.compat.legacy.message.controller.MessageReference
import assertk.assertThat
import assertk.assertions.contains
import assertk.assertions.doesNotContain
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isInstanceOf
import assertk.assertions.isTrue
import app.smallthings.email.legacy.FakeLegacyAccount
import app.smallthings.email.legacy.mail.Address
import java.util.Calendar
import kotlin.time.Clock
import kotlin.time.ExperimentalTime
import kotlin.time.Instant
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.fake.FakeLegacyAccountManager
import app.smallthings.email.core.common.appConfig.PlatformConfigProvider
import app.smallthings.email.core.preference.GeneralSettingsManager
import app.smallthings.email.core.preference.PreferenceManager
import app.smallthings.email.core.preference.interaction.InteractionSettingKey
import app.smallthings.email.core.preference.interaction.InteractionSettings
import app.smallthings.email.core.preference.interaction.InteractionSettingsPreferenceManager
import app.smallthings.email.core.preference.notification.NotificationPreferenceManager
import kotlinx.coroutines.flow.flowOf
import app.smallthings.email.core.preference.GeneralSettings
import app.smallthings.email.core.preference.LockScreenNotificationVisibility
import app.smallthings.email.core.preference.NotificationQuickDelete
import app.smallthings.email.core.preference.display.DisplaySettings
import app.smallthings.email.core.preference.network.NetworkSettings
import app.smallthings.email.core.preference.notification.NotificationPreference
import app.smallthings.email.core.preference.privacy.PrivacySettings
import app.smallthings.email.core.testing.TestClock
import app.smallthings.email.feature.account.AccountIdFactory
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module

private const val TIMESTAMP = 0L

@OptIn(ExperimentalTime::class)
class SummaryNotificationDataCreatorTest {

    private val accountId = AccountIdFactory.create()

    private val account = createAccount()
    private val accountManager = FakeLegacyAccountManager(listOf(account))
    private val testClock = TestClock()
    private var generalSettings = GeneralSettings(
        display = DisplaySettings(),
        network = NetworkSettings(),
        notification = NotificationPreference(
            quietTimeStarts = "23:00",
            quietTimeEnds = "00:00",
        ),
        privacy = PrivacySettings(),
        platformConfigProvider = object : PlatformConfigProvider { override val isDebug = true },
    )

    // These projections read current settings; posting notifications and writing preferences
    // aren't part of this fixture. Both the single and grouped paths use the real Rust plans.
    private class ReadConfig<T>(private val read: () -> T) : PreferenceManager<T> {
        override fun getConfig() = read()
        override fun getConfigFlow() = flowOf(read())
        override fun save(config: T): Unit = error("Unexpected preference write")
    }

    private val notificationDataCreator = SummaryNotificationDataCreator(
        singleMessageNotificationDataCreator = SingleMessageNotificationDataCreator(
            interactionPreferences = object : InteractionSettingsPreferenceManager,
                PreferenceManager<InteractionSettings> by ReadConfig({ generalSettings.interaction }) {
                override fun updateChoice(key: InteractionSettingKey, update: (InteractionSettings) -> InteractionSettings): Unit =
                    error("Unexpected preference write")
            },
            notificationPreference = object : NotificationPreferenceManager,
                PreferenceManager<NotificationPreference> by ReadConfig({ generalSettings.notification }) {},
            accountManager = accountManager,
            notificationIdRegistry = DefaultAccountNotificationIdRegistry(accountManager),
        ),
        generalSettingsManager = object : GeneralSettingsManager, PreferenceManager<GeneralSettings> by ReadConfig({ generalSettings }) {
            @Deprecated("Use getConfig") override fun getSettings() = getConfig()
            @Deprecated("Use getConfigFlow") override fun getSettingsFlow() = getConfigFlow()
        },
    )

    @Before
    fun setUp() {
        startKoin {
            modules(
                module {
                    single<Clock> { testClock }
                },
            )
        }
    }

    @After
    fun tearDown() {
        stopKoin()
        setQuietTime(false)
    }

    @Test
    fun `single new message`() {
        val notificationData = createNotificationData()

        val result = notificationDataCreator.createSummaryNotificationData(
            notificationData,
            silent = false,
        )

        assertThat(result).isInstanceOf<SummarySingleNotificationData>()
    }

    @Test
    fun `legacy single notification during quiet time does not suppress platform alerts`() {
        setClockTo("23:01")
        setQuietTime(true)
        val notificationData = createNotificationData()

        val result = notificationDataCreator.createSummaryNotificationData(
            notificationData,
            silent = false,
        )

        val summaryNotificationData = result as SummarySingleNotificationData
        assertThat(summaryNotificationData.singleNotificationData.isSilent).isFalse()
    }

    @Test
    fun `single notification with quiet time disabled`() {
        setClockTo("23:01")
        setQuietTime(false)
        val notificationData = createNotificationData()

        val result = notificationDataCreator.createSummaryNotificationData(
            notificationData,
            silent = false,
        )

        val summaryNotificationData = result as SummarySingleNotificationData
        assertThat(summaryNotificationData.singleNotificationData.isSilent).isFalse()
    }

    @Test
    fun `legacy inbox-style notification during quiet time does not suppress platform alerts`() {
        setClockTo("23:01")
        setQuietTime(true)
        val notificationData = createNotificationDataWithMultipleMessages()

        val result = notificationDataCreator.createSummaryNotificationData(
            notificationData,
            silent = false,
        )

        val summaryNotificationData = result as SummaryInboxNotificationData
        assertThat(summaryNotificationData.isSilent).isFalse()
    }

    @Test
    fun `inbox-style notification with quiet time disabled`() {
        setQuietTime(false)
        val notificationData = createNotificationDataWithMultipleMessages()

        val result = notificationDataCreator.createSummaryNotificationData(
            notificationData,
            silent = false,
        )

        val summaryNotificationData = result as SummaryInboxNotificationData
        assertThat(summaryNotificationData.isSilent).isFalse()
    }

    @Test
    fun `inbox-style base properties`() {
        val notificationData = createNotificationDataWithMultipleMessages()

        val result = notificationDataCreator.createSummaryNotificationData(
            notificationData,
            silent = true,
        )

        val summaryNotificationData = result as SummaryInboxNotificationData
        assertThat(summaryNotificationData.notificationId).isEqualTo(
            NotificationIds.getNewMailSummaryNotificationId(account.accountNumber),
        )
        assertThat(summaryNotificationData.isSilent).isTrue()
        assertThat(summaryNotificationData.timestamp).isEqualTo(TIMESTAMP)
    }

    @Test
    fun `summary counts inactive mail but keeps only the first five active lines`() {
        val rows = List(7) { i -> createNotificationContent().copy(
            messageReference = MessageReference(accountId, 1, "active-$i"), summary = "Row $i",
        ) }
        val data = createNotificationData(contentList = rows).copy(
            inactiveNotifications = listOf(InactiveNotificationHolder(TIMESTAMP, createNotificationContent())),
        )
        val result = notificationDataCreator.createSummaryNotificationData(data, silent = true) as SummaryInboxNotificationData
        assertThat(result.content).isEqualTo(rows.take(5).map { it.summary })
        assertThat(result.additionalMessagesCount).isEqualTo(3)
        assertThat(result.messageReferences).isEqualTo(rows.map { it.messageReference })
    }

    @Test
    fun `default actions`() {
        val notificationData = createNotificationDataWithMultipleMessages()

        val result = notificationDataCreator.createSummaryNotificationData(
            notificationData,
            silent = true,
        )

        val summaryNotificationData = result as SummaryInboxNotificationData
        assertThat(summaryNotificationData.actions).contains(NotificationAction.MarkAsRead)
        assertThat(summaryNotificationData.wearActions).contains(NotificationAction.MarkAsRead)
    }

    @Test
    fun `always show delete action without confirmation`() {
        setDeleteAction(NotificationQuickDelete.ALWAYS)
        setConfirmDeleteFromNotification(false)
        val notificationData = createNotificationDataWithMultipleMessages()

        val result = notificationDataCreator.createSummaryNotificationData(
            notificationData,
            silent = true,
        )

        val summaryNotificationData = result as SummaryInboxNotificationData
        assertThat(summaryNotificationData.actions).contains(NotificationAction.Delete)
        assertThat(summaryNotificationData.wearActions).contains(NotificationAction.Delete)
    }

    @Test
    fun `always show delete action with confirmation`() {
        setDeleteAction(NotificationQuickDelete.ALWAYS)
        setConfirmDeleteFromNotification(true)
        val notificationData = createNotificationDataWithMultipleMessages()

        val result = notificationDataCreator.createSummaryNotificationData(
            notificationData,
            silent = true,
        )

        val summaryNotificationData = result as SummaryInboxNotificationData
        assertThat(summaryNotificationData.actions).contains(NotificationAction.Delete)
        assertThat(summaryNotificationData.wearActions).doesNotContain(NotificationAction.Delete)
    }

    @Test
    fun `summary Delete remains enabled despite a legacy single-only policy`() {
        setDeleteAction(NotificationQuickDelete.FOR_SINGLE_MSG)
        setConfirmDeleteFromNotification(false)
        val notificationData = createNotificationDataWithMultipleMessages()

        val result = notificationDataCreator.createSummaryNotificationData(
            notificationData,
            silent = true,
        )

        val summaryNotificationData = result as SummaryInboxNotificationData
        assertThat(summaryNotificationData.actions).contains(NotificationAction.Delete)
        assertThat(summaryNotificationData.wearActions).contains(NotificationAction.Delete)
    }

    @Test
    fun `summary Delete remains enabled despite a legacy disabled policy`() {
        setDeleteAction(NotificationQuickDelete.NEVER)
        setConfirmDeleteFromNotification(false)
        val notificationData = createNotificationDataWithMultipleMessages()

        val result = notificationDataCreator.createSummaryNotificationData(
            notificationData,
            silent = true,
        )

        val summaryNotificationData = result as SummaryInboxNotificationData
        assertThat(summaryNotificationData.actions).contains(NotificationAction.Delete)
        assertThat(summaryNotificationData.wearActions).contains(NotificationAction.Delete)
    }

    @Test
    fun `archive action with archive folder`() {
        val accountWithArchive = account.copy(archiveFolderId = 1L)
        val notificationData = createNotificationDataWithMultipleMessages(account = accountWithArchive)

        val result = notificationDataCreator.createSummaryNotificationData(
            notificationData,
            silent = true,
        )

        val summaryNotificationData = result as SummaryInboxNotificationData
        assertThat(summaryNotificationData.wearActions).contains(NotificationAction.Archive)
    }

    @Test
    fun `archive action without archive folder`() {
        val accountWithoutArchive = account.copy(archiveFolderId = null)
        val notificationData = createNotificationDataWithMultipleMessages(account = accountWithoutArchive)

        val result = notificationDataCreator.createSummaryNotificationData(
            notificationData,
            silent = true,
        )

        val summaryNotificationData = result as SummaryInboxNotificationData
        assertThat(summaryNotificationData.wearActions).doesNotContain(NotificationAction.Archive)
    }

    private fun setQuietTime(quietTime: Boolean) {
        generalSettings = generalSettings.copy(
            notification = generalSettings.notification.copy(isQuietTimeEnabled = quietTime),
        )
    }

    private fun setDeleteAction(mode: NotificationQuickDelete) {
        val isSummaryDeleteActionEnabled = mode == NotificationQuickDelete.ALWAYS

        generalSettings = generalSettings.copy(
            notification = generalSettings.notification.copy(
                isSummaryDeleteActionEnabled = isSummaryDeleteActionEnabled,
                notificationQuickDeleteBehaviour = mode,
            ),
        )
    }

    private fun setConfirmDeleteFromNotification(confirm: Boolean) {
        generalSettings = generalSettings.copy(
            interaction = generalSettings.interaction.copy(
                isConfirmDeleteFromNotification = confirm,
            ),
        )
    }

    private fun createAccount(): LegacyAccount {
        return FakeLegacyAccount.ACCOUNT.copy(
            id = accountId,
            accountNumber = 42,
        )
    }

    private fun createNotificationContent() = NotificationContent(
        messageReference = MessageReference(accountId, 1, "irrelevant"),
        sender = Address("irrelevant", "irrelevant"),
        subject = "irrelevant",
        preview = "irrelevant",
        summary = "irrelevant",
    )

    private fun createNotificationData(
        account: LegacyAccount = this.account,
        contentList: List<NotificationContent> = listOf(createNotificationContent()),
    ): NotificationData {
        val activeNotifications = contentList.mapIndexed { index, content ->
            NotificationHolder(notificationId = index, TIMESTAMP, content)
        }

        return NotificationData(
            account,
            activeNotifications,
            inactiveNotifications = emptyList(),
            lockScreenNotificationVisibility = LockScreenNotificationVisibility.MESSAGE_COUNT,
        )
    }

    private fun createNotificationDataWithMultipleMessages(
        account: LegacyAccount = this.account,
        times: Int = 2,
    ): NotificationData {
        val contentList = buildList {
            repeat(times) {
                add(createNotificationContent())
            }
        }
        return createNotificationData(account, contentList)
    }

    private fun setClockTo(time: String) {
        val (hourOfDay, minute) = time.split(':').map { it.toInt() }

        val calendar = Calendar.getInstance()
        calendar.set(Calendar.HOUR_OF_DAY, hourOfDay)
        calendar.set(Calendar.MINUTE, minute)

        testClock.changeTimeTo(Instant.fromEpochMilliseconds(calendar.timeInMillis))
    }
}

private val SummaryInboxNotificationData.actions: List<NotificationAction>
    get() = buildList {
        PortableNotificationPresentation.forEachPhone(actionPlan) { add(NotificationAction.fromNative(it)) }
    }

private val SummaryInboxNotificationData.wearActions: List<NotificationAction>
    get() = buildList {
        PortableNotificationPresentation.forEachWear(actionPlan, summary = true) { add(NotificationAction.fromNative(it)) }
    }
