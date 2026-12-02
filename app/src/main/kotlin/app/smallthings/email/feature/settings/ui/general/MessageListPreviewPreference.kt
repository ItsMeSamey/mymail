package app.smallthings.email.legacy.ui.settings.general

import android.content.Context
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import androidx.preference.Preference
import androidx.preference.PreferenceViewHolder
import app.smallthings.email.android.R
import app.smallthings.email.core.preference.display.DisplaySettings
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.mail.message.list.preferences.MessageListPreferences
import app.smallthings.email.feature.mail.message.list.ui.component.organism.NativeMessageItemView
import app.smallthings.email.feature.mail.message.list.ui.state.Account
import app.smallthings.email.feature.mail.message.list.ui.state.Avatar
import app.smallthings.email.feature.mail.message.list.ui.state.ComposedAddressUi
import app.smallthings.email.feature.mail.message.list.ui.state.MessageItemUi
import app.smallthings.email.legacy.FontSizes
import app.smallthings.email.legacy.contacts.ContactLetterBitmapConfig
import app.smallthings.email.legacy.contacts.ContactLetterBitmapCreator
import app.smallthings.email.legacy.contacts.ContactLetterExtractor
import app.smallthings.email.legacy.helper.MessageHelper
import app.smallthings.email.legacy.mail.Address
import app.smallthings.email.legacy.ui.helper.RelativeDateTimeFormatter
import app.smallthings.email.legacy.ui.messagelist.MessageListRowSettings
import app.smallthings.email.legacy.ui.messagelist.item.rowPreferences
import app.smallthings.email.legacy.ui.settings.SettingsRowAppearance
import java.util.Calendar
import kotlin.time.Clock
import smallthingz.ui.components.NativeGroupLayout
import smallthingz.ui.components.NativeSettingsRow

/** Shows one fictional, already-read conversation without accessing the account or contact stores. */
class MessageListPreviewPreference(context: Context, attrs: AttributeSet) : Preference(context, attrs) {
    private var sample: MessageListSample? = null
    private val address = Address("garden@example.invalid", context.getString(R.string.settings_sample_sender))
    private val letters = ContactLetterExtractor()
    private val formatter = RelativeDateTimeFormatter(context, Clock.System)
    private val receivedAt = Calendar.getInstance().apply {
        add(Calendar.DATE, -1)
        set(Calendar.HOUR_OF_DAY, 10)
        set(Calendar.MINUTE, 30)
    }.timeInMillis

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
        val avatarConfig = ContactLetterBitmapConfig(context, names.isColorizeMissingContactPictures)
        val color = ContactLetterBitmapCreator(letters, avatarConfig).calcUnknownContactColor(address)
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

private class MessageListSampleView(context: Context) : FrameLayout(context) {
    private val appearance = SettingsRowAppearance(context)
    private val surface get() = appearance.ui.appearance.groupSurfaces.settingsGroup
    private val group = surface.create(context)
    private val title = NativeSettingsRow(context, appearance.ui.colors.settingsControls)
    private var row: NativeMessageItemView? = null
    private val account = Account(AccountIdFactory.of("00000000-0000-4000-8000-000000000001"), 0)
    private val subject = context.getString(R.string.settings_sample_subject)
    private val excerpt = context.getString(R.string.settings_sample_excerpt)
    private val label = context.getString(R.string.settings_message_list_sample)

    init {
        isScreenReaderFocusable = true
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        descendantFocusability = FOCUS_BLOCK_DESCENDANTS
        group.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        addView(group, LayoutParams(-1, -2))
        group.addRow(title, NativeGroupLayout.LayoutParams(-1, -2))
    }

    // The pictured star and avatar document the inbox appearance. Gestures belong to the settings list.
    override fun onInterceptTouchEvent(event: MotionEvent): Boolean = true

    fun bind(sample: MessageListSample) {
        appearance.refresh(checkColors = true)
        val ui = appearance.ui
        surface.bind(group, ui.colors)
        val layout = ui.appearance.settingsSelectors.retentionSection
        val side = (layout.sideInsetDp * ui.textDensity.density).toInt()
        setPaddingRelative(side, 0, side, (layout.stackedGapDp * ui.textDensity.density).toInt())
        title.applyPalette(ui.colors.settingsControls)
        title.bind(label)
        val options = sample.options
        val threadCount = if (options.groupConversations) 3 else 0
        val state = MessageItemUi(
            state = MessageItemUi.State.Read, id = "sample", messageReference = "sample", account = account,
            senders = sample.sender,
            subject = subject, excerpt = excerpt, formattedReceivedAt = sample.date,
            hasAttachments = false, starred = false, encrypted = false, answered = false, forwarded = false,
            selected = false, threadCount = threadCount,
        )
        val existing = row
        if (existing == null) {
            row = NativeMessageItemView(context, state, options, null, {}, {}, {}, {}).also {
                group.addRow(it, NativeGroupLayout.LayoutParams(-1, -2))
            }
        } else {
            existing.bind(state, options, null, null)
        }
        val first = if (options.senderAboveSubject) sample.sender.displayName else subject
        val second = if (options.senderAboveSubject) subject else sample.sender.displayName
        contentDescription = listOfNotNull(label, first, second, sample.date, excerpt.takeIf { options.excerptLines > 0 })
            .joinToString("\n")
    }
}
