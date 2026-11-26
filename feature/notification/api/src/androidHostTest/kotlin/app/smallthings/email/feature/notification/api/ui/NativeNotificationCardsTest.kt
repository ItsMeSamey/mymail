package app.smallthings.email.feature.notification.api.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import app.smallthings.email.feature.notification.api.ui.host.visual.BannerGlobalVisual
import app.smallthings.email.feature.notification.api.ui.style.NotificationPriority
import org.junit.Assert.assertArrayEquals
import smallthingz.ui.components.NativeForeground
import smallthingz.ui.graphics.NoiseDrawable
import smallthingz.ui.graphics.NoiseTexture
import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.graphics.PorterDuffColorFilter
import smallthingz.ui.components.NativeSurface
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import app.smallthings.email.feature.notification.api.NotificationSeverity
import app.smallthings.email.feature.notification.api.R
import app.smallthings.email.feature.notification.api.ui.action.NotificationAction
import app.smallthings.email.feature.notification.api.ui.host.visual.BannerInlineVisual
import kotlinx.collections.immutable.persistentListOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import smallthingz.ui.components.NativeButtonTouchTarget
import smallthingz.ui.components.NativeFeedbackTone
import smallthingz.ui.components.NativeUiAppearance
import smallthingz.ui.text.view.ParagraphView

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class NativeNotificationCardsTest {
    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `global information banner paints the library foreground grain in each theme`() {
        NoiseTexture.prepare()
        val deadline = System.nanoTime() + 5_000_000_000L
        while (NoiseTexture.shader(NoiseDrawable.SEED_BACKGROUND) == null) {
            check(System.nanoTime() < deadline) { "Grain not ready" }
            Thread.sleep(10)
        }
        fun pixels(drawable: Drawable): IntArray {
            val bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
            try {
                drawable.setBounds(0, 0, bitmap.width, bitmap.height)
                drawable.draw(Canvas(bitmap))
                return IntArray(64 * 64).also { bitmap.getPixels(it, 0, 64, 0, 0, 64, 64) }
            } finally {
                bitmap.recycle()
            }
        }
        for (dark in listOf(false, true)) {
            val context = configuredContext(dark)
            val ui = NativeUiAppearance.Default
            val colors = ui.resolveColorScheme(context, dark)
            val fill = ui.groupSurfaces.feedback.fillColor(colors, NativeFeedbackTone.INFO)
            val expected = NativeForeground.foregroundBackground(colors.pageControls, fill)
            val banner = NativeNotificationCards(context).global(
                BannerGlobalVisual("Synthetic", NotificationSeverity.Information, null, NotificationPriority.Min),
            ) {}
            val actual = pixels(requireNotNull(banner.background))
            assertTrue(actual.toSet().size > 1)
            assertArrayEquals(pixels(expected), actual)
            val inline = NativeNotificationCards(context).inline(
                visual().copy(severity = NotificationSeverity.Information), clipped = false,
            ) {} as NativeSurface
            val inlinePixels = pixels(requireNotNull(inline.background))
            val expectedPixels = pixels(expected)
            for (y in 24..39) for (x in 24..39) {
                val index = y * 64 + x
                assertEquals(expectedPixels[index], inlinePixels[index])
            }
        }
    }

    @Test
    fun `inline cards use the matching severity colors and icons in light and dark themes`() {
        val appearance = NativeUiAppearance.Default
        for (dark in listOf(false, true)) {
            val context = configuredContext(dark = dark)
            val scheme = appearance.resolveColorScheme(context, dark)
            val recipes = appearance.groupSurfaces
            val cards = NativeNotificationCards(context)
            for (severity in NotificationSeverity.entries) {
                val (fill, ink, drawableId) = when (severity) {
                    NotificationSeverity.Fatal, NotificationSeverity.Critical -> Triple(
                        recipes.feedback.fillColor(scheme, NativeFeedbackTone.ERROR),
                        recipes.feedback.inkColor(scheme, NativeFeedbackTone.ERROR),
                        R.drawable.ic_report,
                    )
                    NotificationSeverity.Warning -> Triple(
                        recipes.settingsWarning.fillColor(scheme),
                        scheme.settingsControls.content,
                        R.drawable.ic_warning,
                    )
                    NotificationSeverity.Temporary, NotificationSeverity.Information -> Triple(
                        recipes.feedback.fillColor(scheme, NativeFeedbackTone.INFO),
                        recipes.feedback.inkColor(scheme, NativeFeedbackTone.INFO),
                        R.drawable.email_notification_info,
                    )
                }
                val surface = cards.inline(visual().copy(severity = severity), clipped = false) {} as NativeSurface
                val card = surface.getChildAt(0) as LinearLayout
                val icon = (card.getChildAt(0) as LinearLayout).getChildAt(0) as ImageView

                assertEquals(fill, surface.paintedFillColor)
                assertEquals(ink, shadowOf(icon.colorFilter as PorterDuffColorFilter).color)
                assertEquals(drawableId, shadowOf(icon.drawable).createdFromResId)
            }
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `learn more appears for either clipped label and routes to the full notification`() {
        val longTitle = "First title line\nSecond title line\nThird title line"
        val longSupport = "First support line\nSecond support line\nThird support line"
        val cappedTitle = "i".repeat(BannerInlineVisual.MAX_TITLE_LENGTH + 1)
        val cappedSupport = "i".repeat(BannerInlineVisual.MAX_SUPPORTING_TEXT_LENGTH + 1)
        Robolectric.buildActivity(Activity::class.java).setup().visible().use { controller ->
            val activity = controller.get()
            val cards = NativeNotificationCards(activity)
            for (visual in listOf(
                visual(title = longTitle),
                visual(supportingText = longSupport),
                visual(title = cappedTitle),
                visual(supportingText = cappedSupport),
            )) {
                val actions = mutableListOf<NotificationAction>()
                val surface = cards.inline(visual, clipped = true) { actions.add(it) } as NativeSurface
                val card = surface.getChildAt(0) as LinearLayout
                activity.setContentView(surface)
                measureAndLayout(surface, cards.dp(1600))

                val learnMore = (card.getChildAt(1) as LinearLayout).getChildAt(0) as NativeButtonTouchTarget
                assertEquals(View.VISIBLE, learnMore.visibility)
                assertTrue(learnMore.button.performClick())
                assertEquals(listOf(NotificationAction.OpenNotificationCentre), actions)

                val fullSurface = cards.inline(visual, clipped = false) {} as NativeSurface
                val fullCard = fullSurface.getChildAt(0) as LinearLayout
                measureAndLayout(fullSurface, cards.dp(1600))
                val fullText = (fullCard.getChildAt(0) as LinearLayout).getChildAt(1) as LinearLayout
                assertEquals(visual.title, (fullText.getChildAt(0) as ParagraphView).getText())
                assertEquals(visual.supportingText, (fullText.getChildAt(1) as ParagraphView).getText())
            }
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `inline actions stack at large font scale and return to a row when space permits`() {
        val cards = NativeNotificationCards(configuredContext(fontScale = 2f))
        val card = cards.inline(
            visual().copy(
                actions = persistentListOf(
                    NotificationAction.CustomAction("Review account details"),
                    NotificationAction.CustomAction("Try connecting again"),
                ),
            ),
            clipped = true,
        ) {} as NativeSurface
        val actions = (card.getChildAt(0) as LinearLayout).getChildAt(1) as LinearLayout
        val learnMore = actions.getChildAt(0)
        val firstAction = actions.getChildAt(1)
        val secondAction = actions.getChildAt(2)

        measureAndLayout(card, cards.dp(280))

        assertEquals(View.GONE, learnMore.visibility)
        assertEquals(LinearLayout.VERTICAL, actions.orientation)
        assertTrue(secondAction.top > firstAction.bottom)
        for (action in listOf(firstAction, secondAction)) {
            assertTrue(action.left >= 0 && action.right <= actions.width)
            assertTrue(action.width >= cards.dp(48) && action.height >= cards.dp(48))
        }

        measureAndLayout(card, cards.dp(800))

        assertEquals(LinearLayout.HORIZONTAL, actions.orientation)
        assertTrue(firstAction.right < secondAction.left)
    }

    private fun visual(title: String = "Sync issue", supportingText: String = "Try again") = BannerInlineVisual(
        title = title,
        supportingText = supportingText,
        severity = NotificationSeverity.Warning,
        actions = persistentListOf(NotificationAction.CustomAction("Retry")),
    )

    private fun measureAndLayout(view: View, width: Int) {
        view.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
    }

    private fun configuredContext(dark: Boolean = false, fontScale: Float = 1f): Context {
        val application = RuntimeEnvironment.getApplication()
        val configuration = Configuration(application.resources.configuration).apply {
            this.fontScale = fontScale
            uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or
                if (dark) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
        }
        return application.createConfigurationContext(configuration)
    }
}
