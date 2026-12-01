package app.smallthings.email.legacy.view

import android.app.Activity
import android.graphics.Rect
import android.view.View
import android.webkit.WebView
import android.widget.LinearLayout
import app.smallthings.email.core.android.testing.RobolectricVisibleWindowRule
import app.smallthings.email.core.android.webkit.WebViewConfig
import assertk.assertThat
import assertk.assertions.isEqualTo
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.RealObject
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowWebView
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter

/** Supply the missing renderer extent and Android placement in the host WebView provider.
 * The real ScrollView, clipping, child offsets and retirement run normally. */
@Implements(WebView::class)
class ContentExtentWebView : ShadowWebView() {
    @RealObject private lateinit var browser: WebView
    var fullHeight = 39_139

    @Implementation protected fun computeVerticalScrollRange() = fullHeight

    @Implementation protected fun setFrame(l: Int, t: Int, r: Int, b: Int): Boolean =
        Shadow.directlyOn(browser, View::class.java, "setFrame", *arrayOf(l, t, r, b).map {
            ClassParameter.from(Int::class.javaPrimitiveType, it)
        }.toTypedArray())

    @Implementation protected fun onMeasure(width: Int, height: Int) {
        ReflectionHelpers.callInstanceMethod<Unit>(browser, "setMeasuredDimension",
            ClassParameter.from(Int::class.javaPrimitiveType, View.MeasureSpec.getSize(width)),
            ClassParameter.from(Int::class.javaPrimitiveType, View.resolveSize(fullHeight, height)))
    }

    @Implementation override fun scrollTo(x: Int, y: Int) {
        Shadow.directlyOn<Unit, View>(browser, View::class.java, "scrollTo",
            ClassParameter.from(Int::class.javaPrimitiveType, x), ClassParameter.from(Int::class.javaPrimitiveType, y))
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w400dp-h800dp-mdpi", shadows = [ContentExtentWebView::class])
class ExtendedTableViewportTest {
    @get:Rule val visibleWindow = RobolectricVisibleWindowRule()

    @Test fun boundedBrowserFollowsRealReaderScrollAndKeepsHeaderFinalRowsAndFooterReachable() {
        Robolectric.buildActivity(Activity::class.java).setup().use { owner ->
            val context = owner.get()
            val outer = NonLockingScrollView(context)
            val column = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
            outer.addView(column)
            context.setContentView(outer)
            val header = View(context)
            val footer = View(context)
            column.addView(header, -1, 200)
            val doc = ExtendedMessageDocument.prepare("<h1>Deployment checks</h1>")
            val web = ExtendedMessageView(context, doc, WebViewConfig(false, true, 100), null, null, false, {}, {}) {}
            val viewport = ExtendedTableViewport(context, web)
            column.addView(viewport, -1, -2)
            column.addView(footer, -1, 80)
            val exact: (Int) -> Int = { View.MeasureSpec.makeMeasureSpec(it, View.MeasureSpec.EXACTLY) }
            val decor = context.window.decorView
            decor.measure(exact(400), exact(800))
            decor.layout(0, 0, 400, 800)
            fun layout(height: Int) {
                repeat(2) {
                    outer.measure(exact(360), exact(height))
                    outer.layout(0, 0, 360, height)
                    outer.viewTreeObserver.dispatchOnPreDraw()
                }
            }
            layout(600)
            assertThat(web.height).isEqualTo(400)
            assertThat(viewport.height).isEqualTo(39_139)
            assertThat(web.scrollY).isEqualTo(0)
            assertThat(outer.scrollY).isEqualTo(0)
            assertThat(web.translationY).isEqualTo(0f)
            assertThat(web.settings.blockNetworkLoads).isEqualTo(true)
            // The same change Chromium delivers for an interior focused-link jump.
            web.scrollTo(0, 850)
            outer.viewTreeObserver.dispatchOnPreDraw()
            layout(600)
            assertThat(web.height).isEqualTo(600)
            assertThat(outer.scrollY).isEqualTo(1050)
            assertThat(web.scrollY).isEqualTo(850)
            assertThat(web.translationY).isEqualTo(850f)
            outer.scrollTo(0, Int.MAX_VALUE / 2)
            outer.viewTreeObserver.dispatchOnPreDraw()
            layout(600)
            assertThat(web.height).isEqualTo(520)
            assertThat(web.scrollY).isEqualTo(39_139 - 520)
            assertThat(outer.scrollY).isEqualTo(200 + 39_139 + 80 - 600)
            val footerBounds = Rect()
            assertThat(footer.getLocalVisibleRect(footerBounds)).isEqualTo(true)
            assertThat(footerBounds).isEqualTo(Rect(0, 0, footer.width, footer.height))
            outer.scrollTo(0, 0)
            outer.viewTreeObserver.dispatchOnPreDraw()
            assertThat(web.scrollY).isEqualTo(0)
            assertThat(web.translationY).isEqualTo(0f)
            Shadow.extract<ContentExtentWebView>(web).fullHeight = 42_000
            outer.viewTreeObserver.dispatchOnPreDraw()
            layout(420)
            assertThat(web.height).isEqualTo(220)
            assertThat(viewport.height).isEqualTo(42_000)
            web.retireDocument()
            assertThat(viewport.parent).isEqualTo(null)
            assertThat(column.childCount).isEqualTo(2)
        }
    }
}
