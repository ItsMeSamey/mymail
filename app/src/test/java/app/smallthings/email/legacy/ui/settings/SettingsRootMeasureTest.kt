package app.smallthings.email.legacy.ui.settings

import android.content.Context
import android.content.res.Configuration
import android.graphics.Rect
import android.util.AttributeSet
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.RelativeLayout
import androidx.core.view.descendants
import androidx.fragment.app.FragmentContainerView
import androidx.test.core.app.ApplicationProvider
import app.smallthings.email.core.android.testing.RobolectricTest
import app.smallthings.email.core.android.testing.shadows.WeightAwareTypefaceShadow
import app.smallthings.email.legacy.UiFakeLegacyAccount
import app.smallthings.email.android.R
import app.smallthings.email.legacy.ui.base.toolbar.NativeMailToolbar
import app.smallthings.email.legacy.ui.settings.account.AccountSelectionSpinner
import kotlin.math.roundToInt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import smallthingz.ui.text.view.ParagraphView

@Config(sdk = [28], shadows = [WeightAwareTypefaceShadow::class])
@GraphicsMode(GraphicsMode.Mode.LEGACY)
class SettingsRootMeasureTest : RobolectricTest() {
    @Test
    fun settingsMeasuresContentOnceAtTheAvailableHeight() {
        verifyExactWindows(R.layout.activity_settings, R.id.nav_host_fragment)
    }

    @Test
    fun accountSettingsMeasuresContentOnceAtTheAvailableHeight() {
        verifyExactWindows(R.layout.activity_account_settings, R.id.accountSettingsContainer)
    }

    @Test
    fun aWrapContentWindowCanShrinkWithAVerticalLinearLayout() {
        // Both framework parents get the same capped size and the same small natural children.
        val context = ApplicationProvider.getApplicationContext<Context>()
        val relativeBar = FrameLayout(context).apply {
            id = View.generateViewId()
            minimumHeight = 80
        }
        val relativeBody = RecordingFrameLayout(context).apply { minimumHeight = 30 }
        val relative = RelativeLayout(context).apply {
            addView(relativeBar, RelativeLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(relativeBody, RelativeLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT).apply {
                addRule(RelativeLayout.BELOW, relativeBar.id)
            })
        }
        val linearBody = RecordingFrameLayout(context).apply { minimumHeight = 30 }
        val linear = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(
                FrameLayout(context).apply { minimumHeight = 80 },
                LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT),
            )
            addView(linearBody, LinearLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        }

        relative.measure(exact(200), atMost(400))
        linear.measure(exact(200), atMost(400))

