package app.smallthings.email.core.ui.theme.api

import android.content.Context
import app.smallthings.email.android.R
import org.smallthingz.ui.ToolbarIconAction

/** Mail supplies its directional back vector and localized navigation command. */
class NativeToolbarBackAction(
    context: Context,
    description: String = context.getString(androidx.appcompat.R.string.abc_action_bar_up_description),
) : ToolbarIconAction(context, requireNotNull(context.getDrawable(R.drawable.ic_arrow_back)), description,
    androidx.appcompat.R.attr.isLightTheme) {
    fun bind(enabled: Boolean = true, onBack: () -> Unit) = bindAction(enabled, onBack)
}
