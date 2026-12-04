package app.smallthings.email.legacy.ui.settings.account

import android.content.Context
import android.util.AttributeSet
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.preference.PreferenceGroup
import androidx.preference.PreferenceViewHolder
import app.smallthings.email.android.R
import app.smallthings.email.core.ui.theme.api.ReverbDropdownOwner
import app.smallthings.email.legacy.ui.settings.general.ReverbDropdownPreference
import app.smallthings.email.legacy.ui.settings.general.ReverbPreferenceContent
import app.smallthings.email.legacy.ui.settings.general.bindDisclosureHeaderEdges
import app.smallthings.email.legacy.ui.settings.general.bindNative
import app.smallthings.email.legacy.ui.settings.general.reverbDropdownOwner
import smallthingz.ui.common.NativeSurfaceInputAdmission
import smallthingz.ui.components.NativeExpansionContent
import smallthingz.ui.components.NativeExpansionView
import smallthingz.ui.components.NativeModalWindowRuntime

/**
 * The adapter owns one stable row. Its nested preferences retain their AndroidX identities while the
 * shipped expansion measures and clips the two Reverb fields. The following folders move by layout.
 */
class FolderAssignmentsPreference(context: Context, attrs: AttributeSet) : PreferenceGroup(context, attrs) {
    private var target: FolderAssignmentFields? = null
    private var mounted: FolderAssignmentReveal? = null
    private var header: PreferenceViewHolder? = null
    private var first = true
    private var last = true

    init { layoutResource = R.layout.preference_folder_assignments }

    override fun isOnSameScreenAsChildren() = false

    internal fun present(selector: ReverbDropdownPreference, destination: FolderListPreference?) {
        target = destination?.let { FolderAssignmentFields(selector, it) }
        mounted?.present(target)
        updateHeaderEdges()
    }

    internal fun bindEdges(first: Boolean, last: Boolean) {
        this.first = first
        this.last = last
        updateHeaderEdges()
    }

    private fun updateHeaderEdges() {
        header?.let { bindDisclosureHeaderEdges(it, first, last, target != null || mounted?.hasContent == true) }
    }

    override fun onBindViewHolder(holder: PreferenceViewHolder) {
        super.onBindViewHolder(holder)
        bindNative(holder, this)
        val container = holder.findViewById(R.id.folder_assignment_expansion) as FrameLayout
        val owner = holder.reverbDropdownOwner() ?: return release(holder)
        val old = mounted
        if (old != null && old.parent === container && old.dropdowns === owner) return
        release()
        header = holder
        FolderAssignmentReveal(context, owner, target, ::updateHeaderEdges).also {
            mounted = it
            container.addView(it, FrameLayout.LayoutParams(-1, -2))
        }
    }

    internal fun release(holder: PreferenceViewHolder? = null) {
        val current = mounted ?: return
        val container = current.parent as? FrameLayout
        if (holder != null && holder.itemView !== container?.parent) return
        mounted = null
        header = null
        current.close()
        container?.removeView(current)
    }
}

private data class FolderAssignmentFields(val selector: ReverbDropdownPreference, val destination: FolderListPreference)

