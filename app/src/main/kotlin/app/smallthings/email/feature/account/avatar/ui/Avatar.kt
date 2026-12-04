package app.smallthings.email.feature.account.avatar.ui

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.RippleDrawable
import android.net.Uri
import android.view.Gravity
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.PathParser
import com.bumptech.glide.Glide
import com.bumptech.glide.RequestManager
import kotlin.math.roundToInt
import app.smallthings.email.core.ui.theme.api.nativeSemanticPalette
import app.smallthings.email.core.ui.theme.api.nativeThemeIsDark
import app.smallthings.email.feature.account.avatar.Avatar
import app.smallthings.email.feature.account.avatar.DefaultAvatarIconCatalog
import app.smallthings.email.feature.account.avatar.DefaultAvatarIcons
import org.smallthingz.ui.NativeSemanticPalette
import smallthingz.ui.components.CachedPathIconDrawable
import smallthingz.ui.components.NativeDecorativeIconView
import smallthingz.ui.components.NativePathIconMask

/**
 * Optional host palette for an avatar embedded in a reskinned surface.
 * The account color still supplies the monogram, outline and selection marker.
 */
data class AvatarColors(
    val monogramSurface: Int,
    val iconTint: Int,
)

internal fun Context.choiceAvatarPalette(
    dark: Boolean = nativeThemeIsDark(),
): NativeSemanticPalette = nativeSemanticPalette(dark)

internal fun NativeAvatarView.bindChoice(
    avatar: Avatar,
    color: Int,
    palette: NativeSemanticPalette,
    size: AvatarSize = AvatarSize.COMPACT,
) {
    val surface = palette.surfaceContainerHigh
    bind(avatar, color, size, colors = AvatarColors(
        monogramSurface = surface,
        iconTint = accountAvatarIconTint(color, surface, palette.onSecondary),
    ))
}

/** Creates a native avatar. Retain the result and call [NativeAvatarView.bind] for state changes. */
@Suppress("FunctionNaming")
fun Avatar(
    context: Context,
    avatar: Avatar,
    color: Int,
    size: AvatarSize,
    onClick: (() -> Unit)? = null,
    selected: Boolean = false,
    colors: AvatarColors? = null,
): NativeAvatarView = NativeAvatarView(context).apply {
    bind(avatar, color, size, onClick, selected, colors)
}

/**
 * Retained avatar with the original 48/64dp geometry, 2dp border, monogram
 * typography, icon paths and selection marker. Rebinding preserves the root,
 * focused click target and compatible content views.
 */
