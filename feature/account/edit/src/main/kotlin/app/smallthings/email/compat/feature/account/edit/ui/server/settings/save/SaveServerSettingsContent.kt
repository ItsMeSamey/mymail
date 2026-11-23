package app.smallthings.email.compat.feature.account.edit.ui.server.settings.save

import android.content.Context
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.lifecycle.LifecycleOwner
import app.smallthings.email.compat.feature.account.edit.R
import app.smallthings.email.core.ui.theme.api.NativeIndeterminateProgressView

/** Retained loading/error content. Updating state does not recreate the screen or restart saving. */
internal class SaveServerSettingsContent(context: Context, lifecycleOwner: LifecycleOwner) : FrameLayout(context) {
    private val message = TextView(context).apply {
        gravity = Gravity.CENTER
        textSize = 16f
        setTypeface(typeface, Typeface.BOLD)
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private val progress = NativeIndeterminateProgressView(context).apply { bindOwner(lifecycleOwner) }

    private val stateContent: NativeSaveStateContent

    init {
        val density = resources.displayMetrics.density
        val column = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            val padding = (24 * density).toInt()
            setPadding(padding, padding, padding, padding)
            addView(message, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            addView(progress, LinearLayout.LayoutParams((40 * density).toInt(), (40 * density).toInt()).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                topMargin = (16 * density).toInt()
            })
        }
        stateContent = NativeSaveStateContent(context, column).apply { bindOwner(lifecycleOwner) }
        addView(stateContent, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER))
    }

    fun bind(state: SaveServerSettingsContract.State) {
        stateContent.begin(saveStatusContentKey(state))
        message.setText(
            when {
                state.isLoading -> R.string.account_edit_save_server_settings_loading_message
                state.error != null -> R.string.account_edit_save_server_settings_error_message
                else -> R.string.account_edit_save_server_settings_success_message
            },
        )
        progress.visibility = if (state.isLoading || state.error == null) View.VISIBLE else View.GONE
        stateContent.rendered()
    }
}
