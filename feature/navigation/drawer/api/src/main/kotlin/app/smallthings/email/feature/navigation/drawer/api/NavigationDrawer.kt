package app.smallthings.email.feature.navigation.drawer.api

import androidx.appcompat.app.AppCompatActivity
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.mail.folder.FolderRole

interface NavigationDrawer {
    val parent: AppCompatActivity
    val isOpen: Boolean

    fun selectAccount(accountId: AccountId)

    fun selectFolder(accountId: AccountId, folderId: Long)

    fun selectUnifiedFolder(role: FolderRole)

    fun deselect()

    fun open()

    fun close()

    fun lock()

    fun unlock()
}
