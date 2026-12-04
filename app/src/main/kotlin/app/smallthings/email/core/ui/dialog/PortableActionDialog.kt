package app.smallthings.email.core.ui.dialog

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.Window
import android.view.WindowManager
import android.widget.Button
import android.widget.TextView
import android.window.BackEvent
import android.window.OnBackAnimationCallback
import android.window.OnBackInvokedCallback
import androidx.annotation.RequiresApi
import androidx.appcompat.R as AppCompatR
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import app.smallthings.email.compat.core.android.common.activity.findActivity
import app.smallthings.email.core.ui.theme.api.ReverbSheetWindowOwner
import org.smallthingz.ui.InspectionWindowInput
import org.smallthingz.ui.NativeBoundedDialog
import org.smallthingz.ui.NativeInspection
import org.smallthingz.ui.NativeSurfaceMaterial
import kotlin.math.roundToInt

/** OS window and text shaping for a portable one- or two-action sheet. */
internal object PortableActionDialog {
    fun show(anchor: View, lifecycle: Lifecycle, title: String, message: String,
        dismiss: String, confirm: String?, selected: () -> Unit) {
        val activity = anchor.context.findActivity() ?: return
        if (!lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) || !anchor.isAttachedToWindow) return
        val origin = activity.currentFocus
        val context = anchor.context
        val scene = NativeInspection(1L, confirm != null, title, message, dismiss, confirm.orEmpty())
        lateinit var input: InspectionWindowInput
        fun event(kind: Int, target: Int = 0, token: Long = 0, progress: Float = 0f) =
            input.send(scene.revision(), token, kind, target, 0, progress)
        val dialog = object : Dialog(context) {
            @Deprecated("Legacy platform callback")
            override fun onBackPressed() = event(NativeInspection.BACK)
            override fun cancel() = event(NativeInspection.OUTSIDE)
        }
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val window = requireNotNull(dialog.window)
        val dark = NativeSurfaceMaterial.isDark(context, AppCompatR.attr.isLightTheme)
        fun color(role: Int) = NativeSurfaceMaterial.color(context, dark, role)
        fun dp(value: Int) = (value * context.resources.displayMetrics.density).roundToInt()
        fun label(text: String, heading: Boolean) = (if (heading) DialogHeading(context) else TextView(context)).apply {
            this.text = text
            textSize = if (heading) 22f else 16f
            setTextColor(color(if (heading) NativeSurfaceMaterial.NEUTRAL_INK else NativeSurfaceMaterial.MUTED_INK))
            if (heading && Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
            setPadding(0, 0, 0, dp(12))
        }
        val (header, body) = scene.acquire().use { frame ->
            frame.text(0).takeIf(String::isNotEmpty)?.let { label(it, true) } to label(frame.text(1), false)
        }
        val buttons = (if (confirm == null) listOf(NativeInspection.DISMISS)
            else listOf(NativeInspection.DISMISS, NativeInspection.SELECT)).map { target ->
            Button(context).apply { setOnClickListener { event(NativeInspection.ADMITTED_CLICK, target) } }
        }
        val actions = InspectionMaterialFrame.createRow(context, buttons, scene, dark)
        val panel = NativeBoundedDialog(context, header, body, actions).apply {
            background = GradientDrawable().apply {
                setColor(color(NativeSurfaceMaterial.NEUTRAL_FILL))
                cornerRadius = dp(20).toFloat()
            }
            clipToOutline = true
        }
        dialog.setContentView(panel)
        dialog.setTitle(title)
        dialog.setCanceledOnTouchOutside(true)
        window.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        window.setGravity(Gravity.BOTTOM)
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        window.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT)
        val takeover = (activity as? ReverbSheetWindowOwner)?.sheetWindowListener
        takeover?.let(window.decorView::addOnAttachStateChangeListener)
        var restore = false
        input = InspectionWindowInput(window, activity.window, scene, object : InspectionWindowInput.Owner {
            override fun hide(hidden: Runnable, interrupted: Runnable) {
                if (Build.VERSION.SDK_INT >= 26 && !android.animation.ValueAnimator.areAnimatorsEnabled()) {
                    hidden.run()
                } else {
                    val animation = panel.animate().translationY(panel.height.toFloat()).setDuration(150)
                    animation.setListener(object : AnimatorListenerAdapter() {
                        private var cancelled = false
                        override fun onAnimationCancel(animator: Animator) {
                            cancelled = true
                            panel.translationY = 0f
                            interrupted.run()
                        }
                        override fun onAnimationEnd(animator: Animator) {
                            animation.setListener(null)
                            if (!cancelled) hidden.run()
                        }
                    }).start()
                }
            }
            override fun finish(admitted: Boolean) {
                restore = true
                dialog.dismiss()
                if (admitted && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) selected()
            }
        })
        dialog.setOnKeyListener { _, key, e ->
            if (key != KeyEvent.KEYCODE_ESCAPE) false else {
                if (e.action == KeyEvent.ACTION_UP && !e.isCanceled) event(NativeInspection.ESCAPE)
                true
            }
        }
        var unregisterBack: (() -> Unit)? = null
        val observer = LifecycleEventObserver { _, e ->
            when (e) {
                Lifecycle.Event.ON_RESUME -> input.setResumed(true)
                Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_DESTROY -> {
                    input.setResumed(false)
                    dialog.dismiss()
                }
                else -> Unit
            }
        }
        fun release() {
            lifecycle.removeObserver(observer)
            unregisterBack?.invoke()
            unregisterBack = null
            panel.animate().cancel()
            actions.close()
            input.close()
            takeover?.let(window.decorView::removeOnAttachStateChangeListener)
            if (restore && origin?.isAttachedToWindow == true && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
                origin.requestFocus()
        }
        dialog.setOnDismissListener { release() }
        try {
            lifecycle.addObserver(observer)
            dialog.show()
            if (Build.VERSION.SDK_INT >= 33) unregisterBack = registerBack(dialog, scene, input, panel)
        } catch (failure: RuntimeException) {
            dialog.dismiss()
            release()
            throw failure
        }
    }

