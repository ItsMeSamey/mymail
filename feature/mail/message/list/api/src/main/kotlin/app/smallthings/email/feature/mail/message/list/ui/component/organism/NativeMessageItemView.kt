package app.smallthings.email.feature.mail.message.list.ui.component.organism

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.SpannableString
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.style.ImageSpan
import android.text.style.StyleSpan
import android.text.style.ReplacementSpan
import android.view.Gravity
import android.view.TouchDelegate
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import com.bumptech.glide.Glide
import com.bumptech.glide.RequestManager
import app.smallthings.email.core.preference.display.visualSettings.message.list.UiDensity
import app.smallthings.email.feature.mail.message.list.R
import app.smallthings.email.core.ui.theme.api.nativeInfoContainerColor
import app.smallthings.email.core.ui.theme.api.nativeColorScheme
import app.smallthings.email.core.ui.theme.api.nativePalette
import app.smallthings.email.feature.mail.message.list.preferences.MessageListPreferences
import app.smallthings.email.feature.mail.message.list.ui.component.config.MessageItemAccountIndicator
import app.smallthings.email.feature.mail.message.list.ui.state.Avatar
import app.smallthings.email.feature.mail.message.list.ui.state.ComposedAddressStyle
import app.smallthings.email.feature.mail.message.list.ui.state.MessageItemUi
import smallthingz.ui.components.NativeText
import smallthingz.ui.components.NativeTextStyle
import smallthingz.ui.controls.ControlPalette
import smallthingz.ui.unit.Density
import smallthingz.ui.unit.sp
import kotlin.math.roundToInt

/**
 * Retained Android row using the same 8/12/16 dp spacing and title/body typography
 * as the former rendering. Mail models, callbacks and formatting remain shared.
 */
