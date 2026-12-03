package app.smallthings.email.core.ui.dialog

import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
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
    @Test fun onlyAnExplicitSoleSharedFooterOwnsTheSheetBottomSpacing() {
        val context: Context = RuntimeEnvironment.getApplication()
        val ui = context.reverbUiEnvironment()
        val buttons = listOf("Cancel", "Confirm").map { label ->
            smallthingz.ui.components.NativeMaterialButtonView(context, ui.appearance.buttons.neutralText,
                ui.textDensity, ui.fontResolver, onClick = {}).apply { bind(label, true, ui.colors.buttonPalette) }
        }
        try {
            val row = app.smallthings.email.core.ui.theme.api.ReverbSheetActionRow(context, buttons)
            val frame = NativeSheetInteropFrame(context, {}, {})
            frame.addView(row)
            assertThat(frame.isActionFooter).isEqualTo(true)
            frame.addView(android.view.View(context))
            assertThat(frame.isActionFooter).isEqualTo(false)
            frame.removeAllViews()
            frame.addView(android.widget.FrameLayout(context).apply { addView(row) })
            assertThat(frame.isActionFooter).isEqualTo(false)
        } finally {
            buttons.forEach { it.close() }
        }
    }

}
