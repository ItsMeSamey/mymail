package app.smallthings.email.core.ui.nativeui

import kotlin.math.roundToInt
import smallthingz.ui.components.NativeUiAppearance
import app.smallthings.email.android.R as ThemeColorsR
import org.smallthingz.ui.NativeSemanticPalette
import org.smallthingz.ui.NativeTextInk
import smallthingz.ui.controls.ControlStyle
import app.smallthings.email.core.ui.theme.api.nativeColorScheme
import app.smallthings.email.core.ui.theme.api.nativeSemanticThemeColor
import android.content.Context
import android.content.ContextWrapper
import android.content.res.TypedArray
import assertk.assertThat
import assertk.assertions.isEqualTo
import android.content.res.Resources
import app.smallthings.email.core.android.testing.shadows.WeightAwareTypefaceShadow
import android.graphics.Color
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Typeface
import android.content.res.Configuration
import android.content.res.XmlResourceParser
import android.text.SpannableString
import android.text.Spanned
import android.text.style.StyleSpan
import android.util.AttributeSet
import android.util.TypedValue
import android.view.ContextThemeWrapper
import android.view.InflateException
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import app.smallthings.email.core.ui.theme.api.nativePalette
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], shadows = [WeightAwareTypefaceShadow::class])
@LooperMode(LooperMode.Mode.PAUSED)
class NativeXmlTextViewTest {
    private fun context(): Context = ContextThemeWrapper(
        ApplicationProvider.getApplicationContext(), android.R.style.Theme_Material_Light_NoActionBar,
    )

    @Suppress("DEPRECATION")
    @Test
    fun allXmlInkChannelsShareOneRawAttributeRead() {
        val base = context()
        val input = Robolectric.buildAttributeSet()
            .addAttribute(android.R.attr.textColor, "#ff123456")
            .addAttribute(android.R.attr.textColorHint, "#ff234567")
            .addAttribute(android.R.attr.textColorLink, "#ff345678")
            .addAttribute(android.R.attr.textColorHighlight, "#ff456789")
            .build()
        val channels = setOf(android.R.attr.textColor, android.R.attr.textColorHint,
            android.R.attr.textColorLink, android.R.attr.textColorHighlight)
        var rawReads = 0
        val underlying = base.resources
        val counted = object : Resources(underlying.assets, underlying.displayMetrics, underlying.configuration) {
            override fun obtainAttributes(set: AttributeSet, attrs: IntArray): TypedArray {
                if (set === input && attrs.any { it in channels }) rawReads++
                return underlying.obtainAttributes(set, attrs)
            }
        }
        val window = object : ContextWrapper(base) {
            override fun getResources(): Resources = counted
        }
        val label = NativeXmlTextView(window, input)
        assertThat(rawReads).isEqualTo(1)
        assertThat(label.currentTextColor).isEqualTo(0xff123456.toInt())
        assertThat(label.currentHintTextColor).isEqualTo(0xff234567.toInt())
        assertThat(label.linkTextColors.defaultColor).isEqualTo(0xff345678.toInt())
        assertThat(label.highlightColor).isEqualTo(0xff456789.toInt())
    }

    @Test
    fun detachedXmlInkUpdatesImmediatelyAndExplicitInkSurvivesMeasurement() {
        val attrs = Robolectric.buildAttributeSet()
            .addAttribute(android.R.attr.textColor, "#ff123456")
            .build()
        var attachListeners = 0
        val label = object : NativeXmlTextView(context(), attrs) {
            override fun addOnAttachStateChangeListener(listener: View.OnAttachStateChangeListener) {
                attachListeners++
                super.addOnAttachStateChangeListener(listener)
            }
        }
        assertEquals(0, attachListeners)
        assertEquals(0xff123456.toInt(), label.currentTextColor)
        label.animateTextColor(Color.BLUE)
        assertEquals(0, attachListeners)
        assertEquals(Color.BLUE, label.currentTextColor)
        label.setTextColor(Color.RED)
        measure(label)
        assertEquals(Color.RED, label.currentTextColor)
    }

    @Test
    fun preservesXmlLiveRegionsWhenStatusTextChanges() {
        assertEquals(View.ACCESSIBILITY_LIVE_REGION_NONE, NativeXmlTextView(context()).accessibilityLiveRegion)
        for ((value, expected) in listOf(
            "polite" to View.ACCESSIBILITY_LIVE_REGION_POLITE,
            "assertive" to View.ACCESSIBILITY_LIVE_REGION_ASSERTIVE,
        )) {
            val attrs = Robolectric.buildAttributeSet()
                .addAttribute(android.R.attr.accessibilityLiveRegion, value)
                .build()
            assertEquals(expected, TextView(context(), attrs).accessibilityLiveRegion)
            val status = NativeXmlTextView(context(), attrs)
            assertEquals(expected, status.accessibilityLiveRegion)
            status.text = "Connection error"
            status.bindNativeTextRole(NativeTextInk.CONTENT)
            assertEquals(expected, status.accessibilityLiveRegion)
        }
    }