class NativeAvatarView private constructor(
    context: Context,
    private val choicePresentation: Boolean,
) : FrameLayout(context) {
    constructor(context: Context) : this(context, choicePresentation = false)

    private val density = context.resources.displayMetrics.density
    private val circle = AvatarCircle(context, density * 2f, clipContent = choicePresentation)
    private var contentView: View? = null
    private var clickAction: (() -> Unit)? = null
    private var selectionBadge: AvatarSelectionBadge? = null

    init {
        circle.setOnClickListener { clickAction?.invoke() }
        addView(circle, LayoutParams(0, 0))
    }

    fun bind(
        avatar: Avatar,
        color: Int,
        size: AvatarSize,
        onClick: (() -> Unit)? = null,
        selected: Boolean = false,
        colors: AvatarColors? = null,
    ) {
        val large = size == AvatarSize.LARGE
        val compact = size == AvatarSize.COMPACT
        val diameter = dp(when (size) {
            AvatarSize.COMPACT -> 24f
            AvatarSize.MEDIUM -> 48f
            AvatarSize.LARGE -> 64f
        })
        val surfaceColor: Int
        val preferredIconTint: Int
        if (colors == null) {
            val palette = context.nativeSemanticPalette()
            surfaceColor = palette.surfaceContainerHigh
            preferredIconTint = palette.onSecondary
        } else {
            surfaceColor = colors.monogramSurface
            preferredIconTint = colors.iconTint
        }
        val backgroundColor = if (avatar is Avatar.Monogram) {
            ColorUtils.compositeColors(
                ColorUtils.setAlphaComponent(color, 51),
                surfaceColor,
            )
        } else {
            color
        }
        val iconTint = if (colors != null) preferredIconTint else accountAvatarIconTint(
            accountColor = backgroundColor,
            surfaceColor = surfaceColor,
            preferredColor = preferredIconTint,
        )
        val ownLayout = layoutParams
        if (ownLayout == null) {
            layoutParams = LayoutParams(diameter, diameter)
        } else if (ownLayout.width != diameter || ownLayout.height != diameter) {
            ownLayout.width = diameter
            ownLayout.height = diameter
            layoutParams = ownLayout
        }
        circle.resize(diameter, diameter)
        clickAction = onClick
        circle.isClickable = onClick != null
        circle.isFocusable = onClick != null
        circle.bind(color, backgroundColor, onClick != null, density * if (compact) 1f else 2f)
        isSelected = selected

        when (avatar) {
            is Avatar.Monogram -> {
                val textView = contentView as? TextView ?: TextView(context).apply {
                    gravity = Gravity.CENTER
                    includeFontPadding = false
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    replaceContent(this, diameter)
                }
                val monogram = avatar.value.uppercase()
                if (textView.text.toString() != monogram) textView.text = monogram
                textView.textSize = when (size) {
                    AvatarSize.COMPACT -> 11f
                    AvatarSize.MEDIUM -> 16f
                    AvatarSize.LARGE -> 22f
                }
                textView.typeface = Typeface.create(if (large) "sans-serif" else "sans-serif-medium", Typeface.NORMAL)
                textView.letterSpacing = if (large) 0f else 0.2f / 16f
                textView.setTextColor(accountAvatarIconTint(backgroundColor, surfaceColor, preferredColor = color))
                textView.resize(diameter, diameter)
            }
            is Avatar.Icon -> {
                val iconView = contentView as? AvatarGlyphView ?: AvatarGlyphView(context, ::iconDrawable).also {
                    replaceContent(it, diameter)
                }
                iconView.bind(avatar.name, iconTint)
                val iconSize = dp(when (size) {
                    AvatarSize.COMPACT -> 16f
                    AvatarSize.MEDIUM -> 32f
                    AvatarSize.LARGE -> 48f
                })
                iconView.resize(iconSize, iconSize)
            }
            is Avatar.Image -> {
                val imageView = contentView as? AvatarImageView ?: AvatarImageView(context, ::iconDrawable).also {
                    replaceContent(it, diameter)
                }
                val inset = when (size) {
                    AvatarSize.COMPACT -> 4f
                    AvatarSize.MEDIUM -> 8f
                    AvatarSize.LARGE -> 16f
                }
                imageView.bind(avatar.uri, diameter, iconTint, dp(inset))
                imageView.resize(diameter, diameter)
            }
        }

        if (selected && selectionBadge == null) {
            val badge = AvatarSelectionBadge(context, density)
            selectionBadge = badge
            addView(badge, LayoutParams(dp(16f), dp(16f), Gravity.TOP or Gravity.START))
        }
        selectionBadge?.bind(color, backgroundColor, selected)
    }

    private fun replaceContent(view: View, diameter: Int) {
        contentView?.let(circle::removeView)
        contentView = view
        circle.addView(view, LayoutParams(diameter, diameter, Gravity.CENTER))
    }

    private fun iconDrawable(name: String): Drawable {
        val icon = DefaultAvatarIconCatalog().find(name)
        return if (choicePresentation) icon.platformDrawable(density) else icon.icon
    }

    private fun dp(value: Float): Int = (value * density).roundToInt()

    companion object {
        internal fun forChoice(context: Context): NativeAvatarView = NativeAvatarView(context, choicePresentation = true)
    }
}

private class AvatarSelectionBadge(context: Context, density: Float) : FrameLayout(context) {
    private val fill = GradientDrawable().apply { shape = GradientDrawable.OVAL }
    private val check = NativeDecorativeIconView(
        context,
        CachedPathIconDrawable(
            pathMask = {
                NativePathIconMask(
                    requireNotNull(PathParser.createPathFromPathData("M9,16.17L4.83,12l-1.42,1.41L9,19L21,7l-1.41,-1.41z")),
                )
            },
            density = density,
            tint = Color.TRANSPARENT,
        ),
        Color.TRANSPARENT,
    )

    init {
        background = fill
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        visibility = View.GONE
        val checkSize = (13.5f * density).roundToInt()
        addView(check, LayoutParams(checkSize, checkSize, Gravity.CENTER))
    }

    fun bind(color: Int, checkColor: Int, selected: Boolean) {
        fill.setColor(color)
        check.setColor(checkColor)
        visibility = if (selected) View.VISIBLE else View.GONE
    }
}

private fun View.resize(width: Int, height: Int) {
    val current = layoutParams
    if (current.width != width || current.height != height) {
        current.width = width
        current.height = height
        layoutParams = current
    }
}

