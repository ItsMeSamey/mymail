package app.smallthings.email.feature.mail.message.list.ui.component.organism

import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.SpannableString
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.style.AbsoluteSizeSpan
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import com.bumptech.glide.Glide
import com.bumptech.glide.RequestManager
import com.bumptech.glide.load.engine.DiskCacheStrategy
import app.smallthings.email.feature.mail.message.list.R
import app.smallthings.email.core.ui.theme.api.nativeColorScheme
import app.smallthings.email.core.ui.theme.api.nativePalette
import app.smallthings.email.feature.mail.message.list.preferences.MessageListPreferences
import app.smallthings.email.feature.mail.message.list.ui.component.config.MessageItemAccountIndicator
import app.smallthings.email.feature.mail.message.list.ui.state.Avatar
import app.smallthings.email.feature.mail.message.list.ui.state.MessageItemUi
import smallthingz.ui.components.NativeText
import smallthingz.ui.components.NativeTextStyle
import smallthingz.ui.controls.ControlPalette
import java.util.Locale
import kotlin.math.roundToInt

/** Native controls retaining the classic two-line compact mail-row contract. */
internal class NativeMessageItemView(
    context: Context,
    private val state: MessageItemUi,
    private val preferences: MessageListPreferences,
    accountIndicator: MessageItemAccountIndicator?,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onAvatarClick: () -> Unit,
    onFavouriteChange: (Boolean) -> Unit,
    firstLineContentDescription: CharSequence? = null,
) : FrameLayout(context) {
    private val unread = state.state != MessageItemUi.State.Read
    private val colors = context.nativeColorScheme()
    private val foregroundColor = when {
        state.selected -> colors.onSurfaceVariant
        state.active -> colors.onSecondaryContainer
        !unread -> colors.outline
        else -> colors.onSurface
    }
    private val previewColor = when {
        state.selected -> colors.onSurfaceVariant
        state.active -> colors.onSecondary
        else -> colors.outline
    }
    private val palette = context.nativePalette().copy(content = foregroundColor, muted = previewColor)

    init {
        layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        isSelected = state.selected
        isActivated = state.active
        isFocusable = true
        minimumHeight = dp(48)
        val backgroundColor = when {
            state.selected -> colors.surfaceVariant
            state.active -> colors.secondaryContainer
            !unread && preferences.colorizeBackgroundWhenRead -> colors.surfaceContainerHigh
            else -> colors.surface
        }
        background = RippleDrawable(
            ColorStateList.valueOf((palette.accent and 0x00ffffff) or 0x22000000),
            GradientDrawable().apply { setColor(backgroundColor) },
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
        val header = MessageRowHeader(context)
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
        header.addView(label(String.format(Locale.US, "%d", state.threadCount), preferences.typography.subjectSizeSp).apply {
            id = R.id.message_list_thread_count
            setTextColor(colors.onSurfaceVariant)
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

        addView(View(context).apply {
            setBackgroundColor(colors.outlineVariant)
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(1).coerceAtLeast(1), Gravity.BOTTOM).apply {
            marginStart = if (preferences.showMessageAvatar) dp(72) else 0
        })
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

    private fun label(value: CharSequence, sizeSp: Float?, large: Boolean = false): NativeText =
        MessageRowText(context, palette, sizeSp, large).apply {
            text = value
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }

    private fun boldWhenUnread(value: CharSequence): CharSequence = SpannableString(value).apply {
        if (unread) setSpan(StyleSpan(Typeface.BOLD), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }

    private fun previewText(): CharSequence {
        val beforePreview = if (preferences.senderAboveSubject) state.subject else state.senders.displayName
        val prefixSize = if (preferences.senderAboveSubject) preferences.typography.subjectSizeSp else preferences.typography.senderSizeSp
        return SpannableStringBuilder(boldWhenUnread(beforePreview)).apply {
            if (prefixSize != null) {
                setSpan(AbsoluteSizeSpan(prefixSize.roundToInt(), true), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            val prefixLength = length
            if (preferences.excerptLines > 0 && state.excerpt.isNotEmpty()) append(" – ").append(state.excerpt)
            if (length > prefixLength) {
                setSpan(ForegroundColorSpan(previewColor), prefixLength, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
    }

    private fun avatar(): View = FrameLayout(context).apply {
        isSelected = state.selected
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        val tint = state.senders.color ?: palette.accent
        val imageRequest = state.senders.avatar is Avatar.ImageRequest
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(when {
                this@NativeMessageItemView.state.selected -> this@NativeMessageItemView.colors.secondaryContainer
                imageRequest -> Color.TRANSPARENT
                else -> (tint and 0x00ffffff) or 0x26000000
            })
            if (!this@NativeMessageItemView.state.selected && !imageRequest) setStroke(dp(1), tint)
        }
        clipToOutline = true
        outlineProvider = ViewOutlineProvider.BACKGROUND
        // A GONE photo still attaches; do not start its decoder while selection hides the artwork.
        val image = if (state.selected || !preferences.showMessageAvatar) View(context) else when (val avatar = state.senders.avatar) {
            is Avatar.Monogram -> label(avatar.value, null, large = true).apply { gravity = Gravity.CENTER }
            is Avatar.Image -> MessageAvatarImage(context, avatar.url)
            is Avatar.ImageRequest -> MessageAvatarImage(context, avatar.model)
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
    private val configuredSizeSp: Float?,
    private val large: Boolean,
) : NativeText(context, palette, rowTextStyle(large)) {
    init {
        applyConfiguredSize()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        applyConfiguredSize()
    }

    private fun applyConfiguredSize() {
        val size = configuredSizeSp ?: return
        val sourceStyle = rowTextStyle(large)
        applyStyle(sourceStyle)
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
 * Each text is measured against the width remaining after the fixed indicators, including in RTL.
 */
private class MessageRowHeader(context: Context) : ViewGroup(context) {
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
        measurePart(getChildAt(2), remaining, heightMeasureSpec)

        var ascent = 0
        var descent = 0
        var tallest = 0
        var desiredWidth = paddingStart + paddingEnd
        for (index in 0 until childCount) {
            val child = getChildAt(index)
            if (child.visibility == GONE) continue
            desiredWidth += outerWidth(child)
            tallest = maxOf(tallest, child.measuredHeight)
            if (child.baseline >= 0) {
                ascent = maxOf(ascent, child.baseline)
                descent = maxOf(descent, child.measuredHeight - child.baseline)
            }
        }
        val contentHeight = maxOf(tallest, ascent + descent)
        textBaseline = paddingTop + ascent
        setMeasuredDimension(
            resolveSize(desiredWidth, widthMeasureSpec),
            resolveSize(contentHeight + paddingTop + paddingBottom, heightMeasureSpec),
        )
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
        for (index in 0..3) {
            val child = getChildAt(index)
            place(child, leading)
            leading += outerWidth(child)
        }
        var trailing = width - paddingEnd
        for (index in intArrayOf(5, 4)) {
            val child = getChildAt(index)
            trailing -= outerWidth(child)
            place(child, trailing)
        }
    }

    private fun place(child: View, logicalStart: Int) {
        if (child.visibility == GONE) return
        val params = child.layoutParams as MarginLayoutParams
        val start = logicalStart + params.marginStart
        val x = if (layoutDirection == LAYOUT_DIRECTION_RTL) width - start - child.measuredWidth else start
        val title = getChildAt(2)
        val titleTop = textBaseline - title.baseline
        val y = when {
            child.baseline >= 0 -> textBaseline - child.baseline
            child.id == R.id.message_list_attachment -> paddingTop
            else -> titleTop + (title.measuredHeight - child.measuredHeight) / 2
        }
        child.layout(x, y, x + child.measuredWidth, y + child.measuredHeight)
    }
}

/** A recycled row must not keep an obsolete contact-image request alive. */
private class MessageAvatarImage(context: Context, private val model: Any) : ImageView(context) {
    private var requests: RequestManager? = null
    init { scaleType = ScaleType.CENTER_CROP }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        requests = Glide.with(this).also { it.load(model).diskCacheStrategy(DiskCacheStrategy.NONE).dontAnimate().circleCrop().into(this) }
    }

    override fun onDetachedFromWindow() {
        requests?.clear(this)
        requests = null
        super.onDetachedFromWindow()
    }
}
