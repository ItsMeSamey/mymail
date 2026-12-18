package app.smallthings.email.feature.account.settings.impl.ui

import android.content.Context
import android.view.View
import android.widget.EditText
import app.smallthings.email.android.R
import app.smallthings.email.core.ui.theme.api.nativeReaderPalette
import app.smallthings.email.core.ui.theme.api.nativeSemanticPalette
import app.smallthings.email.core.ui.theme.api.nativeThemeIsDark
import org.smallthingz.ui.MailFormEditor
import org.smallthingz.ui.MailFormGroup

internal class AccountProfileField @JvmOverloads constructor(context: Context, label: String, editorId: Int = View.generateViewId()) {
    val editor = EditText(context).apply { id = editorId }
    val view = MailFormEditor(context, label, editor,
        R.style.TextAppearance_Email_BodySmall, R.style.TextAppearance_Email_BodyLarge)
}

internal class AccountProfileFields(context: Context, private vararg val fields: AccountProfileField) {
    val view = MailFormGroup(context).apply {
        fields.forEach { addView(it.view) }
    }

    fun bindAppearance() {
        val context = view.context
        val reader = context.nativeReaderPalette()
        val errorInk = context.nativeSemanticPalette().error
        view.bindPalette(reader, context.nativeThemeIsDark())
        fields.forEach { it.view.bindPalette(reader, errorInk) }
    }
}
