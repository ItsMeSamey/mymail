package app.smallthings.email.compat.feature.account.server.settings.ui.common.mapper

import android.content.res.Resources
import app.smallthings.email.android.R
import app.smallthings.email.compat.feature.account.server.settings.domain.ValidateImapPrefixError
import app.smallthings.email.compat.feature.account.server.settings.domain.usecase.ValidatePassword.ValidatePasswordError
import app.smallthings.email.compat.feature.account.server.settings.domain.ValidatePortError
import app.smallthings.email.compat.feature.account.server.settings.domain.ValidateServerError
import app.smallthings.email.compat.feature.account.server.settings.domain.ValidateUsernameError
import app.smallthings.email.core.validation.ValidationError

fun ValidationError.toResourceString(resources: Resources): String {
    return when (this) {
        is ValidateServerError -> toServerErrorString(resources)
        is ValidatePortError -> toPortErrorString(resources)
        is ValidateUsernameError -> toUsernameErrorString(resources)
        is ValidatePasswordError -> toPasswordErrorString(resources)
        is ValidateImapPrefixError -> toImapPrefixErrorString(resources)
        else -> throw IllegalArgumentException("Unknown error: $this")
    }
}

private fun ValidateServerError.toServerErrorString(resources: Resources): String {
    return when (this) {
        ValidateServerError.EmptyServer -> resources.getString(
            R.string.account_server_settings_validation_error_server_required,
        )

        ValidateServerError.InvalidHostnameOrIpAddress -> resources.getString(
            R.string.account_server_settings_validation_error_server_invalid_ip_or_hostname,
        )
    }
}

private fun ValidatePortError.toPortErrorString(resources: Resources): String {
    return when (this) {
        is ValidatePortError.EmptyPort -> resources.getString(
            R.string.account_server_settings_validation_error_port_required,
        )

        is ValidatePortError.InvalidPort -> resources.getString(
            R.string.account_server_settings_validation_error_port_invalid,
        )
    }
}

private fun ValidateUsernameError.toUsernameErrorString(resources: Resources): String {
    return when (this) {
        ValidateUsernameError.EmptyUsername -> resources.getString(
            R.string.account_server_settings_validation_error_username_required,
        )
        ValidateUsernameError.ContainsLineBreak -> resources.getString(
            R.string.account_server_settings_validation_error_username_line_break,
        )
    }
}

private fun ValidatePasswordError.toPasswordErrorString(resources: Resources): String {
    return when (this) {
        ValidatePasswordError.EmptyPassword -> resources.getString(
            R.string.account_server_settings_validation_error_password_required,
        )
        ValidatePasswordError.ContainsLineBreak -> resources.getString(
            R.string.account_server_settings_validation_error_password_line_break,
        )
    }
}

private fun ValidateImapPrefixError.toImapPrefixErrorString(resources: Resources): String {
    return when (this) {
        ValidateImapPrefixError.BlankImapPrefix -> resources.getString(
            R.string.account_server_settings_validation_error_imap_prefix_blank,
        )
    }
}
