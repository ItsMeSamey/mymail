package app.smallthings.email.feature.mail.message.list.ui.component.organism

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
import android.text.TextUtils
import android.text.style.AbsoluteSizeSpan
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.os.SystemClock
import smallthingz.ui.unit.Density
import smallthingz.ui.unit.sp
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
import app.smallthings.email.core.ui.theme.api.nativeColorScheme
import smallthingz.ui.components.NativeColorScheme
import app.smallthings.email.feature.mail.message.list.preferences.MessageListPreferences
import app.smallthings.email.feature.mail.message.list.ui.component.config.MessageItemAccountIndicator
import app.smallthings.email.feature.mail.message.list.ui.state.Avatar
import app.smallthings.email.feature.mail.message.list.ui.state.MessageItemUi
import smallthingz.ui.components.NativeForeground
import smallthingz.ui.components.NativeRoundedClipLayout
import smallthingz.ui.components.NativeText
import smallthingz.ui.components.NativeTextStyle
import smallthingz.ui.controls.ControlPalette
import kotlin.math.roundToInt

/** Native controls retaining the classic two-line compact mail-row contract. */
class NativeMessageItemView(
    context: Context,
    private var state: MessageItemUi,
    private var preferences: MessageListPreferences,
    accountIndicator: MessageItemAccountIndicator?,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onAvatarClick: () -> Unit,
    onFavouriteChange: (Boolean) -> Unit,
    firstLineContentDescription: CharSequence? = null,
    private val resolveColors: (Context) -> NativeColorScheme = Context::nativeColorScheme,
) : FrameLayout(context) {
    private var unread = state.state != MessageItemUi.State.Read
    private var colors = resolveColors(context)
    // Keep the existing selection surface when the palette separates it from the read tint.
    private val selectionUsesPrimaryContainer: Boolean
        get() = colors.surfaceVariant == colors.surfaceContainerHigh

    private val selectionInk: Int
        get() = if (selectionUsesPrimaryContainer) colors.onPrimaryContainer else colors.onSurfaceVariant

    private fun rowFill(): Int = when {
        state.selected -> if (selectionUsesPrimaryContainer) colors.primaryContainer else colors.surfaceVariant
        state.active -> colors.secondaryContainer
        !unread && preferences.colorizeBackgroundWhenRead -> colors.surfaceContainerHigh
        else -> Color.TRANSPARENT
    }

    private var foregroundColor = when {
        state.selected -> selectionInk
        state.active -> colors.onSecondaryContainer
        !unread -> colors.onSurfaceVariant
        else -> colors.onSurface
    }
    private var previewColor = when {
        state.selected -> selectionInk
        state.active -> colors.onSecondaryContainer
        else -> colors.onSurfaceVariant
    }
    private var palette = colors.pageControls.copy(content = foregroundColor, muted = previewColor)
    private val rowSurface = NativeForeground.foregroundBackground(palette, rowFill())

    private var hasBoundContent = true
    private var boundAccountIndicator = accountIndicator
    private var boundFirstLineDescription = firstLineContentDescription

    private val header = MessageRowHeader(context)

    private var gestureInProgress = false
    private var suppressGesture = false
    private var activeKeyCode: Int? = null
    private var activeKeyDownTime = 0L
    private var cancelledKeyCode: Int? = null
    private var cancelledKeyDownTime = 0L

    init {
        layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        isSelected = state.selected
        isActivated = state.active
        isFocusable = true
        minimumHeight = dp(48)
        background = RippleDrawable(
            ColorStateList.valueOf((palette.accent and 0x00ffffff) or 0x22000000),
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
        val avatar = avatar().apply {
            id = R.id.message_list_avatar_graphic
            visibility = if (preferences.showMessageAvatar) VISIBLE else GONE
        }
        row.addView(avatar, LinearLayout.LayoutParams(dp(40), dp(40)).apply { marginEnd = dp(16); topMargin = dp(4) })

        val content = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        row.addView(content, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        content.addView(header, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        header.addView(View(context).apply {
            id = R.id.message_list_account_indicator
            visibility = if (accountIndicator == null) GONE else VISIBLE
            setBackgroundColor(accountIndicator?.color ?: Color.TRANSPARENT)
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(dp(3), dp(12)).apply { marginEnd = dp(4) })
        val status = ImageView(context).apply {
            id = R.id.message_list_status
            val icon = when {
                state.answered && state.forwarded -> R.drawable.message_list_compare_arrows
                state.answered -> R.drawable.message_list_reply
                state.forwarded -> R.drawable.message_list_forward
                else -> null
            }
            visibility = if (icon == null) GONE else VISIBLE
            icon?.let(::setImageResource)
            imageTintList = ColorStateList.valueOf(foregroundColor)
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        header.addView(status, LinearLayout.LayoutParams(dp(18), dp(20)).apply { marginEnd = dp(2) })

        val firstText = if (preferences.senderAboveSubject) state.senders.displayName else state.subject
        val firstSize = if (preferences.senderAboveSubject) preferences.typography.senderSizeSp else preferences.typography.subjectSizeSp
        header.addView(label(boldWhenUnread(firstText), firstSize, large = true).apply {
            id = R.id.message_list_first_line
            contentDescription = firstLineContentDescription
        }, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(6) })
        header.addView(label(state.threadCount.toString(), preferences.typography.subjectSizeSp).apply {
            id = R.id.message_list_thread_count
            setTextColor(previewColor)
            visibility = if (preferences.groupConversations && state.threadCount > 1) VISIBLE else GONE
            isFocusable = false
        }, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(4) })
        header.addView(ImageView(context).apply {
            id = R.id.message_list_attachment
            setImageResource(R.drawable.message_list_attachment)
            imageTintList = ColorStateList.valueOf(foregroundColor)
            visibility = if (state.hasAttachments) VISIBLE else GONE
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
        secondLine.addView(label(previewText(), preferences.typography.previewSizeSp).apply {
            id = R.id.message_list_second_line
            maxLines = preferences.excerptLines.coerceAtLeast(1)
        }, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = if (preferences.showFavouriteButton) dp(8) else 0
        })
        val favourite = ImageView(context).apply {
            id = R.id.message_list_star_image
            setImageResource(if (state.starred) R.drawable.message_list_star_filled else R.drawable.message_list_star)
            imageTintList = ColorStateList.valueOf(if (state.starred) 0xfff4c430.toInt() else foregroundColor)
            isSelected = state.starred
            visibility = if (preferences.showFavouriteButton) VISIBLE else GONE
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        secondLine.addView(favourite, LinearLayout.LayoutParams(dp(24), dp(24)).apply { topMargin = dp(4) })

        actionTarget(
            R.id.message_list_avatar, preferences.showMessageAvatar, state.selected,
            context.getString(if (state.selected) R.string.swipe_action_deselect else R.string.swipe_action_select),
            onAvatarClick, widthDp = 72, atStart = true,
        )
        actionTarget(
            R.id.message_list_star, preferences.showFavouriteButton, state.starred,
            context.getString(if (state.starred) R.string.swipe_action_remove_star else R.string.swipe_action_add_star),
            action = { onFavouriteChange(!state.starred) },
        )

    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        header.narrowRow = MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED &&
            MeasureSpec.getSize(widthMeasureSpec) < dp(320)
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    /** Updates retained controls without replacing the row or its accessible hit targets. */
    fun bind(
        state: MessageItemUi,
        preferences: MessageListPreferences,
        accountIndicator: MessageItemAccountIndicator?,
        firstLineContentDescription: CharSequence?,
    ) {
        this.state = state
        this.preferences = preferences
        boundAccountIndicator = accountIndicator
        boundFirstLineDescription = firstLineContentDescription
        hasBoundContent = true
        unread = state.state != MessageItemUi.State.Read
        colors = resolveColors(context)
        foregroundColor = when {
            state.selected -> selectionInk
            state.active -> colors.onSecondaryContainer
            !unread -> colors.onSurfaceVariant
            else -> colors.onSurface
        }
        previewColor = when {
            state.selected -> selectionInk
            state.active -> colors.onSecondaryContainer
            else -> colors.onSurfaceVariant
        }
        palette = colors.pageControls.copy(content = foregroundColor, muted = previewColor)
        isSelected = state.selected
        isActivated = state.active
        NativeForeground.bindForegroundBackground(rowSurface, palette, rowFill())
        (background as RippleDrawable).setColor(ColorStateList.valueOf((palette.accent and 0x00ffffff) or 0x22000000))
        findViewById<View>(R.id.message_list_account_indicator).apply {
            visibility = if (accountIndicator == null) GONE else VISIBLE
            setBackgroundColor(accountIndicator?.color ?: Color.TRANSPARENT)
        }
        findViewById<ImageView>(R.id.message_list_status).apply {
            val icon = when {
                state.answered && state.forwarded -> R.drawable.message_list_compare_arrows
                state.answered -> R.drawable.message_list_reply
                state.forwarded -> R.drawable.message_list_forward
                else -> null
            }
            visibility = if (icon == null) GONE else VISIBLE
            if (icon == null) setImageDrawable(null) else setImageResource(icon)
            imageTintList = ColorStateList.valueOf(foregroundColor)
        }
        val firstText = if (preferences.senderAboveSubject) state.senders.displayName else state.subject
        val firstSize = if (preferences.senderAboveSubject) preferences.typography.senderSizeSp else preferences.typography.subjectSizeSp
        updateLabel(R.id.message_list_first_line, boldWhenUnread(firstText), firstSize).contentDescription = firstLineContentDescription
        updateLabel(
            R.id.message_list_thread_count, state.threadCount.toString(),
            preferences.typography.subjectSizeSp, palette.copy(content = previewColor),
        ).visibility = if (preferences.groupConversations && state.threadCount > 1) VISIBLE else GONE
        updateLabel(R.id.message_list_date, boldWhenUnread(state.formattedReceivedAt), preferences.typography.dateSizeSp)
        findViewById<ImageView>(R.id.message_list_attachment).apply {
            visibility = if (state.hasAttachments) VISIBLE else GONE
            imageTintList = ColorStateList.valueOf(foregroundColor)
        }
        updateLabel(R.id.message_list_second_line, previewText(), preferences.typography.previewSizeSp).apply {
            maxLines = preferences.excerptLines.coerceAtLeast(1)
            val params = layoutParams as LinearLayout.LayoutParams
            val margin = if (preferences.showFavouriteButton) dp(8) else 0
            if (params.marginEnd != margin) { params.marginEnd = margin; layoutParams = params }
        }
        findViewById<ImageView>(R.id.message_list_star_image).apply {
            setImageResource(if (state.starred) R.drawable.message_list_star_filled else R.drawable.message_list_star)
            imageTintList = ColorStateList.valueOf(if (state.starred) 0xfff4c430.toInt() else foregroundColor)
            isSelected = state.starred
            visibility = if (preferences.showFavouriteButton) VISIBLE else GONE
        }
        updateAction(R.id.message_list_avatar, preferences.showMessageAvatar, state.selected,
            context.getString(if (state.selected) R.string.swipe_action_deselect else R.string.swipe_action_select))
        updateAction(R.id.message_list_star, preferences.showFavouriteButton, state.starred,
            context.getString(if (state.starred) R.string.swipe_action_remove_star else R.string.swipe_action_add_star))
        updateAvatar()
    }

    private fun updateLabel(id: Int, value: CharSequence, size: Float?, colors: ControlPalette = palette): MessageRowText =
        findViewById<MessageRowText>(id).apply {
            updateStyle(colors, size)
            text = value
        }

    private fun updateAction(id: Int, shown: Boolean, selected: Boolean, description: CharSequence) {
        findViewById<View>(id).apply {
            visibility = if (shown) VISIBLE else GONE
            isSelected = selected
            contentDescription = description
        }
    }

    private fun avatarRequest(): Avatar.ImageRequest? = when (val avatar = state.senders.avatar) {
        is Avatar.Image -> Avatar.ImageRequest(avatar.url)
        is Avatar.ImageRequest -> avatar
        else -> null
    }

    private fun bindAvatarSurface(frame: MessageAvatarFrame) {
        val tint = state.senders.color ?: palette.accent
        val imageRequest = state.senders.avatar is Avatar.ImageRequest
        val fill = when {
            state.selected -> colors.secondaryContainer
            imageRequest -> Color.TRANSPARENT
            else -> (tint and 0x00ffffff) or 0x26000000
        }
        frame.bindSurface(colors.pageControls, fill, tint, stroke = if (!state.selected && !imageRequest) dp(1) else 0)
    }

    private fun updateAvatar() {
        val frame = findViewById<MessageAvatarFrame>(R.id.message_list_avatar_graphic)
        frame.visibility = if (preferences.showMessageAvatar) VISIBLE else GONE
        frame.isSelected = state.selected
        bindAvatarSurface(frame)
        frame.findViewById<ImageView>(R.id.message_list_selected).apply {
            visibility = if (state.selected) VISIBLE else GONE
            imageTintList = ColorStateList.valueOf(colors.onSecondaryContainer)
        }
        val old = frame.getChildAt(0)
        if (state.selected || !preferences.showMessageAvatar) {
            (old as? MessageAvatarImage)?.bind(null)
            old.visibility = GONE
            return
        }
        val avatar = state.senders.avatar
        val replacement = when (avatar) {
            is Avatar.Image, is Avatar.ImageRequest ->
                (old as? MessageAvatarImage ?: MessageAvatarImage(context, null, colors.pageControls)).apply {
                    bind(avatarRequest(), colors.pageControls)
                }
            is Avatar.Monogram -> (old as? MessageRowText ?: label("", null, large = true) as MessageRowText).apply {
                updateStyle(palette, null)
                text = avatar.value
                gravity = Gravity.CENTER
            }
            is Avatar.Icon -> (old.takeIf { it is ImageView && it !is MessageAvatarImage } as? ImageView ?: ImageView(context)).apply {
                setImageResource(avatar.drawableRes)
                imageTintList = ColorStateList.valueOf(foregroundColor)
            }
            else -> old.takeIf { it.javaClass == View::class.java } ?: View(context)
        }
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
    }

    private fun refreshBoundPalette() {
        if (!hasBoundContent || colors == resolveColors(context)) return
        // Avoid a second content bind on normal RecyclerView attachment when the palette is unchanged.
        bind(state, preferences, boundAccountIndicator, boundFirstLineDescription)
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
        boundAccountIndicator = null
        boundFirstLineDescription = null
        cancelBindingInput()
        (findViewById<View>(R.id.message_list_avatar_image) as? MessageAvatarImage)?.bind(null)
        for (id in intArrayOf(R.id.message_list_first_line, R.id.message_list_second_line,
            R.id.message_list_date, R.id.message_list_thread_count)) {
            findViewById<NativeText>(id).apply { text = ""; contentDescription = null }
        }
        state = state.copy(id = "", messageReference = "", subject = "", excerpt = "",
            formattedReceivedAt = "", senders = state.senders.copy(displayName = "", avatar = null))
    }

    private fun label(value: CharSequence, sizeSp: Float?, large: Boolean = false): NativeText =
        MessageRowText(context, palette, sizeSp, large).apply {
            text = value
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }

    private fun boldWhenUnread(value: CharSequence): CharSequence {
        if (!unread || value.isEmpty()) return value
        return SpannableString(value).apply {
            setSpan(StyleSpan(Typeface.BOLD), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }

    private fun previewText(): CharSequence {
        val beforePreview = if (preferences.senderAboveSubject) state.subject else state.senders.displayName
        val prefixSize = if (preferences.senderAboveSubject) preferences.typography.subjectSizeSp else preferences.typography.senderSizeSp
        return SpannableStringBuilder(boldWhenUnread(beforePreview)).apply {
            if (prefixSize != null) {
                val pixels = with(Density(context)) { prefixSize.sp.toPx() }
                setSpan(AbsoluteSizeSpan(pixels.roundToInt()), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            val prefixLength = length
            if (preferences.excerptLines > 0 && state.excerpt.isNotEmpty()) append(" – ").append(state.excerpt)
            if (length > prefixLength) {
                setSpan(ForegroundColorSpan(previewColor), prefixLength, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
    }

    private fun avatar(): View = MessageAvatarFrame(context, colors.pageControls).apply {
        isSelected = state.selected
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        bindAvatarSurface(this)
        // A GONE photo still attaches; do not start its decoder while selection hides the artwork.
        val image = if (state.selected || !preferences.showMessageAvatar) View(context) else when (val avatar = state.senders.avatar) {
            is Avatar.Monogram -> label(avatar.value, null, large = true).apply { gravity = Gravity.CENTER }
            is Avatar.Image, is Avatar.ImageRequest -> MessageAvatarImage(context, avatarRequest(), colors.pageControls)
            is Avatar.Icon -> ImageView(context).apply {
                setImageResource(avatar.drawableRes)
                imageTintList = ColorStateList.valueOf(foregroundColor)
            }
            else -> View(context)
        }
        image.id = R.id.message_list_avatar_image
        image.visibility = if (state.selected) GONE else VISIBLE
        image.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        addView(image, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(ImageView(context).apply {
            id = R.id.message_list_selected
            visibility = if (state.selected) VISIBLE else GONE
            setImageResource(R.drawable.message_list_check)
            imageTintList = ColorStateList.valueOf(colors.onSecondaryContainer)
            setPadding(dp(4), dp(4), dp(4), dp(4))
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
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
        visibility = if (shown) VISIBLE else GONE
        isSelected = selected
        isFocusable = true
        contentDescription = description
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
    palette: ControlPalette,
    private var configuredSizeSp: Float?,
    private val large: Boolean,
) : NativeText(context, palette, rowTextStyle(large)) {
    init {
        applyConfiguredSize()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        applyConfiguredSize()
    }

    fun updateStyle(palette: ControlPalette, configuredSizeSp: Float?) {
        applyPalette(palette)
        if (this.configuredSizeSp != configuredSizeSp) {
            this.configuredSizeSp = configuredSizeSp
            applyConfiguredSize()
        }
    }

    private fun applyConfiguredSize() {
        val sourceStyle = rowTextStyle(large)
        applyExtraLineSpacing(null)
        applyStyle(sourceStyle)
        val size = configuredSizeSp ?: return
        val sourceLeading = lineSpacingExtra.coerceAtLeast(0f)
        applyStyle(sourceStyle.copy(sizeSp = size, lineHeightSp = null))
        applyExtraLineSpacing(sourceLeading)
    }
}

private fun rowTextStyle(large: Boolean): NativeTextStyle = NativeTextStyle(
    sizeSp = if (large) 16f else 14f,
    lineHeightSp = if (large) 24f else 20f,
    weight = 400,
    letterSpacing = if (large) 0.03125f else 0.01785714f,
    includeFontPadding = true,
)

/**
 * Keeps the thread count beside the measured title; attachment and date stay at the logical end.
 * Narrow rows with a truncated first line place the metadata below it. Both lines follow RTL.
 */
private class MessageRowHeader(context: Context) : ViewGroup(context) {
    var narrowRow = false
    private var stacked = false
    private var metadataTop = 0
    private var metadataBaseline = 0
    private var textBaseline = 0

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val available = (MeasureSpec.getSize(widthMeasureSpec) - paddingStart - paddingEnd).coerceAtLeast(0)
        var remaining = available
        // Account marker, status, thread count and attachment have stable positions.
        for (index in intArrayOf(0, 1, 3, 4)) {
            measurePart(getChildAt(index), remaining, heightMeasureSpec)
            remaining = (remaining - outerWidth(getChildAt(index))).coerceAtLeast(0)
        }
        measurePart(getChildAt(5), remaining, heightMeasureSpec)
        remaining = (remaining - outerWidth(getChildAt(5))).coerceAtLeast(0)

        val title = getChildAt(2) as MessageRowText
        val date = getChildAt(5) as MessageRowText
        val titleRoom = (remaining - (title.layoutParams as MarginLayoutParams).marginEnd).coerceAtLeast(0)
        stacked = narrowRow && titleRoom < title.textSize * 8 && title.text.isNotEmpty() &&
            Layout.getDesiredWidth(title.text, title.paint) + title.compoundPaddingLeft + title.compoundPaddingRight > titleRoom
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
        for (index in intArrayOf(5, 4)) {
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
private class MessageAvatarFrame(context: Context, palette: ControlPalette) :
    NativeRoundedClipLayout(context, radiusPx = null, softwareClip = true) {
    private val fill = NativeForeground.foregroundBackground(palette, Color.TRANSPARENT)
    private val border = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(Color.TRANSPARENT)
    }

    init {
        background = LayerDrawable(arrayOf(fill, border))
    }

    fun bindSurface(palette: ControlPalette, color: Int, tint: Int, stroke: Int) {
        NativeForeground.bindForegroundBackground(fill, palette, color)
        border.setStroke(stroke, tint)
    }
}

/** A recycled row must not keep an obsolete contact-image request alive. */
// Glide image target; requests, cropping and recycling are explicitly controlled.
@SuppressLint("AppCompatCustomView")
private class MessageAvatarImage(
    context: Context,
    private var model: Avatar.ImageRequest?,
    private var palette: ControlPalette,
) : ImageView(context) {
    private var requests: RequestManager? = null
    private val target = DrawableImageViewTarget(this)
    private var activeTarget: Target<*> = target
    init { scaleType = ScaleType.CENTER_CROP }

    fun bind(model: Avatar.ImageRequest?, palette: ControlPalette = this.palette) {
        val request = activeTarget.request
        val samePaint = model?.style == null || this.palette == palette
        if (this.model == model && samePaint && (model == null || !isAttachedToWindow ||
                request?.isRunning == true || request?.isComplete == true)) return
        requests?.clear(activeTarget)
        requests = null
        setImageDrawable(null)
        this.model = model
        this.palette = palette
        if (isAttachedToWindow) load()
    }

    private fun load() {
        val value = model ?: return
        requests = Glide.with(this).also { manager ->
            val style = value.style
            activeTarget = if (style == null) {
                manager.load(value.model).diskCacheStrategy(DiskCacheStrategy.NONE).dontAnimate().circleCrop().into(target)
            } else {
                style.load(manager, value.model, palette, this)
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