private class FolderAssignmentReveal(
    context: Context,
    val dropdowns: ReverbDropdownOwner,
    initial: FolderAssignmentFields?,
    contentRetired: () -> Unit,
) : FrameLayout(context), DefaultLifecycleObserver, AutoCloseable {
    private var target = initial
    private val runtime = NativeModalWindowRuntime(context)
    private var lifecycle: Lifecycle? = null
    private var closed = false
    private val expansion = NativeExpansionView(context, initial != null, runtime.scope) {
        Fields(context, dropdowns, contentRetired).also { it.bind(requireNotNull(target)) }
    }

    val hasContent get() = expansion.content != null

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        addView(expansion, LayoutParams(-1, -2))
    }

    fun present(fields: FolderAssignmentFields?) {
        if (closed) return
        val wasOpen = target != null
        target = fields
        val controls = expansion.content as? Fields
        if (fields != null) controls?.bind(fields) else if (wasOpen) controls?.retireInput()
        if (wasOpen != (fields != null)) expansion.visible(fields != null)
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        updateAdmission()
    }

    private fun updateAdmission() {
        val body = expansion.content as? Fields ?: return
        body.admit(target != null && isAttachedToWindow && lifecycle?.currentState?.isAtLeast(Lifecycle.State.STARTED) == true &&
            expansion.height > 0 && expansion.height == body.height && body.alpha > 0f)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (closed) return
        lifecycle = findViewTreeLifecycleOwner()?.lifecycle
        lifecycle?.addObserver(this)
        runtime.setStarted(lifecycle?.currentState?.isAtLeast(Lifecycle.State.STARTED) == true)
    }

    override fun onStart(owner: LifecycleOwner) {
        runtime.setStarted(true)
        updateAdmission()
    }

    override fun onStop(owner: LifecycleOwner) {
        runtime.setStarted(false)
        (expansion.content as? Fields)?.admit(false)
    }

    override fun onDestroy(owner: LifecycleOwner) = close()

    override fun onDetachedFromWindow() {
        lifecycle?.removeObserver(this)
        lifecycle = null
        runtime.setStarted(false)
        (expansion.content as? Fields)?.admit(false)
        super.onDetachedFromWindow()
    }

    override fun close() {
        if (closed) return
        closed = true
        lifecycle?.removeObserver(this)
        lifecycle = null
        target = null
        expansion.close()
        runtime.close()
    }

    private data class FieldBinding(
        val field: ReverbDropdownPreference,
        val revision: Any?,
        val value: String?,
        val enabled: Boolean,
        val entries: Array<out CharSequence>?,
    )

    private class Fields(
        context: Context,
        private val owner: ReverbDropdownOwner,
        private val contentRetired: () -> Unit,
    ) : LinearLayout(context), NativeExpansionContent, NativeSurfaceInputAdmission {
        private var admitted = false
        override fun admitsSurfaceInput(descendant: View) = admitted
        override val view: View get() = this
        private val selector = ReverbPreferenceContent(context, this, null)
        private val destination = ReverbPreferenceContent(context, this, null)
        private var selectorBinding: FieldBinding? = null
        private var destinationBinding: FieldBinding? = null

        init {
            orientation = VERTICAL
            admit(false)
            addView(selector, LayoutParams(-1, -2))
            addView(destination, LayoutParams(-1, -2))
            selector.bindEdges(first = false, last = false)
            destination.bindEdges(first = false, last = true, appendGap = false)
        }

        fun admit(value: Boolean) {
            admitted = value
            importantForAccessibility = if (value) IMPORTANT_FOR_ACCESSIBILITY_NO else IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            descendantFocusability = if (value) FOCUS_AFTER_DESCENDANTS else FOCUS_BLOCK_DESCENDANTS
        }

        fun bind(fields: FolderAssignmentFields) {
            selectorBinding = bindField(selector, fields.selector, selectorBinding)
            destinationBinding = bindField(destination, fields.destination, destinationBinding)
        }

        // The group receives aggregate account updates. Rebuild option labels only for a changed field.
        private fun bindField(
            row: ReverbPreferenceContent,
            field: ReverbDropdownPreference,
            previous: FieldBinding?,
        ): FieldBinding {
            val next = FieldBinding(field, field.boundChoiceVersion, field.value, field.isEnabled, field.entries)
            if (next != previous) {
                row.bind(field, false, owner)
            }
            return next
        }

        fun retireInput() {
            admit(false)
            cancelPendingInputEvents()
            clearFocus()
            selectorBinding = null
            destinationBinding = null
            selector.retireDropdownForExit()
            destination.retireDropdownForExit()
        }

        override fun close() {
            selector.unbind()
            destination.unbind()
            contentRetired()
        }
    }
}
