// SPDX-License-Identifier: Apache-2.0
// Modified from SmallThingz/native-ui-components 7344e44. Ported the Android window adapter to Kotlin.
package org.smallthingz.ui

import android.view.View
import android.view.ViewTreeObserver
import android.view.Window
import android.view.WindowManager

class InspectionWindowInput(
    modal: Window,
    anchor: Window,
    private val scene: NativeInspection,
    private val owner: Owner,
) : AutoCloseable, View.OnAttachStateChangeListener, ViewTreeObserver.OnWindowFocusChangeListener {
    interface Owner {
        fun hide(hidden: Runnable, interrupted: Runnable)
        fun beforeEvent() {}
        fun finish(selected: Boolean)
        fun finishEffect(effect: Int) = finish(effect == NativeInspection.SELECTED)
    }

    private val root = modal.decorView
    private var resumed = false
    private var closed = false
    private var observer: ViewTreeObserver? = null

    init {
        if (anchor.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0) {
            modal.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
        root.addOnAttachStateChangeListener(this)
        if (root.isAttachedToWindow) onViewAttachedToWindow(root)
    }

    fun setResumed(value: Boolean) {
        resumed = value
        syncActive()
    }

    private fun syncActive() {
        val active = resumed && root.isAttachedToWindow && root.hasWindowFocus() &&
            root.isShown && root.windowVisibility == View.VISIBLE
        send(scene.revision(), 0, if (active) NativeInspection.ACTIVE else NativeInspection.INACTIVE, 0, 0, 0f)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) = syncActive()

    override fun onViewAttachedToWindow(view: View) {
        if (closed) return
        observer = root.viewTreeObserver.also { it.addOnWindowFocusChangeListener(this) }
        syncActive()
    }

    override fun onViewDetachedFromWindow(view: View) = close()

    fun send(revision: Long, transition: Long, kind: Int, target: Int, source: Int, progress: Float) {
        if (closed) return
        owner.beforeEvent()
        val before = scene.phase()
        val original = scene.transition()
        val effect = scene.event(revision, transition, kind, target, source, progress)
        if (effect != NativeInspection.NONE) {
            owner.finishEffect(effect)
        } else if (scene.phase() == NativeInspection.HIDING &&
            (before != NativeInspection.HIDING || original != scene.transition())
        ) {
            val token = scene.transition()
            val version = scene.revision()
            owner.hide(
                { send(version, token, NativeInspection.HIDDEN, 0, 0, 0f) },
                { send(version, token, NativeInspection.HIDE_INTERRUPTED, 0, 0, 0f) },
            )
        }
    }

    fun cancelContentInput() = send(scene.revision(), 0, NativeInspection.CANCEL_INPUT, 0, 0, 0f)

    override fun close() {
        if (closed) return
        closed = true
        observer?.takeIf { it.isAlive }?.removeOnWindowFocusChangeListener(this)
        observer = null
        root.removeOnAttachStateChangeListener(this)
        scene.close()
    }
}
