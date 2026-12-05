package app.smallthings.email.feature.account.settings.impl.ui.general.components

import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.net.Uri
import android.os.Looper
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.core.graphics.ColorUtils
import app.smallthings.email.android.R
import app.smallthings.email.core.ui.theme.api.nativeSemanticPalette
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.account.avatar.Avatar
import app.smallthings.email.feature.account.avatar.ui.AvatarColors
import app.smallthings.email.feature.account.avatar.ui.AvatarSize
import app.smallthings.email.feature.account.avatar.ui.NativeAvatarView
import app.smallthings.email.legacy.contacts.ContactImageBitmapDecoderFactory
import app.smallthings.email.legacy.contacts.ContactPhotoLoader
import app.smallthings.email.legacy.ui.account.AccountImageModelLoaderFactory
import com.bumptech.glide.Glide
import com.bumptech.glide.request.Request
import com.bumptech.glide.request.target.DrawableImageViewTarget
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import org.junit.After
import org.junit.Before
import org.junit.runner.RunWith
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import org.mockito.kotlin.mock
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
internal class NativeAvatarPhotoRequestTest {
    @Before
    fun startImageRegistry() {
        Glide.tearDown()
        val contactPhotos = mock<ContactPhotoLoader>()
        startKoin {
            modules(module {
                single { ContactImageBitmapDecoderFactory(contactPhotos) }
                single { AccountImageModelLoaderFactory(contactPhotos, mock()) }
            })
        }
    }

    @After
    fun closeImageRegistry() {
        try {
            Glide.tearDown()
        } finally {
            stopKoin()
        }
    }

    @Test
    fun monogramInkRemainsReadableInLightTheme() {
        checkMonogramInk(Configuration.UI_MODE_NIGHT_NO, Color.WHITE, Color.BLACK, Color.rgb(12, 52, 108))
    }

    @Test
    fun monogramInkRemainsReadableInDarkTheme() {
        checkMonogramInk(Configuration.UI_MODE_NIGHT_YES, Color.rgb(12, 16, 22), Color.WHITE, Color.rgb(214, 231, 255))
    }

