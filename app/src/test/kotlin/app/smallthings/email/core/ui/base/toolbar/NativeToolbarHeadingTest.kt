package app.smallthings.email.legacy.ui.base.toolbar

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.descendants
import app.smallthings.email.android.R
import java.io.File
import java.time.Duration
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
import org.robolectric.annotation.LooperMode
import org.smallthingz.ui.NativeRichTextView
import org.smallthingz.ui.NativeSemanticPalette
import org.smallthingz.ui.NativeSurfaceMaterial

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w360dp-h700dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class NativeToolbarHeadingTest {
    @Test
    fun lightFolderHeadingKeepsItsLeftTitleAndDispatchesItsAccessibleClick() =
        checkHeading("light", R.style.Theme_Email_Light, "Synthetic folder", "Account label", false)

    @Test
    @Config(qualifiers = "ar-ldrtl-w360dp-h700dp-night-mdpi")
    fun darkRtlHeadingRetainsItsTitleAndLetterSpacingAtTwofoldScale() =
        checkHeading("dark-rtl", R.style.Theme_Email_Dark, "مجلد بريد طويل للاختبار في عرض ضيق", "بريد الحساب", true)

    private fun checkHeading(mode: String, theme: Int, title: String, subtitle: String, dark: Boolean) {
        val previousScale = RuntimeEnvironment.getApplication().resources.configuration.fontScale
        RuntimeEnvironment.setFontScale(2f)
        val controller = Robolectric.buildActivity(AppCompatActivity::class.java)
        val toolbar: NativeMailToolbar
        try {
            val activity = controller.get().apply { setTheme(theme) }
            controller.create()
            toolbar = NativeMailToolbar(activity)
            activity.setContentView(toolbar)
            controller.start().postCreate(null).resume().postResume().visible().windowFocusChanged(true)

            var selected = 0
            toolbar.setHeading(title, subtitle)
            toolbar.setFolderClickListener { selected++ }
            layout(toolbar)
            val folder = toolbar.folderAnchor as ViewGroup
            val labels = folder.descendants.filterIsInstance<NativeRichTextView>().toList()
            assertEquals(listOf(title, subtitle), labels.map { it.text.toString() })
            assertEquals(2f, toolbar.resources.configuration.fontScale, 0f)

            val palette = NativeSemanticPalette.resolve(activity, dark)
            val titleMetrics = NativeSurfaceMaterial.textMetrics(activity, 22f, 28f)
            val subtitleMetrics = NativeSurfaceMaterial.textMetrics(activity, 16f, 24f)
            val (heading, detail) = labels
            assertEquals(titleMetrics.sizePx, heading.textSize, 0.01f)
            assertEquals(subtitleMetrics.sizePx, detail.textSize, 0.01f)
            assertEquals(0.009375f, detail.letterSpacing, 0.0001f)
            assertEquals(View.TEXT_ALIGNMENT_VIEW_START, heading.textAlignment)
            assertEquals(if (dark) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR, heading.layoutDirection)
            assertEquals(1, heading.layout.lineCount)
            if (dark) assertTrue(heading.layout.getEllipsisCount(0) > 0)

            capture(toolbar, "$mode-first")
            val main = shadowOf(Looper.getMainLooper())
            repeat(18) { main.idleFor(Duration.ofMillis(16)) }
            layout(toolbar)
            assertEquals(palette.onSurface, heading.currentTextColor)
            assertEquals(palette.onSurfaceVariant, detail.currentTextColor)
            capture(toolbar, "$mode-settled")

            val info = folder.createAccessibilityNodeInfo()
            assertTrue(info.contentDescription.toString().contains(title))
            assertTrue(info.contentDescription.toString().contains(subtitle))
            assertTrue(info.isClickable)
            assertTrue(folder.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null))
            assertEquals(1, selected)
            toolbar.close()
        } finally {
            controller.close()
            RuntimeEnvironment.setFontScale(previousScale)
        }
    }

    private fun layout(toolbar: NativeMailToolbar) {
        toolbar.measure(
            View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.AT_MOST),
        )
        toolbar.layout(0, 0, toolbar.measuredWidth, toolbar.measuredHeight)
    }

    private fun capture(toolbar: View, name: String) {
        val output = System.getProperty("mail.toolbar.heading.evidence") ?: return
        val bitmap = Bitmap.createBitmap(toolbar.width, toolbar.height, Bitmap.Config.ARGB_8888)
        try {
            toolbar.draw(Canvas(bitmap))
            File(output, "$name.png").outputStream().use {
                assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
        } finally {
            bitmap.recycle()
        }
    }
}
