package app.smallthings.email.legacy.fixture

import app.smallthings.email.feature.mail.message.list.LocalMessageUidPrefixProvider

class SqliteUidPrefix : LocalMessageUidPrefixProvider {
    override fun get(): String = "FAKE"
}
