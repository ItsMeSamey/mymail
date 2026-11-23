package app.smallthings.email.app.common.account.data

import app.smallthings.email.core.preference.storage.StorageProvider
import app.smallthings.email.feature.account.AccountId

class DefaultAccountDisplayOrderManager(
    private val storageProvider: StorageProvider,
) : AccountDisplayOrderManager {

    override fun moveToPosition(accountId: AccountId, newPosition: Int) {
        val accountUuids = storageProvider.storage.getStringOrDefault("accountUuids", "")
            .split(",")
            .filter { it.isNotEmpty() }

        val oldPosition = accountUuids.indexOf(accountId.toString())
        if (oldPosition == -1) return

        val mutableUuids = accountUuids.toMutableList()
        mutableUuids.removeAt(oldPosition)

        val targetPosition = newPosition.coerceIn(0, mutableUuids.size)
        if (oldPosition == targetPosition) return

        mutableUuids.add(targetPosition, accountId.toString())

        val newAccountUuidsString = mutableUuids.joinToString(separator = ",")
        val editor = storageProvider.createStorageEditor()
        editor.putString("accountUuids", newAccountUuidsString)
        check(editor.commit()) { "Failed to update account display order" }
    }
}
