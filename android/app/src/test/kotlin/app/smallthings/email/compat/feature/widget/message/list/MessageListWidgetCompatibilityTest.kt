package app.smallthings.email.compat.feature.widget.message.list

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.view.View
import android.widget.FrameLayout
import android.widget.RemoteViews
import android.widget.TextView
import app.smallthings.email.android.R
import app.smallthings.email.android.widget.provider.MessageListWidgetProvider
import app.smallthings.email.android.widget.widgetModule
import app.smallthings.email.compat.legacy.mailstore.FakeMessageStoreFactory
import app.smallthings.email.compat.legacy.mailstore.ListenableMessageStore
import app.smallthings.email.compat.legacy.mailstore.MessageDetailsAccessor
import app.smallthings.email.compat.legacy.mailstore.MessageListRepository
import app.smallthings.email.compat.legacy.mailstore.MessageMapper
import app.smallthings.email.compat.legacy.mailstore.MessageStore
import app.smallthings.email.compat.legacy.mailstore.MessageStoreManager
import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.compat.legacy.message.extractors.PreviewResult
import app.smallthings.email.core.android.account.fake.FakeLegacyAccountManager
import app.smallthings.email.core.preference.display.visualSettings.message.list.MessageListPreferencesManager
import app.smallthings.email.core.ui.theme.api.nativeSemanticPalette
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.mail.message.list.internal.fakes.FakeLegacyAccount
import app.smallthings.email.feature.search.legacy.SearchAccount
import app.smallthings.email.feature.search.sql.MessageRowsQuery
import app.smallthings.email.feature.widget.message.list.MessageListWidgetReceiver
import app.smallthings.email.legacy.CoreResourceProvider
import app.smallthings.email.legacy.LegacyUiRobolectricTest
import app.smallthings.email.legacy.activity.MessageCompose
import app.smallthings.email.legacy.activity.MessageHomeActivity
import app.smallthings.email.legacy.controller.UiDeleteRow
import app.smallthings.email.legacy.core.mailstore.folder.FakeOutboxFolderManager
import app.smallthings.email.legacy.helper.MessageHelper
import app.smallthings.email.legacy.mail.Address
import app.smallthings.email.legacy.mailstore.DefaultMessageListRepository
import app.smallthings.email.legacy.mailstore.MessageListCache
import app.smallthings.email.legacy.resources.LegacyMailCoreResourceProvider
import assertk.assertThat
import assertk.assertions.containsExactlyInAnyOrder
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isTrue
import java.lang.reflect.Proxy
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import org.koin.core.context.loadKoinModules
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@Config(sdk = [28])
class MessageListWidgetCompatibilityTest : LegacyUiRobolectricTest() {
    private val context get() = RuntimeEnvironment.getApplication()
    private val manager get() = AppWidgetManager.getInstance(context)
    private val host get() = shadowOf(manager)
    private val repository = mock<MessageListRepository>()

    @Before
    fun setUp() {
        loadKoinModules(listOf(widgetModule, module {
            single<CoreResourceProvider> { LegacyMailCoreResourceProvider(context) }
            single<MessageListRepository> { repository }
        }))
    }

