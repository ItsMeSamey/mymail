package app.smallthings.email.core.ui.dialog

import android.content.Context
import android.content.res.Configuration
import android.widget.FrameLayout
import app.smallthings.email.core.android.testing.RobolectricTest
import assertk.assertThat
import assertk.assertions.isEqualTo
import org.junit.Test
import org.robolectric.RuntimeEnvironment

class NativeSheetInteropFrameTest : RobolectricTest() {
    @Test
    fun forwardsInputInterruptionEnvironmentAndParentInterceptionToTheSheetOwners() {
        val context: Context = RuntimeEnvironment.getApplication()
        var rebounds = 0
        var interruptions = 0
        val frame = NativeSheetInteropFrame(context, { rebounds++ }, { interruptions++ })
        val parentRequests = mutableListOf<Boolean>()
        val parent = object : FrameLayout(context) {
            override fun requestDisallowInterceptTouchEvent(disallowIntercept: Boolean) {
                parentRequests.add(disallowIntercept)
                super.requestDisallowInterceptTouchEvent(disallowIntercept)
            }
        }
        parent.addView(frame)
        val nativeRequests = mutableListOf<Boolean>()
        val registration = frame.nativeInteropRequests.bind { nativeRequests.add(it) }
        try {
            frame.requestDisallowInterceptTouchEvent(true)
            frame.requestDisallowInterceptTouchEvent(false)
            assertThat(nativeRequests).isEqualTo(listOf(true, false))
            assertThat(parentRequests).isEqualTo(nativeRequests)
            frame.onWindowFocusChanged(true)
            assertThat(interruptions).isEqualTo(0)
            frame.onWindowFocusChanged(false)
            assertThat(interruptions).isEqualTo(1)
            frame.dispatchConfigurationChanged(Configuration(context.resources.configuration))
            assertThat(rebounds).isEqualTo(1)
        } finally {
            registration.close()
        }
    }
}
