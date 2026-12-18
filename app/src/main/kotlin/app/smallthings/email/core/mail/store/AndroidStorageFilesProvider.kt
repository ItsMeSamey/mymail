package app.smallthings.email.legacy.mailstore

import android.content.Context
import java.io.File
import app.smallthings.email.feature.account.AccountId

internal class AndroidStorageFilesProvider(
    private val context: Context,
    private val accountId: AccountId,
) : InspectableStorageFiles {
    override fun getDatabaseFile(): File {
        return context.getDatabasePath("$accountId.db")
    }

    // Context.getDatabasePath() can create the databases directory.
    override fun getDatabaseFileForReading(): File = File(context.dataDir, "databases/$accountId.db")

    override fun getAttachmentDirectoryForReading(): File = File(context.dataDir, "databases/$accountId.db_att")

    override fun getAttachmentDirectory(): File {
        return context.getDatabasePath("$accountId.db_att")
    }
}
