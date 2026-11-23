package app.smallthings.email.app.common.feature.mail.message

import app.smallthings.email.legacy.LegacyMail
import app.smallthings.email.legacy.mail.Message
import app.smallthings.email.legacy.mail.Part
import app.smallthings.email.legacy.mailstore.DefaultAttachmentViewInfoMapper
import app.smallthings.email.legacy.ui.helper.SizeFormatter
import app.smallthings.email.app.common.feature.mail.message.data.repository.DefaultMessageQueryRepository
import app.smallthings.email.app.common.feature.mail.message.list.LegacyUpdateSortCriteria
import app.smallthings.email.app.common.feature.mail.message.mapper.AttachmentResolver
import app.smallthings.email.app.common.feature.mail.message.mapper.DefaultMessageDataMapper
import app.smallthings.email.core.android.account.SortType
import app.smallthings.email.feature.mail.message.domain.MessageQueryRepository
import app.smallthings.email.feature.mail.message.list.domain.model.SortCriteria
import app.smallthings.email.feature.mail.message.list.extension.toSortType
import app.smallthings.email.feature.mail.message.mapper.MessageDataMapper
import app.smallthings.email.feature.mail.message.reader.api.domain.mapper.AttachmentViewInfoMapper
import org.koin.android.ext.koin.androidApplication
import org.koin.dsl.module
import app.smallthings.email.feature.mail.message.list.domain.DomainContract as MessageListDomainContract

internal val mailMessageModule = module {
    single<MessageListDomainContract.UseCase.GetDefaultSortCriteria> {
        MessageListDomainContract.UseCase.GetDefaultSortCriteria {
            val primary = LegacyMail.sortType.toSortType(isAscending = LegacyMail.isSortAscending(LegacyMail.sortType))
            val secondary = LegacyMail.sortType
                .takeUnless { it in setOf(SortType.SORT_DATE, SortType.SORT_ARRIVAL) }
                ?.let(LegacyMail::isSortAscending)
                ?.let(SortType.SORT_DATE::toSortType)
            SortCriteria(primary = primary, secondary = secondary)
        }
    }

    single<MessageListDomainContract.UseCase.UpdateSortCriteria> {
        LegacyUpdateSortCriteria(logger = get(), accountManager = get())
    }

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
