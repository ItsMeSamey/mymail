package app.smallthings.email.compat.feature.account.server.settings.ui.common.mapper

import android.content.res.Resources
import app.smallthings.email.android.R
import app.smallthings.email.legacy.mail.ConnectionSecurity

internal fun ConnectionSecurity.toResourceString(resources: Resources): String {
    return when (this) {
        ConnectionSecurity.NONE -> resources.getString(R.string.account_server_settings_connection_security_none)

        ConnectionSecurity.STARTTLS_REQUIRED -> resources.getString(
            R.string.account_server_settings_connection_security_start_tls,
        )

        ConnectionSecurity.SSL_TLS_REQUIRED -> resources.getString(R.string.account_server_settings_connection_security_ssl)
    }
}
