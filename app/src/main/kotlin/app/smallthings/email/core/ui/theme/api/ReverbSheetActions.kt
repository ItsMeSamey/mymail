package app.smallthings.email.core.ui.theme.api

import app.smallthings.email.android.R

import android.content.Context
import android.content.res.ColorStateList
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import smallthingz.ui.components.NativeActionSheet
import smallthingz.ui.components.NativeActionSheetIcon
import smallthingz.ui.components.NativeActionSheetStyle
import smallthingz.ui.components.NativeButtonTouchTarget
import smallthingz.ui.components.NativeMaterialButtonView
import smallthingz.ui.text.view.NativeActionDescriptionView
import kotlin.math.roundToInt

/** Email sheet headers share the same hide motion as Back and the backdrop. */
fun reverbActionSheet(
    anchor: View,
    style: NativeActionSheetStyle,
    title: String,
    onDismiss: () -> Unit,
    closeIcon: NativeActionSheetIcon?,
): NativeActionSheet = NativeActionSheet.create(anchor, style, title, onDismiss, closeIcon).apply {
    setAnimateCloseButton(true)
}

fun Context.nativeSheetCloseIcon(label: String = getString(android.R.string.cancel)): NativeActionSheetIcon {
    val image = ImageView(this).apply { setImageResource(R.drawable.native_ic_close) }
    val description = NativeActionDescriptionView(this, label)
    val glyph = FrameLayout(this).apply {
        addView(image, FrameLayout.LayoutParams(-1, -1))
        addView(description, FrameLayout.LayoutParams(-1, -1))
    }
    return NativeActionSheetIcon(glyph,
        { cursor, node -> description.bindAccessibility(cursor) { node(glyph) } },
        { color -> image.imageTintList = ColorStateList.valueOf(color) })
}

/** Keeps each action and its accessibility target intact when the labels require a vertical layout. */
class ReverbSheetActionRow(context: Context, private val buttons: List<NativeMaterialButtonView>) : LinearLayout(context) {
    private val gapDp = context.reverbUiEnvironment().appearance.modals.sheet.bodyGapDp

    init {
        gravity = Gravity.END
        buttons.forEach { addView(NativeButtonTouchTarget(it), LayoutParams(-2, -2)) }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val gap = (gapDp * resources.displayMetrics.density).roundToInt()
        val needed = gap * (childCount - 1).coerceAtLeast(0) + buttons.sumOf { button ->
            maxOf(button.preferredWidth(false),
                (button.minimumTouchTargetDp * resources.displayMetrics.density).roundToInt())
        }
        val available = MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight
        orientation = if (MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED && needed > available)
            VERTICAL else HORIZONTAL
        for (index in 1 until childCount) {
            val params = getChildAt(index).layoutParams as LayoutParams
            params.marginStart = if (orientation == HORIZONTAL) gap else 0
            params.topMargin = if (orientation == VERTICAL) gap else 0
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }
}
