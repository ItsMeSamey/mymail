package app.smallthings.email.compat.feature.account.oauth.domain.entity

import app.smallthings.email.legacy.mail.AuthType
import app.smallthings.email.legacy.mail.ServerSettings

fun ServerSettings?.isOAuth() = this?.authenticationType == AuthType.XOAUTH2
