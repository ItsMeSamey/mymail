package app.smallthings.email.app.common.feature.mail.message

import app.smallthings.email.legacy.mail.Message
import app.smallthings.email.legacy.mail.Part
import app.smallthings.email.legacy.mailstore.DefaultAttachmentViewInfoMapper
import app.smallthings.email.legacy.ui.helper.SizeFormatter
import app.smallthings.email.app.common.feature.mail.message.data.repository.DefaultMessageQueryRepository
import app.smallthings.email.app.common.feature.mail.message.mapper.AttachmentResolver
import app.smallthings.email.app.common.feature.mail.message.mapper.DefaultMessageDataMapper
import app.smallthings.email.feature.mail.message.domain.MessageQueryRepository
import app.smallthings.email.feature.mail.message.mapper.MessageDataMapper
import app.smallthings.email.feature.mail.message.reader.api.domain.mapper.AttachmentViewInfoMapper
import org.koin.android.ext.koin.androidApplication
import org.koin.dsl.module

internal val mailMessageModule = module {
    single<AttachmentViewInfoMapper<Part>> {
        DefaultAttachmentViewInfoMapper(SizeFormatter(androidApplication().resources)::formatSize)
    }

    factory { AttachmentResolver(logger = get(), context = androidApplication()) }

    single<MessageDataMapper<Message>> {
        DefaultMessageDataMapper(
            logger = get(),
            attachmentResolver = get(),
            context = get(),
        )
    }

    single<MessageQueryRepository> {
        DefaultMessageQueryRepository(
            logger = get(),
            localStoreProvider = get(),
        )
    }
}
