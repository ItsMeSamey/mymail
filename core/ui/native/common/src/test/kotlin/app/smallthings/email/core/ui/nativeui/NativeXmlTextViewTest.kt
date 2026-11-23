package app.smallthings.email.core.ui.nativeui

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.content.res.Configuration
import android.text.SpannableString
import android.text.Spanned
import android.text.style.StyleSpan
import android.util.TypedValue
import android.view.ContextThemeWrapper
import android.view.View
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import app.smallthings.email.core.ui.theme.api.nativePalette
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.RealObject
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowLegacyTypeface
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], shadows = [NativeXmlTextViewTest.WeightAwareTypefaceShadow::class])
@LooperMode(LooperMode.Mode.PAUSED)
class NativeXmlTextViewTest {
    private fun context(): Context = ContextThemeWrapper(
        ApplicationProvider.getApplicationContext(), android.R.style.Theme_Material_Light_NoActionBar,
    )

    @Test
    fun xmlTextSpansSelectionAndBaselineStayOnTheRealTextView() {
        val context = context()
        val attrs = Robolectric.buildAttributeSet()
            .addAttribute(android.R.attr.textAppearance, "@android:style/TextAppearance.Material.Body1")
            .addAttribute(android.R.attr.text, "XML subject")
            .addAttribute(android.R.attr.textColor, "#ffcc1122")
            .addAttribute(android.R.attr.paddingStart, "12dp")
            .addAttribute(android.R.attr.paddingEnd, "8dp")
            .addAttribute(android.R.attr.maxLines, "3")
            .addAttribute(android.R.attr.lineHeight, "41sp")
            .addAttribute(android.R.attr.textIsSelectable, "true")
            .build()
        val view = NativeXmlTextView(context, attrs)
        assertTrue(view is TextView)
        assertEquals("XML subject", view.text.toString())
        assertTrue(view.isTextSelectable)
        assertEquals(3, view.maxLines)
        assertEquals(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 41f, context.resources.displayMetrics).toInt(), view.lineHeight)
        assertEquals(dp(context, 12f), view.paddingStart)
        assertEquals(dp(context, 8f), view.paddingEnd)
        val span = StyleSpan(Typeface.BOLD)
        val rich = SpannableString("Subject: selected content")
        rich.setSpan(span, 0, 8, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        view.text = rich
        measure(view)
        assertTrue(view.text is Spanned)
        val spans = (view.text as Spanned).getSpans(0, view.text.length, StyleSpan::class.java)
        assertEquals(1, spans.size)
        assertSame(span, spans.single())
        assertTrue(view.layout != null && view.baseline > 0)
        view.dispatchConfigurationChanged(Configuration(context.resources.configuration))
        view.bindNativePalette(context.nativePalette().copy(content = Color.BLUE))
        measure(view)
        assertEquals(Color.rgb(204, 17, 34), view.currentTextColor)
        assertTrue(view.isTextSelectable)
        assertSame(span, (view.text as Spanned).getSpans(0, view.text.length, StyleSpan::class.java).single())
    }

