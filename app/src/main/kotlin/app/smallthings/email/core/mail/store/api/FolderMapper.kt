package app.smallthings.email.compat.legacy.mailstore

import app.smallthings.email.feature.mail.folder.FolderType

fun interface FolderMapper<T> {
    fun map(folder: FolderDetailsAccessor): T
}

interface FolderDetailsAccessor {
    val id: Long
    val serverId: String?
    val name: String
    val type: FolderType
    val isLocalOnly: Boolean
    val isInTopGroup: Boolean
    val isSyncEnabled: Boolean
    val isVisible: Boolean
    val isNotificationsEnabled: Boolean
    val isPushEnabled: Boolean
    val visibleLimit: Int
    val moreMessages: MoreMessages
    val lastChecked: Long?
    val unreadMessageCount: Int
    val starredMessageCount: Int

    fun serverIdOrThrow(): String
}
