package app.smallthings.email.legacy.preferences

/** Typed binding for the static legacy backup vocabulary. Neither party
 * exchanges an XML name supplied by a document or a preference value. */
internal enum class XmlTag {
    ROOT, VERSION, FORMAT, GLOBAL, SETTINGS, ACCOUNTS, ACCOUNT, UUID, INCOMING, OUTGOING, TYPE,
    HOST, PORT, SECURITY, AUTH, USERNAME, ALIAS, PASSWORD, EXTRA, IDENTITIES, IDENTITY, FOLDERS,
    FOLDER, VALUE, KEY, NAME, EMAIL, DESCRIPTION, AVATAR;

    val wire: String get() = BackupWire.names.getValue(name)
}

internal object BackupWire {
    enum class Action { TEXT, ENTRY, FIRST, LAST, APPEND, UNIQUE }
    data class Slot(val action: Action, val tag: XmlTag)

    val names = BackupPolicy.table(40)
    val file = BackupPolicy.table(41)
    private val grammar by lazy {
        BackupPolicy.table(42).mapKeys { XmlTag.valueOf(it.key) }.mapValues { (_, rule) ->
            rule.split(' ').map { token ->
                Slot(Action.valueOf(token.substringBefore(':')), XmlTag.valueOf(token.substringAfter(':')))
            }.associateBy { names.getValue(it.tag.name) }
        }
    }
    val roles = BackupPolicy.table(43).mapValues { it.value.toInt() }
    fun children(parent: XmlTag) = grammar.getValue(parent)
}

/** Input comes from a single UUID prefix, in storage-key order. Values
 * remain opaque and local. No usernames, UUIDs or key strings cross JNI. */
internal class BackupIdentityField private constructor(
    val key: String,
    val value: Any,
    private val id: Int,
    private val role: Int,
    private val flags: Int,
) {
    companion object {
        fun group(preferences: Map<String, Any>): Map<String, List<BackupIdentityField>> {
            val source = ArrayList<BackupIdentityField>()
            for ((key, value) in preferences) {
                val dot = key.indexOf('.')
                if (dot < 0) continue
                val name = key.substring(0, dot)
                val role = BackupWire.roles[name] ?: continue
                val end = key.indexOf('.', dot + 1)
                val raw = key.substring(dot + 1, if (end < 0) key.length else end)
                val id = raw.toIntOrNull() ?: continue
                val flags = BackupPolicy.flag(raw == id.toString(), 1) or BackupPolicy.flag(end < 0, 2)
                source += BackupIdentityField(name, value, id, role, flags)
            }
            if (source.isEmpty()) return emptyMap()
            val rows = IntArray(Math.multiplyExact(source.size, 3))
            source.forEachIndexed { i, field ->
                rows[3 * i] = field.id
                rows[3 * i + 1] = field.role
                rows[3 * i + 2] = field.flags
            }
            val order = BackupPolicy.project(4, 0, rows)
            val groups = linkedMapOf<String, MutableList<BackupIdentityField>>()
            var current: MutableList<BackupIdentityField>? = null
            var identity = 0
            for (i in order.indices step 2) {
                val index = order[i]
                val argument = order[i + 1]
                if (index == -1) {
                    identity = argument
                    val fields = mutableListOf<BackupIdentityField>()
                    groups[argument.toString()] = fields
                    current = fields
                } else {
                    val field = source[index]
                    check(field.id == identity && field.role == argument && argument > 0)
                    checkNotNull(current).add(field)
                }
            }
            return groups
        }
    }
}
