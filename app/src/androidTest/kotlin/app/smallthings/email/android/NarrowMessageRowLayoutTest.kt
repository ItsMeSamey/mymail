package app.smallthings.email.android

import app.smallthings.email.legacy.ui.messagelist.item.inboxRowProjection
import app.smallthings.email.legacy.ui.messagelist.item.inboxRowFlags
import android.content.res.Configuration
import android.text.SpannableString
import android.text.Spanned
import android.text.SpannedString
import android.text.style.UnderlineSpan
import android.view.View
import android.widget.TextView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.smallthings.email.core.preference.display.visualSettings.message.list.MessageListDateTimeFormat
import app.smallthings.email.core.ui.theme.api.nativeSemanticPalette
import app.smallthings.email.feature.mail.message.list.preferences.MessageListPreferences
import app.smallthings.email.feature.mail.message.list.ui.state.Avatar
import app.smallthings.email.feature.mail.message.list.ui.state.MessageItemUi
import app.smallthings.email.feature.mail.message.list.ui.component.organism.NativeMessageItemView
import org.junit.Test
import org.junit.runner.RunWith
import app.smallthings.email.legacy.ui.messagelist.item.InboxRow
import kotlin.math.roundToInt

@RunWith(AndroidJUnit4::class)
class NarrowMessageRowLayoutTest {
    @Test
    fun compactHeaderKeepsTitleMetadataAndActionTargetsWhenReused() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            for (scale in listOf(1f, 1.3f)) {
                val base = instrumentation.targetContext
                val context = base.createConfigurationContext(Configuration(base.resources.configuration).apply {
                    fontScale = scale
                })
                val message = MessageItemUi(
                    sender = "Alex Example", avatar = Avatar.Monogram("AE"), contactColor = 0xff4b6cb7.toInt(),
                    subject = "Roadmap review",
                    excerpt = "A deterministic preview of the message body.",
                    formattedReceivedAt = "16/06/2023",
                    threadCount = 12,
                )
                val preferences = MessageListPreferences(
                    groupConversations = true,
                    showMessageAvatar = true,
                    senderAboveSubject = false,
                    excerptLines = 2,
                    dateTimeFormat = MessageListDateTimeFormat.Contextual,
                )
                val calls = mutableListOf<String>()
                val projection = inboxRowProjection()
                fun plan(options: MessageListPreferences): Long {
                    val flags = options.inboxRowFlags(false, message.subject, message.excerpt) or
                        InboxRow.ATTACHMENTS or InboxRow.STARRED or InboxRow.SELECTED
                    return projection.project(flags, message.threadCount, options.excerptLines)
                }
                val row = NativeMessageItemView(
                    context, message, preferences, null, { calls += "open" }, { calls += "hold" },
                    { calls += "avatar" }, { calls += "star" },
                    initialColors = context.nativeSemanticPalette(), initialPlan = plan(preferences), projection = projection,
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
                        val options = preferences.copy(senderAboveSubject = senderFirst)
                        row.bindProjected(message, options, null, context.nativeSemanticPalette(), plan(options))
                        layout(224)
                        date.requestLayout()
                        layout(224)
                        val title = if (senderFirst) message.sender else message.subject
                        check(first.text.toString() == title)
                        check(first.contentDescription == context.getString(R.string.message_list_content_description_unread_prefix, title))
                        check(row.isSelected)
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
                        // Equal characters, different markup: neither title nor summary may
                        // reuse the previous sender's spans when the holder is rebound.
                        val senderLabel = if (senderFirst) first else row.findViewById<TextView>(R.id.message_list_second_line)
                        val marked = message.copy(sender = SpannedString(SpannableString(message.sender).apply {
                            setSpan(UnderlineSpan(), 1, 4, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        }))
                        row.bindProjected(marked, options, null, context.nativeSemanticPalette(), plan(options))
                        val styled = senderLabel.text as Spanned
                        val underline = styled.getSpans(0, styled.length, UnderlineSpan::class.java).single()
                        check(styled.getSpanStart(underline) == 1 && styled.getSpanEnd(underline) == 4)
                        row.bindProjected(message, options, null, context.nativeSemanticPalette(), plan(options))
                        val plain = senderLabel.text as Spanned
                        check(plain.getSpans(0, plain.length, UnderlineSpan::class.java).isEmpty())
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
