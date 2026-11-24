package app.smallthings.email.visual

import android.content.res.Configuration
import android.view.View
import android.widget.TextView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.smallthings.email.feature.mail.message.list.R
import app.smallthings.email.feature.mail.message.list.ui.component.organism.NativeMessageItemView
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.roundToInt

@RunWith(AndroidJUnit4::class)
class NarrowMessageRowLayoutTest {
    @Test
    fun compactHeaderKeepsTitleMetadataAndActionTargetsWhenReused() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        VisualFixtureAdapter.assertIsolatedPackage(instrumentation.targetContext)
        instrumentation.runOnMainSync {
            for (scale in listOf(1f, 1.3f)) {
                val base = instrumentation.targetContext
                val context = base.createConfigurationContext(Configuration(base.resources.configuration).apply {
                    fontScale = scale
                })
                val message = MessageRowVisualFixtures.message("message-row-unread").copy(
                    subject = "Roadmap review", formattedReceivedAt = "16/06/2023", selected = true,
                )
                val preferences = MessageRowVisualFixtures.preferences.copy(senderAboveSubject = false)
                val calls = mutableListOf<String>()
                val row = NativeMessageItemView(
                    context, message, preferences, null, { calls += "open" }, { calls += "hold" },
                    { calls += "avatar" }, { calls += "star" }, "full row",
                )
                val first = row.findViewById<TextView>(R.id.message_list_first_line)
                val date = row.findViewById<TextView>(R.id.message_list_date)
                val count = row.findViewById<TextView>(R.id.message_list_thread_count)
                val clip = row.findViewById<View>(R.id.message_list_attachment)
                fun layout(widthDp: Int) {
                    val width = (widthDp * context.resources.displayMetrics.density).roundToInt()
                    row.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
                    row.layout(0, 0, width, row.measuredHeight)
                }
                for (direction in listOf(View.LAYOUT_DIRECTION_LTR, View.LAYOUT_DIRECTION_RTL)) {
                    row.layoutDirection = direction
                    for (senderFirst in listOf(false, true)) {
                        row.bind(message, preferences.copy(senderAboveSubject = senderFirst), null, "full row")
                        layout(224)
                        date.requestLayout()
                        layout(224)
                        check(first.text.toString() == if (senderFirst) message.senders.displayName else message.subject)
                        check(first.contentDescription == "full row" && row.isSelected)
                        check(first.measuredWidth > first.textSize * 5)
                        if (scale == 1f) check(checkNotNull(first.layout).getEllipsisCount(0) == 0)
                        check(first.bottom <= date.top && first.bottom <= count.top && first.bottom <= clip.top)
                        check(date.text.toString() == message.formattedReceivedAt && count.text.toString() == "12")
                        check((0 until date.lineCount).all { checkNotNull(date.layout).getEllipsisCount(it) == 0 })
                        check(if (direction == View.LAYOUT_DIRECTION_RTL) date.right <= clip.left else clip.right <= date.left)
                        layout(320)
                        check(first.top + first.baseline == date.top + date.baseline)
                        layout(360)
                        check(first.top + first.baseline == date.top + date.baseline)
                    }
                }
                row.performClick()
                row.performLongClick()
                row.findViewById<View>(R.id.message_list_avatar).performClick()
                row.findViewById<View>(R.id.message_list_star).performClick()
                check(calls == listOf("open", "hold", "avatar", "star"))
            }
        }
    }
}
