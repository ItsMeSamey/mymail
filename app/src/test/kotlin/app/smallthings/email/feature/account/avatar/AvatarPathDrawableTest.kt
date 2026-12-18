package app.smallthings.email.feature.account.avatar

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AvatarPathDrawableTest {
    @Test
    fun storedPersonPathFitsAndRetainsItsHolesWhenTinted() {
        val icon = DefaultAvatarIcons.Person.platformDrawable(density = 1f)
        icon.setBounds(0, 0, 30, 24)
        val bitmap = Bitmap.createBitmap(30, 24, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        try {
            icon.setTint(Color.RED)
            icon.draw(canvas)
            assertEquals(Color.RED, bitmap.getPixel(15, 5))
            assertEquals(Color.RED, bitmap.getPixel(15, 19))
            assertEquals(Color.TRANSPARENT, bitmap.getPixel(15, 8))
            assertEquals(Color.TRANSPARENT, bitmap.getPixel(15, 16))
            assertEquals(Color.TRANSPARENT, bitmap.getPixel(1, 19))

            bitmap.eraseColor(Color.TRANSPARENT)
            icon.setLayoutDirection(View.LAYOUT_DIRECTION_RTL)
            icon.setTint(Color.BLUE)
            icon.draw(canvas)
            assertEquals(Color.BLUE, bitmap.getPixel(15, 5))
            assertEquals(Color.TRANSPARENT, bitmap.getPixel(15, 8))
        } finally {
            bitmap.recycle()
        }
    }
}
