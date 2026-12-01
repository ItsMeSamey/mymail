package app.smallthings.email.core.ui.theme.api

import app.smallthings.email.android.R

import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.view.ContextThemeWrapper
import androidx.appcompat.R as AppCompatR
import androidx.core.graphics.ColorUtils
import androidx.test.core.app.ApplicationProvider
import kotlin.math.abs
import kotlin.math.min
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import smallthingz.ui.components.NativeUiAppearance
import smallthingz.ui.components.NativeFeedbackTone
import smallthingz.ui.graphics.NoiseDrawable
import smallthingz.ui.graphics.NoiseTexture
import smallthingz.ui.graphics.hct.Cam16Color

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class NativeSemanticColorsTest {
    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    @Test
    fun semanticRolePairsRemainOpaqueAndReadableAcrossSourceColors() {
        val colors = intArrayOf(
            Color.BLACK, Color.WHITE, Color.RED, Color.GREEN, Color.BLUE,
            0xff1976d2.toInt(), 0xfff57c00.toInt(), 0xff388e3c.toInt(), 0xffd32f2f.toInt(),
            0xff7b1fa2.toInt(), 0xff123456.toInt(), 0xffabcdef.toInt(), 0x00123456,
        )
        for (color in colors) {
            for (light in listOf(true, false)) {
                val roles = nativeColorRoles(color, light)
                for (role in listOf(roles.accent, roles.onAccent, roles.accentContainer, roles.onAccentContainer)) {
                    assertEquals(255, Color.alpha(role))
                }
                assertTrue(ColorUtils.calculateContrast(roles.onAccent, roles.accent) >= 4.5)
                assertTrue(ColorUtils.calculateContrast(roles.onAccentContainer, roles.accentContainer) >= 4.5)
            }
        }
    }

    @Test
    fun explicitWindowThemeWinsOverOppositeSystemNightMode() {
        val darkSystem = context.createConfigurationContext(Configuration(context.resources.configuration).apply {
            uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or Configuration.UI_MODE_NIGHT_YES
        })
        val lightWindow = ContextThemeWrapper(darkSystem, AppCompatR.style.Theme_AppCompat_Light_NoActionBar)
        assertEquals(nativeColorRoles(Color.BLUE, true), nativeColorRoles(lightWindow, Color.BLUE))

        val lightSystem = context.createConfigurationContext(Configuration(context.resources.configuration).apply {
            uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or Configuration.UI_MODE_NIGHT_NO
        })
        val darkWindow = ContextThemeWrapper(lightSystem, AppCompatR.style.Theme_AppCompat_NoActionBar)
        assertEquals(nativeColorRoles(Color.BLUE, false), nativeColorRoles(darkWindow, Color.BLUE))
    }

    @Test
    fun absentLightThemeAttributeRetainsTheExistingLightFallback() {
        assertEquals(nativeColorRoles(Color.RED, true), nativeColorRoles(emptyThemeContext(), Color.RED))
    }

    @Test
    fun harmonizationCrossesZeroByTheShortHuePath() {
        val source = Cam16Color.toneToArgb(350f, 50f, 60f)
        val target = Cam16Color.toneToArgb(10f, 50f, 60f)
        val before = Cam16Color.fromArgb(source).hue
        val destination = Cam16Color.fromArgb(target).hue
        val after = Cam16Color.fromArgb(nativeHarmonize(source, target)).hue
        assertTrue(hueDistance(after, destination) < hueDistance(before, destination))
        assertTrue(hueDistance(before, after) <= 15.5f)
    }

    @Test
    fun distantHueHarmonizationRetainsLightnessAndLimitsRotation() {
        val pairs = listOf(Color.RED to Color.BLUE, Color.BLUE to Color.GREEN, Color.GREEN to Color.RED)
        for ((source, target) in pairs) {
            val result = nativeHarmonize(source, target)
            val before = Cam16Color.fromArgb(source).hue
            val after = Cam16Color.fromArgb(result).hue
            assertTrue(hueDistance(before, after) <= 15.5f)
            val sourceLab = DoubleArray(3).also { ColorUtils.colorToLAB(source, it) }
            val resultLab = DoubleArray(3).also { ColorUtils.colorToLAB(result, it) }
            assertTrue(abs(sourceLab[0] - resultLab[0]) <= 0.4)
        }
    }

    @Test
    fun extremeLightnessSurvivesHarmonization() {
        assertEquals(Color.BLACK, nativeHarmonize(Color.BLACK, Color.RED))
        assertEquals(Color.WHITE, nativeHarmonize(Color.WHITE, Color.BLUE))
    }

    @Test
    fun nativeThemeRolesDoNotDependOnLegacyXmlColors() {
        val empty = emptyThemeContext()
        val expected = NativeUiAppearance.Default.resolveColorScheme(empty, false)
        assertEquals(expected, empty.nativeColorScheme())
        assertEquals(expected.surface, nativeThemeColor(empty, R.attr.colorSurface, Color.MAGENTA))
        assertEquals(expected.primary, nativeThemeColor(empty, AppCompatR.attr.colorPrimary, Color.BLUE))
        assertEquals(nativeHarmonize(Color.RED, expected.primary), nativeHarmonizeWithPrimary(empty, Color.RED))
        assertEquals(Color.MAGENTA, nativeThemeColor(empty, android.R.attr.colorEdgeEffect, Color.MAGENTA))
    }

    @Test
    fun allNativePalettesUseLibraryRolesForExplicitWindowMode() {
        for (dark in listOf(false, true)) {
            val oppositeSystem = context.createConfigurationContext(Configuration(context.resources.configuration).apply {
                uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or
                    if (dark) Configuration.UI_MODE_NIGHT_NO else Configuration.UI_MODE_NIGHT_YES
            })
            val window = ContextThemeWrapper(oppositeSystem, if (dark) AppCompatR.style.Theme_AppCompat_NoActionBar
                else AppCompatR.style.Theme_AppCompat_Light_NoActionBar)
            val expected = NativeUiAppearance.Default.resolveColorScheme(window, dark)
            assertEquals(expected, window.nativeColorScheme())
            if (dark) assertEquals("Dark pages use the AMOLED black background", Color.BLACK, window.nativeColorScheme().background)
            assertEquals(expected.pageControls, window.nativePalette())
            assertEquals(expected.buttonPalette, window.nativeButtonPalette())
            assertEquals(expected.switchPalette, window.nativeSwitchPalette())
            assertEquals(NativeUiAppearance.Default.groupSurfaces.feedback.fillColor(expected, NativeFeedbackTone.INFO),
                window.nativeInfoContainerColor())
            assertEquals(expected.onSecondary, window.nativeOnSecondaryColor())
            assertEquals(expected.error, window.nativeErrorColor())
            assertEquals(expected, window.reverbUiEnvironment().colors)
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun pagesWindowsAndImmediateToolbarsDrawTheSharedGrainInBothThemes() {
        NoiseTexture.prepare()
        val deadline = System.nanoTime() + 5_000_000_000L
        while (NoiseTexture.shader(NoiseDrawable.SEED_BACKGROUND) == null) {
            check(System.nanoTime() < deadline) { "Background grain did not become ready" }
            Thread.sleep(10)
        }

        fun pixels(drawable: Drawable): List<Int> {
            val tile = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
            try {
                drawable.setBounds(0, 0, tile.width, tile.height)
                drawable.draw(Canvas(tile))
                val values = IntArray(tile.width * tile.height)
                tile.getPixels(values, 0, tile.width, 0, 0, tile.width, tile.height)
                return values.toList()
            } finally {
                tile.recycle()
            }
        }

        val toolbar = android.view.View(context)
        val toolbarPaint = ImmediateToolbarBackdrop(toolbar)
        var retainedToolbar: Drawable? = null
        for (dark in listOf(false, true)) {
            val style = if (dark) AppCompatR.style.Theme_AppCompat else AppCompatR.style.Theme_AppCompat_Light
            val ui = ContextThemeWrapper(context, style).reverbUiEnvironment()
            assertEquals(dark, ui.darkTheme)
            val backdrops = ui.appearance.backdrops
            val shared = NativeUiAppearance.Default.backdrops
            val page = pixels(backdrops.pageBackground(ui.colors))
            val window = pixels(backdrops.windowBackground(ui.colors))
            assertEquals(pixels(shared.pageBackground(ui.colors)), page)
            assertEquals(pixels(shared.windowBackground(ui.colors)), window)
            assertTrue(page.toSet().size > 1)
            assertTrue(window.toSet().size > 1)
            toolbarPaint.bind(ui)
            val seen = requireNotNull(toolbar.background)
            retainedToolbar?.let { org.junit.Assert.assertSame(it, seen) }
            retainedToolbar = seen
            val reference = android.view.View(context)
            smallthingz.ui.components.NativeToolbarBackground(reference, ui.appearance.toolbars, ui.colors)
            val actual = pixels(seen)
            assertEquals(pixels(requireNotNull(reference.background)), actual)
            assertTrue(actual.toSet().size > 1)
            toolbarPaint.bind(ui)
            org.junit.Assert.assertSame(seen, toolbar.background)
        }
    }

    private fun emptyThemeContext(): Context = object : ContextWrapper(context) {
        private val emptyTheme = resources.newTheme()
        override fun getTheme(): Resources.Theme = emptyTheme
    }

    private fun hueDistance(first: Float, second: Float): Float {
        val distance = abs(first - second) % 360f
        return min(distance, 360f - distance)
    }
}