private class AvatarCircle(context: Context, borderWidth: Float, clipContent: Boolean) : FrameLayout(context) {
    private val fill = GradientDrawable().apply { shape = GradientDrawable.OVAL }
    private val contentClip = if (clipContent) Path() else null
    private var ripple: RippleDrawable? = null
    private val border = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = borderWidth
    }

    init {
        background = fill
        outlineProvider = ViewOutlineProvider.BACKGROUND
        clipToOutline = true
    }

    fun bind(color: Int, backgroundColor: Int, clickable: Boolean, borderWidth: Float) {
        fill.setColor(backgroundColor)
        border.color = color
        border.strokeWidth = borderWidth
        val requiredForeground = if (clickable) touchRipple(color) else null
        if (foreground !== requiredForeground) foreground = requiredForeground
        invalidate()
    }

    private fun touchRipple(color: Int): RippleDrawable {
        val tint = ColorStateList.valueOf(ColorUtils.setAlphaComponent(color, 40))
        val existing = ripple
        if (existing != null) {
            existing.setColor(tint)
            return existing
        }
        val mask = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.WHITE)
        }
        return RippleDrawable(tint, null, mask).also { ripple = it }
    }

    override fun dispatchDraw(canvas: Canvas) {
        val clip = contentClip
        if (clip == null) {
            super.dispatchDraw(canvas)
        } else {
            val checkpoint = canvas.save()
            canvas.clipPath(clip)
            super.dispatchDraw(canvas)
            canvas.restoreToCount(checkpoint)
        }
        canvas.drawCircle(width / 2f, height / 2f, (minOf(width, height) - border.strokeWidth) / 2f, border)
    }

    override fun onSizeChanged(width: Int, height: Int, oldWidth: Int, oldHeight: Int) {
        super.onSizeChanged(width, height, oldWidth, oldHeight)
        contentClip?.apply {
            rewind()
            addCircle(width / 2f, height / 2f, minOf(width, height) / 2f, Path.Direction.CW)
        }
    }
}

// Explicit native glyph tint; framework ImageView is only the drawable payload.
@SuppressLint("AppCompatCustomView")
private class AvatarGlyphView(context: Context, private val icon: (String) -> Drawable) : ImageView(context) {
    private var iconName: String? = null

    init {
        scaleType = ScaleType.FIT_CENTER
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun bind(name: String, tint: Int) {
        if (iconName != name) {
            iconName = name
            setImageDrawable(icon(name))
        }
        drawable?.setTint(tint)
        invalidate()
    }
}

// Glide bitmap payload; the account avatar owns shape and placeholder styling.
@SuppressLint("AppCompatCustomView")
private class AvatarImageView(context: Context, private val icon: (String) -> Drawable) : ImageView(context) {
    private var uri: String? = null
    private var diameter = 0
    private var tint = Color.WHITE
    private var inset = 0
    private var placeholder: InsetDrawable? = null
    private var requestManager: RequestManager? = null

    init {
        scaleType = ScaleType.CENTER_CROP
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun bind(uri: String, diameter: Int, tint: Int, inset: Int) {
        val photoOrSizeChanged = this.uri != uri || this.diameter != diameter || this.inset != inset
        val tintChanged = this.tint != tint
        this.uri = uri
        this.diameter = diameter
        this.tint = tint
        this.inset = inset
        if (photoOrSizeChanged && isAttachedToWindow) {
            loadImage()
        } else if (tintChanged) {
            // The request's placeholder and error share this glyph. Repainting it leaves the photo in place.
            placeholder?.drawable?.setTint(tint)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        requestManager = Glide.with(this)
        loadImage()
    }

    private fun loadImage() {
        val imageUri = uri ?: return
        val manager = requestManager ?: return
        val fallback = InsetDrawable(icon(DefaultAvatarIcons.Image.id).apply { setTint(tint) }, inset)
        placeholder = fallback
        // A rebind may arrive before the ImageView is laid out at its new diameter.
        manager.load(Uri.parse(imageUri))
            .override(diameter, diameter)
            .placeholder(fallback).error(fallback).centerCrop().into(this)
    }

    override fun onDetachedFromWindow() {
        requestManager?.clear(this)
        requestManager = null
        placeholder = null
        super.onDetachedFromWindow()
    }
}

/** The icon sits on the account color, which can differ substantially from the settings surface. */
fun accountAvatarIconTint(accountColor: Int, surfaceColor: Int, preferredColor: Int): Int {
    val background = ColorUtils.compositeColors(accountColor, surfaceColor)
    if (ColorUtils.calculateContrast(preferredColor, background) >= 4.5) return preferredColor
    return if (ColorUtils.calculateContrast(Color.BLACK, background) >=
        ColorUtils.calculateContrast(Color.WHITE, background)
    ) {
        Color.BLACK
    } else {
        Color.WHITE
    }
}