    @Test
    fun drawsReaderTextWithAbsentAndExplicitlyNonfadingScrollbars() {
        val attrs = Robolectric.buildAttributeSet()
            .addAttribute(android.R.attr.scrollbars, "vertical")
            .addAttribute(android.R.attr.fadeScrollbars, "false")
            .build()
        val ordinary = NativeXmlTextView(context())
        val persistent = NativeXmlTextView(context(), attrs)
        assertFalse(ordinary.isHorizontalScrollBarEnabled || ordinary.isVerticalScrollBarEnabled)
        assertTrue(persistent.isVerticalScrollBarEnabled)
        assertFalse(persistent.isScrollbarFadingEnabled)
        for (view in listOf(ordinary, persistent)) {
            view.text = "Reader subject"
            measure(view)
            val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            try {
                view.draw(Canvas(bitmap))
            } finally {
                bitmap.recycle()
            }
        }
    }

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
        view.bindNativePalette(NativeXmlTextColors(context).pageInk.copy(content = Color.BLUE))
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
        view.bindNativePalette(NativeXmlTextColors(context).pageInk.copy(content = Color.GREEN))
        measure(view)
        assertEquals(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 22f, context.resources.displayMetrics), view.textSize, .01f)
        // The default Typeface may already have Robolectric's base shadow.
        assertEquals(Typeface.BOLD, view.typeface.style and Typeface.BOLD)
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
        val expected = TextView(context).apply {
            setTypeface(null, Typeface.BOLD)
            setTypeface(null, Typeface.NORMAL)
        }
        assertNull(expected.typeface) // Null is the platform's default-family representation.
        view.setLineSpacing(3.5f, 1.15f)
        view.dispatchConfigurationChanged(Configuration(context.resources.configuration))
        measure(view)
        assertNull(view.typeface)
        assertEquals(expected.paint.isFakeBoldText, view.paint.isFakeBoldText)
        assertEquals(expected.paint.textSkewX, view.paint.textSkewX, 0f)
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
        view.bindNativePalette(NativeXmlTextColors(context).pageInk.copy(content = Color.GREEN))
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
            .setStyleAttribute("@android:style/TextAppearance.Material.Body1")
            .addAttribute(android.R.attr.textAppearance, "@android:style/TextAppearance.Material.Inverse")
            .build()
        val expected = TextView(context, attrs)
        val view = NativeXmlTextView(context, attrs)
        val appearanceOnly = TextView(context).apply {
            setTextAppearance(android.R.style.TextAppearance_Material_Inverse)
        }
        assertNotEquals(appearanceOnly.currentTextColor, expected.currentTextColor)
        view.bindNativePalette(NativeXmlTextColors(context).pageInk.copy(content = Color.GREEN))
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
        val explicit = android.os.LocaleList(java.util.Locale.GERMANY)
        val expected = TextView(context).apply { textLocales = explicit }
        val view = NativeXmlTextView(context).apply { textLocales = explicit }
        assertEquals(explicit, expected.textLocales)
        assertEquals(explicit, view.textLocales)
        val previous = android.os.LocaleList.getDefault()
        try {
            val locales = android.os.LocaleList(java.util.Locale.JAPAN)
            android.os.LocaleList.setDefault(locales)
            val changed = Configuration(context.resources.configuration).apply { setLocales(locales) }
            expected.dispatchConfigurationChanged(changed)
            view.dispatchConfigurationChanged(changed)
            assertEquals(expected.textLocales, view.textLocales)
            assertEquals(explicit, view.textLocales)
        } finally {
            android.os.LocaleList.setDefault(previous)
        }
    }

    @Test
    fun unsupportedTextLocaleXmlDoesNotFreezeTheFrameworkDefault() {
        val context = context()
        val attrs = Robolectric.buildAttributeSet()
            .addAttribute(android.R.attr.textLocale, "de-DE")
            .build()
        val previous = android.os.LocaleList.getDefault()
        try {
            val initial = android.os.LocaleList(java.util.Locale.US)
            android.os.LocaleList.setDefault(initial)
            val expected = TextView(context, attrs)
            val view = NativeXmlTextView(context, attrs)
            assertEquals(initial, expected.textLocales)
            assertEquals(expected.textLocales, view.textLocales)
            val locales = android.os.LocaleList(java.util.Locale.JAPAN)
            android.os.LocaleList.setDefault(locales)
            val changed = Configuration(context.resources.configuration).apply { setLocales(locales) }
            expected.dispatchConfigurationChanged(changed)
            view.dispatchConfigurationChanged(changed)
            assertEquals(locales, expected.textLocales)
            assertEquals(expected.textLocales, view.textLocales)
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
        view.bindNativePalette(NativeXmlTextColors(context).pageInk)
        measure(view)
        assertSame(weighted, view.typeface)
        assertEquals(550, view.typeface.weight)
        assertTrue(view.typeface.isItalic)
    }

    @Test
    fun ownerRoleFollowsTheNativeWindowPaletteWithoutLosingCallerOverridesOrSpans() {
        val context = ContextThemeWrapper(context(), androidx.appcompat.R.style.Theme_AppCompat_Light_NoActionBar)
        val view = NativeXmlTextView(context)
        val span = StyleSpan(Typeface.BOLD)
        val rich = SpannableString("Native supporting text").apply {
            setSpan(span, 0, 6, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        view.text = rich
        view.bindNativeTextRole(NativeTextInk.MUTED)
        assertEquals(context.nativeColorScheme().pageControls.muted, view.currentTextColor)
        view.isEnabled = false
        val states = ControlStyle(context, context.nativePalette()).foregroundStates(
            context.nativePalette().muted, context.nativePalette().muted,
        )
        assertEquals(states.getColorForState(view.drawableState, states.defaultColor), view.currentTextColor)
        view.isEnabled = true
        context.setTheme(androidx.appcompat.R.style.Theme_AppCompat_NoActionBar)
        view.dispatchConfigurationChanged(Configuration(context.resources.configuration))
        assertEquals(context.nativeColorScheme().onSurfaceVariant, view.currentTextColor)
        view.setTextColor(Color.MAGENTA)
        view.dispatchConfigurationChanged(Configuration(context.resources.configuration))
        assertEquals(Color.MAGENTA, view.currentTextColor)
        view.bindNativeTextRole(NativeTextInk.ACCENT)
        assertEquals(context.nativeColorScheme().primary, view.currentTextColor)
        assertSame(span, (view.text as Spanned).getSpans(0, view.text.length, StyleSpan::class.java).single())
    }

    @Test
    fun groupRoleBindMatchesIndividualRolesAcrossWindowThemeChangesAndChildOverlays() {
        val themed = ContextThemeWrapper(context(), ThemeColorsR.style.Theme2_Main_Light)
        val overlay = ContextThemeWrapper(context(), ThemeColorsR.style.Theme2_Main_Light)
        val owner = FrameLayout(themed)
        fun label(context: Context): NativeXmlTextView {
            val attrs = Robolectric.buildAttributeSet()
                .addAttribute(android.R.attr.textColorHint, "?android:attr/textColorPrimaryInverse")
                .build()
            return NativeXmlTextView(context, attrs).apply { id = View.generateViewId() }
        }
        val content = label(themed)
        val muted = label(themed)
        val overlayAccent = label(overlay)
        val labels = listOf(content to label(themed), muted to label(themed), overlayAccent to label(overlay))
        val roles = listOf(NativeTextInk.CONTENT, NativeTextInk.MUTED, NativeTextInk.ACCENT)
        val entries = labels.indices.associate { i -> labels[i].first.id to roles[i] }
        val link = android.content.res.ColorStateList.valueOf(Color.MAGENTA)
        for ((actual, individual) in labels) {
            owner.addView(actual)
            actual.setExplicitLinkTextColor(link)
            individual.setExplicitLinkTextColor(link)
        }

        val lightPalette = themed.reverbUiEnvironment().colors.pageControls
        val lightOverlayAccent = overlay.reverbUiEnvironment().colors.pageControls.accent
        for (dark in listOf(false, true)) {
            themed.setTheme(if (dark) ThemeColorsR.style.Theme2_Main_Dark else ThemeColorsR.style.Theme2_Main_Light)
            val window = themed.reverbUiEnvironment()
            assertEquals(dark, window.darkTheme)
            assertFalse(overlay.reverbUiEnvironment().darkTheme)
            for ((actual, individual) in labels) {
                actual.isEnabled = true
                individual.isEnabled = true
            }
            NativeXmlTextView.bindNativeTextRoles(owner, entries)
            assertEquals(window.colors.pageControls.content, content.currentTextColor)
            assertEquals(window.colors.pageControls.muted, muted.currentTextColor)
            assertEquals(lightOverlayAccent, overlayAccent.currentTextColor)
            if (dark) {
                assertNotEquals(lightPalette.content, content.currentTextColor)
                assertNotEquals(lightPalette.muted, muted.currentTextColor)
            }
            for ((i, pair) in labels.withIndex()) {
                val (actual, individual) = pair
                individual.bindNativeTextRole(roles[i])
                for (enabled in listOf(true, false)) {
                    individual.isEnabled = enabled
                    actual.isEnabled = enabled
                    assertEquals(individual.currentTextColor, actual.currentTextColor)
                    assertEquals(individual.currentHintTextColor, actual.currentHintTextColor)
                    assertSame(link, actual.linkTextColors)
                    assertEquals(individual.highlightColor, actual.highlightColor)
                }
            }
        }
    }

    @Test
    fun semanticAttributeIsCanonicalImmediatelyAndSecondaryKeepsItsLiteralRole() {
        val context = context()
        val attrs = Robolectric.buildAttributeSet()
            .addAttribute(android.R.attr.textColor, "?android:attr/colorBackground")
            .build()
        val view = NativeXmlTextView(context, attrs)
        assertEquals(context.nativeColorScheme().background, view.currentTextColor)
        assertEquals(
            context.nativeColorScheme().secondary,
            nativeSemanticThemeColor(context, app.smallthings.email.android.R.attr.colorSecondary),
        )
        assertNull(nativeSemanticThemeColor(context, android.R.attr.textColor))
    }

    @Test
    fun oneBindingResolvesEachRequestedSchemeOnceAcrossTextChannels() {
        val context = context()
        val calls = mutableListOf<Boolean>()
        val colors = NativeXmlTextColors(context) { dark ->
            calls += dark
            NativeSemanticPalette.resolve(context, dark)
        }
        assertNull(nativeSemanticThemeColor(android.R.attr.textColor) { error("Unknown scalar role") })
        colors.resource(android.R.color.secondary_text_light)
        assertTrue(calls.isEmpty())

        colors.attribute(android.R.attr.colorBackground)
        colors.resource(ThemeColorsR.color.email_default_color_primary_text)
        colors.resource(ThemeColorsR.color.email_dark_default_color_secondary_text)
        colors.resource(ThemeColorsR.color.email_dark_hint_foreground)
        colors.resource(ThemeColorsR.color.email_native_text_link)
        assertEquals(listOf(false, true), calls)
    }

    @Test
    @Config(sdk = [34])
    fun readerInflationSharesNativeColorsAcrossLabelsOnlyInTheCurrentWindow() {
        val darkTheme = ContextThemeWrapper(context(), ThemeColorsR.style.Theme2_Main_Dark)
        val lightTheme = ContextThemeWrapper(context(), ThemeColorsR.style.Theme2_Main_Light)
        var paletteReads = 0
        val window = countPaletteReads(darkTheme, android.R.color.system_primary_dark) { paletteReads++ }
        fun label(context: Context, color: String = "?android:attr/colorBackground") = NativeXmlTextView(
            context, Robolectric.buildAttributeSet().addAttribute(android.R.attr.textColor, color).build(),
        )

        NativeXmlTextColors.duringInflation(window) {
            val first = label(window)
            val afterFirst = paletteReads
            assertTrue("The first XML label resolves the platform palette", afterFirst > 0)
            assertEquals(Color.BLACK, first.currentTextColor)
            NativeXmlTextColors.duringInflation(window) {
                assertEquals(first.currentTextColor, label(window).currentTextColor)
                assertEquals(Color.CYAN, label(window, "#00ffff").currentTextColor)
                val selector = label(window, "@android:color/secondary_text_dark")
                val framework = window.getColorStateList(android.R.color.secondary_text_dark)
                val disabled = intArrayOf(-android.R.attr.state_enabled)
                assertEquals(framework.defaultColor, selector.textColors.defaultColor)
                assertEquals(framework.getColorForState(disabled, 0), selector.textColors.getColorForState(disabled, 0))
            }
            assertEquals("Same-context labels reuse the first palette", afterFirst, paletteReads)
            assertEquals(lightTheme.nativeColorScheme().background, label(lightTheme).currentTextColor)
            assertEquals("The child theme cannot replace the current palette", afterFirst, paletteReads)
        }

        val beforeFreshLabel = paletteReads
        label(window)
        assertTrue("A separate construction reads its own current scheme", paletteReads > beforeFreshLabel)
        darkTheme.setTheme(ThemeColorsR.style.Theme2_Main_Light)
        NativeXmlTextColors.duringInflation(window) {
            assertEquals(lightTheme.nativeColorScheme().background, label(window).currentTextColor)
        }
    }

    @Test
    @Config(sdk = [34])
    fun readerXmlInflationRestoresItsPaletteWhenAChildContextInflationThrows() {
        val darkTheme = ContextThemeWrapper(context(), ThemeColorsR.style.Theme2_Main_Dark)
        val lightTheme = ContextThemeWrapper(context(), ThemeColorsR.style.Theme2_Main_Light)
        var darkReads = 0
        var lightReads = 0
        val darkWindow = countPaletteReads(darkTheme, android.R.color.system_primary_dark) { darkReads++ }
        val lightWindow = countPaletteReads(lightTheme, android.R.color.system_primary_light) { lightReads++ }
        val layout = ThemeColorsR.layout.recipient_names
        val expectedTextColor = darkTheme.nativeColorScheme().secondary
        val expectedFailure = IllegalStateException("Synthetic inner inflation failure")
        fun inflater(window: Context, beforeLabel: (Int) -> Unit): LayoutInflater {
            return LayoutInflater.from(window).cloneInContext(window).apply {
                factory2 = object : LayoutInflater.Factory2 {
                    private var labels = 0

                    override fun onCreateView(parent: View?, name: String, context: Context, attrs: AttributeSet): View? {
                        if (name == NativeXmlTextView::class.java.name) {
                            assertSame(window, context)
                            beforeLabel(++labels)
                        }
                        return null
                    }

                    override fun onCreateView(name: String, context: Context, attrs: AttributeSet): View? =
                        onCreateView(null, name, context, attrs)
                }
            }
        }
        val inner = inflater(lightWindow) { if (it == 2) throw expectedFailure }
        var readsAfterFirstLabel = 0
        val outer = inflater(darkWindow) { label ->
            if (label == 2) {
                readsAfterFirstLabel = darkReads
                val failure = assertThrows(InflateException::class.java) {
                    inner.inflateWithNativeTextColors(layout, FrameLayout(lightWindow), true)
                }
                assertTrue(generateSequence<Throwable>(failure) { it.cause }.any { it === expectedFailure })
                assertTrue("The nested theme resolved independently before it failed", lightReads > 0)
            }
        }
        val root = outer.inflateWithNativeTextColors(layout, FrameLayout(darkWindow), true) as ViewGroup
        assertEquals(2, root.childCount)
        assertTrue(readsAfterFirstLabel > 0)
        assertEquals("The outer palette was restored for its second XML label", readsAfterFirstLabel, darkReads)
        repeat(root.childCount) { index ->
            assertEquals(expectedTextColor, (root.getChildAt(index) as NativeXmlTextView).currentTextColor)
        }

        val readsAfterExit = darkReads
        LayoutInflater.from(darkWindow).cloneInContext(darkWindow)
            .inflateWithNativeTextColors(layout, FrameLayout(darkWindow), true)
        assertTrue("A separate XML inflation resolves a fresh palette", darkReads > readsAfterExit)
    }

    @Suppress("DEPRECATION") // The counting Resources forwards real resource reads.
    private fun countPaletteReads(context: Context, watchedColor: Int, onRead: () -> Unit): Context {
        val underlying = context.resources
        val counted = object : Resources(underlying.assets, underlying.displayMetrics, underlying.configuration) {
            override fun getColor(id: Int, theme: Resources.Theme?): Int {
                if (id == watchedColor) onRead()
                return underlying.getColor(id, theme)
            }
        }
        return object : ContextWrapper(context) {
            override fun getResources(): Resources = counted
        }
    }

    @Suppress("DEPRECATION") // This Resources delegates counted XML opens to the real themed resources.
    @Test
    fun groupedBindOpensEachOwnedSelectorOnceAndReprojectsAfterThemeChange() {
        val themed = ContextThemeWrapper(context(), ThemeColorsR.style.Theme2_Main_Light)
        val underlying = themed.resources
        val opens = mutableMapOf<Int, Int>()
        val counted = object : Resources(underlying.assets, underlying.displayMetrics, underlying.configuration) {
            override fun getXml(id: Int): XmlResourceParser {
                opens[id] = (opens[id] ?: 0) + 1
                return underlying.getXml(id)
            }
        }
        val windowContext = object : ContextWrapper(themed) {
            override fun getResources(): Resources = counted
        }
        val owner = FrameLayout(windowContext)
        val labels = List(2) {
            val attrs = Robolectric.buildAttributeSet()
                .addAttribute(android.R.attr.textColorHint, "?android:attr/textColorHint")
                .addAttribute(android.R.attr.textColorLink, "?android:attr/textColorLink")
                .build()
            NativeXmlTextView(windowContext, attrs).apply {
                id = View.generateViewId()
                owner.addView(this)
            }
        }
        val roles = labels.associate { it.id to NativeTextInk.CONTENT }
        val links = mutableListOf<Int>()
        for (dark in listOf(false, true)) {
            themed.setTheme(if (dark) ThemeColorsR.style.Theme2_Main_Dark else ThemeColorsR.style.Theme2_Main_Light)
            val window = windowContext.reverbUiEnvironment()
            val hints = if (dark) ThemeColorsR.color.email_dark_hint_foreground else ThemeColorsR.color.email_hint_foreground
            opens.clear()
            NativeXmlTextView.bindNativeTextRoles(owner, roles)
            assertEquals("One hint selector open per grouped bind", 1, opens[hints])
            assertEquals("One link selector open per grouped bind", 1, opens[ThemeColorsR.color.email_native_text_link])
            val ink = window.colors.onSurface
            fun alpha(fraction: Float) = (ink and 0x00ffffff) or ((Color.alpha(ink) * fraction).roundToInt() shl 24)
            for (label in labels) {
                assertEquals(alpha(if (dark) .6f else .38f), label.hintTextColors.getColorForState(intArrayOf(-android.R.attr.state_enabled), 0))
                assertEquals(alpha(if (dark) .87f else .6f), label.hintTextColors.getColorForState(
                    intArrayOf(android.R.attr.state_enabled, android.R.attr.state_pressed), 0))
                assertEquals(window.colors.primary, label.linkTextColors.defaultColor)
            }
            links += labels.first().linkTextColors.defaultColor
        }
        assertNotEquals(links.first(), links.last())
    }

    @Test
    fun foreignResourceSelectorKeepsEveryOriginalStateAcrossRebinding() {
        val context = context()
        val attrs = Robolectric.buildAttributeSet()
            .addAttribute(android.R.attr.textColor, "@android:color/secondary_text_light")
            .build()
        val view = NativeXmlTextView(context, attrs)
        val original = context.getColorStateList(android.R.color.secondary_text_light)
        view.bindNativePalette(NativeXmlTextColors(context).pageInk)
        view.dispatchConfigurationChanged(Configuration(context.resources.configuration))
        for (state in arrayOf(
            intArrayOf(android.R.attr.state_enabled),
            intArrayOf(-android.R.attr.state_enabled),
            intArrayOf(android.R.attr.state_enabled, android.R.attr.state_pressed),
        )) {
            assertEquals(original.getColorForState(state, original.defaultColor), view.textColors.getColorForState(state, view.textColors.defaultColor))
        }
    }

    @Test
    fun compiledSelectorStatesAndAlphaMatchFallbackForZeroIds() {
        val context = context()
        val scheme = context.nativeColorScheme()
        val enabled = android.R.attr.state_enabled
        val pressed = android.R.attr.state_pressed
        val checked = android.R.attr.state_checked

        fun project(resource: Int, selector: OwnedTextSelector, zeroIds: Boolean): android.content.res.ColorStateList {
            return context.resources.getXml(resource).use { compiled ->
                var stateIdReads = 0
                val parser = object : XmlResourceParser by compiled {
                    override fun getAttributeNameResource(index: Int): Int {
                        val compiledId = compiled.getAttributeNameResource(index)
                        val expected = when (compiled.getAttributeName(index)) {
                            "state_enabled" -> enabled
                            "state_pressed" -> pressed
                            else -> error("Unexpected state attribute")
                        }
                        assertEquals(expected, compiledId)
                        stateIdReads++
                        return if (zeroIds) 0 else compiledId
                    }
                }
                checkNotNull(NativeXmlTextColors(context).projectOwnedSelector(selector, parser)).also {
                    assertTrue(stateIdReads > 0)
                }
            }
        }

        fun withAlpha(ink: Int, alpha: Float) =
            (ink and 0x00ffffff) or ((Color.alpha(ink) * alpha).roundToInt() shl 24)

        for (zeroIds in listOf(false, true)) {
            val secondary = project(ThemeColorsR.color.email_default_color_secondary_text, OwnedTextSelector.SECONDARY_LIGHT, zeroIds)
            assertEquals(scheme.onSurfaceVariant, secondary.defaultColor)
            assertEquals(withAlpha(scheme.onSurface, .38f), secondary.getColorForState(intArrayOf(-enabled), 0))
            assertEquals(secondary.defaultColor, secondary.getColorForState(intArrayOf(enabled, checked), 0))

            val hint = project(ThemeColorsR.color.email_hint_foreground, OwnedTextSelector.HINT_LIGHT, zeroIds)
            assertEquals(withAlpha(scheme.onSurface, .38f), hint.defaultColor)
            assertEquals(hint.defaultColor, hint.getColorForState(intArrayOf(-enabled, pressed), 0))
            assertEquals(hint.defaultColor, hint.getColorForState(intArrayOf(enabled, checked), 0))
            assertEquals(withAlpha(scheme.onSurface, .6f), hint.getColorForState(intArrayOf(enabled, pressed, checked), 0))
        }
    }

    @Test
    fun ownedSelectorProjectionRetainsAlphaStateOrderingAndSemanticRoles() {
        val context = context()
        val parser = android.util.Xml.newPullParser().apply {
            setInput(java.io.StringReader(
                """<selector xmlns:android="http://schemas.android.com/apk/res/android">
                    <item android:state_enabled="false" android:alpha="0.38" android:color="#ff010203"/>
                    <item android:color="#ff040506"/>
                </selector>""",
            ))
        }
        val colors = checkNotNull(NativeXmlTextColors(context).projectOwnedSelector(
            OwnedTextSelector.SECONDARY_LIGHT, parser,
        ))
        val scheme = context.nativeColorScheme()
        assertEquals(scheme.onSurfaceVariant, colors.defaultColor)
        val disabled = colors.getColorForState(intArrayOf(-android.R.attr.state_enabled), colors.defaultColor)
        assertEquals(scheme.onSurface and 0x00ffffff, disabled and 0x00ffffff)
        assertEquals((Color.alpha(scheme.onSurface) * .38f).roundToInt(), Color.alpha(disabled))
        assertTrue(colors.isStateful)

    }

    @Test
    fun semanticHintsLinksAndSelectionRefreshWithoutReplacingExplicitColorsOrRichText() {
        val context = context()
        val attrs = Robolectric.buildAttributeSet()
            .addAttribute(android.R.attr.textColorHint, "?android:attr/colorBackground")
            .addAttribute(android.R.attr.textColorLink, "?android:attr/colorBackground")
            .addAttribute(android.R.attr.textColorHighlight, "?android:attr/colorBackground")
            .addAttribute(android.R.attr.textIsSelectable, "true")
            .build()
        val view = NativeXmlTextView(context, attrs)
        val color = context.nativeColorScheme().background
        assertEquals(color, view.hintTextColors.defaultColor)
        assertEquals(color, view.linkTextColors.defaultColor)
        assertEquals(color, view.highlightColor)
        val link = android.text.style.URLSpan("https://example.invalid")
        val rich = SpannableString("A preserved link").apply {
            setSpan(link, 2, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        view.text = rich
        val explicit = android.content.res.ColorStateList(
            arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
            intArrayOf(Color.GRAY, Color.CYAN),
        )
        view.setHintTextColor(explicit)
        view.setLinkTextColor(explicit)
        view.highlightColor = Color.YELLOW
        view.bindNativeTextRole(NativeTextInk.MUTED)
        view.dispatchConfigurationChanged(Configuration(context.resources.configuration))
        assertEquals(Color.CYAN, view.hintTextColors.defaultColor)
        assertEquals(Color.CYAN, view.linkTextColors.defaultColor)
        assertEquals(Color.GRAY, view.linkTextColors.getColorForState(intArrayOf(-android.R.attr.state_enabled), 0))
        assertEquals(Color.YELLOW, view.highlightColor)
        assertTrue(view.isTextSelectable)
        assertSame(link, (view.text as Spanned).getSpans(0, view.text.length, android.text.style.URLSpan::class.java).single())
    }

    @Test
    @Config(sdk = [34])
    fun appThemeAliasResourcesUseTheLiveNativeSchemeOnFirstFrameAndReconfiguration() {
        val themed = ContextThemeWrapper(context(), ThemeColorsR.style.Theme2_Main_Light)
        val view = NativeXmlTextView(themed)
        val primary = NativeXmlTextView(themed, Robolectric.buildAttributeSet()
            .addAttribute(android.R.attr.textColor, "?android:attr/textColorPrimary")
            .build())
        // The framework's default small text appearance uses the theme's secondary selector.
        assertEquals(themed.getColorStateList(ThemeColorsR.color.email_default_color_secondary_text).defaultColor,
            TextView(themed).textColors.defaultColor)
        val light = themed.nativeColorScheme()
        assertEquals(light.onSurfaceVariant, view.textColors.defaultColor)
        assertEquals(light.onSurface, primary.textColors.defaultColor)
        assertEquals(light.primary, view.linkTextColors.defaultColor)
        assertEquals(light.primaryFixedDim, view.highlightColor)
        themed.setTheme(ThemeColorsR.style.Theme2_Main_Dark)
        view.dispatchConfigurationChanged(Configuration(themed.resources.configuration))
        primary.dispatchConfigurationChanged(Configuration(themed.resources.configuration))
        val dark = themed.nativeColorScheme()
        assertEquals(dark.onSurfaceVariant, view.textColors.defaultColor)
        assertEquals(dark.onSurface, primary.textColors.defaultColor)
        assertEquals(dark.primary, view.linkTextColors.defaultColor)
    }

    @Test
    fun inverseTextUsesTheOppositeExplicitResourceVariantOfTheThemedWindow() {
        val themed = ContextThemeWrapper(context(), ThemeColorsR.style.Theme2_Main_Light)
        val attrs = Robolectric.buildAttributeSet()
            .addAttribute(android.R.attr.textColor, "?android:attr/textColorPrimaryInverse")
            .build()
        val view = NativeXmlTextView(themed, attrs)
        assertEquals(NativeUiAppearance.Default.resolveColorScheme(themed, true).onSurface, view.textColors.defaultColor)
        themed.setTheme(ThemeColorsR.style.Theme2_Main_Dark)
        view.dispatchConfigurationChanged(Configuration(themed.resources.configuration))
        assertEquals(NativeUiAppearance.Default.resolveColorScheme(themed, false).onSurface, view.textColors.defaultColor)
    }

    @Test
    fun explicitNullHintAndLinkColorsRemainClearedAfterRoleAndConfigurationChanges() {
        val context = context()
        val view = NativeXmlTextView(context)
        view.setHintTextColor(null)
        view.setLinkTextColor(null)
        view.bindNativeTextRole(NativeTextInk.CONTENT)
        view.dispatchConfigurationChanged(Configuration(context.resources.configuration))
        assertNull(view.hintTextColors)
        assertNull(view.linkTextColors)
    }

    @Test
    fun explicitChannelHelpersRetainIdenticalOwnedListsAcrossThemeChanges() {
        val themed = ContextThemeWrapper(context(), ThemeColorsR.style.Theme2_Main_Light)
        val view = NativeXmlTextView(themed)
        val hints = view.hintTextColors
        val links = view.linkTextColors
        view.setExplicitHintTextColor(hints)
        view.setExplicitLinkTextColor(links)
        themed.setTheme(ThemeColorsR.style.Theme2_Main_Dark)
        view.dispatchConfigurationChanged(Configuration(themed.resources.configuration))
        assertSame(hints, view.hintTextColors)
        assertSame(links, view.linkTextColors)
    }

    @Test
    fun inheritedFinalSettersRetainNewListsEvenWhenTheirColorsMatchThePalette() {
        val themed = ContextThemeWrapper(context(), ThemeColorsR.style.Theme2_Main_Light)
        val view = NativeXmlTextView(themed)
        val hints = android.content.res.ColorStateList(arrayOf(intArrayOf()), intArrayOf(view.hintTextColors.defaultColor))
        val links = android.content.res.ColorStateList(arrayOf(intArrayOf()), intArrayOf(view.linkTextColors.defaultColor))
        view.setHintTextColor(hints)
        view.setLinkTextColor(links)
        themed.setTheme(ThemeColorsR.style.Theme2_Main_Dark)
        view.dispatchConfigurationChanged(Configuration(themed.resources.configuration))
        view.bindNativeTextRole(NativeTextInk.MUTED)
        assertSame(hints, view.hintTextColors)
        assertSame(links, view.linkTextColors)
    }

    @Test
    fun richArabicLabelInflatesOnceAndKeepsFrameworkLineBreaksAtTwofoldScale() {
        val base = context()
        val config = Configuration(base.resources.configuration).apply {
            fontScale = 2f
            setLocale(java.util.Locale.forLanguageTag("ar"))
        }
        val themed = ContextThemeWrapper(base.createConfigurationContext(config), android.R.style.Theme_Material_Light)
        val attrs = Robolectric.buildAttributeSet()
            .addAttribute(android.R.attr.textSize, "19sp")
            .addAttribute(android.R.attr.gravity, "end")
            .addAttribute(android.R.attr.maxLines, "2")
            .addAttribute(android.R.attr.ellipsize, "end")
            .addAttribute(android.R.attr.accessibilityLiveRegion, "polite")
            .build()
        val reference = TextView(themed, attrs)
        val actual = NativeXmlTextView(themed, attrs)
        val value = SpannableString("حساب البريد 123 Nachrichten 📬 البريد الإلكتروني")
        val link = android.text.style.URLSpan("https://example.invalid/mail")
        value.setSpan(link, 0, 4, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        val movement = android.text.method.LinkMovementMethod.getInstance()
        for (label in listOf(reference, actual)) {
            label.layoutDirection = View.LAYOUT_DIRECTION_RTL
            label.setText(value, TextView.BufferType.SPANNABLE)
            label.movementMethod = movement
            measure(label)
        }
        actual.bindNativeTextRole(NativeTextInk.CONTENT)
        measure(actual)
        assertEquals(reference.textSize, actual.textSize, .01f)
        assertEquals(reference.measuredHeight, actual.measuredHeight)
        assertEquals(reference.lineCount, actual.lineCount)
        for (line in 0 until reference.lineCount) {
            assertEquals(reference.layout.getLineStart(line), actual.layout.getLineStart(line))
            assertEquals(reference.layout.getLineEnd(line), actual.layout.getLineEnd(line))
            assertEquals(reference.layout.getLineBaseline(line), actual.layout.getLineBaseline(line))
            assertEquals(reference.layout.getEllipsisCount(line), actual.layout.getEllipsisCount(line))
        }
        assertEquals(reference.baseline, actual.baseline)
        assertEquals(reference.isFocusable, actual.isFocusable)
        assertSame(link, (actual.text as Spanned).getSpans(0, 4, android.text.style.URLSpan::class.java).single())
        assertSame(reference.movementMethod, actual.movementMethod)
        assertEquals(reference.accessibilityLiveRegion, actual.accessibilityLiveRegion)
        assertEquals(value.toString(), actual.createAccessibilityNodeInfo().text.toString())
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
