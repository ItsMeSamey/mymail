package app.smallthings.email.feature.account.avatar.data.datasource

import com.eygraber.uri.Uri
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlin.time.Clock
import kotlin.time.ExperimentalTime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import net.thunderbird.components.core.outcome.Outcome
import app.smallthings.email.core.file.DirectoryProvider
import app.smallthings.email.core.file.FileManager
import app.smallthings.email.core.file.MimeType
import app.smallthings.email.core.file.MimeTypeResolver
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.avatar.data.AvatarDataContract.DataSource.LocalAvatarImage

@OptIn(ExperimentalTime::class)
internal class LocalAvatarImageDataSource(
    private val fileManager: FileManager,
    private val directoryProvider: DirectoryProvider,
    private val mimeTypeResolver: MimeTypeResolver,
    private val clock: Clock,
) : LocalAvatarImage {
    override suspend fun update(id: AccountId, imageUri: Uri): Uri = withContext(Dispatchers.IO) {
        val extension = if (mimeTypeResolver.getMimeType(imageUri) == MimeType.PNG) "png" else "jpg"
        val directory = avatarDirectory()
        requireSuccess(fileManager.createDirectories(directory), "Unable to create avatar directory")
        // Immutable names keep the currently referenced image intact until the profile commit.
        val destination = directory.buildUpon().appendPath("$id-${UUID.randomUUID()}.$extension").build()
        var copied = false
        try {
            requireSuccess(fileManager.copy(imageUri, destination), "Unable to copy avatar image")
            copied = true
            destination.buildUpon()
                .appendQueryParameter("v", clock.now().toEpochMilliseconds().toString())
                .build()
        } finally {
            if (!copied) {
                withContext(NonCancellable) {
                    try {
                        fileManager.delete(destination)
                    } catch (_: Exception) {
                        // Never remove the previous image to recover a failed new copy.
                    }
                }
            }
        }
    }

    override suspend fun delete(id: AccountId) = deleteUnused(id, currentImageUri = null)

    override suspend fun deleteUnused(id: AccountId, currentImageUri: Uri?) = withContext(Dispatchers.IO) {
        val directory = avatarDirectory()
        val directoryFile = File(directory.path ?: throw IOException("Missing avatar directory path"))
        val currentPath = currentImageUri?.path?.let { File(it).canonicalPath }
        val fileNames = linkedSetOf("$id.jpg", "$id.png")
        directoryFile.listFiles()?.forEach { file ->
            if (isManagedName(id, file.name)) fileNames += file.name
        }
        for (name in fileNames) {
            val file = File(directoryFile, name)
            if (file.canonicalPath != currentPath) {
                requireSuccess(
                    fileManager.delete(directory.buildUpon().appendPath(name).build()),
                    "Unable to delete unused avatar image",
                )
            }
        }
    }

    override suspend fun discard(id: AccountId, imageUri: Uri) = withContext(Dispatchers.IO) {
        val directoryPath = avatarDirectory().path ?: throw IOException("Missing avatar directory path")
        val file = File(imageUri.path ?: throw IOException("Missing avatar image path"))
        if (file.canonicalFile.parentFile != File(directoryPath).canonicalFile || !isManagedName(id, file.name)) {
            throw IOException("Refusing to discard an unmanaged avatar image")
        }
        requireSuccess(fileManager.delete(imageUri), "Unable to discard avatar image")
    }

    private suspend fun avatarDirectory(): Uri = directoryProvider.getFilesDir().buildUpon()
        .appendPath(LocalAvatarImage.DIRECTORY_NAME).build()

    private fun isManagedName(id: AccountId, name: String): Boolean {
        val uuid = "[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}"
        return Regex("^${Regex.escape(id.toString())}(?:-$uuid)?[.](?:jpg|png)$").matches(name)
    }

    private fun requireSuccess(result: Outcome<Unit, *>, message: String) {
        if (result is Outcome.Failure) throw IOException(message, result.cause as? Throwable)
    }
}
