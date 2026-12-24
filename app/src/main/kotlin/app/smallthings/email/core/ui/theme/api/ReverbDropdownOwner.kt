package app.smallthings.email.core.ui.theme.api

import android.content.Context
import android.content.res.Configuration
import android.view.View
import android.widget.FrameLayout
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.findViewTreeLifecycleOwner
import java.lang.ref.WeakReference
import java.util.Collections
import java.util.WeakHashMap
import smallthingz.ui.common.ControlTheme
import smallthingz.ui.common.DropdownDismissPolicy
import smallthingz.ui.email.EmailDropdownGroup

/** One group shared by the fields of an attached route or preference screen. */
class ReverbDropdownOwner(
    private val root: View,
    private val inputAllowed: () -> Boolean = { true },
) : AutoCloseable, View.OnAttachStateChangeListener {
    private var lifecycleOwner: LifecycleOwner? = null
    private val lifecycleObserver = LifecycleEventObserver { _, event ->
        when (event) {
            Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP -> dismiss()
            Lifecycle.Event.ON_DESTROY -> close()
            else -> Unit
        }
    }
    private var darkTheme = root.context.nativeThemeIsDark()
    private var configuration = Configuration(root.resources.configuration)
    private val fields = Collections.newSetFromMap(WeakHashMap<ReverbChoiceField<*>, Boolean>())
    private var closed = false
    internal var beforeChoiceOpens: () -> Unit = {}

    private var priorFocus: WeakReference<View>? = null
    private val group = EmailDropdownGroup(
        ControlTheme.resolve(root.context, darkTheme),
        overlayHost = {
            val window = root.rootView
            val host = window.findViewById<View>(android.R.id.content) as? FrameLayout
                ?: window as? FrameLayout
            if (host != null) {
                priorFocus = window.findFocus()?.let { WeakReference(it) }
                beforeChoiceOpens()
            }
            host
        },
        dismissPolicy = DropdownDismissPolicy.COMMIT,
        inputAllowed = {
            !closed && root.isAttachedToWindow && root.isShown && root.hasWindowFocus() &&
                lifecycleOwner?.lifecycle?.currentState?.isAtLeast(Lifecycle.State.RESUMED) != false && inputAllowed()
        },
    )

    init {
        root.addOnAttachStateChangeListener(this)
        if (root.isAttachedToWindow) onViewAttachedToWindow(root)
    }

    internal fun <T> field(
        context: Context,
        content: ReverbChoiceContent<T>,
        inputRoot: (() -> View?)? = null,
        onSelected: (T) -> Unit,
    ): ReverbChoiceField<T> {
        check(!closed)
        return ReverbChoiceField(context, group, content, inputRoot, { priorFocus?.get() }, onSelected) {
            fields.remove(it)
        }.also { fields.add(it) }
    }

    fun bindTheme() {
        val next = root.resources.configuration
        val dark = root.context.nativeThemeIsDark()
        if (configuration == next && darkTheme == dark) return
        configuration = Configuration(next)
        darkTheme = dark
        group.bindTheme(ControlTheme.resolve(root.context, dark))
        fields.toList().forEach { it.refreshAppearance() }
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
        closed = true
        group.close()
        priorFocus = null
        fields.toList().forEach { it.close() }
    }
}
