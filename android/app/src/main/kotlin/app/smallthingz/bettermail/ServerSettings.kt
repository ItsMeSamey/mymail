package app.smallthingz.bettermail

import android.util.Patterns
import android.widget.ScrollView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import org.json.JSONObject
import smallthingz.ui.common.CredentialFieldGroup
import smallthingz.ui.common.CredentialFieldSpec
import smallthingz.ui.common.CredentialFieldState
import smallthingz.ui.common.CredentialKeyboard
import smallthingz.ui.components.NativeGroupLayout
import smallthingz.ui.components.NativeSettingsRow
import smallthingz.ui.components.NativeUiAppearance

private enum class ServerField { FROM, HOST, USER, PASSWORD }

internal fun MainActivity.serverSettings() {
    val user = model.activeUser
    val host = model.activeHost
    if (user.isBlank() || host.isBlank()) return accounts()
    val automatic = model.activeOAuth
    val outgoing = model.outgoing()
    val smtp = when {
        !automatic -> outgoing?.label("host").orEmpty()
        host.equals("imap.gmail.com", true) || host.equals("imap.googlemail.com", true) -> "smtp.gmail.com"
        else -> "smtp.office365.com"
    }
    val recipe = NativeUiAppearance.Default.groupSurfaces.settingsGroup
    val group = recipe.create(this)
    recipe.bind(group, palette)
    val dialog = MaterialAlertDialogBuilder(this).setTitle("Sending and receiving")
        .setView(ScrollView(this).apply {
            setPadding(dp(20), dp(8), dp(20), 0)
            isVerticalScrollBarEnabled = false
            addView(group)
        }).setPositiveButton("Done", null).create()
    fun row(title: String, detail: String, edit: (() -> Unit)? = null) {
        val row = NativeSettingsRow(this, palette.settingsControls)
        row.bind(title, detail, onClick = edit)
        val divider = group.childCount > 0
        group.addRow(row, NativeGroupLayout.LayoutParams(-1, -2).apply { dividerTop = divider })
    }
    fun edit(sending: Boolean): (() -> Unit)? {
        if (automatic) return null
        return {
            if (!model.busy.value && model.activeUser == user && model.activeHost == host && !model.activeOAuth) {
                dialog.dismiss()
                editServer(sending, user, host, outgoing)
            }
        }
    }
    row(user, if (automatic) "OAuth · managed by your provider" else "App password")
    row("Receiving", "$host\nIMAP · TLS · 993", edit(false))
    val security = if (automatic) "STARTTLS · 587" else "TLS · 465"
    row("Sending", smtp.ifBlank { "Set up outgoing mail" } + "\nSMTP · $security", edit(true))
    dialog.show()
}

private fun MainActivity.editServer(sending: Boolean, user: String, host: String, outgoing: JSONObject?) {
    val specs = buildList {
        if (sending) add(CredentialFieldSpec(ServerField.FROM, "From address", CredentialKeyboard.TEXT))
        add(CredentialFieldSpec(ServerField.HOST, if (sending) "SMTP server" else "IMAP server", CredentialKeyboard.URI))
        add(CredentialFieldSpec(ServerField.USER, "Username", CredentialKeyboard.TEXT))
        add(CredentialFieldSpec(ServerField.PASSWORD, "App password"))
    }
    // Keep secrets out of the editable form, including when both servers use the same username.
    val values = mutableMapOf(
        ServerField.HOST to if (sending) outgoing?.label("host").orEmpty() else host,
        ServerField.USER to if (sending) outgoing?.label("user").orEmpty().ifBlank { user } else user,
        ServerField.FROM to outgoing?.label("from").orEmpty().ifBlank { user.takeIf { '@' in it }.orEmpty() },
    )
    var passwordFor: Pair<String, String>? = null
    fun identity() = values.getValue(ServerField.HOST).trim() to values.getValue(ServerField.USER).trim()
    val form = CredentialFieldGroup(this, controls, specs) { id, value ->
        values[id] = value
        if (id == ServerField.PASSWORD) passwordFor = identity()
    }
    fun bind(validate: Boolean): Boolean {
        val fields = specs.map { spec ->
            val value = values[spec.id].orEmpty()
            val error = when {
                !validate -> null
                value.isBlank() -> "Required"
                spec.id == ServerField.FROM && !Patterns.EMAIL_ADDRESS.matcher(value.trim()).matches() -> "Check address"
                spec.id == ServerField.HOST && value.trim().any { it.isWhitespace() || it in "/:@?#" } -> "Enter just the host name"
                spec.id == ServerField.PASSWORD && passwordFor != identity() -> "Re-enter for this server and username"
                else -> null
            }
            if (error != null && spec.id == ServerField.PASSWORD) values.remove(spec.id)
            CredentialFieldState(spec.id, values[spec.id].orEmpty(), error = error)
        }
        form.bind(fields)
        return fields.none { it.error != null }
    }
    bind(false)
    val dialog = MaterialAlertDialogBuilder(this)
        .setTitle(if (sending) "SMTP · TLS · 465" else "IMAP · TLS · 993")
        .setView(ScrollView(this).apply {
            setPadding(dp(20), dp(8), dp(20), 0)
            isVerticalScrollBarEnabled = false
            addView(form.view)
        }).setNegativeButton("Cancel", null)
        .setPositiveButton(if (sending) "Save" else "Connect", null).show()
    dialog.setOnDismissListener { form.close(); values.clear() }
    dialog.getButton(-1).setOnClickListener {
        if (model.busy.value || !bind(true)) return@setOnClickListener
        if (model.activeUser != user || model.activeHost != host || model.activeOAuth) {
            dialog.dismiss()
            notice("Account changed. Reopen settings.")
            return@setOnClickListener
        }
        val (server, username) = identity()
        val login = JSONObject().put("host", server).put("user", username)
            .put("password", values.getValue(ServerField.PASSWORD))
        if (sending) model.saveOutgoing(login.put("from", values.getValue(ServerField.FROM).trim()))
        else {
            if (server == host && username == user && outgoing != null) login.put("smtp", outgoing)
            model.send("connect", login)
        }
        dialog.dismiss()
    }
}
