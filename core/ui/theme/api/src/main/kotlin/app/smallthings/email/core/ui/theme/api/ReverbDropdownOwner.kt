package app.smallthings.email.core.ui.theme.api

import android.content.Context
import android.content.res.Configuration
import android.view.View
import android.widget.FrameLayout
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.findViewTreeLifecycleOwner
import smallthingz.ui.common.ControlTheme
import smallthingz.ui.common.DropdownContent
import smallthingz.ui.common.DropdownDismissPolicy
import smallthingz.ui.common.DropdownField
import smallthingz.ui.email.EmailDropdownGroup

/** One group shared by the fields of an attached route or preference screen. */
class ReverbDropdownOwner(
    private val root: View,
    inputAllowed: () -> Boolean = { true },
) : AutoCloseable, View.OnAttachStateChangeListener {
    private var lifecycleOwner: LifecycleOwner? = null
    private val lifecycleObserver = LifecycleEventObserver { _, event ->
        when (event) {
            Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP -> dismiss()
            Lifecycle.Event.ON_DESTROY -> close()
            else -> Unit
        }
    }
    private var ui = root.context.reverbUiEnvironment()
    private var configuration = Configuration(root.resources.configuration)
    private val group = EmailDropdownGroup(
        ControlTheme.resolve(root.context, ui.darkTheme),
        overlayHost = { root.rootView.findViewById<View>(android.R.id.content) as? FrameLayout },
        dismissPolicy = DropdownDismissPolicy.COMMIT,
        inputAllowed = {
            root.isAttachedToWindow && root.isShown && root.hasWindowFocus() &&
                lifecycleOwner?.lifecycle?.currentState?.isAtLeast(Lifecycle.State.RESUMED) != false && inputAllowed()
        },
    )

    init {
        root.addOnAttachStateChangeListener(this)
        if (root.isAttachedToWindow) onViewAttachedToWindow(root)
    }

    fun <T> field(
        context: Context,
        content: DropdownContent<T>,
        inputRoot: (() -> View?)? = null,
        onSelected: (T) -> Unit,
    ): DropdownField<T> = group.field(context, content, inputRoot, onSelected)

    fun bindTheme(ui: ReverbUiEnvironment = root.context.reverbUiEnvironment()) {
        val next = root.resources.configuration
        if (configuration == next && this.ui.colors == ui.colors && this.ui.darkTheme == ui.darkTheme) return
        configuration = Configuration(next)
        this.ui = ui
        group.bindTheme(ControlTheme.resolve(root.context, ui.darkTheme))
    }

    val isExpanded: Boolean get() = group.isExpanded

    fun dismiss() = group.dismiss()

    override fun onViewAttachedToWindow(view: View) {
        lifecycleOwner = view.findViewTreeLifecycleOwner()
        lifecycleOwner?.lifecycle?.addObserver(lifecycleObserver)
    }

    override fun onViewDetachedFromWindow(view: View) {
        lifecycleOwner?.lifecycle?.removeObserver(lifecycleObserver)
        lifecycleOwner = null
        dismiss()
    }

    override fun close() {
        lifecycleOwner?.lifecycle?.removeObserver(lifecycleObserver)
        lifecycleOwner = null
        root.removeOnAttachStateChangeListener(this)
        group.close()
    }
}