    @Test
    fun bothPinnedProvidersUseTheSameLayoutServiceAndActionsAfterRestoreAndResize() {
        val primary = host.createWidget(MessageListWidgetProvider::class.java, R.layout.message_list_widget_loading)
        val secondary = host.createWidget(MessageListWidgetReceiver::class.java, R.layout.message_list_widget_loading)
        assertPin(primary, Int.MAX_VALUE)
        assertPin(secondary, MessageListWidgetService.SECONDARY_MAX_ROWS)

        // Match the framework restore sequence: the supplied replacements are already bound by the host.
        manager.updateAppWidget(secondary, RemoteViews(context.packageName, R.layout.message_list_widget_loading))
        host.getAppWidgetProviderFor(secondary).onReceive(
            context,
            Intent(AppWidgetManager.ACTION_APPWIDGET_RESTORED)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_OLD_IDS, intArrayOf(secondary + 20))
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, intArrayOf(secondary)),
        )
        assertPin(secondary, MessageListWidgetService.SECONDARY_MAX_ROWS)

        manager.updateAppWidget(primary, RemoteViews(context.packageName, R.layout.message_list_widget_loading))
        host.getAppWidgetProviderFor(primary).onAppWidgetOptionsChanged(context, manager, primary, Bundle())
        assertPin(primary, Int.MAX_VALUE)
        verify(repository).addListener(any())
    }

    @Test
    fun coldStartRefreshTargetsBothKnownComponentsAndTheirOwnIds() {
        val ids = listOf(51, 83)
        for ((provider, id) in listOf(MessageListWidgetProvider::class.java, MessageListWidgetReceiver::class.java).zip(ids)) {
            host.addBoundWidget(id, AppWidgetProviderInfo().apply { this.provider = ComponentName(context, provider) })
        }
        val application = shadowOf(context)
        val previouslySent = application.broadcastIntents.size
        GlobalContext.get().get<MessageListWidgetManager>().init()
        val updates = application.broadcastIntents.drop(previouslySent)
            .filter { it.action == AppWidgetManager.ACTION_APPWIDGET_UPDATE }

        assertThat(updates.map { it.component?.className to it.getIntArrayExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS)?.single() })
            .containsExactlyInAnyOrder(
                MessageListWidgetProvider::class.java.name to ids[0],
                MessageListWidgetReceiver::class.java.name to ids[1],
            )
    }

    private fun assertPin(id: Int, maxRows: Int) {
        val bound = host.getViewFor(id)
        assertThat(bound.id).isEqualTo(R.id.message_list_widget_root)
        val widgets = ReflectionHelpers.getField<Map<Int, Any>>(host, "widgetInfos")
        val views = ReflectionHelpers.getField<RemoteViews>(widgets.getValue(id), "lastRemoteViews")
        val actions = ReflectionHelpers.getField<List<Any>>(views, "mActions")
        val remoteAdapter = actions.single { it.javaClass.simpleName == "SetRemoteViewsAdapterIntent" }
        val adapterIntent = ReflectionHelpers.getField<Intent>(remoteAdapter, "intent")
        assertThat(adapterIntent.component?.className).isEqualTo(MessageListWidgetService::class.java.name)
        assertThat(adapterIntent.data?.lastPathSegment).isEqualTo(id.toString())
        assertThat(adapterIntent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, -1)).isEqualTo(id)
        assertThat(adapterIntent.getIntExtra(MessageListWidgetService.EXTRA_MAX_ROWS, -1)).isEqualTo(maxRows)

        val rowAction = actions.single { it.javaClass.simpleName == "SetPendingIntentTemplate" }
        val row = shadowOf(ReflectionHelpers.getField<PendingIntent>(rowAction, "pendingIntentTemplate"))
        assertThat(row.savedIntent.component?.className).isEqualTo(MessageHomeActivity::class.java.name)
        assertThat(row.requestCode).isEqualTo(-id - 1)
        assertThat(row.isImmutable).isFalse()

        val application = shadowOf(context)
        assertThat(bound.findViewById<View>(R.id.new_message).performClick()).isTrue()
        val compose = application.nextStartedActivity
        assertThat(compose.component?.className).isEqualTo(MessageCompose::class.java.name)
        assertThat(compose.action).isEqualTo(MessageCompose.ACTION_COMPOSE)

        assertThat(bound.findViewById<View>(R.id.top_controls).performClick()).isTrue()
        val inbox = application.nextStartedActivity
        assertThat(inbox.component?.className).isEqualTo(MessageHomeActivity::class.java.name)
        assertThat(inbox.flags and Intent.FLAG_ACTIVITY_NEW_TASK).isEqualTo(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}

class MessageListWidgetLoaderTest {
    @Test
    fun cappedRefreshKeepsAccountOrderForTiesAndRefillsHiddenRows() {
        val first = FakeLegacyAccount().copy(accountNumber = 8, inboxFolderId = 7)
        val second = FakeLegacyAccount().copy(accountNumber = 2, inboxFolderId = 7)
        val stores = mapOf(
            first.id to store(first.id, row(11, 101), row(10, 100), row(9, 42), row(7, 0), row(6, -1), row(5, -2)),
            second.id to store(second.id, row(9, 42), row(3, 0), row(2, -1), row(1, -2)),
        )
        val repository = DefaultMessageListRepository(MessageStoreManager(FakeMessageStoreFactory(stores)))
        val prefs = unused<MessageListPreferencesManager>()
        var displayed = 0
        val strings = object : CoreResourceProvider by unused() {
            override fun contactUnknownSender(): String {
                displayed++
                return "Sender"
            }
        }
        val loader = MessageListLoader(
            FakeLegacyAccountManager(listOf(first, second)), repository,
            MessageHelper(strings, unused(), prefs), FakeOutboxFolderManager(),
        )
        val search = SearchAccount.createUnifiedInboxSearch("Inbox", "").relatedSearch
        val newest = MessageReference(first.id, 7, "11")
        val next = MessageReference(first.id, 7, "10")
        val firstTie = MessageReference(first.id, 7, "9")
        val secondTie = MessageReference(second.id, 7, "9")
        startKoin { modules(module { single<MessageListRepository> { repository } }) }
        try {
            val release = MessageListCache.getCache(first.id).stageDeletion(
                setOf(UiDeleteRow(newest, 11, 1), UiDeleteRow(next, 10, 1)),
            )
            try {
                val rows = loader.getMessageList(search, showingThreadedList = false, maxRows = 3)
                assertEquals(
                    listOf(firstTie, secondTie, MessageReference(first.id, 7, "7")),
                    rows.map { it.messageReference },
                )
                assertTrue("Formatted $displayed rows for two three-row quotas", displayed <= 6)
            } finally {
                release()
            }
            val refreshed = loader.getMessageList(search, showingThreadedList = false, maxRows = 3)
            assertEquals(listOf(newest, next, firstTie), refreshed.map { it.messageReference })
        } finally {
            stopKoin()
        }
    }

