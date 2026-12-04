package app.smallthings.email.backend

import app.smallthings.email.legacy.ui.settings.general.PackageBytes
import app.smallthings.email.legacy.ui.settings.general.StorageCategory
import app.smallthings.email.legacy.ui.settings.general.StorageOverview
import java.io.IOException

/** Android adapter for Mail's fixed-size storage ABI. A negative wire value denotes an unavailable measurement. */
internal object StorageBackend {
    private val categories = listOf(StorageCategory.APP_CODE, StorageCategory.MAIL_DATABASES,
        StorageCategory.ATTACHMENTS, StorageCategory.OFFLINE_MESSAGES, StorageCategory.REMOTE_IMAGES,
        StorageCategory.OTHER_CACHE, StorageCategory.OTHER_DATA, StorageCategory.RENDERED_MESSAGES)

    private external fun reconcile(mode: Int, input: LongArray): LongArray?
    private external fun sumVolumes(input: LongArray): LongArray?

    private external fun addFileSizes(previous: Long, allocatedBlocks: Boolean, values: LongArray, count: Int): Long

    /** One scanner category. One call crosses JNI per 128 files, plus the final partial batch. */
    class ByteCounter(private val allocatedBlocks: Boolean = false) {
        private val values = LongArray(128)
        private var count = 0
        private var total = 0L

        fun add(value: Long) {
            values[count++] = value
            if (count == values.size) flush()
        }

        fun finish(): Long {
            if (count > 0) flush()
            return total
        }

        private fun flush() {
            total = native { addFileSizes(total, allocatedBlocks, values, count) }
            if (total < 0) throw ArithmeticException("File allocation unavailable")
            count = 0
        }
    }

    fun settings(stats: PackageBytes?, allocations: Map<StorageCategory, Long?>, otherVolumes: Long?): StorageOverview =
        readReport(0, stats, stats, allocations, emptyMap(), otherVolumes, null)

    fun logical(stats: PackageBytes?, install: PackageBytes?, lengths: Map<StorageCategory, Long?>,
        eligible: Map<StorageCategory, Long?>, inline: Long?): StorageOverview = readReport(1, stats, install, lengths, eligible, null, inline)

    fun sum(samples: List<PackageBytes>): PackageBytes {
        val fields = LongArray(Math.multiplyExact(samples.size, 3))
        samples.forEachIndexed { index, sample -> fields.putSample(index * 3, sample) }
        val result = native { sumVolumes(fields) } ?: throw ArithmeticException("Package storage total unavailable")
        return PackageBytes(result[0], result[1], result[2])
    }

    private fun LongArray.putSample(offset: Int, sample: PackageBytes?) {
        this[offset] = sample?.code ?: -1
        this[offset + 1] = sample?.data ?: -1
        this[offset + 2] = sample?.cache ?: -1
    }

    private fun readReport(mode: Int, stats: PackageBytes?, install: PackageBytes?, values: Map<StorageCategory, Long?>,
        eligible: Map<StorageCategory, Long?>, otherVolumes: Long?, inline: Long?): StorageOverview {
        val fields = LongArray(15)
        fields[14] = inline ?: -1
        fields.putSample(0, stats)
        fields.putSample(3, install)
        categories.forEachIndexed { index, category -> fields[6 + index] = values[category] ?: -1 }
        val result = checkNotNull(native { reconcile(mode, fields) }) { "Storage report unavailable" }
        fun bytes(offset: Int): Long? = result[offset].takeIf { it >= 0 }
        val measured = buildMap {
            categories.forEachIndexed { index, category ->
                if (mode == 1 || (category != StorageCategory.APP_CODE && category in values)) {
                    put(category, bytes(10 + index))
                }
            }
        }
        return StorageOverview(totalBytes = bytes(0), cacheBytes = bytes(1), appBytes = bytes(2), dataBytes = bytes(3),
            breakdownMatchesTotal = result[4] == 1L, estimated = result[5] == 1L, unattributedBytes = bytes(6),
            installVolumeTotalBytes = bytes(7), nonCacheDataBytes = bytes(8), installVolume = install.takeIf { result[9] == 1L },
            categories = measured, eligibleBytes = eligible, otherVolumesBytes = otherVolumes)
    }

    private inline fun <T> native(call: () -> T): T = try {
        MailNativeLibrary.load()
        call()
    } catch (error: UnsatisfiedLinkError) {
        throw IOException("Native storage accounting unavailable", error)
    }
}
