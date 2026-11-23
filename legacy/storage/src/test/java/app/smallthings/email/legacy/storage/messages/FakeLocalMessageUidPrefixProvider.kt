package app.smallthings.email.legacy.storage.messages

import app.smallthings.email.feature.mail.message.list.LocalMessageUidPrefixProvider

class FakeLocalMessageUidPrefixProvider : LocalMessageUidPrefixProvider {
    override fun get(): String = "K9LOCAL:"
}
