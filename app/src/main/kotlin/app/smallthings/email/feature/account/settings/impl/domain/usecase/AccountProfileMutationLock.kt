package app.smallthings.email.feature.account.settings.impl.domain.usecase

import app.smallthings.email.core.file.MimeType
import app.smallthings.email.core.file.MimeTypeResolver
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.avatar.Avatar
import app.smallthings.email.feature.account.avatar.AvatarImageRepository
import app.smallthings.email.feature.account.profile.AccountProfile
import app.smallthings.email.feature.account.profile.AccountProfileRepository
import app.smallthings.email.feature.account.settings.impl.domain.AccountSettingsDomainContract.AccountSettingError
import app.smallthings.email.feature.account.settings.impl.domain.AccountSettingsDomainContract.UpdateGeneralSettingCommand
import app.smallthings.email.feature.account.settings.impl.domain.AccountSettingsDomainContract.UseCase
import app.smallthings.email.feature.account.settings.impl.domain.AccountSettingsDomainContract.ValidateAccountNameError
import app.smallthings.email.feature.account.settings.impl.domain.AccountSettingsDomainContract.ValidateMonogramError
import com.eygraber.uri.Uri
import com.eygraber.uri.toKmpUri
import java.io.File
import java.io.IOException
import java.text.BreakIterator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import net.thunderbird.components.core.outcome.Outcome

/** Serializes profile read-modify-write operations, including avatar publication. */
internal object AccountProfileMutationLock {
    val mutex = Mutex()
}

internal class GetAccountName(
    private val repository: AccountProfileRepository,
) : UseCase.GetAccountName {

    override fun invoke(accountId: AccountId): Flow<Outcome<String, AccountSettingError>> {
        return repository.getById(accountId).map { profile ->
            if (profile != null) {
                Outcome.success(profile.name)
            } else {
                Outcome.failure(
                    AccountSettingError.NotFound(
                        message = "Account profile not found for accountId: $accountId",
                    ),
                )
            }
        }
    }
}

internal class GetAccountProfile(
    private val repository: AccountProfileRepository,
) : UseCase.GetAccountProfile {
    override fun invoke(accountId: AccountId): Flow<Outcome<AccountProfile, AccountSettingError>> {
        return repository.getById(accountId).map { profile ->
            if (profile != null) {
                Outcome.Success(profile)
            } else {
                Outcome.failure(
                    AccountSettingError.NotFound(
                        message = "AccountProfile not found for accountId: $accountId",
                    ),
                )
            }
        }
    }
}

