package app.smallthings.email.legacy.activity

import android.app.Application
import android.view.LayoutInflater
import android.view.View
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.drawerlayout.widget.DrawerLayout
import androidx.test.core.app.ApplicationProvider
import app.smallthings.email.feature.navigation.drawer.api.R
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], qualifiers = "mdpi", application = Application::class)
class MessageNavigationDrawerLayoutTest {
    @Test
    fun `open drawer fits narrow host and restores its preferred width on resize`() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val host = MessageNavigationDrawerLayout(context, null)
        host.addView(View(context), DrawerLayout.LayoutParams(-1, -1))
        val panel = LayoutInflater.from(context).inflate(R.layout.navigation_drawer_content, host, false)
        host.addView(panel)
        host.openDrawer(panel, false)

        fun checkLayout(width: Int, panelWidth: Int, left: Int = 0) {
            host.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
            host.layout(0, 0, width, 800)
            assertEquals(panelWidth, panel.measuredWidth)
            assertEquals(left, panel.left)
            assertEquals(left + panelWidth, panel.right)
        }

        checkLayout(224, 224)
        checkLayout(420, 360)
        checkLayout(210, 210)

        val cutout = Insets.of(16, 0, 8, 0)
        val insets = WindowInsetsCompat.Builder()
            .setInsets(WindowInsetsCompat.Type.displayCutout(), cutout)
            .build()
        ViewCompat.dispatchApplyWindowInsets(host, insets)
        checkLayout(420, 376)
        host.layoutDirection = View.LAYOUT_DIRECTION_RTL
        checkLayout(420, 368, left = 52)
        checkLayout(224, 224)
    }
}
