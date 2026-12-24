package app.smallthings.email.feature.mail.message.list.ui.component.organism

import app.smallthings.email.legacy.ui.messagelist.item.hasRowRole
import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.RippleDrawable
import android.text.Layout
import android.text.SpannableString
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.SpannedString
import android.text.TextUtils
import android.text.style.AbsoluteSizeSpan
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.os.SystemClock
import android.util.TypedValue
import app.smallthings.email.core.ui.theme.api.nativeThemeIsDark
import app.smallthings.email.legacy.ui.ContactAvatarClip
import smallthingz.ui.components.NativeText
import smallthingz.ui.components.NativeTextRole
import smallthingz.ui.components.NativeTextStyle
import smallthingz.ui.controls.ControlPalette
import org.smallthingz.ui.NativeWindowBackdrop
import kotlin.math.ceil
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import com.bumptech.glide.Glide
import com.bumptech.glide.RequestManager
import com.bumptech.glide.request.target.DrawableImageViewTarget
import com.bumptech.glide.request.target.Target
import com.bumptech.glide.load.engine.DiskCacheStrategy
import app.smallthings.email.android.R
import app.smallthings.email.core.ui.theme.api.nativeSemanticPalette
import org.smallthingz.ui.NativeSemanticPalette
import app.smallthings.email.feature.mail.message.list.preferences.MessageListPreferences
import androidx.annotation.ColorInt
import app.smallthings.email.feature.mail.message.list.ui.state.Avatar
import app.smallthings.email.feature.mail.message.list.ui.state.MessageItemUi
import app.smallthings.email.legacy.ui.messagelist.item.InboxRow as Row
import kotlin.math.roundToInt

private object InboxRebind {
    const val REPAINT = 1
    const val STATUS = 2
    const val TITLE = 4
    const val COUNT = 8
    const val DATE = 16
    const val SUFFIX = 32
    const val STAR = 64
    private fun bit(on: Boolean, bit: Int) = if (on) bit else 0
    fun changed(delta: Int, fresh: Boolean, palette: Boolean): Int {
        val emphasis = delta and Row.BOLD != 0
        return bit(palette || delta and 7 != 0, REPAINT) or
            bit(palette || delta and 24 != 0, STATUS) or
            bit(fresh || emphasis || delta and Row.SENDER_TITLE != 0, TITLE) or
            bit(fresh, COUNT) or bit(fresh || emphasis, DATE) or
            bit(delta and Row.APPEND_EXCERPT != 0, SUFFIX) or
            bit(palette || delta and Row.FILLED_STAR != 0, STAR)
    }

    fun avatar(selected: Boolean, shown: Boolean, photo: Boolean) =
        bit(shown && !selected, 1) or when {
            selected -> 2
            photo -> 4
            else -> 8
        }

}

