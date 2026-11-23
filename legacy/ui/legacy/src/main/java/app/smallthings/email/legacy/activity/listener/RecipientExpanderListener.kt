package app.smallthings.email.legacy.activity.listener

import app.smallthings.email.legacy.helper.SimpleTextWatcher

class RecipientExpanderListener(
    private val isRecipientExpanderExpanded: () -> Boolean,
    private val onBeforeTextChanged: () -> Unit,
) : SimpleTextWatcher() {
    override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {
        if (isRecipientExpanderExpanded()) {
            onBeforeTextChanged()
        }
    }
}