    @Test
    fun callerFontAndFixedLineHeightSurviveNativeRefreshBeforeMeasurement() {
        val context = context()
        val view = NativeXmlTextView(context)
        view.text = "A weighted subject wraps across more than one line."
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
        view.setTypeface(null, Typeface.BOLD)
        view.letterSpacing = .06f
        view.includeFontPadding = false
        view.setLineHeight(68)
        view.setTextColor(Color.MAGENTA)
        view.dispatchConfigurationChanged(Configuration(context.resources.configuration))
        view.bindNativePalette(context.nativePalette().copy(content = Color.GREEN))
        measure(view)
        assertEquals(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 22f, context.resources.displayMetrics), view.textSize, .01f)
        assertTrue(view.typeface.isBold)
        assertEquals(.06f, view.letterSpacing, .0001f)
        assertFalse(view.includeFontPadding)
        assertEquals(68, view.lineHeight)
        assertEquals(Color.MAGENTA, view.currentTextColor)
        assertEquals(view.layout.getLineBaseline(0) + view.totalPaddingTop, view.baseline)
    }

    @Test
    fun alternateIdentityTypefaceCanReturnToNormalAndSpacingCanReplaceFixedHeight() {
        val context = context()
        val view = NativeXmlTextView(context)
        view.text = "identity@example.invalid"
        view.setTypeface(null, Typeface.BOLD)
        view.setLineHeight(80)
        view.setTypeface(null, Typeface.NORMAL)
        view.setLineSpacing(3.5f, 1.15f)
        view.dispatchConfigurationChanged(Configuration(context.resources.configuration))
        measure(view)
        assertFalse(view.typeface.isBold)
        assertEquals(3.5f, view.lineSpacingExtra, .0001f)
        assertEquals(1.15f, view.lineSpacingMultiplier, .0001f)
        view.typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD_ITALIC)
        val exact = view.typeface
        view.dispatchConfigurationChanged(Configuration(context.resources.configuration))
        measure(view)
        assertSame(exact, view.typeface)
    }

    @Test
    fun pixelSizeAndParentStateColorsRemainExplicitAfterRebinding() {
        val context = context()
        val view = NativeXmlTextView(context)
        val colors = android.content.res.ColorStateList(
            arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
            intArrayOf(Color.GRAY, Color.RED),
        )
        view.text = "A fixed-pixel snapshot"
        view.setTextSize(TypedValue.COMPLEX_UNIT_PX, 31f)
        view.setTextColor(colors)
        view.isEnabled = false
        view.dispatchConfigurationChanged(Configuration(context.resources.configuration))
        view.bindNativePalette(context.nativePalette().copy(content = Color.GREEN))
        measure(view)
        assertEquals(31f, view.textSize, .01f)
        assertEquals(Color.GRAY, view.currentTextColor)
        view.isEnabled = true
        assertEquals(Color.RED, view.currentTextColor)
    }

    @Test
    fun explicitWidgetStyleColorsOutrankConflictingTextAppearanceAfterRebind() {
        val context = context()
        val attrs = Robolectric.buildAttributeSet()
            .setStyleAttribute("@android:style/Widget.Material.Button")
            .addAttribute(android.R.attr.textAppearance, "@android:style/TextAppearance.Material.Inverse")
            .build()
        val expected = TextView(context, attrs)
        val view = NativeXmlTextView(context, attrs)
        val appearanceOnly = TextView(context).apply {
            setTextAppearance(android.R.style.TextAppearance_Material_Inverse)
        }
        assertNotEquals(appearanceOnly.currentTextColor, expected.currentTextColor)
        view.bindNativePalette(context.nativePalette().copy(content = Color.GREEN))
        assertEquals(expected.textColors.defaultColor, view.textColors.defaultColor)
        view.isEnabled = false
        expected.isEnabled = false
        assertEquals(expected.currentTextColor, view.currentTextColor)
    }

    @Test
    fun defaultLocaleDirectionAndAutomaticFocusFollowTheFramework() {
        val context = context()
        val expected = TextView(context)
        val view = NativeXmlTextView(context)
        val previous = android.os.LocaleList.getDefault()
        val original = Configuration(context.resources.configuration)
        try {
            val locales = android.os.LocaleList(java.util.Locale.JAPAN)
            android.os.LocaleList.setDefault(locales)
            val changed = Configuration(original).apply { setLocales(locales) }
            context.resources.updateConfiguration(changed, context.resources.displayMetrics)
            expected.dispatchConfigurationChanged(changed)
            view.dispatchConfigurationChanged(changed)
            assertEquals(expected.textLocales, view.textLocales)
            assertEquals(locales[0], view.textLocales[0])
            val parent = android.widget.LinearLayout(context).apply {
                layoutDirection = View.LAYOUT_DIRECTION_RTL
                addView(expected)
                addView(view)
            }
            measure(parent)
            assertEquals(expected.layoutDirection, view.layoutDirection)
            expected.setOnClickListener {}
            view.setOnClickListener {}
            assertEquals(expected.focusable, view.focusable)
            assertEquals(expected.isFocusable, view.isFocusable)
        } finally {
            android.os.LocaleList.setDefault(previous)
            context.resources.updateConfiguration(original, context.resources.displayMetrics)
        }
    }

    @Test
    fun explicitTextLocaleRemainsExplicitOnConfigurationChange() {
        val context = context()
        val attrs = Robolectric.buildAttributeSet()
            .addAttribute(android.R.attr.textLocale, "de-DE")
            .build()
        val expected = TextView(context, attrs)
        val view = NativeXmlTextView(context, attrs)
        val previous = android.os.LocaleList.getDefault()
        try {
            val locales = android.os.LocaleList(java.util.Locale.JAPAN)
            android.os.LocaleList.setDefault(locales)
            val changed = Configuration(context.resources.configuration).apply { setLocales(locales) }
            expected.dispatchConfigurationChanged(changed)
            view.dispatchConfigurationChanged(changed)
            assertEquals(expected.textLocales, view.textLocales)
            assertEquals("de", view.textLocales[0].language)
        } finally {
            android.os.LocaleList.setDefault(previous)
        }
    }

    @Test
    fun nondefaultWeightedItalicTypefaceSurvivesNativeMetricRefresh() {
        val context = context()
        val weighted = Typeface.create(Typeface.SANS_SERIF, 550, true)
        assertEquals(550, weighted.weight)
        assertTrue(weighted.isItalic)
        val another = Typeface.create(Typeface.SANS_SERIF, 450, false)
        assertNotSame(weighted, another)
        assertEquals(450, another.weight)
        assertFalse(another.isItalic)
        assertEquals(550, weighted.weight)
        assertTrue(weighted.isItalic)
        assertEquals(400, Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL).weight)
        assertEquals(700, Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD_ITALIC).weight)
        val view = NativeXmlTextView(context)
        view.text = "A medium-weight italic subject"
        view.typeface = weighted
        view.dispatchConfigurationChanged(Configuration(context.resources.configuration))
        view.bindNativePalette(context.nativePalette())
        measure(view)
        assertSame(weighted, view.typeface)
        assertEquals(550, view.typeface.weight)
        assertTrue(view.typeface.isItalic)
    }

    /**
     * Robolectric 4.17's legacy Typeface shadow models style but not API-28 font
     * weight, and its weighted create overload treats the weight as a style bitmask.
     * Model only that missing platform boundary; production validation stays unchanged.
     */
    @Implements(Typeface::class)
    class WeightAwareTypefaceShadow : ShadowLegacyTypeface() {
        @RealObject private lateinit var actualTypeface: Typeface
        private var explicitWeight: Int? = null

        @Implementation(minSdk = 28)
        protected fun getWeight(): Int = explicitWeight ?: if (actualTypeface.style and Typeface.BOLD != 0) 700 else 400

        // API28 reads native-populated mStyle directly in these final methods;
        // the legacy shadow keeps that information in its FontDesc instead.
        @Implementation
        protected fun isBold(): Boolean = actualTypeface.style and Typeface.BOLD != 0

        @Implementation
        protected fun isItalic(): Boolean = actualTypeface.style and Typeface.ITALIC != 0

        companion object {
            @JvmStatic
            @Implementation(minSdk = 28)
            protected fun create(family: Typeface?, weight: Int, italic: Boolean): Typeface {
                require(weight in 1..1000)
                val style = (if (weight >= 600) Typeface.BOLD else Typeface.NORMAL) or
                    (if (italic) Typeface.ITALIC else Typeface.NORMAL)
                return Typeface.create(family, style).also {
                    Shadow.extract<WeightAwareTypefaceShadow>(it).explicitWeight = weight
                }
            }
        }
    }

    private fun measure(view: View) {
        view.measure(
            View.MeasureSpec.makeMeasureSpec(280, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
    }

    private fun dp(context: Context, value: Float): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, context.resources.displayMetrics).toInt()
}
