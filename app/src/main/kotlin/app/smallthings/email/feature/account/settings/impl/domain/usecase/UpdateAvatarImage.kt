package app.smallthings.email.feature.account.settings.impl.domain.usecase

import com.eygraber.uri.Uri
import com.eygraber.uri.toKmpUri
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import net.thunderbird.components.core.outcome.Outcome
import app.smallthings.email.core.file.MimeType
import app.smallthings.email.core.file.MimeTypeResolver
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.avatar.Avatar
import app.smallthings.email.feature.account.avatar.AvatarImageRepository
import app.smallthings.email.feature.account.profile.AccountProfileRepository
import app.smallthings.email.feature.account.settings.impl.domain.AccountSettingsDomainContract.AccountSettingError
import app.smallthings.email.feature.account.settings.impl.domain.AccountSettingsDomainContract.UseCase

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