    @Test
    fun oneAccountPublishesTheAlreadyCappedDaoRunInOrder() {
        val account = FakeLegacyAccount().copy(accountNumber = 8, inboxFolderId = 7)
        val store = store(account.id, row(5, 42), row(7, 0), row(6, -1), expectedLimit = 2)
        val repository = DefaultMessageListRepository(MessageStoreManager(FakeMessageStoreFactory(mapOf(account.id to store))))
        val strings = object : CoreResourceProvider by unused() {
            override fun contactUnknownSender() = "Sender"
        }
        val loader = MessageListLoader(
            FakeLegacyAccountManager(listOf(account)), repository,
            MessageHelper(strings, unused(), unused()), FakeOutboxFolderManager(),
        )
        val search = SearchAccount.createUnifiedInboxSearch("Inbox", "").relatedSearch
        assertEquals(
            listOf(MessageReference(account.id, 7, "5"), MessageReference(account.id, 7, "7")),
            loader.getMessageList(search, showingThreadedList = false, maxRows = 2).map { it.messageReference },
        )
    }

    @Test
    fun uncappedSeveralAccountRunsRetainExactTieOrderAfterDeferredPublication() {
        val first = FakeLegacyAccount().copy(accountNumber = 8, inboxFolderId = 7)
        val second = FakeLegacyAccount().copy(accountNumber = 2, inboxFolderId = 7)
        val third = FakeLegacyAccount().copy(accountNumber = 6, inboxFolderId = 7)
        val uncapped = Int.MAX_VALUE
        val stores = mapOf(
            first.id to store(first.id, row(9, 42), row(7, 0), expectedLimit = uncapped),
            second.id to store(second.id, row(8, 101), row(9, 42), expectedLimit = uncapped),
            third.id to store(third.id, row(10, 1_000_000), row(9, 42), expectedLimit = uncapped),
        )
        val repository = DefaultMessageListRepository(MessageStoreManager(FakeMessageStoreFactory(stores)))
        val strings = object : CoreResourceProvider by unused() {
            override fun contactUnknownSender() = "Sender"
        }
        val loader = MessageListLoader(
            FakeLegacyAccountManager(listOf(first, second, third)), repository,
            MessageHelper(strings, unused(), unused()), FakeOutboxFolderManager(),
        )
        val search = SearchAccount.createUnifiedInboxSearch("Inbox", "").relatedSearch
        assertEquals(
            listOf(
                MessageReference(third.id, 7, "10"),
                MessageReference(second.id, 7, "8"),
                MessageReference(first.id, 7, "9"),
                MessageReference(second.id, 7, "9"),
                MessageReference(third.id, 7, "9"),
                MessageReference(first.id, 7, "7"),
            ),
            loader.getMessageList(search, showingThreadedList = false, maxRows = uncapped).map { it.messageReference },
        )
    }

    // Supply rows in the order returned by the flat storage query.
    private fun store(
        accountId: AccountId, vararg rows: MessageDetailsAccessor, expectedLimit: Int = 3,
    ): ListenableMessageStore {
        val store = object : MessageStore by unused() {
            override fun <T> getMessageRows(query: MessageRowsQuery, messageMapper: MessageMapper<out T?>): List<T> {
                assertEquals(accountId, query.accountId)
                assertEquals(false, query.grouped)
                // SQLite NULL dates read as zero from the cursor. Both must precede pre-epoch rows.
                assertTrue(query.sql.endsWith("ORDER BY COALESCE(date, 0) DESC, id DESC"))
                assertEquals(expectedLimit, query.visibleLimit)
                return rows.asSequence().mapNotNull(messageMapper::map).take(checkNotNull(query.visibleLimit)).toList()
            }
        }
        return ListenableMessageStore(store, Dispatchers.Unconfined)
    }

    private fun row(id: Long, date: Long) = object : MessageDetailsAccessor by unused() {
        override val id = id
        override val messageDate = date
        override val messageServerId = id.toString()
        override val uidValidity = 1L
        override val folderId = 7L
        override val fromAddresses = emptyList<Address>()
        override val toAddresses = emptyList<Address>()
        override val isInOutbox = false
        override val subject = "Subject"
        override val preview = PreviewResult.none()
        override val isRead = true
        override val hasAttachments = false
        override val threadRoot = id
        override val threadCount = 0
    }

