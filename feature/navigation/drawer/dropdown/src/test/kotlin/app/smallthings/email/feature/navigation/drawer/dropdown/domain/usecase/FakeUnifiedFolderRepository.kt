package app.smallthings.email.feature.navigation.drawer.dropdown.domain.usecase

import kotlinx.coroutines.flow.Flow
import app.smallthings.email.feature.mail.folder.FolderRole
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.DomainContract.UnifiedFolderRepository
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.UnifiedDisplayFolder

internal class FakeUnifiedFolderRepository(
    private val displayUnifiedFolderFlows: Map<FolderRole, Flow<UnifiedDisplayFolder>> = emptyMap(),
) : UnifiedFolderRepository {
    override fun getUnifiedDisplayFolderFlow(role: FolderRole): Flow<UnifiedDisplayFolder> {
        return displayUnifiedFolderFlows.getValue(role)
    }
}
