package app.smallthingz.bettermail

import android.content.SharedPreferences

/** Status is only a diagnostic side effect, never authority over the
 * credential transaction. Failure cannot roll back or hide saved accounts. */
internal enum class CredentialSyncStatusFault(val notice: String) {
    OPEN("MySync credential status storage could not be opened."),
    READ("MySync credential status could not be read."),
    INVALID("MySync credential status has an invalid stored type."),
    WRITE("MySync credential status could not start a write."),
    COMMIT("MySync credential status was not saved durably.")
}

/** One model's writer. A failed commit may already have changed the in-memory
 * SharedPreferences map. Do not treat equality as durable until a real retry
 * has returned success; never issue an editor on unchanged confirmed states. */
internal class CredentialSyncStatusWriter {
    private var unconfirmed = false
    @Synchronized fun record(status: SharedPreferences, failure: String?, step: String?): CredentialSyncStatusFault? {
        require((failure == null) == (step == null))
        val same = try {
            if (failure == null) status.all.isEmpty()
            else status.getString("failure", null) == failure && status.getString("step", null) == step
        } catch (_: ClassCastException) { return CredentialSyncStatusFault.INVALID }
        catch (_: Exception) { return CredentialSyncStatusFault.READ }
        if (same && !unconfirmed) return null
        val editor = try {
            if (failure == null) status.edit().clear()
            else status.edit().putString("failure", failure).putString("step", requireNotNull(step))
        } catch (_: Exception) { return CredentialSyncStatusFault.WRITE }
        unconfirmed = true
        return try {
            if (!editor.commit()) CredentialSyncStatusFault.COMMIT
            else { unconfirmed = false; null }
        } catch (_: Exception) { CredentialSyncStatusFault.COMMIT }
    }
}
