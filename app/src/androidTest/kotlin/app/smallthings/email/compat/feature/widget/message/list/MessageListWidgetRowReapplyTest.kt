package app.smallthings.email.compat.feature.widget.message.list

import android.graphics.Typeface
import android.text.Spanned
import android.text.style.StyleSpan
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.smallthings.email.android.R
import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.feature.account.AccountIdFactory
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MessageListWidgetRowReapplyTest {
    @Test
    fun reusingAnUnreadThreadViewClearsItsEmphasisAndBadges() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            val context = instrumentation.targetContext
            val colors = context.messageListWidgetPalette()
            val parent = FrameLayout(context)
            val account = AccountIdFactory.of("00000000-0000-0000-0000-000000000001")
            val thread = MessageListItem(
                displayName = "差出人",
                displayDate = "8 déc.",
                subject = "موضوع",
                preview = "Un aperçu",
                isRead = false,
                hasAttachments = true,
                threadCount = 3,
                accountColor = 0xff13579b.toInt(),
                messageReference = MessageReference(account, 7L, "synthetic"),
                uniqueId = 19,
                sortMessageDate = 0,
                sortDatabaseId = 19,
            )
            val view = thread.toWidgetRemoteViews(context, colors, senderAboveSubject = true).apply(context, parent)
            fun assertTitle(id: Int, expected: String, bold: Boolean, ink: Int) {
                val title = view.findViewById<TextView>(id)
                val text = title.text
                assertEquals(expected, text.toString())
                val styles = (text as? Spanned)?.getSpans(0, text.length, StyleSpan::class.java)
                assertEquals(bold, styles?.any { it.style == Typeface.BOLD } == true)
                assertEquals(ink, title.currentTextColor)
            }
            val badge = view.findViewById<TextView>(R.id.thread_count)
            val attachment = view.findViewById<View>(R.id.attachment)
            assertTitle(R.id.sender, thread.displayName, true, colors.onSurface)
            assertTitle(R.id.mail_subject, thread.subject, true, colors.onSurface)
            assertEquals(View.VISIBLE, badge.visibility)
            assertEquals("3", badge.text.toString())
            assertEquals(View.VISIBLE, attachment.visibility)

            val single = thread.copy(isRead = true, hasAttachments = false, threadCount = 1)
            single.toWidgetRemoteViews(context, colors, senderAboveSubject = false).reapply(context, view)
            assertTitle(R.id.sender, single.subject, false, colors.onSurfaceVariant)
            assertTitle(R.id.mail_subject, single.displayName, false, colors.onSurfaceVariant)
            assertEquals(View.GONE, badge.visibility)
            assertEquals(View.GONE, attachment.visibility)

            val missing = thread.copy(subject = "")
            missing.toWidgetRemoteViews(context, colors, senderAboveSubject = true).reapply(context, view)
            assertTitle(R.id.mail_subject, context.getString(R.string.general_no_subject), true, colors.onSurface)
            missing.toWidgetRemoteViews(context, colors, senderAboveSubject = false).reapply(context, view)
            assertTitle(R.id.sender, context.getString(R.string.general_no_subject), true, colors.onSurface)
            val literal = single.copy(subject = " (no subject) ")
            literal.toWidgetRemoteViews(context, colors, senderAboveSubject = false).reapply(context, view)
            assertTitle(R.id.sender, literal.subject, false, colors.onSurfaceVariant)
        }
    }
}
