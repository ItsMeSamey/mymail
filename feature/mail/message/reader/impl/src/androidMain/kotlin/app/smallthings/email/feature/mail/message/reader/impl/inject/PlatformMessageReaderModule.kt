package app.smallthings.email.feature.mail.message.reader.impl.inject

import app.smallthings.email.feature.mail.message.reader.api.ui.bridge.MessageReaderBottomSheet
import app.smallthings.email.feature.mail.message.reader.impl.ui.molecule.DefaultMessageReaderBottomSheet
import org.koin.core.module.Module
import org.koin.dsl.module

internal actual fun platformMessageReaderModule(): Module = module {
    single<MessageReaderBottomSheet> { DefaultMessageReaderBottomSheet }
}
