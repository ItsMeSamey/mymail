package app.smallthings.email.core.architecture.model

import app.smallthings.email.backend.MailNativeLibrary
import kotlin.uuid.Uuid

/** Android UUID adapter for the portable legacy row-ID layout. */
abstract class LegacyEntityIdFactory<TEntityId : BaseUuidIdentifier>(
    private val entityByteRepresentation: ByteRepresentation,
    private val fromUuid: (Uuid) -> TEntityId,
) {
    // The live mapper calls this for message, folder and thread IDs. Only the
    // fixed plan crosses JNI once; UUID construction itself never needs a buffer.
    private val plan by lazy { LegacyRowIdCodec.plan(entityByteRepresentation.bytes) }

    fun of(legacyId: Long): TEntityId {
        require(legacyId >= 0) { "Legacy IDs must be non-negative" }
        val p = plan
        return fromUuid(Uuid.fromLongs(
            p[0] or ((legacyId ushr p[3].toInt()) shl p[4].toInt()),
            p[1] or (legacyId and p[2]),
        ))
    }

    /** As before, decoding does not require the UUID to bear the legacy markers. */
    fun toLegacyId(id: TEntityId): Long =
        id.value.toLongs { upper, lower -> LegacyRowIdCodec.decodeV1(upper, lower, false) }

    fun isLegacy(id: TEntityId): Boolean =
        id.value.toLongs { upper, lower -> LegacyRowIdCodec.decodeV1(upper, lower, true) == 1L }

    enum class ByteRepresentation(val bytes: Int) {
        MESSAGE(0x8000),
        MESSAGE_PARTS(0x8100),
        THREADS(0x8200),
        FOLDERS(0x8300),
        FOLDERS_EXTRA_VALUES(0x8400),
        OUTBOX_STATE(0x8500),
        PENDING_COMMANDS(0x8600),
        NOTIFICATIONS(0x8700),
    }
}

private object LegacyRowIdCodec {
    init { MailNativeLibrary.load() }

    fun plan(tag: Int): LongArray = checkNotNull(planV1(tag))
    private external fun planV1(tag: Int): LongArray?
    external fun decodeV1(upper: Long, lower: Long, markerOnly: Boolean): Long
}
