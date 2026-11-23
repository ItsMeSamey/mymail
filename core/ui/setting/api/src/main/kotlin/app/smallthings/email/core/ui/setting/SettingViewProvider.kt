package app.smallthings.email.core.ui.setting

import android.content.Context
import android.view.View

/** Creates a native settings surface without retaining an Activity or any composition runtime. */
interface SettingViewProvider {
    fun createView(
        context: Context,
        title: String,
        settings: Settings,
        onSettingValueChange: (SettingValue<*>) -> Unit,
        onBack: () -> Unit,
        subtitle: String? = null,
        actions: List<View> = emptyList(),
    ): View

    /** Rebinds a compatible retained surface; providers may fall back to replacement. */
    fun bindView(
        existingView: View?,
        context: Context,
        title: String,
        settings: Settings,
        onSettingValueChange: (SettingValue<*>) -> Unit,
        onBack: () -> Unit,
        subtitle: String? = null,
        actions: List<View> = emptyList(),
    ): View = createView(context, title, settings, onSettingValueChange, onBack, subtitle, actions)
}
