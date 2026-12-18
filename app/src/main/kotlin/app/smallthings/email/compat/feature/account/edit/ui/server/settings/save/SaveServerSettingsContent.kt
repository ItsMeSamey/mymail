package app.smallthings.email.compat.feature.account.edit.ui.server.settings.save

import app.smallthings.email.compat.feature.account.common.ui.AccountStatusContentKey
import app.smallthings.email.compat.feature.account.common.ui.NativeAccountStatusContent
import android.content.Context
import android.content.res.Configuration
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.lifecycle.LifecycleOwner
import app.smallthings.email.android.R
import app.smallthings.email.core.ui.theme.api.NativeIndeterminateProgressView
import androidx.appcompat.R as AppCompatR
import org.smallthingz.ui.NativeSemanticPalette
import app.smallthings.email.compat.feature.account.common.ui.bindAccountStatusTypography
import org.smallthingz.ui.NativeRichTextView
import org.smallthingz.ui.NativeSurfaceMaterial
import kotlin.math.roundToInt

/** Retained loading/error content. Updating state does not recreate the screen or restart saving. */
internal class SaveServerSettingsContent(context: Context, lifecycleOwner: LifecycleOwner) : FrameLayout(context) {
    private var failed = false
    private val message = NativeRichTextView(context).apply {
        gravity = Gravity.CENTER
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private val progress = NativeIndeterminateProgressView(context).apply { bindOwner(lifecycleOwner) }

    private val stateContent: NativeAccountStatusContent

    init {
        val density = resources.displayMetrics.density
        val column = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            val padding = (32 * density).roundToInt()
            setPadding(padding, padding, padding, padding)
            addView(message, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            addView(progress, LinearLayout.LayoutParams((40 * density).toInt(), (40 * density).toInt()).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                topMargin = (16 * density).toInt()
            })
        }
        stateContent = NativeAccountStatusContent(context, column).apply { bindOwner(lifecycleOwner) }
        addView(stateContent, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER))
    }

    fun bind(state: SaveServerSettingsContract.State) {
        stateContent.begin(saveStatusContentKey(state))
        failed = !state.isLoading && state.error != null
        bindMessage()
        message.setText(
            when {
                state.isLoading -> R.string.account_edit_save_server_settings_loading_message
                state.error == SaveServerSettingsContract.Failure.MailboxChangeRequiresNewAccount ->
                    R.string.account_edit_save_server_settings_mailbox_change_error
                state.error != null -> R.string.account_edit_save_server_settings_error_message
                else -> R.string.account_edit_save_server_settings_success_message
            },
        )
        progress.visibility = if (state.isLoading || state.error == null) View.VISIBLE else View.GONE
        stateContent.rendered()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        stateContent.settleTransition()
        stateContent.requestLayout()
        stateContent.invalidate()
        bindMessage()
    }

    private fun bindMessage() {
        val dark = NativeSurfaceMaterial.isDark(context, AppCompatR.attr.isLightTheme)
        val palette = NativeSemanticPalette.resolve(context, dark)
        message.bindAccountStatusTypography()
        message.setTextColor(if (failed) palette.error else palette.onSurface)
    }
}

internal fun saveStatusContentKey(state: SaveServerSettingsContract.State) =
    AccountStatusContentKey(state.isLoading, state.error)
