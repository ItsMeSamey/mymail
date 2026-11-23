package app.smallthings.email.feature.account.settings.impl.domain.usecase

import com.eygraber.uri.toKmpUri
import java.io.IOException
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.sync.withLock
import net.thunderbird.components.core.outcome.Outcome
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.avatar.Avatar
import app.smallthings.email.feature.account.avatar.AvatarImageRepository
import app.smallthings.email.feature.account.profile.AccountProfile
import app.smallthings.email.feature.account.profile.AccountProfileRepository
import app.smallthings.email.feature.account.settings.impl.domain.AccountSettingsDomainContract.AccountSettingError
import app.smallthings.email.feature.account.settings.impl.domain.AccountSettingsDomainContract.UpdateGeneralSettingCommand
import app.smallthings.email.feature.account.settings.impl.domain.AccountSettingsDomainContract.UseCase

internal class UpdateGeneralSettings(
    private val repository: AccountProfileRepository,
    private val avatarImageRepository: AvatarImageRepository,
) : UseCase.UpdateGeneralSettings {
    override suspend fun invoke(
        accountId: AccountId,
        command: UpdateGeneralSettingCommand,
    ): Outcome<Unit, AccountSettingError> = AccountProfileMutationLock.mutex.withLock {
        val result = when (command) {
            is UpdateGeneralSettingCommand.UpdateName -> updateAccountProfile(accountId) {
                copy(name = command.value)
            }

            is UpdateGeneralSettingCommand.UpdateColor -> updateAccountProfile(accountId) {
                copy(color = command.value)
            }

            is UpdateGeneralSettingCommand.UpdateAvatar -> updateAccountProfile(accountId) {
                copy(avatar = command.value)
            }
        }

        if (command is UpdateGeneralSettingCommand.UpdateAvatar && result is Outcome.Success) {
            try {
                val current = repository.getById(accountId).firstOrNull()?.avatar as? Avatar.Image
                avatarImageRepository.deleteUnused(accountId, current?.uri?.toKmpUri())
            } catch (_: IOException) {
                // A cleanup failure must not undo a successfully saved profile.
            } catch (_: SecurityException) {
                // Retry obsolete-file cleanup on the next avatar change or account removal.
            }
        }
        result
    }

    private suspend fun updateAccountProfile(
        accountId: AccountId,
        update: AccountProfile.() -> AccountProfile,
    ): Outcome<Unit, AccountSettingError> {
        val accountProfile = repository.getById(accountId).firstOrNull()
            ?: return Outcome.failure(
                AccountSettingError.NotFound(message = "Account profile not found for accountId: $accountId"),
            )
        repository.update(update(accountProfile))
        return Outcome.success(Unit)
    }
}
