package app.smallthings.email.legacy.ui.messagelist.item

import android.content.res.ColorStateList
import android.graphics.drawable.RippleDrawable
import android.text.SpannableString
import androidx.appcompat.app.AppCompatActivity
import app.smallthings.email.core.android.testing.shadows.WeightAwareTypefaceShadow
import app.smallthings.email.core.ui.nativeui.NativeXmlTextView
import app.smallthings.email.core.ui.theme.api.nativeSemanticPalette
import androidx.core.graphics.ColorUtils
import app.smallthings.email.android.R
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import org.robolectric.annotation.SQLiteMode
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@LooperMode(LooperMode.Mode.PAUSED)
@Config(sdk = [28], shadows = [WeightAwareTypefaceShadow::class])
@GraphicsMode(GraphicsMode.Mode.LEGACY)
@SQLiteMode(SQLiteMode.Mode.LEGACY)
@ConscryptMode(ConscryptMode.Mode.OFF)
class NativeMailFooterPaletteTest {
    private lateinit var controller: ActivityController<AppCompatActivity>
    private lateinit var activity: AppCompatActivity
    private lateinit var footer: NativeMailFooterLayout
    private lateinit var label: NativeXmlTextView

    @Before fun setUp() {
        controller = Robolectric.buildActivity(AppCompatActivity::class.java)
        activity = controller.get()
        activity.setTheme(androidx.appcompat.R.style.Theme_AppCompat_Light_NoActionBar)
        controller.setup()
        footer = NativeMailFooterLayout(activity)
        label = NativeXmlTextView(activity).apply {
            id = R.id.main_text
            isDuplicateParentStateEnabled = true
            text = SpannableString("Load more")
        }
        footer.addView(label)
        activity.setContentView(footer)
        footer.bindNativePalette()
    }

    @After fun tearDown() {
        controller.pause().stop().destroy()
    }

    @Test fun paletteChangeRetainsContentCallbacksAndActiveFeedback() {
        val feedback = footer.background as RippleDrawable
        val text = label.text
        var clicks = 0
        footer.setOnClickListener { clicks++ }
        footer.isSelected = true
        footer.isPressed = true

        activity.setTheme(androidx.appcompat.R.style.Theme_AppCompat_NoActionBar)
        footer.bindNativePalette()

        assertSame(feedback, footer.background)
        // Native selected fill must be behind the label, never in an opaque foreground.
        assertNull(footer.foreground)
        assertSame(text, label.text)
        assertTrue(footer.isPressed)
        assertTrue(footer.isSelected)
        val colors = activity.nativeSemanticPalette()
        val ripple = rippleColors(feedback)
        assertEquals((colors.primary and 0x00ffffff) or (40 shl 24), ripple.defaultColor)
        val selectedRipple = ripple.getColorForState(footer.drawableState, ripple.defaultColor)
        val ink = label.currentTextColor
        val selection = colors.pageSelection
        assertTrue(ColorUtils.calculateContrast(ink, selection) >= 4.5)
        assertTrue(ColorUtils.calculateContrast(ink, ColorUtils.compositeColors(selectedRipple, selection)) >= 4.5)
        footer.performClick()
        assertEquals(1, clicks)
    }

    @Test fun disabledStateAndGeometrySurvivePaletteRefresh() {
        footer.setPadding(3, 5, 7, 11)
        footer.isEnabled = false
        val feedback = footer.background
        activity.setTheme(androidx.appcompat.R.style.Theme_AppCompat_NoActionBar)
        footer.bindNativePalette()
        assertSame(feedback, footer.background)
        assertNull(footer.foreground)
        assertTrue(!footer.isEnabled)
        assertEquals(activity.nativeSemanticPalette().pageDisabledContent, label.currentTextColor)
        assertEquals(listOf(3, 5, 7, 11),
            listOf(footer.paddingLeft, footer.paddingTop, footer.paddingRight, footer.paddingBottom))
        assertEquals("Load more", label.text.toString())
    }

    // SDK28 exposes no public getter. Inspect the actual framework state written by setColor;
    // this is test-only reflection against the runtime explicitly pinned by @Config above.
    private fun rippleColors(drawable: RippleDrawable): ColorStateList {
        val state = ReflectionHelpers.getField<Any>(drawable, "mState")
        return ReflectionHelpers.getField(state, "mColor")
    }
}
