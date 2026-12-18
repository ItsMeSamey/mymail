package app.smallthings.email.compat.feature.account.server.settings.ui.common

import app.smallthings.email.core.common.mail.toEmailAddressOrNull

// Leave room for the user to enter the server prefix. Never infer a server from an incomplete address.
fun String.toInvalidEmailDomain(): String = toEmailAddressOrNull()?.let { ".${it.domain.value}" }.orEmpty()
