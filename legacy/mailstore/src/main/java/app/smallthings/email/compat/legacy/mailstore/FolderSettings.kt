package app.smallthings.email.compat.legacy.mailstore

data class FolderSettings(
    val visibleLimit: Int,
    val isVisible: Boolean,
    val isSyncEnabled: Boolean,
    val isNotificationsEnabled: Boolean,
    val isPushEnabled: Boolean,
    val inTopGroup: Boolean,
)
