package app.smallthings.email.core.ui.nativeui

import android.app.Activity
import android.app.Application
import android.content.pm.ApplicationInfo
import android.content.res.Configuration
import android.graphics.Color
import android.view.ContextThemeWrapper
import android.view.View
import android.widget.FrameLayout
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = Application::class, qualifiers = "w400dp-h800dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MailParagraphLeadingTest {
    @Test
    fun repeatedStatusesRetainTheirTextButAPlainBindClearsCallerOwnedSpans() {
        val context = Robolectric.buildActivity(Activity::class.java).setup().get()
        val label = MailParagraph(context, MailParagraphRole.BODY_MEDIUM, Color.BLACK)
        label.setPlainText("Cargando")
        val first = label.text
        label.setPlainText("Cargando")
        org.junit.Assert.assertSame(first, label.text)
        val mark = android.text.style.StyleSpan(android.graphics.Typeface.BOLD)
        label.text = android.text.SpannableString("Cargando").apply {
            setSpan(mark, 0, length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        label.setPlainText("Cargando")
        assertEquals(-1, (label.text as android.text.Spanned).getSpanStart(mark))
    }

    @Test
    fun rtlFallbackKeepsTheFinalEmptyLineAndItsSourceOffsetAtDoubleScale() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        activity.applicationInfo.flags = activity.applicationInfo.flags or ApplicationInfo.FLAG_SUPPORTS_RTL
        val configuration = Configuration(activity.resources.configuration).apply {
            setLocale(Locale.forLanguageTag("ar"))
            fontScale = 2f
        }
        val context = ContextThemeWrapper(activity.createConfigurationContext(configuration), android.R.style.Theme_Material)
        val root = FrameLayout(context)
        val label = MailParagraph(context, MailParagraphRole.BODY_MEDIUM, Color.BLACK)
        val value = "Ein Konto\nالبريد\n"
        label.text = value
        root.addView(label, FrameLayout.LayoutParams(-1, -2))
        activity.setContentView(root)
        root.layoutDirection = View.LAYOUT_DIRECTION_RTL
        root.measure(View.MeasureSpec.makeMeasureSpec(350, View.MeasureSpec.EXACTLY), 0)
        root.layout(0, 0, 350, root.measuredHeight)

        assertEquals(listOf(27, 65, 103), (0 until label.lineCount).map(label.layout::getLineBaseline))
        assertEquals(109, label.measuredHeight)
        assertEquals(value.length, label.layout.getLineStart(2))
        assertEquals(value.length, label.layout.getLineEnd(2))
        assertEquals(value, label.createAccessibilityNodeInfo().text.toString())
    }
}
