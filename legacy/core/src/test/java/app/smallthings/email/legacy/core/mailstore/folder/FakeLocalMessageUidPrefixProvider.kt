package app.smallthings.email.legacy.core.mailstore.folder

import app.smallthings.email.feature.mail.message.list.LocalMessageUidPrefixProvider

class FakeLocalMessageUidPrefixProvider : LocalMessageUidPrefixProvider {
    override fun get(): String = "FAKE"
}
