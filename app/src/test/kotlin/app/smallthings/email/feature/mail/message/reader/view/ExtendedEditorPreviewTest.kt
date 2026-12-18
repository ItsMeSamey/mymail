package app.smallthings.email.legacy.view

import android.app.Activity
import android.os.Looper
import android.view.View
import app.smallthings.email.core.android.testing.RobolectricVisibleWindowRule
import app.smallthings.email.core.android.testing.RobolectricTest
import assertk.assertThat
import assertk.assertions.*
import java.lang.reflect.InvocationTargetException
import org.junit.Rule
import org.junit.Test
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.util.ReflectionHelpers

class ExtendedEditorPreviewTest : RobolectricTest() {
    @get:Rule val visibleWindow = RobolectricVisibleWindowRule()
    @Test fun hiddenQuoteDefersIncompatibleLayoutThenShowsTheCompleteLocalOnlyQuote() = exercise(false)
    @Test fun hiddenSignatureDefersIncompatibleLayoutAndKeepsTheSignatureImagePolicy() = exercise(true)

    private fun exercise(signature: Boolean) {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val body = NativeMessageBodyView(controller.get())
            body.visibility = View.GONE
            val panel = android.widget.FrameLayout(controller.get())
            panel.addView(body)
            controller.get().setContentView(panel)
            controller.visible().windowFocusChanged(true)
            shadowOf(Looper.getMainLooper()).idle()
            assertThat(body.isAttachedToWindow).isTrue()
            assertThat(body.windowVisibility).isEqualTo(View.VISIBLE)
            assertThat(body.isShown).isFalse()
            val html = "<table><tr><td rowspan='2'>Tuesday</td><td>09:30</td></tr><tr><td>Lunch</td></tr></table>"
            val parse = Class.forName("org.smallthingz.blitz.MailDom").getDeclaredMethod("parse", String::class.java)
            parse.isAccessible = true
            val failure = try {
                parse.invoke(null, html)
                error("Expected the real compact table layout to reject a multi-row cell")
            } catch (expected: InvocationTargetException) { expected.targetException }
            if (signature) body.displaySignature(html) else body.displayQuote(html, null)
            checkNotNull(body.submission()).finish(failure)
            assertThat(body.childCount).isEqualTo(0)
            body.visibility = View.VISIBLE
            assertThat(body.isShown).isTrue()
            val limit = System.nanoTime() + 8_000_000_000L
            while (body.childCount == 0 && System.nanoTime() < limit) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(4)
            }
            val browser = body.getChildAt(0) as? android.webkit.WebView
            assertThat(browser).isNotNull()
            assertThat(shadowOf(checkNotNull(browser)).lastLoadDataWithBaseURL.data).contains(html)
            assertThat(ReflectionHelpers.getField<Boolean>(browser, "remoteAllowed")).isEqualTo(signature)
            body.visibility = View.GONE
            assertThat(body.childCount).isEqualTo(0)
            body.retire()
            body.visibility = View.VISIBLE
            shadowOf(Looper.getMainLooper()).idle()
            assertThat(body.childCount).isEqualTo(0)
        }
    }
}
