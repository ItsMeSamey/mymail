// SPDX-License-Identifier: Apache-2.0
// Modified from SmallThingz/native-ui-components 7344e44. Dialog behavior now runs in Kotlin.
package app.smallthings.email.core.ui.dialog

import android.animation.ValueAnimator
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import androidx.appcompat.R as AppCompatR
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import app.smallthings.email.compat.core.android.common.activity.findActivity
import app.smallthings.email.core.ui.theme.api.ReverbSheetWindowOwner
import kotlin.math.roundToInt
import org.smallthingz.ui.NativeInspection
import org.smallthingz.ui.NativeSurfaceMaterial
import smallthingz.ui.geometry.roundedGroupContains

/** Paints one joined surface around the framework's independently actionable, shaped labels. */
internal class InspectionActionSurface(private val row: ViewGroup, private val buttons: List<Button>, private val destructiveIndex: Int = -1) {
    private val outer = RectF()
    private val cell = RectF()
    private val path = Path()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val colors = IntArray(5)
    private var radius = 0f
    private var grainAlpha = 0
    private var animatedFeedback = true
    private lateinit var grainShader: Shader

    fun rebind(dark: Boolean = NativeSurfaceMaterial.isDark(row.context)) {
        val resources = row.resources
        grainShader = NativeSurfaceMaterial.grainShader()
        grainAlpha = NativeSurfaceMaterial.foregroundGrainAlpha(dark)
        for (i in colors.indices) colors[i] = NativeSurfaceMaterial.color(row.context, dark, i)
        if (destructiveIndex in buttons.indices) {
            colors[2 * destructiveIndex] = NativeSurfaceMaterial.color(row.context, dark, NativeSurfaceMaterial.ERROR_FILL)
            colors[2 * destructiveIndex + 1] = NativeSurfaceMaterial.color(row.context, dark, NativeSurfaceMaterial.ERROR_INK)
        }
        val density = resources.displayMetrics.density
        radius = 14f * density
        val minimum = (48f * density).roundToInt()
        val horizontal = (12f * density).roundToInt()
        animatedFeedback = if (Build.VERSION.SDK_INT >= 26) ValueAnimator.areAnimatorsEnabled()
            else Settings.Global.getFloat(row.context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f
        val vertical = (8f * density).roundToInt()
        buttons.forEachIndexed { index, button ->
            val ink = colors[index * 2 + 1]
            button.backgroundTintList = null
            button.background = if (animatedFeedback) RippleDrawable(
                ColorStateList.valueOf(withAlpha(ink, 24)),
                null, ColorDrawable(Color.WHITE),
            ) else null
            button.stateListAnimator = null
            button.elevation = 0f
            button.gravity = Gravity.CENTER
            button.setAllCaps(false)
            button.setSingleLine(false)
            button.maxLines = Int.MAX_VALUE
            button.ellipsize = null
            button.typeface = if (Build.VERSION.SDK_INT >= 28) Typeface.create(Typeface.DEFAULT, 600, false)
                else Typeface.create("sans-serif-medium", Typeface.NORMAL)
            button.letterSpacing = 0.1f / 14f
            button.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            val lineHeight = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 20f, resources.displayMetrics)
            button.setLineSpacing(lineHeight - button.paint.getFontMetricsInt(null), 1f)
            button.setTextColor(ColorStateList(
                arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
                intArrayOf(withAlpha(colors[1], 97), ink),
            ))
            button.minWidth = minimum
            button.minimumWidth = minimum
            button.minHeight = minimum
            button.minimumHeight = minimum
            button.setPaddingRelative(horizontal, vertical, horizontal, vertical)
        }
        row.invalidate()
    }

    private fun bounds(index: Int, geometry: IntArray) {
        val offset = 3 + 4 * index
        cell.set(geometry[offset].toFloat(), geometry[offset + 1].toFloat(),
            geometry[offset].toFloat() + geometry[offset + 2], geometry[offset + 1].toFloat() + geometry[offset + 3])
    }

    private fun updateOuter(geometry: IntArray) {
        outer.setEmpty()
        for (index in buttons.indices) {
            bounds(index, geometry)
            outer.union(cell)
        }
    }

