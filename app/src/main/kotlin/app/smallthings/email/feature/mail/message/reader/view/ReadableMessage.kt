package app.smallthings.email.legacy.view

import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.style.RelativeSizeSpan
import android.text.style.StrikethroughSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan
import android.text.style.UnderlineSpan
import android.text.Spanned
import android.text.style.ClickableSpan
import android.view.View
import app.smallthings.email.backend.MailNativeLibrary

/** Rust owns visible text and link ranges. Only the platform typesetting and
 * the selected reader's gesture-gated activation callback belong here. */
internal class ReadableMessage private constructor(
    private val checkActive: () -> Unit,
    private val onLink: (String) -> Unit,
) {
    internal class Link(val address: String, private val activate: (String) -> Unit) : ClickableSpan() {
        override fun onClick(widget: View) = activate(address)
    }

    private val text = SpannableStringBuilder()
    private external fun render(source: String)
    private external fun flow(source: String, generated: Boolean): Boolean

    @Suppress("unused") // Called synchronously by the MailCraft block adapter.
    private fun appendRun(value: String, flags: Int, target: String?) {
        checkActive()
        if (value.isEmpty()) return
        val start = text.length
        text.append(value)
        fun applySpan(span: Any) = text.setSpan(span, start, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        val face = flags and (Typeface.BOLD or Typeface.ITALIC)
        if (face != Typeface.NORMAL) applySpan(StyleSpan(face))
        if (flags and 4 != 0) applySpan(UnderlineSpan())
        if (flags and 8 != 0) applySpan(StrikethroughSpan())
        if (flags and 16 != 0) applySpan(TypefaceSpan("monospace"))
        if (flags and 32 != 0) applySpan(RelativeSizeSpan(1.45f))
        if (flags and 64 != 0) applySpan(RelativeSizeSpan(1.2f))
        if (target != null) publish(target, start, text.length)
    }

    @Suppress("unused") // Called synchronously during render, never retained by Rust.
    private fun publish(value: String?, start: Int, end: Int) {
        checkActive()
        if (value == null) return
        if (start < 0) {
            text.append(value)
        } else {
            text.setSpan(Link(value, onLink), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }

    companion object {
        @JvmStatic private external fun previewV1(source: String): String

        fun preview(source: String): String {
            MailNativeLibrary.load()
            return previewV1(source)
        }

        fun formatted(source: String, generated: Boolean, checkActive: () -> Unit, onLink: (String) -> Unit): CharSequence? {
            checkActive()
            MailNativeLibrary.load()
            val scene = ReadableMessage(checkActive, onLink)
            return if (scene.flow(source, generated) && scene.text.isNotBlank()) scene.text else null
        }

        fun prepare(source: String, checkActive: () -> Unit, onLink: (String) -> Unit): CharSequence {
            checkActive()
            MailNativeLibrary.load()
            val scene = ReadableMessage(checkActive, onLink)
            scene.render(source)
            return scene.text
        }
    }
}
