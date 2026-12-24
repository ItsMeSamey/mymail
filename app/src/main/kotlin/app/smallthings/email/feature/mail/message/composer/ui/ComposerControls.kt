package app.smallthings.email.legacy.ui.compose

import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import androidx.core.view.isVisible
import kotlin.math.roundToInt

object ComposerControls {
    enum class Mode { COMPOSE, REPLY, REPLY_ALL, FORWARD, FORWARD_AS_ATTACHMENT, EDIT_DRAFT }
    enum class Focus { TO, SUBJECT, BODY }
    enum class RecipientEvent { LEAVE, EXPAND, CC_ERROR, BCC_ERROR }
    enum class Action {
        ATTACH, SEND, CONTACTS, SAVE, DISCARD, RECEIPT, ENABLE_ENCRYPTION, DISABLE_ENCRYPTION,
        ENABLE_SIGN_ONLY, DISABLE_SIGN_ONLY, ENABLE_INLINE, DISABLE_INLINE
    }

    class MenuPlan(
        private val hasDrafts: Boolean,
        private val busy: Boolean,
        private val contacts: Boolean,
        private val providerReady: Boolean,
        private val encrypt: Boolean,
        private val signOnly: Boolean,
        private val inlineMode: Boolean,
        private val hideSignOnly: Boolean,
    ) {
        fun visible(action: Action) = when (action) {
            Action.CONTACTS -> contacts
            Action.ENABLE_ENCRYPTION -> providerReady && !encrypt
            Action.DISABLE_ENCRYPTION -> providerReady && encrypt
            Action.ENABLE_SIGN_ONLY -> providerReady && !hideSignOnly && !signOnly
            Action.DISABLE_SIGN_ONLY -> providerReady && !hideSignOnly && signOnly
            Action.ENABLE_INLINE -> providerReady && !inlineMode && (encrypt || signOnly)
            Action.DISABLE_INLINE -> providerReady && inlineMode
            else -> true
        }

        fun enabled(action: Action) = !busy && visible(action) && (action != Action.SAVE || hasDrafts)
    }

    @JvmStatic
    fun editorFocus(toAdded: Boolean, subjectPresent: Boolean) = when {
        !toAdded -> Focus.TO
        !subjectPresent -> Focus.SUBJECT
        else -> Focus.BODY
    }

    data class Fields(val cc: Boolean, val bcc: Boolean) {
        val expander get() = !cc || !bcc
    }

    fun fields(event: RecipientEvent, ccVisible: Boolean, bccVisible: Boolean, ccContent: Boolean, bccContent: Boolean) =
        when (event) {
            RecipientEvent.EXPAND -> Fields(true, true)
            RecipientEvent.LEAVE -> Fields(ccVisible && ccContent, bccVisible && bccContent)
            RecipientEvent.CC_ERROR -> Fields(true, bccVisible)
            RecipientEvent.BCC_ERROR -> Fields(ccVisible, true)
        }

    class AttachmentRow(@JvmField val named: Boolean, complete: Boolean, image: Boolean) {
        @JvmField val loading = !complete
        @JvmField val preview = complete && image
    }
}

object MailComposerForm {
    enum class Section { HEADER, PAGE }
    enum class Slot {
        FROM, REPLY_DIVIDER, REPLY_TO, REPLY_ERROR, TO_DIVIDER, TO, TO_ERROR, AFTER_TO,
        CC, CC_ERROR, AFTER_CC, BCC, BCC_ERROR, AFTER_BCC, SUBJECT,
        HEADERS, BODY, UPPER_SIGNATURE, UPPER_PREVIEW, SHOW_QUOTE, QUOTE,
        LOWER_SIGNATURE, LOWER_PREVIEW, ATTACHMENTS
    }

    private val sections = Slot.entries.partition { it.ordinal < Slot.HEADERS.ordinal }
    private val rules = setOf(Slot.REPLY_DIVIDER, Slot.TO_DIVIDER, Slot.AFTER_TO, Slot.AFTER_CC, Slot.AFTER_BCC)

    internal fun mount(section: Section, target: LinearLayout, control: (Slot) -> View?) {
        check(!target.isAttachedToWindow)
        val slots = if (section == Section.HEADER) sections.first else sections.second
        val density = target.resources.displayMetrics.density
        fun dp(value: Int) = (value * density).roundToInt()
        target.orientation = LinearLayout.VERTICAL
        slots.forEachIndexed { index, slot ->
            val child = checkNotNull(control(slot)) { "Missing compose control $slot" }
            val params = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                when {
                    slot in rules -> height = dp(1).coerceAtLeast(1)
                    slot == Slot.SUBJECT -> topMargin = dp(6)
                    section == Section.HEADER -> {
                        marginStart = dp(12)
                        marginEnd = dp(12)
                    }
                    slot == Slot.BODY -> {
                        topMargin = dp(8)
                        weight = 1f
                    }
                    slot == Slot.SHOW_QUOTE -> {
                        width = WRAP_CONTENT
                        gravity = Gravity.END
                    }
                    slot == Slot.ATTACHMENTS -> {
                        topMargin = dp(8)
                        bottomMargin = dp(8)
                    }
                }
            }
            if (target.getChildAt(index) === child) {
                child.layoutParams = params
            } else {
                (child.parent as? ViewGroup)?.removeView(child)
                target.addView(child, index, params)
            }
        }
        check(target.childCount == slots.size)
    }

    enum class QuoteMode { NONE, SHOW, HIDE }

    @JvmStatic
    fun bindQuote(mode: QuoteMode, html: Boolean, reveal: View, group: View, text: View, preview: View, edit: View) {
        val shown = mode == QuoteMode.SHOW
        reveal.isVisible = mode == QuoteMode.HIDE
        group.isVisible = shown
        text.isVisible = shown && !html
        preview.isVisible = shown && html
        edit.isVisible = shown && html
    }
}
