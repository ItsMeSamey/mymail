package smallthingz.ui.components

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Path
import android.view.View
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.util.ReflectionHelpers
import java.nio.file.Files
import java.nio.file.Paths
import java.nio.file.StandardOpenOption

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GraphicsVisibilityHostTest {
    @Test
    fun hiddenIconRebuildsItsRasterWithTheSameTintAndRtlGeometry() {
        val icon = CachedPathIconDrawable(density = 1f, tint = Color.MAGENTA, mirroredInRtl = true) { canvas, paint ->
            canvas.drawRect(2f, 6f, 10f, 15f, paint)
        }
        icon.setBounds(20, 20, 44, 44)
        icon.layoutDirection = View.LAYOUT_DIRECTION_RTL
        val rtl = pixels("icon-before-hide", icon::draw)
        assertEquals(Color.TRANSPARENT, rtl[29 * SIZE + 25])
        assertEquals(Color.MAGENTA, rtl[29 * SIZE + 39])
        val original = checkNotNull(cache(icon, "maskBitmap"))

        assertTrue(icon.setVisible(false, false))
        assertNull(cache(icon, "maskBitmap"))
        assertFalse(original.isRecycled)
        assertTrue(icon.setVisible(true, false))
        assertArrayEquals(rtl, pixels("icon-revealed", icon::draw))
        assertNotSame(original, checkNotNull(cache(icon, "maskBitmap")))

        icon.layoutDirection = View.LAYOUT_DIRECTION_LTR
        icon.setTint(Color.CYAN)
        val retinted = pixels("icon-retinted", icon::draw)
        assertEquals(Color.CYAN, retinted[29 * SIZE + 25])
        assertEquals(Color.TRANSPARENT, retinted[29 * SIZE + 39])
    }

    @Test
    fun hiddenWindowMarkRebuildsItsRasterWithTheSameClippedPlateAndLayers() {
        val path = Path().apply {
            moveTo(9f, 12f)
            lineTo(13f, 12f)
        }
        val art = NativeLayeredMarkArt(
            sizeDp = 24f, viewport = 24f, strokeWidth = 2f, originX = 0f, paths = listOf(path),
            layers = listOf(NativeLayeredMarkStroke(-4f, 1f, true), NativeLayeredMarkStroke(4f, 1f, false)),
        )
        val mark = NativeLayeredMarkView(RuntimeEnvironment.getApplication(), "Test mark", art) {
            NativeLayeredMarkPalette(Color.BLACK, Color.MAGENTA, Color.CYAN)
        }
        val exact = View.MeasureSpec.makeMeasureSpec(SIZE, View.MeasureSpec.EXACTLY)
        mark.measure(exact, exact)
        mark.layout(0, 0, SIZE, SIZE)
        val before = pixels("mark-before-hide", mark::draw)
        assertEquals(Color.TRANSPARENT, before[0])
        assertEquals(Color.BLACK, before[16 * SIZE + 32])
        assertEquals(Color.MAGENTA, before[32 * SIZE + 18])
        assertEquals(Color.CYAN, before[32 * SIZE + 40])
        val original = checkNotNull(cache(mark, "bitmap"))

        mark.dispatchWindowVisibilityChanged(View.INVISIBLE)
        assertNull(cache(mark, "bitmap"))
        assertFalse(original.isRecycled)
        mark.dispatchWindowVisibilityChanged(View.VISIBLE)
        assertArrayEquals(before, pixels("mark-revealed", mark::draw))
        assertNotSame(original, checkNotNull(cache(mark, "bitmap")))
    }

    private fun cache(owner: Any, field: String): Bitmap? = ReflectionHelpers.getField(owner, field)

    private fun pixels(evidenceName: String, draw: (Canvas) -> Unit): IntArray {
        val bitmap = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888)
        try {
            draw(Canvas(bitmap))
            recordEvidence(evidenceName, bitmap)
            return IntArray(SIZE * SIZE).also { bitmap.getPixels(it, 0, SIZE, 0, 0, SIZE, SIZE) }
        } finally {
            bitmap.recycle()
        }
    }

    private fun recordEvidence(name: String, bitmap: Bitmap) {
        val configuredDirectory = System.getProperty("emailGraphicsEvidenceDir") ?: return
        val directory = Paths.get(configuredDirectory)
        require(directory.isAbsolute && Files.isDirectory(directory)) {
            "emailGraphicsEvidenceDir must be an existing absolute directory"
        }
        val output = directory.toRealPath().resolve("$name.png")
        Files.newOutputStream(output, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE).use {
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) { "Could not record $name" }
        }
    }

    private companion object {
        const val SIZE = 64
    }
}
