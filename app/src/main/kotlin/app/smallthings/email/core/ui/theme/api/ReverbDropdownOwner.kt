package app.smallthings.email.core.ui.theme.api

import android.content.Context
import android.content.res.Configuration
import android.view.View
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.appcompat.R as AppCompatR
import androidx.lifecycle.findViewTreeLifecycleOwner
import java.lang.ref.WeakReference
import java.util.Collections
import java.util.WeakHashMap
import org.smallthingz.ui.NativeSurfaceMaterial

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
    private var darkTheme = isDark()
    private var configuration = Configuration(root.resources.configuration)
    private val fields = Collections.newSetFromMap(WeakHashMap<ReverbChoiceField<*>, Boolean>())
    private var closed = false
    internal var beforeChoiceOpens: () -> Unit = {}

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
        val owner = WeakReference(this)
        return ReverbChoiceField(context, content, {
            val target = inputRoot?.invoke() ?: root
            !closed && root.isAttachedToWindow && root.isShown && root.hasWindowFocus() &&
                target.isAttachedToWindow && target.isShown && target.hasWindowFocus() &&
                lifecycleOwner?.lifecycle?.currentState?.isAtLeast(Lifecycle.State.RESUMED) != false && inputAllowed()
        }, { owner.get()?.beforeChoiceOpens?.invoke() }, onSelected, { fields.remove(it) }).also { fields.add(it) }
    }

    private fun isDark() = NativeSurfaceMaterial.isDark(root.context, AppCompatR.attr.isLightTheme)

    fun bindTheme() {
        val next = root.resources.configuration
        val dark = isDark()
        if (configuration == next && darkTheme == dark) return
        configuration = Configuration(next)
        darkTheme = dark
        fields.toList().forEach { it.view.refreshAppearance() }
    }

    val isExpanded: Boolean get() = fields.any { it.view.isExpanded }

    fun dismiss() = fields.toList().forEach { it.view.close() }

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
        fields.toList().forEach { it.close() }
    }
}
