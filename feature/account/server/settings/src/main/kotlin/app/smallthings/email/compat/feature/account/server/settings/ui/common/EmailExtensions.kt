package app.smallthings.email.compat.feature.account.server.settings.ui.common

fun String.toInvalidEmailDomain() = ".${this.substringAfter("@")}"
