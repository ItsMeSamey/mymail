package app.smallthings.email.backend

import app.smallthings.email.legacy.ui.settings.general.PackageBytes
import app.smallthings.email.legacy.ui.settings.general.StorageCategory
import app.smallthings.email.legacy.ui.settings.general.StorageOverview
import app.smallthings.email.legacy.ui.settings.general.PartUsage
import java.io.IOException

/** Android adapter for Mail's fixed-size storage ABI. A negative wire value denotes an unavailable measurement. */
internal object StorageBackend {
    private external fun schemaStatementV1(code: Int): String?
    private external fun openSchemaV1(version: Int, create: Boolean, executor: java.util.function.Predicate<String>): Int

    @JvmStatic
    fun schemaStatement(code: Int): String {
        MailNativeLibrary.load()
        return checkNotNull(schemaStatementV1(code))
    }

    @JvmStatic
    fun openSchema(version: Int, create: Boolean, executor: java.util.function.Predicate<String>): Int {
        MailNativeLibrary.load()
        return openSchemaV1(version, create, executor)
    }

    private external fun retirementPlanV1(): ByteArray

    const val RETIRE_DISK = 2
    const val RETIRED = 3

    private const val RETIREMENT_V1_SHA256 =
        "224502fa9719c4abf75b3c5b868fa080d4a10aec1dd93322d9f59feb910c6142"

    // Pin the exact V1 PROGRAM in mail-backend storage/retirement.rs before
    // dispatching any effect. ABI changes need a new version and digest.
    private val retirementProgram by lazy {
        MailNativeLibrary.load()
        val raw = retirementPlanV1()
        check(raw.size == 155) { "Invalid V1 retirement program" }
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(raw).joinToString("") {
            (it.toInt() and 0xff).toString(16).padStart(2, '0')
        }
        check(digest == RETIREMENT_V1_SHA256) { "Invalid V1 retirement program" }
        // Keep only an immutable copy, including across an inline caller.
        String(raw, Charsets.ISO_8859_1)
    }

    internal inline fun runRetirement(physical: Boolean, effect: (Int) -> Int): Int {
        val tape = retirementProgram
        var node = tape[if (physical) 1 else 0].code
        while (node > RETIRED) {
            val op = 2 + (node - 4) * 9
            val facts = effect(tape[op].code)
            check(facts in 0..7)
            node = tape[op + 1 + facts].code
        }
        return node
    }

    private val categories by lazy {
        listOf(StorageCategory.APP_CODE, StorageCategory.MAIL_DATABASES,
            StorageCategory.ATTACHMENTS, StorageCategory.OFFLINE_MESSAGES, StorageCategory.REMOTE_IMAGES,
            StorageCategory.OTHER_CACHE, StorageCategory.OTHER_DATA, StorageCategory.RENDERED_MESSAGES)
    }

    private external fun reconcile(mode: Int, input: LongArray): LongArray?
    private external fun quotaOldestV1(rows: LongArray, count: Int, indices: IntArray): Int
    private external fun sumVolumes(input: LongArray): LongArray?

    private external fun addFileSizes(previous: Long, allocatedBlocks: Boolean, values: LongArray, count: Int): Long

    fun quotaOldest(rows: LongArray, count: Int, indices: IntArray): Int =
        native { quotaOldestV1(rows, count, indices) }.also { check(it == minOf(count, indices.size)) }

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

    private external fun accumulateParts(state: LongArray, rows: LongArray, count: Int): Boolean

    /** Two words per part. The six state words carry both category totals, both eligible totals,
     * inline bytes and the mask of categories with shared files across batches. */
    class PartCounter {
        private val state = LongArray(6)
        private val rows = LongArray(256)
        private var count = 0

        fun add(bytes: Long, category: StorageCategory, exclusive: Boolean, inline: Boolean, eligible: Boolean) {
            val kind = when (category) {
                StorageCategory.ATTACHMENTS -> 0L
                StorageCategory.OFFLINE_MESSAGES -> 1L
                else -> error("Unexpected mail part category")
            }
            rows[count * 2] = bytes
            rows[count * 2 + 1] = kind or (if (exclusive) 0L else 2L) or
                (if (inline) 4L else 0L) or (if (eligible) 8L else 0L)
            count++
            if (count == rows.size / 2) flush()
        }

        fun finish(): PartUsage {
            if (count > 0) flush()
            return PartUsage(state[0].takeIf { state[5] and 1L == 0L },
                state[1].takeIf { state[5] and 2L == 0L }, state[4],
                mapOf(StorageCategory.ATTACHMENTS to state[2], StorageCategory.OFFLINE_MESSAGES to state[3]))
        }

        private fun flush() {
            if (!native { accumulateParts(state, rows, count) }) throw ArithmeticException("Mail part size overflow")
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