/** Native controls retaining the classic two-line compact mail-row contract. */
class NativeMessageItemView internal constructor(
    context: Context,
    private var state: MessageItemUi,
    private var preferences: MessageListPreferences,
    @ColorInt accountColor: Int?,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onAvatarClick: () -> Unit,
    onFavouriteChange: (Boolean) -> Unit,
    private val resolveColors: (Context) -> NativeSemanticPalette = { it.nativeSemanticPalette() },
    initialColors: NativeSemanticPalette,
    initialPlan: Long,
    private val projection: Row,
) : FrameLayout(context) {
    private var plan = initialPlan
    private var colors = initialColors

    private val unread get() = plan.hasRowRole(Row.BOLD)
    private val selectedRow get() = plan.hasRowRole(Row.SELECT)
    private val activeRow get() = plan.hasRowRole(Row.ACTIVATE)
    private val filledStar get() = plan.hasRowRole(Row.FILLED_STAR)
    private val showAvatar get() = plan.hasRowRole(Row.AVATAR_ACTION)
    private val showStar get() = plan.hasRowRole(Row.STAR_ACTION)
    internal val senderFirst get() = plan.hasRowRole(Row.SENDER_TITLE)
    internal val showCount get() = plan.hasRowRole(Row.THREAD_COUNT)
    internal val appendExcerpt get() = plan.hasRowRole(Row.APPEND_EXCERPT)
    private val shownLines get() = (plan ushr 32).toInt()
    private fun statusIcon(): Int {
        val index = (plan.toInt() ushr 3) and 3
        return when (index) {
            1 -> R.drawable.message_list_reply
            2 -> R.drawable.message_list_forward
            3 -> R.drawable.message_list_compare_arrows
            else -> 0
        }
    }
    private val surface get() = plan.toInt() and 7
    private fun rowFill(): Int = when (surface) {
        Row.SELECTED_PRIMARY -> colors.primaryContainer
        Row.SELECTED_SURFACE -> colors.surfaceVariant
        Row.ACTIVE_SURFACE -> colors.secondaryContainer
        Row.UNREAD_SURFACE -> colors.surfaceContainerHigh
        else -> Color.TRANSPARENT
    }
    private fun ink(preview: Boolean): Int = when (surface) {
        Row.SELECTED_PRIMARY -> colors.onPrimaryContainer
        Row.ACTIVE_SURFACE -> colors.onSecondaryContainer
        Row.UNREAD_SURFACE -> if (preview) colors.onSurfaceVariant else colors.onSurface
        else -> colors.onSurfaceVariant
    }
    private var foregroundColor = ink(false)
    private var previewColor = ink(true)
    private var dark = context.nativeThemeIsDark()
    private val rowSurface = NativeWindowBackdrop.foreground(rowFill(), dark)

    private var hasBoundContent = true
    private var boundAccountColor = accountColor

    private val header = MessageRowHeader(context)
    // Structural children stay attached to this row for its entire lifetime.
    // The artwork inside avatarFrame can be replaced; never retain it here.
    private val avatarFrame: MessageAvatarFrame
    private val previewLabel: MessageRowText
    private val favourite: ImageView
    private val avatarTarget: View
    private val starTarget: View

    private var gestureInProgress = false
    private var suppressGesture = false
    private var activeKeyCode: Int? = null
    private var activeKeyDownTime = 0L
    private var cancelledKeyCode: Int? = null
    private var cancelledKeyDownTime = 0L

    init {
        layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        isSelected = selectedRow
        isActivated = activeRow
        isFocusable = true
        minimumHeight = dp(48)
        background = RippleDrawable(
            ColorStateList.valueOf((colors.primary and 0x00ffffff) or 0x22000000),
            rowSurface,
            GradientDrawable().apply { setColor(Color.WHITE) },
        )
        setOnClickListener { onClick() }
        setOnLongClickListener { onLongClick(); true }

        // Product density is fixed compact; retain the classic 4dp/16dp padding.
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.TOP
            setPaddingRelative(dp(16), dp(4), dp(16), dp(4))
        }
        addView(row, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        avatarFrame = avatar().apply {
            id = R.id.message_list_avatar_graphic
            visibility = if (showAvatar) VISIBLE else GONE
        }
        row.addView(avatarFrame, LinearLayout.LayoutParams(dp(40), dp(40)).apply { marginEnd = dp(16); topMargin = dp(4) })

        val content = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        row.addView(content, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        content.addView(header, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        header.addView(View(context).apply {
            id = R.id.message_list_account_indicator
            bindIndicator(accountColor)
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(dp(3), dp(12)).apply { marginEnd = dp(4) })
        val status = ImageView(context).apply {
            id = R.id.message_list_status
            bindStatus(reload = statusIcon() != 0)
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        header.addView(status, LinearLayout.LayoutParams(dp(18), dp(20)).apply { marginEnd = dp(2) })

        val firstText = if (senderFirst) state.sender else state.subject
        val firstSize = if (senderFirst) preferences.typography.senderSizeSp else preferences.typography.subjectSizeSp
        header.addView(label(boldWhenUnread(firstText), firstSize, large = true).apply {
            id = R.id.message_list_first_line
            contentDescription = firstLineDescription(firstText)
        }, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(6) })
        header.addView(label(state.threadCount.toString(), preferences.typography.subjectSizeSp, ink = previewColor).apply {
            id = R.id.message_list_thread_count
            visibility = if (showCount) VISIBLE else GONE
            isFocusable = false
        }, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(4) })
        header.addView(ImageView(context).apply {
            id = R.id.message_list_attachment
            setImageResource(R.drawable.message_list_attachment)
            imageTintList = ColorStateList.valueOf(foregroundColor)
            visibility = if (plan.hasRowRole(Row.ATTACHMENT)) VISIBLE else GONE
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(dp(24), dp(24)).apply { marginEnd = dp(4) })
        header.addView(label(boldWhenUnread(state.formattedReceivedAt), preferences.typography.dateSizeSp).apply {
            id = R.id.message_list_date
        }, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))

        val secondLine = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.TOP
        }
        content.addView(secondLine, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        previewLabel = label(previewText(), preferences.typography.previewSizeSp).apply {
            id = R.id.message_list_second_line
            maxLines = shownLines
        }
        secondLine.addView(previewLabel, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = if (showStar) dp(8) else 0
        })
        favourite = ImageView(context).apply {
            id = R.id.message_list_star_image
            bindFavourite(reload = true)
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        secondLine.addView(favourite, LinearLayout.LayoutParams(dp(24), dp(24)).apply { topMargin = dp(4) })

        avatarTarget = actionTarget(
            R.id.message_list_avatar, showAvatar, selectedRow,
            context.getString(if (selectedRow) R.string.swipe_action_deselect else R.string.swipe_action_select),
            onAvatarClick, widthDp = 72, atStart = true,
        )
        starTarget = actionTarget(
            R.id.message_list_star, showStar, filledStar,
            context.getString(if (filledStar) R.string.swipe_action_remove_star else R.string.swipe_action_add_star),
            action = { onFavouriteChange(!filledStar) },
        )

    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        header.narrowRow = MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED &&
            MeasureSpec.getSize(widthMeasureSpec) < dp(header.narrowDp)
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    /** Updates retained controls without replacing the row or its accessible hit targets. */
    internal fun bindProjected(
        state: MessageItemUi,
        preferences: MessageListPreferences,
        @ColorInt accountColor: Int?,
        resolvedColors: NativeSemanticPalette,
        projected: Long,
    ) {
        val previous = this.state
        val previousSenderFirst = senderFirst
        val previousPreviewInk = previewColor
        val previousTypography = this.preferences.typography
        val colorsChanged = colors !== resolvedColors
        val changes = InboxRebind.changed((plan xor projected).toInt(), !hasBoundContent, colorsChanged)
        this.state = state
        this.preferences = preferences
        boundAccountColor = accountColor
        hasBoundContent = true
        plan = projected
        colors = resolvedColors
        foregroundColor = ink(false)
        previewColor = ink(true)
        if (changes and InboxRebind.REPAINT != 0) {
            if (colorsChanged) dark = context.nativeThemeIsDark()
            rowSurface.bind(rowFill(), dark)
            (background as RippleDrawable).setColor(ColorStateList.valueOf((colors.primary and 0x00ffffff) or 0x22000000))
        }
        isSelected = selectedRow
        isActivated = activeRow
        header.indicator.bindIndicator(accountColor)
        header.status.bindStatus(reload = changes and InboxRebind.STATUS != 0)
        val firstText = if (senderFirst) state.sender else state.subject
        val firstSize = if (senderFirst) preferences.typography.senderSizeSp else preferences.typography.subjectSizeSp
        val textRolesChanged = changes and InboxRebind.TITLE != 0
        val previousTitle = if (previousSenderFirst) previous.sender else previous.subject
        val title = header.firstLine
        title.updateStyle(foregroundColor, firstSize)
        if (textRolesChanged || !sameLabel(previousTitle, firstText)) title.text = boldWhenUnread(firstText)
        title.contentDescription = firstLineDescription(firstText)

        val count = header.threadCount
        count.updateStyle(previewColor, preferences.typography.subjectSizeSp)
        if (changes and InboxRebind.COUNT != 0 || previous.threadCount != state.threadCount) count.text = state.threadCount.toString()
        count.visibility = if (showCount) VISIBLE else GONE
        val date = header.receivedAt
        date.updateStyle(foregroundColor, preferences.typography.dateSizeSp)
        if (changes and InboxRebind.DATE != 0 || previous.formattedReceivedAt != state.formattedReceivedAt) {
            date.text = boldWhenUnread(state.formattedReceivedAt)
        }
        header.attachment.apply {
            visibility = if (plan.hasRowRole(Row.ATTACHMENT)) VISIBLE else GONE
            imageTintList = ColorStateList.valueOf(foregroundColor)
        }
        val prefix = if (senderFirst) state.subject else state.sender
        val oldPrefix = if (previousSenderFirst) previous.subject else previous.sender
        previewLabel.apply {
            updateStyle(foregroundColor, preferences.typography.previewSizeSp)
            if (textRolesChanged || previousPreviewInk != previewColor || !sameLabel(oldPrefix, prefix) ||
                previous.excerpt != state.excerpt || changes and InboxRebind.SUFFIX != 0 ||
                previousTypography != preferences.typography) text = previewText()
            if (maxLines != shownLines) maxLines = shownLines
            val params = layoutParams as LinearLayout.LayoutParams
            val margin = if (showStar) dp(8) else 0
            if (params.marginEnd != margin) { params.marginEnd = margin; layoutParams = params }
        }
        favourite.bindFavourite(reload = changes and InboxRebind.STAR != 0)
        avatarTarget.bindAction(showAvatar, selectedRow,
            context.getString(if (selectedRow) R.string.swipe_action_deselect else R.string.swipe_action_select))
        starTarget.bindAction(showStar, filledStar,
            context.getString(if (filledStar) R.string.swipe_action_remove_star else R.string.swipe_action_add_star))
        updateAvatar()
    }

    // The normal holder snapshots styled sender names, while the public preview may supply a mutable span.
    private fun sameLabel(previous: CharSequence, next: CharSequence): Boolean =
        (next is String || next is SpannedString) && previous == next

    private fun View.bindIndicator(color: Int?) {
        visibility = if (color != null) VISIBLE else GONE
        setBackgroundColor(color ?: Color.TRANSPARENT)
    }

    private fun ImageView.bindStatus(reload: Boolean) {
        val icon = statusIcon()
        visibility = if (icon == 0) GONE else VISIBLE
        if (reload) setImageResource(icon)
        imageTintList = ColorStateList.valueOf(foregroundColor)
    }

    private fun ImageView.bindFavourite(reload: Boolean) {
        if (reload) setImageResource(if (filledStar) R.drawable.message_list_star_filled else R.drawable.message_list_star)
        imageTintList = ColorStateList.valueOf(if (filledStar) 0xfff4c430.toInt() else foregroundColor)
        isSelected = filledStar
        visibility = if (showStar) VISIBLE else GONE
    }

    private fun View.bindAction(shown: Boolean, selected: Boolean, description: CharSequence, initial: Boolean = false) {
        visibility = if (shown) VISIBLE else GONE
        isSelected = selected
        if (initial) isFocusable = true
        contentDescription = description
    }

    private fun bindAvatarSurface(frame: MessageAvatarFrame): Boolean {
        val paint = InboxRebind.avatar(selectedRow, showAvatar, state.avatar is Avatar.ImageRequest)
        val tint = state.contactColor ?: colors.primary
        val fill = when (paint and 6) {
            2 -> colors.secondaryContainer
            4 -> Color.TRANSPARENT
            else -> (tint and 0x00ffffff) or 0x26000000
        }
        frame.bindSurface(dark, fill, tint, stroke = if (paint and 8 != 0) dp(1) else 0)
        return paint and 1 != 0
    }

    private fun updateAvatar() {
        val frame = avatarFrame
        frame.visibility = if (showAvatar) VISIBLE else GONE
        frame.isSelected = selectedRow
        val showArtwork = bindAvatarSurface(frame)
        frame.findViewById<ImageView>(R.id.message_list_selected).apply {
            visibility = if (selectedRow) VISIBLE else GONE
            imageTintList = ColorStateList.valueOf(colors.onSecondaryContainer)
        }
        val old = frame.getChildAt(0)
        if (!showArtwork) {
            (old as? MessageAvatarImage)?.bind(null)
            old.visibility = GONE
            return
        }
        val replacement = avatarArtwork(old)
        if (replacement !== old) {
            (old as? MessageAvatarImage)?.bind(null)
            frame.removeViewAt(0)
            frame.addView(replacement, 0, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        }
        replacement.id = R.id.message_list_avatar_image
        replacement.visibility = VISIBLE
        replacement.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        refreshBoundPalette()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        refreshBoundPalette()
        if (hasBoundContent) previewLabel.text = previewText()
    }

    private fun refreshBoundPalette() {
        if (!hasBoundContent) return
        val next = resolveColors(context)
        if (colors == next) return
        val nextPlan = projection.refreshSelectionPalette(next.surfaceVariant == next.surfaceContainerHigh)
        bindProjected(state, preferences, boundAccountColor, next, nextPlan)
    }

    /** Cancel input before changing message identity, never for same-message state updates. */
    fun cancelBindingInput() {
        if (gestureInProgress) {
            val now = SystemClock.uptimeMillis()
            val cancel = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, 0f, 0f, 0)
            try { super.dispatchTouchEvent(cancel) } finally { cancel.recycle() }
            suppressGesture = true
        }
        activeKeyCode?.let {
            cancelledKeyCode = it
            cancelledKeyDownTime = activeKeyDownTime
            activeKeyCode = null
        }
        cancelPendingInputEvents()
        cancelLongPress()
        clearPressed(this)
    }

    private fun clearPressed(view: View) {
        view.isPressed = false
        view.cancelLongPress()
        view.jumpDrawablesToCurrentState()
        if (view is ViewGroup) for (index in 0 until view.childCount) clearPressed(view.getChildAt(index))
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            suppressGesture = false
            gestureInProgress = true
        }
        val terminal = event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL
        if (suppressGesture) {
            if (terminal) gestureInProgress = false
            return true
        }
        val handled = super.dispatchTouchEvent(event)
        if (terminal) gestureInProgress = false
        return handled
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val freshDown = event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0
        val cancelled = event.keyCode == cancelledKeyCode && event.downTime == cancelledKeyDownTime
        if (cancelled && !freshDown) {
            if (event.action == KeyEvent.ACTION_UP) cancelledKeyCode = null
            return true
        }
        if (freshDown && event.keyCode == cancelledKeyCode) cancelledKeyCode = null
        val handled = super.dispatchKeyEvent(event)
        if (handled && freshDown && isActivationKey(event.keyCode)) {
            activeKeyCode = event.keyCode
            activeKeyDownTime = event.downTime
        } else if (event.action == KeyEvent.ACTION_UP && event.keyCode == activeKeyCode) {
            activeKeyCode = null
        }
        return handled
    }

    private fun isActivationKey(code: Int): Boolean = when (code) {
        KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_NUMPAD_ENTER,
        KeyEvent.KEYCODE_SPACE, KeyEvent.KEYCODE_BUTTON_A -> true
        else -> false
    }

    /** Keep structural views for reuse but release images, pending actions and displayed content. */
    fun unbind() {
        // Stop lifecycle refresh before cancellation callbacks can run on this recycled row.
        hasBoundContent = false
        boundAccountColor = null
        cancelBindingInput()
        (avatarFrame.findViewById<View>(R.id.message_list_avatar_image) as? MessageAvatarImage)?.bind(null)
        header.firstLine.clearLabel()
        previewLabel.clearLabel()
        header.receivedAt.clearLabel()
        header.threadCount.clearLabel()
        state = state.copy(subject = "", excerpt = "",
            formattedReceivedAt = "", sender = "", avatar = null)
    }

    private fun label(value: CharSequence, sizeSp: Float?, large: Boolean = false, ink: Int = foregroundColor): MessageRowText =
        MessageRowText(context, colors, ink, sizeSp, large).apply {
            text = value
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }

    private fun firstLineDescription(title: CharSequence): String? =
        if (unread) context.getString(R.string.message_list_content_description_unread_prefix, title) else null

    private fun boldWhenUnread(value: CharSequence): CharSequence {
        if (!unread || value.isEmpty()) return value
        return SpannableString(value).apply {
            setSpan(StyleSpan(Typeface.BOLD), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }

    private fun previewText(): CharSequence {
        val beforePreview = if (senderFirst) state.subject else state.sender
        val prefixSize = if (senderFirst) preferences.typography.subjectSizeSp else preferences.typography.senderSizeSp
        return SpannableStringBuilder(boldWhenUnread(beforePreview)).apply {
            if (prefixSize != null) {
                val pixels = inboxRowTextMetrics(context, prefixSize, prefixSize).fontSizePx
                setSpan(AbsoluteSizeSpan(pixels.roundToInt()), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            val prefixLength = length
            if (appendExcerpt) append(" – ").append(state.excerpt)
            if (length > prefixLength) {
                setSpan(ForegroundColorSpan(previewColor), prefixLength, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
    }

    private fun avatar(): MessageAvatarFrame = MessageAvatarFrame(context, dark).apply {
        isSelected = selectedRow
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        // A GONE photo still attaches; do not start its decoder while selection hides the artwork.
        val image = if (bindAvatarSurface(this)) avatarArtwork(null) else View(context)
        image.id = R.id.message_list_avatar_image
        image.visibility = if (selectedRow) GONE else VISIBLE
        image.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        addView(image, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(ImageView(context).apply {
            id = R.id.message_list_selected
            visibility = if (selectedRow) VISIBLE else GONE
            setImageResource(R.drawable.message_list_check)
            imageTintList = ColorStateList.valueOf(colors.onSecondaryContainer)
            setPadding(dp(4), dp(4), dp(4), dp(4))
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    private fun avatarArtwork(old: View?): View = when (val avatar = state.avatar) {
        is Avatar.ImageRequest -> (old as? MessageAvatarImage)?.apply { bind(avatar, dark) }
            ?: MessageAvatarImage(context, avatar, dark)
        is Avatar.Monogram -> (old as? MessageRowText ?: label(avatar.value, null, large = true)).apply {
            updateStyle(foregroundColor, null)
            if (text != avatar.value) text = avatar.value
            gravity = Gravity.CENTER
        }
        is Avatar.Icon -> ((old as? ImageView)?.takeUnless { it is MessageAvatarImage } ?: ImageView(context)).apply {
            setImageResource(avatar.drawableRes)
            imageTintList = ColorStateList.valueOf(foregroundColor)
        }
        else -> old?.takeIf { it.javaClass == View::class.java } ?: View(context)
    }

    private fun actionTarget(
        viewId: Int,
        shown: Boolean,
        selected: Boolean,
        description: CharSequence,
        action: () -> Unit,
        widthDp: Int = 48,
        atStart: Boolean = false,
    ): View = View(context).apply {
        id = viewId
        bindAction(shown, selected, description, initial = true)
        setOnClickListener { action() }
        this@NativeMessageItemView.addView(
            this, FrameLayout.LayoutParams(
                dp(widthDp), LayoutParams.MATCH_PARENT, Gravity.TOP or (if (atStart) Gravity.START else Gravity.END),
            ),
        )
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).roundToInt()
}

/**
 * Applies the source BodyLarge/BodyMedium metrics before an optional configured font size.
 * Extra natural leading survives custom sizes, as it did with TextView.setTextSize().
 */
private class MessageRowText(
    context: Context,
    colors: NativeSemanticPalette,
    private var ink: Int,
    private var configuredSizeSp: Float?,
    private val large: Boolean,
) : NativeText(
    context,
    ControlPalette(
        colors.surfaceVariant, colors.surfaceContainerHigh, colors.onSurface, colors.onSurfaceVariant,
        colors.primaryContainer, colors.onPrimaryContainer, colors.secondaryContainer, colors.onSurfaceVariant,
    ),
    NativeTextStyle(
        sizeSp = if (large) 16f else 14f,
        includeFontPadding = true,
        letterSpacing = if (large) 0.03125f else 0.01785714f,
    ),
    NativeTextRole.CONTENT,
    initializeOwnInk = false,
) {
    init {
        setTextColor(ink)
        applyConfiguredSize()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        applyConfiguredSize()
    }

    fun clearLabel() {
        text = ""
        contentDescription = null
    }

    fun updateStyle(ink: Int, configuredSizeSp: Float?) {
        if (this.ink != ink) {
            this.ink = ink
            animateTextColor(ink)
        }
        if (this.configuredSizeSp != configuredSizeSp) {
            this.configuredSizeSp = configuredSizeSp
            applyConfiguredSize()
        }
    }

    private fun applyConfiguredSize() {
        val base = inboxRowTextMetrics(context, if (large) 16f else 14f, if (large) 24f else 20f)
        setTextSize(TypedValue.COMPLEX_UNIT_PX, base.fontSizePx)
        val extra = ceil(base.lineHeightPx).toInt() - paint.getFontMetricsInt(null)
        val size = configuredSizeSp
        if (size == null) {
            setLineSpacing(extra.toFloat(), 1f)
        } else {
            setTextSize(TypedValue.COMPLEX_UNIT_PX, inboxRowTextMetrics(context, size, size).fontSizePx)
            setLineSpacing(extra.coerceAtLeast(0).toFloat(), 1f)
        }
    }
}

/**
 * Keeps the thread count beside the measured title; attachment and date stay at the logical end.
 * Narrow rows with a truncated first line place the metadata below it. Both lines follow RTL.
 */
private class MessageRowHeader(context: Context) : ViewGroup(context) {
    private companion object {
        val HEADER_PARTS = intArrayOf(0, 1, 3, 4)
    }

    val indicator: View get() = getChildAt(0)
    val status get() = getChildAt(1) as ImageView
    val firstLine get() = getChildAt(2) as MessageRowText
    val threadCount get() = getChildAt(3) as MessageRowText
    val attachment get() = getChildAt(4) as ImageView
    val receivedAt get() = getChildAt(5) as MessageRowText

    val narrowDp = 320
    private val minimumTitleEm = 8

    private fun stackTitle(title: MessageRowText, room: Int): Boolean {
        if (!narrowRow || room >= title.textSize * minimumTitleEm || title.text.isEmpty()) return false
        return Layout.getDesiredWidth(title.text, title.paint) +
            title.compoundPaddingLeft + title.compoundPaddingRight > room
    }

    var narrowRow = false
    private var stacked = false
    private var metadataTop = 0
    private var metadataBaseline = 0
    private var textBaseline = 0

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val available = (MeasureSpec.getSize(widthMeasureSpec) - paddingStart - paddingEnd).coerceAtLeast(0)
        var remaining = available
        // Account marker, status, thread count and attachment have stable positions.
        for (index in HEADER_PARTS) {
            measurePart(getChildAt(index), remaining, heightMeasureSpec)
            remaining = (remaining - outerWidth(getChildAt(index))).coerceAtLeast(0)
        }
        measurePart(getChildAt(5), remaining, heightMeasureSpec)
        remaining = (remaining - outerWidth(getChildAt(5))).coerceAtLeast(0)

        val title = getChildAt(2) as MessageRowText
        val date = getChildAt(5) as MessageRowText
        val titleRoom = (remaining - (title.layoutParams as MarginLayoutParams).marginEnd).coerceAtLeast(0)
        stacked = stackTitle(title, titleRoom)
        val dateLines = if (stacked) Int.MAX_VALUE else 1
        val dateLinesChanged = date.maxLines != dateLines
        if (dateLinesChanged) date.maxLines = dateLines
        if (stacked) {
            measurePart(title, available - outerWidth(getChildAt(0)) - outerWidth(getChildAt(1)), heightMeasureSpec)
            measurePart(date, available - outerWidth(getChildAt(3)) - outerWidth(getChildAt(4)), heightMeasureSpec)
            val firstHeight = measureLine(0..2, paddingTop)
            metadataTop = paddingTop + firstHeight
            val metadataHeight = measureLine(3..5, metadataTop)
            setMeasuredDimension(
                resolveSize(available + paddingStart + paddingEnd, widthMeasureSpec),
                resolveSize(metadataTop + metadataHeight + paddingBottom, heightMeasureSpec),
            )
            return
        }
        // A recycled header may move from a narrow window back to its original single line.
        if (dateLinesChanged) {
            measurePart(date, available - outerWidth(getChildAt(0)) - outerWidth(getChildAt(1)) -
                outerWidth(getChildAt(3)) - outerWidth(getChildAt(4)), heightMeasureSpec)
        }

        measurePart(title, remaining, heightMeasureSpec)
        val contentHeight = measureLine(0 until childCount, paddingTop)
        var desiredWidth = paddingStart + paddingEnd
        for (index in 0 until childCount) desiredWidth += outerWidth(getChildAt(index))
        setMeasuredDimension(
            resolveSize(desiredWidth, widthMeasureSpec),
            resolveSize(contentHeight + paddingTop + paddingBottom, heightMeasureSpec),
        )
    }

    private fun measureLine(indices: IntRange, top: Int): Int {
        var ascent = 0
        var descent = 0
        var tallest = 0
        for (index in indices) {
            val child = getChildAt(index)
            if (child.visibility == GONE) continue
            tallest = maxOf(tallest, child.measuredHeight)
            if (child.baseline >= 0) {
                ascent = maxOf(ascent, child.baseline)
                descent = maxOf(descent, child.measuredHeight - child.baseline)
            }
        }
        if (indices.first == 0) textBaseline = top + ascent else metadataBaseline = top + ascent
        return maxOf(tallest, ascent + descent)
    }

    private fun measurePart(child: View, available: Int, heightMeasureSpec: Int) {
        if (child.visibility == GONE) return
        val params = child.layoutParams as MarginLayoutParams
        val width = (available - params.marginStart - params.marginEnd).coerceAtLeast(0)
        val exactWidth = params.width.takeIf { it > 0 }
        child.measure(
            MeasureSpec.makeMeasureSpec(
                exactWidth?.coerceAtMost(width) ?: width,
                if (exactWidth == null) MeasureSpec.AT_MOST else MeasureSpec.EXACTLY,
            ),
            getChildMeasureSpec(heightMeasureSpec, paddingTop + paddingBottom, params.height),
        )
    }

    private fun outerWidth(child: View): Int {
        if (child.visibility == GONE) return 0
        val params = child.layoutParams as MarginLayoutParams
        return params.marginStart + child.measuredWidth + params.marginEnd
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        var leading = paddingStart
        for (index in 0..(if (stacked) 2 else 3)) {
            val child = getChildAt(index)
            place(child, leading)
            leading += outerWidth(child)
        }
        if (stacked) place(getChildAt(3), paddingStart, metadataBaseline, metadataTop)
        var trailing = width - paddingEnd
        for (index in 5 downTo 4) {
            val child = getChildAt(index)
            trailing -= outerWidth(child)
            if (stacked) place(child, trailing, metadataBaseline, metadataTop) else place(child, trailing)
        }
    }

    private fun place(child: View, logicalStart: Int, baseline: Int = textBaseline, lineTop: Int = paddingTop) {
        if (child.visibility == GONE) return
        val params = child.layoutParams as MarginLayoutParams
        val start = logicalStart + params.marginStart
        val x = if (layoutDirection == LAYOUT_DIRECTION_RTL) width - start - child.measuredWidth else start
        val title = getChildAt(2)
        val titleTop = textBaseline - title.baseline
        val y = when {
            child.baseline >= 0 -> baseline - child.baseline
            child.id == R.id.message_list_attachment -> lineTop
            else -> titleTop + (title.measuredHeight - child.measuredHeight) / 2
        }
        child.layout(x, y, x + child.measuredWidth, y + child.measuredHeight)
    }
}

/** Keep the native circle and stroke while sharing the window's current foreground grain. */
private class MessageAvatarFrame(context: Context, dark: Boolean) : ContactAvatarClip(context) {
    private val fill = NativeWindowBackdrop.foreground(Color.TRANSPARENT, dark)
    private val border = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(Color.TRANSPARENT)
    }

    init {
        background = LayerDrawable(arrayOf(fill, border))
    }

    fun bindSurface(dark: Boolean, color: Int, tint: Int, stroke: Int) {
        fill.bind(color, dark)
        border.setStroke(stroke, tint)
    }
}

/** A recycled row must not keep an obsolete contact-image request alive. */
// Glide image target; requests, cropping and recycling are explicitly controlled.
@SuppressLint("AppCompatCustomView")
private class MessageAvatarImage(
    context: Context,
    private var model: Avatar.ImageRequest?,
    private var dark: Boolean,
) : ImageView(context) {
    private var requests: RequestManager? = null
    private val target = DrawableImageViewTarget(this)
    private var activeTarget: Target<*> = target
    init { scaleType = ScaleType.CENTER_CROP }

    fun bind(model: Avatar.ImageRequest?, dark: Boolean = this.dark) {
        val request = activeTarget.request
        val samePaint = model?.style == null || this.dark == dark
        if (this.model == model && samePaint && (model == null || !isAttachedToWindow ||
                request?.isRunning == true || request?.isComplete == true)) return
        requests?.clear(activeTarget)
        requests = null
        setImageDrawable(null)
        this.model = model
        this.dark = dark
        if (isAttachedToWindow) load()
    }

    private fun load() {
        val value = model ?: return
        requests = Glide.with(this).also { manager ->
            val style = value.style
            activeTarget = if (style == null) {
                manager.load(value.model).diskCacheStrategy(DiskCacheStrategy.NONE).dontAnimate().circleCrop().into(target)
            } else {
                style.load(manager, value.model, dark, this)
            }
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        load()
    }

    override fun onDetachedFromWindow() {
        requests?.clear(activeTarget)
        requests = null
        super.onDetachedFromWindow()
    }
}
