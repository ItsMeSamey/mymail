package app.smallthings.email.legacy.view

import android.content.Context
import android.text.Layout
import android.util.AttributeSet
import android.view.View
import android.widget.LinearLayout
import app.smallthings.email.core.ui.nativeui.NativeXmlButton
import app.smallthings.email.legacy.ui.R
import java.text.BreakIterator
import java.util.Locale
import kotlin.math.roundToInt

/** Keeps the existing lazy footer items and places consent by the account label when both fit. */
class ReaderHeaderFooter(context: Context, attrs: AttributeSet) : LinearLayout(context, attrs) {
    var isConsentInline: Boolean = false
        private set

    internal var isConsentInOverflow = false
        private set
    internal var onOverflowPlacementChanged: (() -> Unit)? = null
    private var requestedConsentVisibility = GONE
    private var inlineRowHeight = 0
    private var cachedBadgeText: String? = null
    private var cachedBadgeLocale: Locale? = null
    private var readablePrefixEnd = Int.MAX_VALUE

    internal fun placeConsent(visibility: Int) {
        requestedConsentVisibility = visibility
        if (visibility != VISIBLE) setOverflowPlacement(false)
        findViewById<View>(R.id.extra_header_container)?.visibility =
            if (visibility == VISIBLE && !isConsentInline) GONE else visibility
        requestLayout()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val badge = findViewById<NativeReaderAccountBadge>(R.id.account_name)
        val consent = findViewById<View>(R.id.extra_header_container)
        val attachment = visibleAttachment()
        val requestedVisibility = requestedConsentVisibility
        isConsentInline = false
        if (badge?.visibility == VISIBLE && consent != null && requestedVisibility != GONE &&
            MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.EXACTLY
        ) {
            val width = MeasureSpec.getSize(widthMeasureSpec)
            val params = badge.layoutParams as LayoutParams
            val minimumBadgeWidth = maxOf(dp(48), badge.paddingStart + badge.paddingEnd + badge.textSize.roundToInt())
            val action = consent.findViewById<NativeXmlButton>(R.id.show_pictures)
            val consentWidth = action.preferredWidth(compact = false) + consent.paddingStart + consent.paddingEnd
            val badgeWidth = width - params.marginStart - dp(8) - consentWidth
            if (badgeWidth >= minimumBadgeWidth) {
                val naturalHeight = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
                val inlineBadgeSpec = MeasureSpec.makeMeasureSpec(badgeWidth, MeasureSpec.AT_MOST)
                badge.measure(inlineBadgeSpec, naturalHeight)
                val readableBadge = hasReadableAccountLabel(badge, inlineBadgeSpec, naturalHeight)
                consent.measure(MeasureSpec.makeMeasureSpec(consentWidth, MeasureSpec.EXACTLY), naturalHeight)
                val badgeHeight = badge.measuredHeight + params.topMargin + params.bottomMargin
                val rowHeight = maxOf(badgeHeight, consent.measuredHeight)
                val totalHeight = rowHeight + measureAttachment(attachment, widthMeasureSpec, naturalHeight)
                val fitsHeight = MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.UNSPECIFIED ||
                    totalHeight <= MeasureSpec.getSize(heightMeasureSpec)
                if (fitsHeight && action.label.currentParagraph?.lineCount == 1 && readableBadge) {
                    if (requestedVisibility == INVISIBLE) {
                        val fullBadgeWidth = width - params.marginStart - params.marginEnd
                        badge.measure(MeasureSpec.makeMeasureSpec(fullBadgeWidth, MeasureSpec.AT_MOST), naturalHeight)
                        if (badge.measuredHeight + params.topMargin + params.bottomMargin > rowHeight) {
                            badge.measure(inlineBadgeSpec, naturalHeight)
                        }
                    }
                    isConsentInline = true
                    inlineRowHeight = rowHeight
                    consent.visibility = requestedVisibility
                    setOverflowPlacement(false)
                    setMeasuredDimension(width, resolveSize(totalHeight, heightMeasureSpec))
                    return
                }
            }
        }
        consent?.visibility = GONE
        setOverflowPlacement(consent != null && requestedVisibility == VISIBLE)
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    private fun visibleAttachment() =
        findViewById<View>(R.id.attachment_summary_container)?.takeIf { it.visibility != GONE }

    private fun measureAttachment(attachment: View?, widthSpec: Int, heightSpec: Int): Int {
        if (attachment == null) return 0
        measureChildWithMargins(attachment, widthSpec, 0, heightSpec, 0)
        val params = attachment.layoutParams as LayoutParams
        return attachment.measuredHeight + params.topMargin + params.bottomMargin
    }

    private fun setOverflowPlacement(value: Boolean) {
        if (value == isConsentInOverflow) return
        isConsentInOverflow = value
        onOverflowPlacementChanged?.invoke()
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        if (!isConsentInline) {
            super.onLayout(changed, left, top, right, bottom)
            return
        }
        val badge = checkNotNull(findViewById<NativeReaderAccountBadge>(R.id.account_name))
        val consent = checkNotNull(findViewById<View>(R.id.extra_header_container))
        val params = badge.layoutParams as LayoutParams
        val rtl = layoutDirection == LAYOUT_DIRECTION_RTL
        val badgeLeft = if (rtl) width - params.marginStart - badge.measuredWidth else params.marginStart
        val badgeTop = (inlineRowHeight - badge.measuredHeight - params.topMargin - params.bottomMargin) / 2 + params.topMargin
        badge.layout(badgeLeft, badgeTop, badgeLeft + badge.measuredWidth, badgeTop + badge.measuredHeight)
        val consentLeft = if (rtl) 0 else width - consent.measuredWidth
        val consentTop = (inlineRowHeight - consent.measuredHeight) / 2
        consent.layout(consentLeft, consentTop, consentLeft + consent.measuredWidth, consentTop + consent.measuredHeight)
        val attachment = visibleAttachment() ?: return
        val attachmentParams = attachment.layoutParams as LayoutParams
        val attachmentLeft = if (rtl) width - attachmentParams.marginStart - attachment.measuredWidth
            else attachmentParams.marginStart
        val attachmentTop = inlineRowHeight + attachmentParams.topMargin
        attachment.layout(attachmentLeft, attachmentTop, attachmentLeft + attachment.measuredWidth,
            attachmentTop + attachment.measuredHeight)
    }

    private fun hasReadableAccountLabel(badge: NativeReaderAccountBadge, widthSpec: Int, heightSpec: Int): Boolean {
        if (badge.text.isBlank()) return false
        val layout = badge.labelAtMeasuredWidth() ?: run {
            // A cached measure can restore dimensions while TextView still holds the previous label layout.
            badge.forceLayout()
            badge.measure(widthSpec, heightSpec)
            badge.labelAtMeasuredWidth() ?: return false
        }
        if (layout.getEllipsisCount(0) == 0) return true
        val text = badge.text.toString()
        val locale = resources.configuration.locales[0]
        if (text != cachedBadgeText || locale != cachedBadgeLocale) {
            cachedBadgeText = text
            cachedBadgeLocale = locale
            readablePrefixEnd = firstTwoVisibleCharacters(text, locale)
        }
        return layout.getEllipsisStart(0) >= readablePrefixEnd
    }

    private fun NativeReaderAccountBadge.labelAtMeasuredWidth(): Layout? {
        val label = layout ?: return null
        if (label.lineCount != 1) return null
        val contentWidth = measuredWidth - compoundPaddingLeft - compoundPaddingRight
        if (label.ellipsizedWidth == contentWidth) return label
        // Android may give a full, unellipsized single-line label a wider internal layout.
        return label.takeIf { it.getEllipsisCount(0) == 0 && it.getLineWidth(0) <= contentWidth }
    }

    private fun firstTwoVisibleCharacters(text: String, locale: Locale): Int {
        val characters = BreakIterator.getCharacterInstance(locale).apply { setText(text) }
        var start = characters.first()
        var end = characters.next()
        var visible = 0
        while (end != BreakIterator.DONE) {
            if (hasVisibleBase(text, start, end) && ++visible == 2) return end
            start = end
            end = characters.next()
        }
        return Int.MAX_VALUE
    }

    private fun hasVisibleBase(text: String, start: Int, end: Int): Boolean {
        // Direction marks and combining marks without a base do not make an account prefix readable.
        var offset = start
        while (offset < end) {
            val codePoint = Character.codePointAt(text, offset)
            when (Character.getType(codePoint)) {
                Character.FORMAT.toInt(), Character.CONTROL.toInt(), Character.NON_SPACING_MARK.toInt(),
                Character.COMBINING_SPACING_MARK.toInt(), Character.ENCLOSING_MARK.toInt() -> Unit
                else -> if (!Character.isSpaceChar(codePoint)) return true
            }
            offset += Character.charCount(codePoint)
        }
        return false
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()
}
