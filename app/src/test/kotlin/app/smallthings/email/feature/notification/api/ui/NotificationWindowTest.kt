package app.smallthings.email.feature.notification.api.ui

import android.app.Activity
import android.os.Looper
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.TextView
import androidx.core.view.descendants
import app.smallthings.email.android.R
import app.smallthings.email.core.android.testing.RobolectricVisibleWindowRule
import app.smallthings.email.feature.notification.api.NotificationSeverity
import app.smallthings.email.feature.notification.api.ui.action.NotificationAction
import app.smallthings.email.feature.notification.api.ui.dialog.NativeErrorNotificationsSheet
import app.smallthings.email.feature.notification.api.ui.host.visual.BannerInlineVisual
import app.smallthings.email.legacy.ui.push.NativePushInfoView
import java.time.Duration
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentSetOf
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowViewRootImpl
import org.robolectric.util.ReflectionHelpers
import org.smallthingz.ui.MaterialActionButton

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class NotificationWindowTest {
    @get:Rule val visibleWindow = RobolectricVisibleWindowRule()

    @Test fun pushActionsRespectDisabledAndRetiredStates() {
        Robolectric.buildActivity(Activity::class.java).setup().visible().use { controller ->
            val activity = controller.get()
            val view = NativePushInfoView(activity)
            val invocations = mutableListOf<String>()
            view.onConfigureNotification = { invocations += "configure" }
            view.onDisablePush = { invocations += "disable" }
            activity.setContentView(view)
            controller.windowFocusChanged(true)
            view.render("Synthetic Mail", true)
            val configure = view.findViewById<MaterialActionButton>(R.id.configureNotificationButton)
            val disable = view.findViewById<MaterialActionButton>(R.id.disablePushButton)
            assertTrue(view.findViewById<TextView>(R.id.notificationText).text.contains("Synthetic Mail"))
            configure.performClick()
            disable.performClick()
            view.render("Synthetic Mail", false)
            assertFalse(disable.isEnabled)
            disable.performClick()
            view.close()
            configure.performClick()
            assertEquals(listOf("configure", "disable"), invocations)
        }
    }

    @Test fun errorCardsRetainIdentityAndAdmitActionsOnlyInTheActiveSheet() {
        Robolectric.buildActivity(Activity::class.java).setup().visible().use { controller ->
            val activity = controller.get()
            activity.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
            val action = NotificationAction.CustomAction("Retry synthetic sync")
            val banner = BannerInlineVisual("Synthetic failure", "Synthetic detail", NotificationSeverity.Warning,
                persistentListOf(action))
            val received = mutableListOf<NotificationAction>()
            NativeErrorNotificationsSheet(activity, {}, received::add).use { sheet ->
                sheet.submit(persistentSetOf(banner))
                sheet.show()
                val root = sheet.dialog.window!!.decorView as ViewGroup
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(64))
                assertTrue(root.isAttachedToWindow)
                val viewRoot = ReflectionHelpers.callInstanceMethod<Any>(root, "getViewRootImpl")
                val registered = Shadow.extract<ShadowViewRootImpl>(viewRoot)
                registered.callDispatchResized()
                controller.windowFocusChanged(false)
                registered.callWindowFocusChanged(true)
                shadowOf(Looper.getMainLooper()).idle()
                assertTrue(root.hasWindowFocus())
                val button = root.descendants.filterIsInstance<MaterialActionButton>().single { it.label == action.label }
                assertTrue(sheet.dialog.window!!.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
                sheet.setOwnerResumed(false)
                button.performClick()
                assertTrue(received.isEmpty())
                sheet.setOwnerResumed(true)
                sheet.submit(persistentSetOf(banner))
                sheet.bindAppearance()
                assertSame(button, root.descendants.filterIsInstance<MaterialActionButton>().single { it.label == action.label })
                button.performClick()
                assertEquals(listOf(action), received)
                sheet.submit(persistentSetOf())
                assertFalse(button.isAttachedToWindow)
                button.performClick()
                assertEquals(listOf(action), received)
            }
        }
    }
}