internal class UpdateAvatarImage(
    private val repository: AvatarImageRepository,
    private val mimeTypeResolver: MimeTypeResolver,
    private val profileRepository: AccountProfileRepository,
) : UseCase.UpdateAvatarImage {
    override suspend fun invoke(accountId: AccountId, imageUri: Uri): Outcome<Avatar.Image, AccountSettingError> =
        AccountProfileMutationLock.mutex.withLock {
            var stagedUri: Uri? = null
            try {
                val mimeType = withContext(Dispatchers.IO) { mimeTypeResolver.getMimeType(imageUri) }
                if (mimeType != MimeType.JPEG && mimeType != MimeType.PNG) {
                    return@withLock Outcome.Failure(
                        AccountSettingError.UnsupportedFormat("Only JPEG and PNG images are supported."),
                    )
                }
                val profile = profileRepository.getById(accountId).firstOrNull()
                    ?: return@withLock Outcome.Failure(AccountSettingError.NotFound("Account profile not found"))
                val storedUri = repository.update(accountId, imageUri)
                stagedUri = storedUri
                val avatar = Avatar.Image(accountId = accountId, uri = storedUri.toString())
                profileRepository.update(profile.copy(avatar = avatar))
                // A failed or cancelled metadata write must not delete a possibly committed image.
                // Read the authoritative profile before cleaning up any obsolete images.
                withContext(NonCancellable) {
                    val current = profileRepository.getById(accountId).firstOrNull()?.avatar
                    try {
                        repository.deleteUnused(accountId, (current as? Avatar.Image)?.uri?.toKmpUri())
                    } catch (_: IOException) {
                        // Cleanup can retry on the next successful update or account removal.
                    } catch (_: SecurityException) {
                        // The published image remains valid when old-file cleanup is denied.
                    }
                }
                Outcome.Success(avatar)
            } catch (error: CancellationException) {
                discardUncommitted(accountId, stagedUri)
                throw error
            } catch (error: Exception) {
                discardUncommitted(accountId, stagedUri)
                Outcome.Failure(AccountSettingError.StorageError("Failed to store avatar image"), cause = error)
            }
        }

    private suspend fun discardUncommitted(accountId: AccountId, stagedUri: Uri?) {
        if (stagedUri == null) return
        withContext(NonCancellable) {
            try {
                val current = profileRepository.getById(accountId).firstOrNull()?.avatar as? Avatar.Image
                val isPublished = withContext(Dispatchers.IO) {
                    val currentPath = current?.uri?.toKmpUri()?.path?.let { File(it).canonicalPath }
                    val stagedPath = stagedUri.path?.let { File(it).canonicalPath }
                    currentPath == stagedPath
                }
                if (!isPublished) repository.discard(accountId, stagedUri)
            } catch (_: Exception) {
                // If commit status cannot be read, retaining the file is safer than deleting a referenced image.
            }
        }
    }
}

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
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                // The profile is already committed. Retry obsolete-file cleanup on a later change or removal.
            }
        }
        result
    }

    private suspend fun updateAccountProfile(
        accountId: AccountId,
        update: AccountProfile.() -> AccountProfile,
    ): Outcome<Unit, AccountSettingError> {
        return try {
            val accountProfile = repository.getById(accountId).firstOrNull()
                ?: return Outcome.failure(
                    AccountSettingError.NotFound(message = "Account profile not found for accountId: $accountId"),
                )
            repository.update(update(accountProfile))
            Outcome.success(Unit)
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            Outcome.failure(AccountSettingError.StorageError("Failed to save account profile"))
        }
    }
}

internal class ValidateAccountName : UseCase.ValidateAccountName {

    override fun invoke(name: String): Outcome<Unit, ValidateAccountNameError> {
        return when {
            name.isBlank() -> Outcome.failure(ValidateAccountNameError.EmptyName)
            name.length > MAX_NAME_LENGTH -> Outcome.failure(ValidateAccountNameError.TooLongName)
            else -> Outcome.success(Unit)
        }
    }

    private companion object {
        /**
         * Maximum length for an account name.
         *
         * See [RFC 5321, 4.5.3.1.3](https://datatracker.ietf.org/doc/html/rfc5321#section-4.5.3.1.3).
         *
         * The account name could be an email address. So the maximum length of 'Path' limits the length of the
         * whole email address and thus the account name.
         */
        const val MAX_NAME_LENGTH = 254
    }
}

internal class ValidateAvatarMonogram : UseCase.ValidateAvatarMonogram {

    override fun invoke(monogram: String): Outcome<Unit, ValidateMonogramError> = when {
        monogram.isBlank() -> Outcome.failure(ValidateMonogramError.EmptyMonogram)
        monogram.graphemeClusterCount() > MAX_MONOGRAM_LENGTH -> Outcome.failure(ValidateMonogramError.TooLongMonogram)
        else -> Outcome.success(Unit)
    }

    /**
     * Counts the grapheme clusters in this string, so that a single multi-code-point character such
     * as an emoji (including ZWJ sequences like 🐦‍🔥) counts as one, not as several UTF-16 units.
     */
    private fun String.graphemeClusterCount(): Int {
        val iterator = BreakIterator.getCharacterInstance()
        iterator.setText(this)
        var count = 0
        while (iterator.next() != BreakIterator.DONE) {
            count++
        }
        return count
    }

    private companion object {
        const val MAX_MONOGRAM_LENGTH = 3
    }
}
