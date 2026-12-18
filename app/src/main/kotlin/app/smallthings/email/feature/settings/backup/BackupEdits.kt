package app.smallthings.email.legacy.preferences

import app.smallthings.email.backend.MailNativeLibrary
import app.smallthings.email.core.preference.AnimationPreference
import app.smallthings.email.core.preference.AppTheme
import app.smallthings.email.core.preference.SubTheme
import app.smallthings.email.feature.account.storage.serializer.ServerSettingsDtoSerializer
import app.smallthings.email.legacy.notification.NotificationLightDecoder

/** Type boundary for a single synchronous historical migration. Never shared between imports. */
internal class BackupEdits private constructor(
    private val settings: MutableMap<String, Any?>,
    private val lights: NotificationLightDecoder?,
    private val serializer: ServerSettingsDtoSerializer?,
) {
    private var path: String? = null
    private var auth: String? = null
    private var lightFlag: Boolean? = null
    private var lightColor: Int? = null

    // JNI Access tags. Only scalars leave this method; in particular no server
    // DTO, path, username, address, password or other arbitrary text is returned.
    @Suppress("MagicNumber", "CyclomaticComplexMethod")
    fun visit(kind: Int, key: String, token: String, value: Int): Long {
        when (kind) {
            1 -> return (settings[key] as AppTheme?)?.ordinal?.toLong() ?: ABSENT
            2 -> return (settings[key] as Int?)?.toLong() ?: ABSENT
            3 -> return (settings[key] as Int?)!!.toLong()
            4 -> return bit(settings[key] as Boolean?)
            5 -> return bit(settings[key] as? Boolean)
            6 -> return (settings[key] as? Int)?.toLong() ?: ABSENT
            7 -> return bit((settings[key] as String?) == token)
            8 -> return when (settings[key] as? String) {
                "NONE" -> 1
                "STARTTLS_OPTIONAL" -> 2
                "STARTTLS_REQUIRED" -> 3
                "SSL_TLS_REQUIRED" -> 4
                else -> 0
            }
            9 -> {
                auth = settings[key] as? String
                return when (auth) { "AUTOMATIC" -> 1; "LOGIN" -> 2; else -> 0 }
            }
            10 -> return bit((settings[key] as? String).isNullOrEmpty())
            11 -> {
                path = (settings[key] as? String)?.let { serializer!!.deserialize(it).extra[token] }
                return bit(path.isNullOrBlank())
            }
            12 -> return bit(settings.remove(key) as? Boolean)
            13 -> {
                lightFlag = settings[key] as Boolean?
                return bit(lightFlag)
            }
            14 -> {
                lightColor = settings[key] as Int?
                return lightColor?.toLong() ?: ABSENT
            }
            20 -> settings[key] = null
            21 -> settings[key] = value
            22 -> settings[key] = value != 0
            23 -> settings[key] = token
            24 -> settings[key] = AppTheme.valueOf(token)
            25 -> settings[key] = SubTheme.valueOf(token)
            26 -> settings[key] = AnimationPreference.valueOf(token)
            27 -> settings[key] = settings[token]
            28 -> settings[key] = auth
            29 -> settings[key] = lights!!.decode(lightFlag!!, lightColor!!, value).name
            30 -> settings[key] = checkNotNull(path)
            else -> error("Unsupported backup edit")
        }
        return 0
    }

    private fun bit(value: Boolean?) = when (value) { true -> 1L; false -> 0L; null -> ABSENT }

    companion object {
        private const val ABSENT = Long.MIN_VALUE

        @JvmStatic
        fun bind(
            version: Int,
            lights: NotificationLightDecoder? = null,
            serializer: ServerSettingsDtoSerializer? = null,
        ): SettingsUpgrader = SettingsUpgrader { values ->
            MailNativeLibrary.load()
            check(Settings.editV1(version, BackupEdits(values, lights, serializer)))
        }
    }
}
