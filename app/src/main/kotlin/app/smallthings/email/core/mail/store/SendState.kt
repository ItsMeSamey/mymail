package app.smallthings.email.legacy.mailstore

enum class SendState(val databaseName: String) {
    READY("ready"),
    PAUSED_FOR_DELETE("paused_for_delete"),
    RETRIES_EXCEEDED("retries_exceeded"),
    ERROR("error"),
    ;

    companion object {
        @JvmStatic
        fun fromDatabaseName(databaseName: String): SendState {
            return entries.firstOrNull { it.databaseName == databaseName }
                ?: throw IllegalArgumentException("Unknown value: $databaseName")
        }
    }
}