    @Suppress("UNUSED_PARAMETER") // Footer geometry supplies the physical divider after resolving layout direction.
    fun draw(canvas: Canvas, geometry: IntArray, rtl: Boolean, drawChildren: () -> Unit) {
        updateOuter(geometry)
        if (outer.isEmpty) return
        path.rewind()
        path.addRoundRect(outer, radius, radius, Path.Direction.CW)
        val checkpoint = canvas.save()
        try {
            canvas.clipRect(0, 0, row.width, (row.height - geometry[1]).coerceAtLeast(0))
            canvas.clipPath(path)
            for ((index, button) in buttons.withIndex()) {
                bounds(index, geometry)
                paint.color = if (button.isEnabled) colors[index * 2] else colors[0]
                canvas.drawRect(cell, paint)
                val overlay = when {
                    !button.isEnabled -> withAlpha(colors[1], 31)
                    button.isPressed -> withAlpha(colors[index * 2 + 1], if (animatedFeedback) 10 else 31)
                    button.isFocused -> withAlpha(colors[index * 2 + 1], 31)
                    button.isHovered -> withAlpha(colors[index * 2 + 1], 20)
                    else -> Color.TRANSPARENT
                }
                if (overlay != Color.TRANSPARENT) {
                    paint.color = overlay
                    canvas.drawRect(cell, paint)
                }
            }
            paint.color = withAlpha(Color.WHITE, grainAlpha)
            paint.shader = grainShader
            canvas.drawRect(outer, paint)
            paint.shader = null
            drawChildren()
            if (buttons.size == 2) {
                bounds(2, geometry)
                paint.color = colors[4]
                canvas.drawRect(cell, paint)
            }
        } finally {
            paint.shader = null
            canvas.restoreToCount(checkpoint)
        }
    }

    @Suppress("UNUSED_PARAMETER") // Physical rectangles already include the current layout direction.
    fun acceptsDown(x: Float, y: Float, geometry: IntArray, rtl: Boolean): Boolean {
        if (!(x >= 0 && y >= 0 && x < row.width && y < row.height - geometry[1])) return false
        updateOuter(geometry)
        return roundedGroupContains(outer.width(), outer.height(), 1f, radius, x - outer.left, y - outer.top)
    }

    private companion object {
        private fun withAlpha(color: Int, alpha: Int) = (color and 0xffffff) or (alpha shl 24)
    }
}

/** Optional joined material presentation. The default row may still mount any caller-owned frame. */
internal class InspectionMaterialFrame private constructor(
    context: Context, buttons: List<Button>, private var windowDark: Boolean?, destructiveIndex: Int,
) :
    FrameLayout(context), InspectionFrameGeometry {
    private val localBounds = IntArray(15)
    private val material = InspectionActionSurface(this, buttons, destructiveIndex)

    init {
        setAddStatesFromChildren(true)
        buttons.forEach { addView(it) }
        material.rebind(windowDark ?: NativeSurfaceMaterial.isDark(context))
    }

    fun setWindowDark(dark: Boolean) {
        windowDark = dark
        material.rebind(dark)
    }

    override fun setGeometry(bounds: IntArray, groupLeft: Int) {
        bounds.copyInto(localBounds)
        localBounds[0] -= bounds[1]
        localBounds[1] = 0
        for (offset in 3..11 step 4) localBounds[offset] -= groupLeft
    }

    private fun containsPoint(x: Float, y: Float) =
        material.acceptsDown(x, y, localBounds, layoutDirection == LAYOUT_DIRECTION_RTL)

    override fun dispatchDraw(canvas: Canvas) {
        material.draw(canvas, localBounds, layoutDirection == LAYOUT_DIRECTION_RTL) {
            super.dispatchDraw(canvas)
        }
    }

    override fun childDrawableStateChanged(child: View) {
        super.childDrawableStateChanged(child)
        invalidate()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        material.rebind(windowDark ?: NativeSurfaceMaterial.isDark(context))
    }

    companion object {
        @JvmStatic @JvmOverloads fun createRow(
            context: Context, buttons: List<Button>, scene: NativeInspection, windowDark: Boolean? = null, destructiveIndex: Int = -1,
        ): InspectionActionRow {
            val frame = InspectionMaterialFrame(context, buttons, windowDark, destructiveIndex)
            return InspectionActionRow(context, buttons, scene, frame, frame::containsPoint)
        }
    }
}

/** Binds the Outbox decision to the original resumed fragment view. */
internal object PortableActionDialog {
    fun show(anchor: View, lifecycle: Lifecycle, title: String, message: String,
        dismiss: String, confirm: String?, selected: () -> Unit) {
        val activity = anchor.context.findActivity() ?: return
        if (!lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) || !anchor.isAttachedToWindow) return
        val owner = PortableDialogWindow(anchor.context, activity.window, title, message, dismiss, confirm,
            AppCompatR.attr.isLightTheme, dismissBeforeDecision = true, takeover = (activity as? ReverbSheetWindowOwner)?.sheetWindowListener,
        ) { decision ->
            if (decision == SheetDecision.PRIMARY && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) selected()
        }
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> owner.setOwnerResumed(true)
                Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_DESTROY -> {
                    owner.setOwnerResumed(false)
                    owner.dialog.dismiss()
                }
                else -> Unit
            }
        }
        fun release() {
            lifecycle.removeObserver(observer)
            owner.close()
        }
        owner.dialog.setOnDismissListener { release() }
        try {
            lifecycle.addObserver(observer)
            owner.dialog.show()
        } catch (failure: RuntimeException) {
            owner.dialog.dismiss()
            release()
            throw failure
        }
    }
}