    private fun checkMonogramInk(mode: Int, faint: Int, repaired: Int, readable: Int) {
        val owner = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            val activity = owner.get()
            val configuration = Configuration(activity.resources.configuration).apply {
                uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or mode
            }
            val context = ContextThemeWrapper(activity.createConfigurationContext(configuration), R.style.Theme2_Main_DayNight)
            val colors = AvatarColors(context.nativeSemanticPalette().surfaceContainerHigh, Color.MAGENTA)
            val avatar = NativeAvatarView(context)
            val monogram = Avatar.Monogram(AccountIdFactory.create(), "TE")
            activity.setContentView(FrameLayout(activity).apply { addView(avatar) })
            owner.visible()
            for ((tint, expectedInk) in listOf(faint to repaired, readable to readable)) {
                avatar.bind(monogram, tint, AvatarSize.LARGE, colors = colors)
                val size = avatar.layoutParams.width
                val exact = View.MeasureSpec.makeMeasureSpec(size, View.MeasureSpec.EXACTLY)
                avatar.measure(exact, exact)
                avatar.layout(0, 0, size, size)
                val circle = avatar.getChildAt(0) as FrameLayout
                val label = circle.getChildAt(0) as TextView
                val fill = ColorUtils.compositeColors(ColorUtils.setAlphaComponent(tint, 51), colors.monogramSurface)
                assertEquals(fill, (circle.background as GradientDrawable).color?.defaultColor)
                val actualInk = label.currentTextColor
                val painted = imagePixels(avatar)
                label.setTextColor(Color.TRANSPARENT)
                val withoutLetters = imagePixels(avatar)
                label.setTextColor(actualInk)
                assertContentEquals(painted, imagePixels(avatar))
                assertTrue(painted.indices.any { painted[it] == actualInk && withoutLetters[it] == fill })
                assertEquals(expectedInk, actualInk)
                assertTrue(ColorUtils.calculateContrast(actualInk, fill) >= 4.5)
            }
        } finally {
            owner.pause().stop().destroy()
        }
    }

    @Test
    fun touchRippleIsCreatedOnFirstClickableBindAndReusedWithTheCurrentTint() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            val avatar = NativeAvatarView(controller.get())
            val circle = avatar.getChildAt(0)
            val monogram = Avatar.Monogram(AccountIdFactory.create(), "QA")
            val colors = AvatarColors(Color.WHITE, Color.BLACK)
            fun bind(color: Int, onClick: (() -> Unit)? = null) {
                avatar.bind(monogram, color, AvatarSize.LARGE, onClick = onClick, colors = colors)
            }
            fun assertTint(ripple: RippleDrawable, color: Int) {
                // SDK 28 exposes no public getter for the installed ripple tint.
                val state = ReflectionHelpers.getField<Any>(ripple, "mState")
                val tint = ReflectionHelpers.getField<ColorStateList>(state, "mColor")
                assertEquals(ColorUtils.setAlphaComponent(color, 40), tint.defaultColor)
            }

            bind(Color.RED)
            // A null foreground alone would also pass when an unused ripple was constructed.
            assertNull(ReflectionHelpers.getField<RippleDrawable?>(circle, "ripple"))
            assertNull(circle.foreground)
            assertFalse(circle.isClickable)
            assertFalse(circle.isFocusable)

            val clicks = mutableListOf<Int>()
            bind(Color.BLUE) { clicks.add(1) }
            val ripple = circle.foreground as RippleDrawable
            val mask = ripple.findDrawableByLayerId(android.R.id.mask) as GradientDrawable
            assertEquals(GradientDrawable.OVAL, mask.shape)
            assertEquals(Color.WHITE, mask.color?.defaultColor)
            assertTint(ripple, Color.BLUE)
            assertTrue(circle.isClickable)
            assertTrue(circle.isFocusable)
            circle.performClick()
            assertEquals(listOf(1), clicks)

            bind(Color.GREEN)
            assertNull(circle.foreground)
            assertFalse(circle.isClickable)
            assertFalse(circle.isFocusable)
            circle.performClick()
            assertEquals(listOf(1), clicks)

            bind(Color.YELLOW) { clicks.add(2) }
            assertSame(ripple, circle.foreground)
            assertSame(mask, ripple.findDrawableByLayerId(android.R.id.mask))
            assertTint(ripple, Color.YELLOW)
            assertTrue(circle.isClickable)
            assertTrue(circle.isFocusable)
            circle.performClick()
            assertEquals(listOf(1, 2), clicks)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun selectionBadgeIsCreatedOnFirstSelectionAndRetainsItsGlyphAcrossRebinding() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            val activity = controller.get()
            val avatar = NativeAvatarView(activity)
            val monogram = Avatar.Monogram(AccountIdFactory.create(), "QA")
            val density = activity.resources.displayMetrics.density
            fun dp(value: Float) = (density * value).roundToInt()
            fun bind(color: Int, selected: Boolean) {
                avatar.bind(monogram, color, AvatarSize.LARGE, selected = selected, colors = AvatarColors(Color.WHITE, Color.BLACK))
                val size = dp(64f)
                val exact = View.MeasureSpec.makeMeasureSpec(size, View.MeasureSpec.EXACTLY)
                avatar.measure(exact, exact)
                avatar.layout(0, 0, size, size)
            }

            activity.setContentView(FrameLayout(activity).apply { addView(avatar) })
            controller.visible()
            bind(Color.RED, selected = false)
            assertEquals(1, avatar.childCount)
            val circle = avatar.getChildAt(0)

            bind(Color.BLUE, selected = true)
            assertEquals(2, avatar.childCount)
            val badge = avatar.getChildAt(1) as FrameLayout
            val check = badge.getChildAt(0)
            fun assertMarker(color: Int) {
                assertSame(circle, avatar.getChildAt(0))
                assertSame(badge, avatar.getChildAt(1))
                assertSame(check, badge.getChildAt(0))
                assertEquals(View.VISIBLE, badge.visibility)
                assertEquals(color, (badge.background as GradientDrawable).color?.defaultColor)
                val expected = ColorUtils.compositeColors(ColorUtils.setAlphaComponent(color, 51), Color.WHITE)
                assertTrue(expected in imagePixels(check))
            }
            assertMarker(Color.BLUE)
            assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO, badge.importantForAccessibility)
            assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO, check.importantForAccessibility)
            assertEquals(dp(16f) to dp(16f), badge.width to badge.height)
            assertEquals(dp(13.5f) to dp(13.5f), check.width to check.height)
            assertEquals(Gravity.TOP or Gravity.START, (badge.layoutParams as FrameLayout.LayoutParams).gravity)
            assertEquals(Gravity.CENTER, (check.layoutParams as FrameLayout.LayoutParams).gravity)

            bind(Color.GREEN, selected = false)
            assertSame(badge, avatar.getChildAt(1))
            assertEquals(View.GONE, badge.visibility)
            bind(Color.RED, selected = true)
            assertMarker(Color.RED)
        } finally {
            controller.pause().stop().destroy()
        }
    }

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
                "Local PNG incomplete: running=${request.isRunning}, target=${image.width}×${image.height}",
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

    private fun imagePixels(image: View): IntArray {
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
