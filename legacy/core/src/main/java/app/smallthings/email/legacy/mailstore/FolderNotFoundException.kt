package app.smallthings.email.legacy.mailstore

class FolderNotFoundException(val folderId: Long) : RuntimeException("Folder not found: $folderId")
