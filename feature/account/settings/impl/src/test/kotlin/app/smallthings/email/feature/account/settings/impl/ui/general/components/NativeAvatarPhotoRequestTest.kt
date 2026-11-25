package app.smallthings.email.feature.account.settings.impl.ui.general.components

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Looper
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.activity.ComponentActivity
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.account.avatar.Avatar
import app.smallthings.email.feature.account.avatar.ui.AvatarColors
import app.smallthings.email.feature.account.avatar.ui.AvatarSize
import app.smallthings.email.feature.account.avatar.ui.NativeAvatarView
import com.bumptech.glide.request.Request
import com.bumptech.glide.request.target.DrawableImageViewTarget
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
internal class NativeAvatarPhotoRequestTest {
    @Test
    fun photoRequestStaysBoundAcrossTintAndRefreshesForSizeUriOrReattachment() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            val activity = controller.get()
            // An absent local fixture keeps Glide's fallback visible before and after failure.
            fun missingPhoto(name: String) = Uri.fromFile(File(activity.cacheDir, name)).toString()
            val photo = Avatar.Image(AccountIdFactory.create(), missingPhoto("missing-avatar.png"))
            val avatar = NativeAvatarView(activity)
            fun bind(model: Avatar.Image, size: AvatarSize, tint: Int) {
                avatar.bind(model, Color.BLACK, size, colors = AvatarColors(Color.WHITE, tint))
            }

            bind(photo, AvatarSize.MEDIUM, Color.RED)
            val root = FrameLayout(activity).apply { addView(avatar) }
            activity.setContentView(root)
            controller.visible()

            val circle = avatar.getChildAt(0) as ViewGroup
            val image = circle.getChildAt(0) as ImageView
            val target = DrawableImageViewTarget(image)
            val density = activity.resources.displayMetrics.density
            val medium = (48f * density).roundToInt()
            val large = (64f * density).roundToInt()
            val initial = requireNotNull(target.request)
            assertEquals(medium to medium, requestSize(initial))
            val fallback = requireNotNull(image.drawable)
            assertTrue(Color.RED in palettePixels(fallback, medium))

            bind(photo, AvatarSize.MEDIUM, Color.GREEN)
            assertSame(initial, target.request)
            assertSame(fallback, image.drawable)
            assertTrue(Color.GREEN in palettePixels(fallback, medium))

            bind(photo, AvatarSize.LARGE, Color.GREEN)
            val resized = requireNotNull(target.request)
            assertNotSame(initial, resized)
            assertEquals(large to large, requestSize(resized))

            val other = photo.copy(uri = missingPhoto("other-missing-avatar.png"))
            bind(other, AvatarSize.LARGE, Color.GREEN)
            val replaced = requireNotNull(target.request)
            assertNotSame(resized, replaced)
            assertEquals(large to large, requestSize(replaced))

            root.removeView(avatar)
            assertNull(target.request)
            root.addView(avatar)
            val reattached = requireNotNull(target.request)
            assertNotSame(replaced, reattached)
            assertEquals(large to large, requestSize(reattached))
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    @LooperMode(LooperMode.Mode.PAUSED)
    fun loadedPhotoPixelsAndRequestSurviveTintOnlyRebind() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = controller.get()
        val file = File.createTempFile("avatar-pixels-", ".png", activity.cacheDir)
        try {
            val colors = IntArray(16 * 16) { if (it % 16 < 8) Color.BLUE else Color.YELLOW }
            val bitmap = Bitmap.createBitmap(colors, 16, 16, Bitmap.Config.ARGB_8888)
            try {
                file.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            } finally {
                bitmap.recycle()
            }

            val photo = Avatar.Image(AccountIdFactory.create(), Uri.fromFile(file).toString())
            val avatar = NativeAvatarView(activity)
            fun bind(tint: Int) {
                avatar.bind(photo, Color.BLACK, AvatarSize.MEDIUM, colors = AvatarColors(Color.WHITE, tint))
            }
            bind(Color.RED)
            activity.setContentView(FrameLayout(activity).apply { addView(avatar) })
            controller.visible()

            val image = (avatar.getChildAt(0) as ViewGroup).getChildAt(0) as ImageView
            val target = DrawableImageViewTarget(image)
            val request = requireNotNull(target.request)
            val main = shadowOf(Looper.getMainLooper())
            // Glide decodes the file on its worker and delivers to this view on the paused main looper.
            for (attempt in 1..500) {
                main.idleFor(16, TimeUnit.MILLISECONDS)
                if (request.isComplete && image.width > 0 && image.height > 0) break
                Thread.sleep(10)
            }
            assertTrue(
                request.isComplete && image.width > 0 && image.height > 0,
                "Local PNG did not reach the laid-out target",
            )
            val drawable = requireNotNull(image.drawable)
            val before = imagePixels(image)
            val middleRow = image.height / 2 * image.width
            assertEquals(Color.BLUE, before[middleRow + image.width / 4])
            assertEquals(Color.YELLOW, before[middleRow + image.width * 3 / 4])

            fun assertPhotoUnchanged() {
                assertSame(request, target.request)
                assertTrue(request.isComplete)
                assertSame(drawable, image.drawable)
                assertContentEquals(before, imagePixels(image))
            }
            bind(Color.GREEN)
            assertPhotoUnchanged()
            main.idleFor(16, TimeUnit.MILLISECONDS)
            assertPhotoUnchanged()
        } finally {
            try {
                controller.pause().stop().destroy()
            } finally {
                file.delete()
            }
        }
    }

    private fun imagePixels(image: ImageView): IntArray {
        val bitmap = Bitmap.createBitmap(image.width, image.height, Bitmap.Config.ARGB_8888)
        try {
            image.draw(Canvas(bitmap))
            return IntArray(bitmap.width * bitmap.height).also {
                bitmap.getPixels(it, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
            }
        } finally {
            bitmap.recycle()
        }
    }

    // Inspect the actual Glide 4.16 SingleRequest held by the ViewTarget, before layout can supply a size.
    private fun requestSize(request: Request): Pair<Int, Int> {
        fun dimension(field: String): Int =
            request.javaClass.getDeclaredField(field).apply { isAccessible = true }.getInt(request)
        return dimension("overrideWidth") to dimension("overrideHeight")
    }

    private fun palettePixels(drawable: Drawable, diameter: Int): IntArray {
        val original = Rect(drawable.bounds)
        val bitmap = Bitmap.createBitmap(diameter, diameter, Bitmap.Config.ARGB_8888)
        try {
            drawable.setBounds(0, 0, diameter, diameter)
            drawable.draw(Canvas(bitmap))
            val pixels = IntArray(diameter * diameter)
            bitmap.getPixels(pixels, 0, diameter, 0, 0, diameter, diameter)
            return pixels
        } finally {
            drawable.bounds = original
            bitmap.recycle()
        }
    }
}
