package app.smallthings.email.legacy.ui.messageview

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import app.smallthings.email.compat.legacy.message.controller.MessageReference

/** Explicit color choices for messages opened in this reader activity. */
internal class ReaderColorChoices(private val savedState: SavedStateHandle) : ViewModel() {
    fun usesOriginal(reference: MessageReference): Boolean =
        savedState.get<ArrayList<String>>(ORIGINAL)?.contains(reference.toIdentityString()) == true

    fun setOriginal(reference: MessageReference, enabled: Boolean) {
        val key = reference.toIdentityString()
        val choices = ArrayList(savedState.get<ArrayList<String>>(ORIGINAL).orEmpty())
        choices.remove(key)
        if (enabled) choices.add(key)
        savedState[ORIGINAL] = choices
    }

    private companion object {
        const val ORIGINAL = "originalMessageColors"
    }
}
