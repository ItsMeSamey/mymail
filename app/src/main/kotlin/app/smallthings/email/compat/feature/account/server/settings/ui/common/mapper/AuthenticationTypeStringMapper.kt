package app.smallthings.email.compat.feature.account.server.settings.ui.common.mapper

import app.smallthings.email.legacy.mail.AuthType
import android.content.res.Resources
import app.smallthings.email.android.R

internal fun AuthType.toResourceString(resources: Resources): String {
    return when (this) {
        AuthType.NONE -> {
            resources.getString(R.string.account_server_settings_authentication_none)
        }

        AuthType.PLAIN -> {
            resources.getString(R.string.account_server_settings_authentication_password_cleartext)
        }

        AuthType.CRAM_MD5 -> {
            resources.getString(R.string.account_server_settings_authentication_password_encrypted)
        }

        AuthType.EXTERNAL -> {
            resources.getString(R.string.account_server_settings_authentication_client_certificate)
        }

        AuthType.XOAUTH2 -> {
            resources.getString(R.string.account_server_settings_authentication_client_oauth)
        }
    }
}
