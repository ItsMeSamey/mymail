package app.smallthings.email.legacy.mailstore

class MessageNotFoundException(val folderId: Long, val messageServerId: String) :
    RuntimeException("Message not found: $folderId:$messageServerId")