internal class NativeMessageItemView(
    context: Context,
    private val state: MessageItemUi,
    private val preferences: MessageListPreferences,
    accountIndicator: MessageItemAccountIndicator?,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onAvatarClick: () -> Unit,
    onFavouriteChange: (Boolean) -> Unit,
) : LinearLayout(context) {
    private val unread = state.state != MessageItemUi.State.Read
    private val colors = context.nativeColorScheme()
    private val palette = context.nativePalette().copy(
        surface = colors.surfaceContainerLowest,
        raised = colors.surfaceContainerLow,
        content = if (!unread && preferences.colorizeBackgroundWhenRead) colors.onSurfaceVariant else colors.onSurface,
        muted = colors.onSurfaceVariant,
        selection = colors.surfaceContainer,
        outline = colors.outlineVariant,
    )

    init {
        orientation = VERTICAL
        layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        isSelected = state.selected
        isActivated = state.active
        isFocusable = true
        val backgroundColor = when {
            state.selected -> palette.selection
            state.active -> context.nativeInfoContainerColor()
            !unread && preferences.colorizeBackgroundWhenRead -> palette.raised
            else -> palette.surface
        }
        background = RippleDrawable(
            ColorStateList.valueOf((palette.accent and 0x00ffffff) or 0x22000000),
            GradientDrawable().apply { setColor(backgroundColor) },
            GradientDrawable().apply { setColor(Color.WHITE) },
        )
        setOnClickListener { onClick() }
        setOnLongClickListener { onLongClick(); true }

        val verticalPadding = when (preferences.density) {
            UiDensity.Compact -> 8
            UiDensity.Default -> 12
            UiDensity.Relaxed -> 16
        }
        val startPadding = when (preferences.density) {
            UiDensity.Compact -> 4
            UiDensity.Default -> 8
            UiDensity.Relaxed -> 16
        }
        val row = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPaddingRelative(dp(startPadding), dp(verticalPadding), 0, dp(verticalPadding))
        }
        addView(row, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        row.addView(FrameLayout(context).apply {
            if (unread) addView(View(context).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(if (this@NativeMessageItemView.state.state == MessageItemUi.State.New) palette.accent else palette.surface)
                    if (this@NativeMessageItemView.state.state != MessageItemUi.State.New) setStroke(dp(2), palette.accent)
                }
            }, FrameLayout.LayoutParams(
                dp(if (state.state == MessageItemUi.State.New) 12 else 10),
                dp(if (state.state == MessageItemUi.State.New) 12 else 10), Gravity.CENTER,
            ))
        }, LayoutParams(dp(14), LayoutParams.MATCH_PARENT))

        if (state.selected || (preferences.showMessageAvatar && state.senders.avatar != null)) {
            row.addView(avatar(onAvatarClick), LayoutParams(dp(48), dp(48)).apply { marginStart = dp(2) })
        }
        val content = LinearLayout(context).apply { orientation = VERTICAL }
        row.addView(content, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(8) })
        val firstLine = LinearLayout(context).apply { orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; minimumHeight = dp(20) }
        if (accountIndicator != null) firstLine.addView(View(context).apply {
            background = GradientDrawable().apply {
                cornerRadius = dp(2).toFloat()
                setColor(accountIndicator.color)
            }
        }, LayoutParams(dp(3), dp(20)).apply { marginEnd = dp(4) })
        firstLine.addView(label(styledText(preferences.senderAboveSubject, !unread), title = true),
            LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        val header = MessageAdaptiveHeader(
            context, firstLine, label(state.formattedReceivedAt, title = true),
        )
        content.addView(header, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        content.addView(label(withIndicators(
            styledText(!preferences.senderAboveSubject, false), preferences.excerptLines == 0,
        )), LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4) })
        if (preferences.excerptLines > 0) content.addView(label(withIndicators(state.excerpt, true)).apply {
            maxLines = preferences.excerptLines
        }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4) })

        val trailing = LinearLayout(context).apply { orientation = VERTICAL; gravity = Gravity.CENTER }
        row.addView(trailing, LayoutParams(
            dp(if (preferences.showFavouriteButton) 48 else 24), LayoutParams.WRAP_CONTENT,
        ).apply { marginStart = dp(4) })
        if (state.encrypted) trailing.addView(ImageView(context).apply {
            setImageResource(R.drawable.message_list_encrypted)
            imageTintList = ColorStateList.valueOf(palette.content)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LayoutParams(dp(24), dp(24)))
        if (preferences.showFavouriteButton) {
            val favourite = ImageView(context).apply {
            setImageResource(if (state.starred) R.drawable.message_list_star_filled else R.drawable.message_list_star)
            imageTintList = ColorStateList.valueOf(if (state.starred) 0xfff4c430.toInt() else colors.onSurface)
            contentDescription = context.getString(
                if (state.starred) R.string.swipe_action_remove_star else R.string.swipe_action_add_star,
            )
            setPadding(dp(12), 0, dp(12), 0)
            isFocusable = true
            setOnClickListener { onFavouriteChange(!state.starred) }
            }
            trailing.addView(favourite, LayoutParams(dp(48), dp(24)))
            addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
                val hitBounds = Rect()
                favourite.getDrawingRect(hitBounds)
                offsetDescendantRectToMyCoords(favourite, hitBounds)
                hitBounds.inset(
                    -((dp(48) - hitBounds.width()).coerceAtLeast(0) / 2),
                    -((dp(48) - hitBounds.height()).coerceAtLeast(0) / 2),
                )
                touchDelegate = TouchDelegate(hitBounds, favourite)
            }
        }
        addView(View(context).apply { setBackgroundColor(palette.outline) },
            LayoutParams(LayoutParams.MATCH_PARENT, dp(1).coerceAtLeast(1)))
    }

    private fun label(value: CharSequence, title: Boolean = false): NativeText = NativeText(
        context, palette, NativeTextStyle(
            sizeSp = if (title) 14f else 12f,
            lineHeightSp = if (title) 20f else 16f,
            weight = if (title) 500 else 400,
            letterSpacingSp = if (title) 0.1f else 0.4f,
        ),
    ).apply {
        text = value
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }

    private fun avatar(onClick: () -> Unit): View = FrameLayout(context).apply {
        setPadding(dp(4), dp(4), dp(4), dp(4))
        isFocusable = true
        contentDescription = context.getString(
            if (state.selected) R.string.swipe_action_deselect else R.string.swipe_action_select,
        )
        setOnClickListener { onClick() }
        val tint = state.senders.color ?: palette.accent
        val circle = FrameLayout(context).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(if (this@NativeMessageItemView.state.selected) this@NativeMessageItemView.colors.secondaryContainer else (tint and 0x00ffffff) or 0x26000000)
                if (!this@NativeMessageItemView.state.selected) setStroke(dp(1), tint)
            }
            clipToOutline = true
            outlineProvider = ViewOutlineProvider.BACKGROUND
        }
        addView(circle, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        when {
            state.selected -> circle.addView(ImageView(context).apply {
                setImageResource(R.drawable.message_list_check)
                imageTintList = ColorStateList.valueOf(colors.onSecondaryContainer)
            }, FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER))
            state.senders.avatar is Avatar.Monogram -> circle.addView(
                label((state.senders.avatar as Avatar.Monogram).value, title = true).apply { gravity = Gravity.CENTER },
                FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT),
            )
            state.senders.avatar is Avatar.Image -> circle.addView(
                MessageAvatarImage(context, (state.senders.avatar as Avatar.Image).url),
                FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT),
            )
            state.senders.avatar is Avatar.Icon -> circle.addView(ImageView(context).apply {
                setImageResource((state.senders.avatar as Avatar.Icon).drawableRes)
                imageTintList = ColorStateList.valueOf(palette.content)
            }, FrameLayout.LayoutParams(dp(16), dp(16), Gravity.CENTER))
        }
    }

    private fun styledText(sender: Boolean, regular: Boolean): CharSequence {
        val value = if (sender) state.senders.displayName else state.subject
        return SpannableString(value).apply {
            if (regular) return@apply
            if (!sender && unread) setSpan(StyleSpan(Typeface.BOLD), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            if (sender) state.senders.displayNameStyles.forEach { style ->
                val (start, end, bold) = when (style) {
                    is ComposedAddressStyle.Bold -> Triple(style.start, style.end ?: length, true)
                    is ComposedAddressStyle.Regular -> Triple(style.start, style.end ?: length, false)
                }
                val safeStart = start.coerceIn(0, length)
                val safeEnd = end.coerceIn(safeStart, length)
                setSpan(StyleSpan(if (bold) Typeface.BOLD else Typeface.NORMAL), safeStart, safeEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
    }

    private fun withIndicators(value: CharSequence, include: Boolean): CharSequence {
        if (!include) return value
        return SpannableStringBuilder().apply {
            if (state.threadCount > 1) {
                val chip = if (state.threadCount > 99) "99+" else state.threadCount.toString()
                val background = when (state.state) {
                    MessageItemUi.State.New -> colors.primary
                    MessageItemUi.State.Unread -> colors.inverseSurface
                    MessageItemUi.State.Read -> colors.surfaceContainerLow
                }
                val foreground = when (state.state) {
                    MessageItemUi.State.New -> colors.onPrimary
                    MessageItemUi.State.Unread -> colors.inverseOnSurface
                    MessageItemUi.State.Read -> colors.onSurface
                }
                append(chip)
                setSpan(
                    ThreadCounterSpan(context, background, foreground,
                        if (state.state == MessageItemUi.State.Read) colors.outline else background),
                    0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                )
                append(" ")
            }
            if (state.hasAttachments) {
                val drawable = requireNotNull(context.getDrawable(R.drawable.message_list_attachment)).mutate().apply { setTint(palette.content); setBounds(0, 0, with(Density(context)) { 16.sp.toPx() }.roundToInt(), with(Density(context)) { 16.sp.toPx() }.roundToInt()) }
                val start = length
                append(" ")
                setSpan(ImageSpan(drawable, ImageSpan.ALIGN_BASELINE), start, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                append(" ")
            }
            append(value)
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).roundToInt()
}

/** Inline retained chip with the source label-small typography, padding and 99+ cap. */
private class ThreadCounterSpan(
    context: Context,
    private val backgroundColor: Int,
    private val contentColor: Int,
    private val borderColor: Int,
) : ReplacementSpan() {
    private val density = context.resources.displayMetrics.density
    private val widths = with(Density(context)) { floatArrayOf(14.sp.toPx(), 22.sp.toPx(), 28.sp.toPx()) }
    private val lineHeight = with(Density(context)) { 12.sp.toPx() }
    private val height = lineHeight + 6f * density
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = with(Density(context)) { 11.sp.toPx() }
        typeface = Typeface.create("sans-serif", Typeface.NORMAL)
        color = contentColor
    }
    private val backgroundPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun getSize(
        paint: Paint, text: CharSequence, start: Int, end: Int, fm: Paint.FontMetricsInt?,
    ): Int {
        fm?.let {
            val center = (paint.fontMetricsInt.ascent + paint.fontMetricsInt.descent) / 2
            it.ascent = minOf(it.ascent, center - (height / 2).roundToInt())
            it.descent = maxOf(it.descent, center + (height / 2).roundToInt())
            it.top = it.ascent
            it.bottom = it.descent
        }
        return widths[(end - start - 1).coerceIn(0, 2)].roundToInt()
    }

    override fun draw(
        canvas: Canvas, text: CharSequence, start: Int, end: Int, x: Float,
        top: Int, y: Int, bottom: Int, paint: Paint,
    ) {
        val label = text.subSequence(start, end).toString()
        val width = widths[(label.length - 1).coerceIn(0, 2)]
        val centerY = y + (paint.ascent() + paint.descent()) / 2
        val chipTop = centerY - height / 2
        backgroundPaint.style = Paint.Style.FILL
        backgroundPaint.color = backgroundColor
        canvas.drawRoundRect(x, chipTop, x + width, chipTop + height, height / 2, height / 2, backgroundPaint)
        backgroundPaint.style = Paint.Style.STROKE
        backgroundPaint.strokeWidth = density
        backgroundPaint.color = borderColor
        canvas.drawRoundRect(
            x + density / 2, chipTop + density / 2, x + width - density / 2, chipTop + height - density / 2,
            height / 2, height / 2, backgroundPaint,
        )
        canvas.drawText(label, x + (width - textPaint.measureText(label)) / 2, centerY - (textPaint.ascent() + textPaint.descent()) / 2, textPaint)
    }
}


/** Uses the complete window width, matching the source Small (<350dp) breakpoint. */
private class MessageAdaptiveHeader(
    context: Context,
    private val firstLine: View,
    private val timestamp: View,
) : LinearLayout(context) {
    private var smallWindow: Boolean? = null

    init {
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(20)
        addView(firstLine)
        addView(timestamp)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        var owner: Context = context
        while (owner is ContextWrapper && owner !is Activity) owner = owner.baseContext
        val windowPixels = (owner as? Activity)?.window?.decorView?.width ?: 0
        val widthDp = if (windowPixels > 0) {
            windowPixels / resources.displayMetrics.density
        } else {
            resources.configuration.screenWidthDp.toFloat()
        }
        val small = widthDp < 350f
        if (smallWindow != small) {
            smallWindow = small
            orientation = if (small) VERTICAL else HORIZONTAL
            firstLine.layoutParams = if (small) {
                LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
            } else {
                LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
            }
            timestamp.layoutParams = LayoutParams(
                LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
            ).apply {
                if (small) topMargin = dp(2) else marginStart = dp(8)
            }
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).roundToInt()
}

/** A recycled row must not keep an obsolete contact-image request alive. */
private class MessageAvatarImage(context: Context, private val url: String) : ImageView(context) {
    private var requests: RequestManager? = null
    init { scaleType = ScaleType.CENTER_CROP }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        requests = Glide.with(this).also { it.load(url).circleCrop().into(this) }
    }

    override fun onDetachedFromWindow() {
        requests?.clear(this)
        requests = null
        super.onDetachedFromWindow()
    }
}