        assertEquals(400, relative.measuredHeight)
        assertEquals(320, relativeBody.measuredHeight)
        assertEquals(110, linear.measuredHeight)
        assertEquals(30, linearBody.measuredHeight)
    }

    private fun verifyExactWindows(layout: Int, fragmentHostId: Int) {
        val windows = listOf(
            WindowSize(560, View.LAYOUT_DIRECTION_LTR, 1f, EdgeInsets()),
            WindowSize(560, View.LAYOUT_DIRECTION_RTL, 1f, EdgeInsets(7, 24, 13, 28)),
            WindowSize(224, View.LAYOUT_DIRECTION_LTR, 2f, EdgeInsets(7, 24, 13, 124)),
            WindowSize(224, View.LAYOUT_DIRECTION_RTL, 2f, EdgeInsets(13, 24, 7, 28)),
        )
        val expected = mutableListOf<List<Specs>>()
        val actual = mutableListOf<List<Specs>>()
        val title = if (layout == R.layout.activity_settings) "Settings" else "Account settings"
        val titleSizes = mutableMapOf<Pair<Int, Float>, Float>()
        for (window in windows) {
            inflate(layout, window).use { fixture ->
                val density = fixture.root.resources.displayMetrics.density
                fun dp(value: Int) = (value * density).roundToInt()
                val width = dp(window.width)
                val height = dp(520)
                val expectedBarHeight = inflate(layout, window).use { reference ->
                    // Measure a fresh copy of the real bar under the window cap independently of either root.
                    reference.bar.layoutDirection = window.direction
                    reference.bar.measure(exact(width), atMost(height))
                    reference.bar.measuredHeight
                }
                val bodyHeight = height - expectedBarHeight
                assertTrue(window.toString(), expectedBarHeight > dp(window.insets.top))
                assertTrue(window.toString(), bodyHeight > dp(window.insets.bottom))

                assertEquals(MATCH_PARENT, fixture.root.layoutParams.width)
                assertEquals(MATCH_PARENT, fixture.root.layoutParams.height)
                fixture.host.measure(exact(width), exact(height))
                fixture.host.layout(0, 0, width, height)

                assertEquals(window.toString(), window.direction, fixture.bar.layoutDirection)
                assertEquals(window.toString(), Rect(0, 0, width, height), fixture.root.bounds())
                assertEquals(window.toString(), Rect(0, 0, width, expectedBarHeight), fixture.bar.bounds())
                assertEquals(window.toString(), Rect(0, expectedBarHeight, width, height), fixture.body.bounds())
                assertEquals(
                    window.toString(),
                    Rect(
                        dp(window.insets.left),
                        0,
                        width - dp(window.insets.right),
                        bodyHeight - dp(window.insets.bottom),
                    ),
                    fixture.body.findViewById<View>(fragmentHostId).bounds(),
                )
                expected += listOf(Specs(exact(width), exact(bodyHeight)))
                actual += fixture.body.measures.toList()

                val titleView = fixture.bar.descendants.filterIsInstance<ParagraphView>()
                    .single { it.getText() == title }
                val resourceScale = titleView.resources.configuration.fontScale
                val intrinsics = checkNotNull(titleView.currentParagraph).paragraphIntrinsics
                val paragraphScale = intrinsics.density.fontScale
                val fontSizePx = with(intrinsics.density) { intrinsics.style.fontSize.toPx() }
                val direction = if (window.direction == View.LAYOUT_DIRECTION_LTR) "LTR" else "RTL"
                println(
                    "$title $direction ${window.width}dp requestedScale=${window.fontScale} " +
                        "resourceScale=$resourceScale paragraphScale=$paragraphScale fontSizePx=$fontSizePx",
                )
                assertEquals("$title resource scale for $window", window.fontScale, resourceScale, 0f)
                assertEquals("$title paragraph scale for $window", window.fontScale, paragraphScale, 0f)
                titleSizes[window.direction to window.fontScale] = fontSizePx
            }
        }
        assertEquals("Body measure specs for $windows", expected, actual)
        for (direction in listOf(View.LAYOUT_DIRECTION_LTR, View.LAYOUT_DIRECTION_RTL)) {
            val regular = titleSizes.getValue(direction to 1f)
            val large = titleSizes.getValue(direction to 2f)
            assertTrue(
                "$title font size at scale 1 in direction $direction is $regular",
                regular.isFinite() && regular > 0f,
            )
            assertTrue(
                "$title font size at scale 2 in direction $direction must exceed $regular, got $large",
                large.isFinite() && large > regular,
            )
        }
    }

    private fun inflate(layout: Int, window: WindowSize): Fixture {
        val application = ApplicationProvider.getApplicationContext<Context>()
        val config = Configuration(application.resources.configuration).apply { fontScale = window.fontScale }
        val context = ContextThemeWrapper(application.createConfigurationContext(config), R.style.Theme_Legacy_Test)
        val inflater = LayoutInflater.from(context).cloneInContext(context)
        inflater.factory2 = object : LayoutInflater.Factory2 {
            override fun onCreateView(parent: View?, name: String, context: Context, attrs: AttributeSet): View? {
                val id = attrs.getAttributeResourceValue("http://schemas.android.com/apk/res/android", "id", View.NO_ID)
                return when {
                    name == "FrameLayout" && id == R.id.content_container -> RecordingFrameLayout(context, attrs)
                    name == FragmentContainerView::class.java.name && id == R.id.nav_host_fragment ->
                        // Keep the XML ID and sizing while leaving fragment navigation outside this measurement test.
                        FrameLayout(context, attrs)
                    else -> null
                }
            }

            override fun onCreateView(name: String, context: Context, attrs: AttributeSet): View? =
                onCreateView(null, name, context, attrs)
        }

        val host = FrameLayout(context).apply { layoutDirection = window.direction }
        val root = inflater.inflate(layout, host, false) as ViewGroup
        val bar = root.findViewById<ViewGroup>(R.id.app_bar_layout)
        val body = root.findViewById<RecordingFrameLayout>(R.id.content_container)
        val toolbar = bar.findViewById<NativeMailToolbar>(R.id.toolbar)
        val spinner = bar.findViewById<AccountSelectionSpinner>(R.id.accountSpinner)
        if (spinner == null) {
            toolbar.setHeading("Settings", "Mail and account preferences")
        } else {
            val account = UiFakeLegacyAccount.create(name = "Regional office mail and archive account")
            spinner.setTitle("Account settings")
            spinner.selection = account
            spinner.setAccounts(listOf(account))
        }

        val density = context.resources.displayMetrics.density
        fun dp(value: Int) = (value * density).roundToInt()
        val insets = window.insets
        bar.setPadding(dp(insets.left), dp(insets.top), dp(insets.right), 0)
        body.setPadding(dp(insets.left), 0, dp(insets.right), dp(insets.bottom))
        host.addView(root)
        return Fixture(host, root, bar, body, toolbar, spinner)
    }

    private class RecordingFrameLayout(context: Context, attrs: AttributeSet? = null) : FrameLayout(context, attrs) {
        val measures = mutableListOf<Specs>()

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            measures += Specs(widthMeasureSpec, heightMeasureSpec)
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }
    }

    private data class Specs(val width: Int, val height: Int) {
        override fun toString() = "(${MeasureSpec.toString(width)}, ${MeasureSpec.toString(height)})"
    }

    private data class WindowSize(val width: Int, val direction: Int, val fontScale: Float, val insets: EdgeInsets)
    private data class EdgeInsets(val left: Int = 0, val top: Int = 0, val right: Int = 0, val bottom: Int = 0)

    private class Fixture(
        val host: FrameLayout,
        val root: ViewGroup,
        val bar: ViewGroup,
        val body: RecordingFrameLayout,
        private val toolbar: NativeMailToolbar,
        private val spinner: AccountSelectionSpinner?,
    ) : AutoCloseable {
        override fun close() {
            toolbar.close()
            spinner?.close()
        }
    }

    private fun View.bounds() = Rect(left, top, right, bottom)
    private fun exact(size: Int) = MeasureSpec.makeMeasureSpec(size, MeasureSpec.EXACTLY)
    private fun atMost(size: Int) = MeasureSpec.makeMeasureSpec(size, MeasureSpec.AT_MOST)
}
