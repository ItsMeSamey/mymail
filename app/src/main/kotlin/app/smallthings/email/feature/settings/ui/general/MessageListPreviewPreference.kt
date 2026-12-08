package app.smallthings.email.legacy.ui.settings.general

import android.content.Context
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.preference.Preference
import androidx.preference.PreferenceViewHolder
import app.smallthings.email.android.R
import app.smallthings.email.core.preference.display.DisplaySettings
import app.smallthings.email.core.ui.theme.api.nativeSemanticPalette
import app.smallthings.email.feature.mail.message.list.preferences.MessageListPreferences
import app.smallthings.email.feature.mail.message.list.ui.component.organism.NativeMessageItemView
import app.smallthings.email.feature.mail.message.list.ui.state.Avatar
import app.smallthings.email.feature.mail.message.list.ui.state.ComposedAddressUi
import app.smallthings.email.feature.mail.message.list.ui.state.MessageItemUi
import app.smallthings.email.legacy.FontSizes
import app.smallthings.email.legacy.contacts.ContactLetterBitmapCreator
import app.smallthings.email.legacy.contacts.ContactLetterExtractor
import app.smallthings.email.legacy.helper.MessageHelper
import app.smallthings.email.legacy.mail.Address
import app.smallthings.email.legacy.ui.helper.RelativeDateTimeFormatter
import app.smallthings.email.legacy.ui.messagelist.MessageListRowSettings
import app.smallthings.email.legacy.ui.messagelist.item.inboxRowFlags
import app.smallthings.email.legacy.ui.messagelist.item.rowPreferences
import org.smallthingz.ui.NativeInboxRow as Row
import kotlin.math.roundToInt
import java.util.Calendar
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

/** Shows one fictional, already-read conversation without accessing the account or contact stores. */
class MessageListPreviewPreference(context: Context, attrs: AttributeSet) : Preference(context, attrs) {
    private var sample: MessageListSample? = null
    private val address = Address("garden@example.invalid", context.getString(R.string.settings_sample_sender))
    private val letters = ContactLetterExtractor()
    private val receivedAt = Calendar.getInstance().apply {
        clear()
        set(2025, Calendar.MAY, 16, 10, 30)
    }.timeInMillis
    // Both preview screens show the same Friday message as seen the following day.
    private val formatter = RelativeDateTimeFormatter(context, object : Clock {
        override fun now() = Instant.fromEpochMilliseconds(receivedAt) + 1.days
    })

    init {
        layoutResource = R.layout.preference_reverb
        isPersistent = false
        isSelectable = false
    }

    internal fun update(display: DisplaySettings, fonts: FontSizes) {
        val grouped = display.inboxSettings.isThreadedViewEnabled
        val appearance = MessageListRowSettings(fonts, showAccountIndicator = false).apply { update(display) }
            .forGrouping(grouped)
        val options = appearance.rowPreferences()
        val names = display.visualSettings.messageListSettings
        val sender = MessageHelper.toFriendly(
            address,
            names.isShowCorrespondentNames, names.isChangeContactNameColor, names.contactNameColor, null,
        )
        val color = ContactLetterBitmapCreator(letters, context).calcUnknownContactColor(address)
        val next = MessageListSample(
            options, ComposedAddressUi(sender.toString(), avatar = Avatar.Monogram(letters.extractContactLetter(address)), color = color),
            formatter.formatDate(receivedAt, options.dateTimeFormat),
        )
        if (next == sample) return
        sample = next
        notifyChanged()
    }

    override fun onBindViewHolder(holder: PreferenceViewHolder) {
        super.onBindViewHolder(holder)
        holder.isDividerAllowedAbove = false
        holder.isDividerAllowedBelow = false
        holder.itemView.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        val container = holder.findViewById(R.id.reverb_preference_content) as FrameLayout
        val content = container.getChildAt(0) as? MessageListSampleView ?: MessageListSampleView(context).also {
            container.removeAllViews()
            container.addView(it, FrameLayout.LayoutParams(-1, -2))
        }
        sample?.let(content::bind)
    }
}

private data class MessageListSample(val options: MessageListPreferences, val sender: ComposedAddressUi, val date: String)

private class MessageListSampleView(context: Context) : LinearLayout(context) {
    private var row: NativeMessageItemView? = null
    private val projection = if (Row.isAvailable()) Row() else null
    private val subject = context.getString(R.string.settings_sample_subject)
    private val excerpt = context.getString(R.string.settings_sample_excerpt)
    private val label = context.getString(R.string.settings_message_list_sample)

    init {
        isScreenReaderFocusable = true
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        descendantFocusability = FOCUS_BLOCK_DESCENDANTS
        orientation = VERTICAL
        addView(ReverbSectionTitle(context, label).apply {
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }, LayoutParams(-1, -2))
    }

    // The pictured star and avatar document the inbox appearance. Gestures belong to the settings list.
    override fun onInterceptTouchEvent(event: MotionEvent): Boolean = true

    fun bind(sample: MessageListSample) {
        setPaddingRelative(0, 0, 0, (8 * resources.displayMetrics.density).roundToInt())
        val options = sample.options
        val threadCount = 3
        val state = MessageItemUi(
            state = MessageItemUi.State.Read,
            senders = sample.sender,
            subject = subject, excerpt = excerpt, formattedReceivedAt = sample.date,
            hasAttachments = false, starred = false, answered = false, forwarded = false,
            selected = false, threadCount = threadCount,
        )
        val colors = context.nativeSemanticPalette()
        val plan = projection?.project(
            options.inboxRowFlags(isRead = true, subject = subject, preview = excerpt), threadCount, options.excerptLines,
        ) ?: Row.UNAVAILABLE
        val displayed = row?.apply {
            bindProjected(state, options, null, null, colors, plan)
        } ?: NativeMessageItemView(context, state, options, null, {}, {}, {}, {},
            initialColors = colors, initialPlan = plan, projection = projection,
        ).also {
            it.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            addView(it, LayoutParams(-1, -2))
            row = it
        }
        val first = if (displayed.senderFirst) sample.sender.displayName else subject
        val second = if (displayed.senderFirst) subject else sample.sender.displayName
        val messageCount = if (displayed.showCount) {
            resources.getQuantityString(R.plurals.account_setup_options_email_display_count_messages, threadCount, threadCount)
        } else null
        contentDescription = listOfNotNull(label, first, messageCount, second, sample.date, excerpt.takeIf { displayed.appendExcerpt })
            .joinToString("\n")
    }
}
