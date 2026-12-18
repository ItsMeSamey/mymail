package app.smallthings.email.compat.feature.widget.unread

import android.app.Application
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.ComponentName
import app.smallthings.email.android.widget.provider.UnreadWidgetProvider
import assertk.assertThat
import assertk.assertions.isEqualTo
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [28])
class UnreadWidgetUpdaterTest {
    @Test
    fun `updates stop at an empty host and resume for newly bound widgets`() {
        val context = RuntimeEnvironment.getApplication()
        val application = shadowOf(context)
        val manager = shadowOf(AppWidgetManager.getInstance(context))
        val providerComponent = ComponentName(context, UnreadWidgetProvider::class.java)
        val updater = UnreadWidgetUpdater(context, UnreadWidgetProvider::class.java)
        val previouslySent = application.broadcastIntents.size

        repeat(3) { updater.updateAll() }
        assertThat(application.broadcastIntents.size).isEqualTo(previouslySent)

        for (id in listOf(11, 29)) {
            manager.addBoundWidget(id, AppWidgetProviderInfo().apply { provider = providerComponent })
        }
        val beforeUpdates = application.broadcastIntents.size
        updater.updateAll()
        updater.update(29)

        val updates = application.broadcastIntents.drop(beforeUpdates)
        assertThat(updates.size).isEqualTo(2)
        for (intent in updates) {
            assertThat(intent.component).isEqualTo(providerComponent)
            assertThat(intent.action).isEqualTo(AppWidgetManager.ACTION_APPWIDGET_UPDATE)
        }
        assertThat(updates[0].getIntArrayExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS)?.sorted())
            .isEqualTo(listOf(11, 29))
        assertThat(updates[1].getIntArrayExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS)?.toList())
            .isEqualTo(listOf(29))
    }
}