    private inline fun <reified T> unused(): T = Proxy.newProxyInstance(
        T::class.java.classLoader, arrayOf(T::class.java),
    ) { _, method, _ -> error("Unexpected call to ${method.name}") } as T
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 30])
class MessageListWidgetPaletteTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()

    @Test
    @Config(qualifiers = "notnight")
    fun `light widget uses shared colors and pre31 badge tint`() = assertWidgetPalette(darkTheme = false)

    @Test
    @Config(qualifiers = "night")
    fun `dark widget uses shared colors and pre31 badge tint`() = assertWidgetPalette(darkTheme = true)

    private fun assertWidgetPalette(darkTheme: Boolean) {
        val expected = context.nativeSemanticPalette(darkTheme)
        val colors = context.messageListWidgetPalette()
        val widget = RemoteViews(context.packageName, R.layout.message_list_widget_layout).apply {
            bindMessageListWidgetHeader(colors)
        }.apply(context, FrameLayout(context))
        fun fill(id: Int) = (widget.findViewById<View>(id).background as ColorDrawable).color
        assertEquals(expected.surface, fill(R.id.message_list_widget_root))
        assertEquals(expected.surfaceContainerHighest, fill(R.id.top_controls))
        assertEquals(expected.surface, fill(R.id.message_list_widget_empty))
        assertEquals(expected.onSurface, widget.findViewById<TextView>(R.id.folder).currentTextColor)

        val row = RemoteViews(context.packageName, R.layout.message_list_widget_list_item).apply {
            bindMessageListWidgetRow(colors, unread = true)
        }.apply(context, FrameLayout(context))
        val badge = row.findViewById<TextView>(R.id.thread_count)
        assertEquals(expected.primaryContainer, badge.backgroundTintList!!.defaultColor)
        assertEquals(expected.onPrimaryContainer, badge.currentTextColor)
    }

    @Test
    fun `real RemoteViews keeps account data and selector transparency while using native roles`() {
        val colors = context.messageListWidgetPalette()
        val accountColor = 0xff13579b.toInt()
        val views = RemoteViews(context.packageName, R.layout.message_list_widget_list_item).apply {
            setInt(R.id.chip, "setBackgroundColor", accountColor)
            setTextViewText(R.id.thread_count, "3")
            bindMessageListWidgetRow(colors, unread = true)
        }
        val root = views.apply(context, FrameLayout(context))
        assertNull(root.background)
        assertEquals(accountColor, (root.findViewById<View>(R.id.chip).background as ColorDrawable).color)
        assertEquals(colors.onSurface, root.findViewById<TextView>(R.id.sender).currentTextColor)
        assertEquals(colors.onPrimaryContainer, root.findViewById<TextView>(R.id.thread_count).currentTextColor)
        assertEquals(colors.primaryContainer, root.findViewById<TextView>(R.id.thread_count).backgroundTintList!!.defaultColor)
        assertEquals(colors.outlineVariant, (root.findViewById<View>(R.id.message_list_widget_separator).background as ColorDrawable).color)
    }

    @Test
    fun `launcher reapply and fresh inflation display the same updated read row`() {
        val colors = context.messageListWidgetPalette()
        val parent = FrameLayout(context)
        fun row(isRead: Boolean) = RemoteViews(context.packageName, R.layout.message_list_widget_list_item).apply {
            setTextViewText(R.id.sender, "Sender")
            setInt(R.id.chip, "setBackgroundColor", 0xff864213.toInt())
            bindMessageListWidgetRow(colors, unread = !isRead)
        }
        val original = row(isRead = false).apply(context, parent)
        val update = row(isRead = true)
        update.reapply(context, original)
        val cold = update.apply(context, parent)
        for (actual in listOf(original, cold)) {
            val sender = actual.findViewById<TextView>(R.id.sender)
            assertEquals("Sender", sender.text.toString())
            assertEquals(colors.onSurfaceVariant, sender.currentTextColor)
            assertEquals(0xff864213.toInt(), (actual.findViewById<View>(R.id.chip).background as ColorDrawable).color)
        }
    }

    @Test
    fun `read text remains distinct and loading has canonical support and surface roles`() {
        val colors = context.messageListWidgetPalette()
        val row = RemoteViews(context.packageName, R.layout.message_list_widget_list_item).apply {
            bindMessageListWidgetRow(colors, unread = false)
        }.apply(context, FrameLayout(context))
        assertEquals(colors.onSurfaceVariant, row.findViewById<TextView>(R.id.sender).currentTextColor)
        val loading = MessageListRemoteViewFactory(context).getLoadingView()
            .apply(context, FrameLayout(context)) as TextView
        assertEquals(colors.onSurfaceVariant, loading.currentTextColor)
        assertEquals(colors.surface, (loading.background as ColorDrawable).color)
    }
}
