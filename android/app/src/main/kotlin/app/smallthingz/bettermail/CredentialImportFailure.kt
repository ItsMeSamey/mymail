package app.smallthingz.bettermail

import kotlinx.coroutines.CancellationException

internal enum class CredentialImportStage(val notice: String) {
    EXPIRED_RECOVERY("Recovery confirmation expired. Choose Restore again."),
    BUSY("Mail is busy. Restore was not started."),
    READ("Could not read credential backup."),
    DECRYPT("Could not unlock credential backup. Check the passphrase or file."),
    FORMAT("Credential backup is invalid or conflicts with an existing owner."),
    VAULT("Could not save credentials securely.")
}
internal class CredentialImportFailure(val stage: CredentialImportStage): Exception(stage.notice)
internal inline fun <T> credentialImportStage(stage: CredentialImportStage, block: () -> T): T =
    try { block() }
    catch (cancelled: CancellationException) { throw cancelled }
    catch (_: Exception) { throw CredentialImportFailure(stage) }
