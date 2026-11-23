package app.smallthings.email.feature.mail.message.export.eml

import com.eygraber.uri.Uri
import net.thunderbird.components.core.outcome.Outcome
import app.smallthings.email.core.file.FileManager
import app.smallthings.email.core.file.FileOperationError

internal class FakeFileManager : FileManager {
    var lastSource: Uri? = null
    var lastDestination: Uri? = null
    var lastCreatedDir: Uri? = null

    var nextResult: Outcome<Unit, FileOperationError> = Outcome.Success(Unit)

    override suspend fun copy(sourceUri: Uri, destinationUri: Uri): Outcome<Unit, FileOperationError> {
        lastSource = sourceUri
        lastDestination = destinationUri
        return nextResult
    }

    override suspend fun delete(uri: Uri): Outcome<Unit, FileOperationError> {
        return nextResult
    }

    override suspend fun createDirectories(uri: Uri): Outcome<Unit, FileOperationError> {
        lastCreatedDir = uri
        return nextResult
    }
}
