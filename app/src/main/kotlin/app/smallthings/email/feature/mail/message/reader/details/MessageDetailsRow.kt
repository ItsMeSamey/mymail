package app.smallthings.email.legacy.ui.messagedetails

internal enum class AddressGroup { From, Sender, ReplyTo, To, Cc, Bcc }

internal sealed class MessageDetailsRow(val id: Long) {
    data object Date : MessageDetailsRow(0)
    data object Crypto : MessageDetailsRow(1)
    data object Divider : MessageDetailsRow(2)
    data object Folder : MessageDetailsRow(3)
    class Header(val group: AddressGroup, val count: Int) : MessageDetailsRow(4L + group.ordinal)
    class Person(id: Long, val participant: Participant) : MessageDetailsRow(id)
}

internal fun MessageDetailsUi.rows(): List<MessageDetailsRow> = buildList {
    add(MessageDetailsRow.Date)
    if (cryptoDetails != null) add(MessageDetailsRow.Crypto)

    fun section(group: AddressGroup, people: List<Participant>) {
        if (people.isEmpty()) return
        add(MessageDetailsRow.Header(group, people.size))
        val ids = ParticipantIds(group)
        for (person in people) add(MessageDetailsRow.Person(ids.next(person.emailAddress), person))
    }

    section(AddressGroup.From, from)
    section(AddressGroup.Sender, sender)
    section(AddressGroup.ReplyTo, replyTo)
    add(MessageDetailsRow.Divider)
    section(AddressGroup.To, to)
    section(AddressGroup.Cc, cc)
    section(AddressGroup.Bcc, bcc)
    if (folder != null) add(MessageDetailsRow.Folder)
}

// Preserve the original UTF-16 address hash and disjoint header namespaces. A contact
// lookup or display name change must never change a RecyclerView item's identity.
private const val ADDRESS_MASK = (1L shl 58) - 1

private class ParticipantIds(group: AddressGroup) {
    private val prefix = (1L shl 62) or (group.ordinal.toLong() shl 58)
    private val used = mutableSetOf<Long>()
    private val nextCandidate = mutableMapOf<Long, Long>()

    fun next(address: String): Long {
        val seed = address.fold(0xcbf29ce484222325uL.toLong()) { hash, char ->
            (hash xor char.code.toLong()) * 0x100000001b3L
        } and ADDRESS_MASK
        var candidate = nextCandidate[seed] ?: seed
        var id: Long
        do {
            id = prefix or (candidate and ADDRESS_MASK)
            candidate++
        } while (!used.add(id))
        nextCandidate[seed] = candidate
        return id
    }
}
