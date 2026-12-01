package app.smallthings.email.feature.navigation.drawer.dropdown.data

import app.smallthings.email.compat.legacy.message.controller.MessageCountsProvider
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import app.smallthings.email.feature.mail.folder.FolderRole
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.DomainContract
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.UnifiedDisplayFolder
import app.smallthings.email.feature.search.legacy.LocalMessageSearch

internal class UnifiedFolderRepository(
    private val messageCountsProvider: MessageCountsProvider,
) : DomainContract.UnifiedFolderRepository {

    override fun getUnifiedDisplayFolderFlow(role: FolderRole): Flow<UnifiedDisplayFolder> {
        val search = LocalMessageSearch.createUnifiedSearch(role)

        return messageCountsProvider.getMessageCountsFlow(search).map {
            UnifiedDisplayFolder(
                role = role,
                unreadMessageCount = it.unread,
                starredMessageCount = it.starred,
            )
        }
    }
}
