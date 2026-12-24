package app.smallthings.email.legacy.view

import android.text.SpannableStringBuilder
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
    private val text = SpannableStringBuilder()
    private external fun render(source: String)

    @Suppress("unused") // Called synchronously during render, never retained by Rust.
    private fun publish(value: String?, start: Int, end: Int) {
        checkActive()
        if (value == null) return
        if (start < 0) {
            text.append(value)
        } else {
            val activate = onLink
            text.setSpan(object : ClickableSpan() {
                override fun onClick(widget: View) = activate(value)
            }, start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }

    companion object {
        @JvmStatic private external fun previewV1(source: String): String

        fun preview(source: String): String {
            MailNativeLibrary.load()
            return previewV1(source)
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
