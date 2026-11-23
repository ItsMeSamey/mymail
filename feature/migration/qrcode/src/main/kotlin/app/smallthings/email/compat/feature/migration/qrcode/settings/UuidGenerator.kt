package app.smallthings.email.compat.feature.migration.qrcode.settings

internal fun interface UuidGenerator {
    fun generateUuid(): String
}