    @RequiresApi(33)
    private fun registerBack(dialog: Dialog, scene: NativeInspection, input: InspectionWindowInput, panel: View): () -> Unit {
        val dispatcher = dialog.onBackInvokedDispatcher
        val callback = if (Build.VERSION.SDK_INT >= 34) predictive(scene, input, panel)
            else OnBackInvokedCallback { input.send(scene.revision(), 0, NativeInspection.BACK, 0, 0, 0f) }
        dispatcher.registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_OVERLAY, callback)
        return { dispatcher.unregisterOnBackInvokedCallback(callback) }
    }

    @RequiresApi(34)
    private fun predictive(scene: NativeInspection, input: InspectionWindowInput, panel: View): OnBackInvokedCallback =
        object : OnBackAnimationCallback {
            private var token = 0L
            private fun send(kind: Int, progress: Float = 0f) =
                input.send(scene.revision(), token, kind, 0, 0, progress)
            override fun onBackStarted(backEvent: BackEvent) {
                send(NativeInspection.BACK_START)
                token = scene.transition()
            }
            override fun onBackProgressed(backEvent: BackEvent) {
                send(NativeInspection.BACK_PROGRESS, backEvent.progress)
                if (scene.phase() == NativeInspection.BACK_PREVIEW && scene.transition() == token)
                    panel.translationY = panel.height * 0.25f * backEvent.progress.coerceIn(0f, 1f)
            }
            override fun onBackCancelled() {
                send(NativeInspection.BACK_CANCEL)
                panel.translationY = 0f
                token = 0
            }
            override fun onBackInvoked() {
                send(if (token != 0L) NativeInspection.BACK_COMMIT else NativeInspection.BACK)
                token = 0
            }
        }
}

/** Keep a constrained heading on whole lines while exposing the full text to accessibility. */
private class DialogHeading(context: Context) : TextView(context) {
    init { ellipsize = TextUtils.TruncateAt.END }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val metrics = paint.fontMetricsInt
        val extra = if (includeFontPadding) metrics.bottom - metrics.descent + metrics.ascent - metrics.top else 0
        val available = MeasureSpec.getSize(heightMeasureSpec) - paddingTop - paddingBottom - extra
        val lines = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.UNSPECIFIED) Int.MAX_VALUE
            else (available / lineHeight.coerceAtLeast(1)).coerceAtLeast(1)
        if (maxLines != lines) maxLines = lines
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }
}
