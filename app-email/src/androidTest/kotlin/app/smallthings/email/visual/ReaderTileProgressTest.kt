package app.smallthings.email.visual

import android.graphics.Bitmap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderTileProgressTest {
    private val blank = ReaderTilePixels.Observation(1)
    private val outside = ReaderTilePixels.Observation(2)
    private fun match(row: Int) = ReaderTilePixels.Observation(0, row)
    private fun progress(direction: Int, vararg observations: ReaderTilePixels.Observation?) =
        ReaderTileProgress(direction).also { state -> observations.forEach(state::record) }

    @Test fun unchangedBoundaryPixelsCannotAdvanceUnderShiftedExpectations() {
        val marker = ReaderTilePixels.marker()
        // The center scan line is row 10 (y=43), while center+2 is row 11.
        val boundary = try {
            Bitmap.createBitmap(marker, 0, 39, marker.width, 9)
        } finally { marker.recycle() }
        try {
            val calibration = ReaderTilePixels.Calibration(0, 4.0, 10, 0)
            val first = ReaderTilePixels.classify(boundary, calibration, 0, 0)
            val overlapping = ReaderTilePixels.classify(boundary, calibration, 4, 4)
            val shifted = ReaderTilePixels.classify(boundary, calibration, 8, 8)
            assertEquals(match(10), first)
            assertEquals(match(10), overlapping)
            assertEquals(ReaderTilePixels.Observation(2, 10), shifted)
            assertFalse(progress(1, first, overlapping, shifted).passes(0))
        } finally { boundary.recycle() }
    }

    @Test fun settledEndpointCannotSubstituteForMovingRows() {
        assertFalse(progress(1, blank, outside).passes(0))
        assertFalse(progress(1, outside, blank, match(11)).passes(0))
        assertFalse(progress(1, match(11), match(11)).passes(0))
        assertFalse(progress(1, match(11), match(10)).passes(0))
        assertFalse(progress(1, match(10), blank, outside, match(12)).passes(0))
        assertFalse(progress(-1, match(12), outside, blank, match(10)).passes(0))
        assertFalse(progress(1, match(12), match(13), match(12)).passes(0))
        assertFalse(progress(-1, match(12), match(10)).passes(2))
        assertTrue(progress(1, match(10), blank, match(12)).passes(0))
        assertTrue(progress(-1, match(12), match(10)).passes(0))
    }
}
