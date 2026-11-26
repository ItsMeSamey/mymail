package app.smallthings.email.legacy.view

import android.view.View
import assertk.assertThat
import assertk.assertions.isEqualTo
import app.smallthings.email.core.android.testing.RobolectricTest
import org.junit.Test
import org.robolectric.RuntimeEnvironment

class MessageWebViewTest : RobolectricTest() {
    private val context = RuntimeEnvironment.getApplication()

    @Test
    fun retainedRendererQueriesTouchCapabilityOnceAndReappliesMutableSettings() {
        val manager = org.mockito.Mockito.spy(context.packageManager)
        val touch = android.content.pm.PackageManager.FEATURE_TOUCHSCREEN_MULTITOUCH
        val fakeTouch = android.content.pm.PackageManager.FEATURE_FAKETOUCH_MULTITOUCH_DISTINCT
        org.mockito.Mockito.doReturn(false).`when`(manager).hasSystemFeature(touch)
        org.mockito.Mockito.doReturn(true).`when`(manager).hasSystemFeature(fakeTouch)
        val owner = object : android.content.ContextWrapper(context) {
            override fun getPackageManager() = manager
        }
        val renderer = MessageWebView(owner)
        try {
            // This host has no AndroidX WebView provider. Keep only its optional dark-mode probe disabled.
            org.mockito.Mockito.mockStatic(androidx.webkit.WebViewFeature::class.java).use {
                org.mockito.Mockito.clearInvocations(manager)
                renderer.configure(WebViewConfig(false, false, 80))
                assertThat(renderer.settings.displayZoomControls).isEqualTo(false)
                val zoom = renderer.settings.textZoom
                renderer.settings.displayZoomControls = true
                renderer.blockNetworkData(false)
                renderer.configure(WebViewConfig(false, true, 150))
                assertThat(renderer.settings.displayZoomControls).isEqualTo(false)
                assertThat(renderer.settings.loadWithOverviewMode).isEqualTo(true)
                assertThat(renderer.settings.textZoom > zoom).isEqualTo(true)
                assertThat(renderer.settings.blockNetworkLoads).isEqualTo(true)
                org.mockito.Mockito.verify(manager).hasSystemFeature(touch)
                org.mockito.Mockito.verify(manager).hasSystemFeature(fakeTouch)
            }
        } finally {
            renderer.destroy()
        }
    }

    @Test
    fun configure_shouldNotUseViewSpecificHardwareLayer() {
        val testSubject = MessageWebView(context).apply {
            setLayerType(View.LAYER_TYPE_HARDWARE, null)
        }

        try {
            testSubject.configure(
                WebViewConfig(
                    useDarkMode = false,
                    autoFitWidth = false,
                    textZoom = 100,
                ),
            )
        } catch (_: UnsupportedOperationException) {
            // Robolectric's WebView provider can reject the AndroidX dark-mode WebSettings API.
        }

        assertThat(testSubject.layerType).isEqualTo(View.LAYER_TYPE_NONE)
    }
}
