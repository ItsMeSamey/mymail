package app.smallthings.email.compat.feature.widget.message.list

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.ComponentName
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.RemoteViews
import app.smallthings.email.android.R
import app.smallthings.email.android.widget.widgetModule
import org.koin.core.context.GlobalContext
import app.smallthings.email.android.widget.provider.MessageListWidgetProvider
import app.smallthings.email.compat.legacy.mailstore.MessageListRepository
import app.smallthings.email.feature.widget.message.list.MessageListWidgetReceiver
import app.smallthings.email.legacy.CoreResourceProvider
import app.smallthings.email.legacy.LegacyUiRobolectricTest
import app.smallthings.email.legacy.activity.MessageCompose
import app.smallthings.email.legacy.activity.MessageHomeActivity
import app.smallthings.email.legacy.resources.LegacyMailCoreResourceProvider
import assertk.assertThat
import assertk.assertions.containsExactlyInAnyOrder
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isTrue
import org.junit.Before
import org.junit.Test
import org.koin.core.context.loadKoinModules
import org.koin.dsl.module
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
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
