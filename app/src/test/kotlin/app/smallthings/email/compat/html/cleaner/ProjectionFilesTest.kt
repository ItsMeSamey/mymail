package app.smallthings.email.compat.html.cleaner

import java.io.File
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isNull
import assertk.assertions.isTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ProjectionFilesTest {
    @get:Rule val temp = TemporaryFolder()
    private val owner = ReaderHtmlCache.ProjectionOwner(7, "synthetic", 1, 2, "42", 11, 100, true)
    private val style = ReaderHtmlCache.ProjectionStyle(true, false, 1, 2, 3, 4, "quote", "canvas")
    private val result = ReaderHtmlCache.ProjectionResult("<p>再見 🌊</p>", true)
    private fun key(id: Long = 2, source: String = "synthetic") =
        ProjectionRecord.address(owner.copy(id = id), style, source, 1)
    private fun open(dir: File = temp.root, bytes: Long = 8192) = ProjectionFiles(dir, bytes, 4096) {}
    private fun ProjectionFiles.put(address: ProjectionRecord.Address, ahead: Boolean = false, valid: () -> Boolean = { true }): Boolean =
        write(epoch, address, checkNotNull(ProjectionRecord.encode(address, result)), ahead, valid)

    @Test fun exactChecksSurviveRestartAndCorruptRecordsMiss() {
        val store = open()
        val address = key()
        assertThat(store.put(address)).isTrue()
        val reopened = open()
        assertThat(reopened.read(reopened.epoch, address)).isEqualTo(result)
        assertThat(reopened.read(reopened.epoch, key(source = "replacement"))).isNull()
        assertThat(reopened.read(reopened.epoch, ProjectionRecord.address(owner.copy(account = "another"), style, "synthetic", 1))).isNull()
        assertThat(reopened.read(reopened.epoch, ProjectionRecord.address(owner, style.copy(original = true), "synthetic", 1))).isNull()
        assertThat(reopened.read(reopened.epoch, ProjectionRecord.address(owner, style, "synthetic", 2))).isNull()
        val data = File(temp.root, address.fileName)
        val bytes = data.readBytes()
        bytes[bytes.size - 5] = (bytes[bytes.size - 5].toInt() xor 1).toByte()
        data.writeBytes(bytes)
        assertThat(reopened.read(reopened.epoch, address)).isNull()
        assertThat(ProjectionRecord.encode(address, result.copy(html = "\uD800"))).isNull()
    }

    @Test fun canonicalMemberChecksExactSourcePolicyAndRoot() {
        val store = open()
        val selected = checkNotNull(ReaderHtmlCache.shared.message("synthetic", 1, 2, "42"))
        val policy = HtmlDisplayPolicy("head", null, listOf("reader", "dark"))
        fun canonical(raw: String = "source", display: HtmlDisplayPolicy = policy, root: Long = 11, version: Long = 9) =
            ProjectionRecord.canonicalAddress(selected, root, display, selected.cache.contentDigest(raw), version)
        val html = ReaderHtmlCache.ProjectionResult("<p>verified résumé</p>", false)
        val projected = checkNotNull(ProjectionRecord.encode(key(), result))
        val sanitized = checkNotNull(ProjectionRecord.encode(canonical(), html))
        val combined = ProjectionRecord.combine(projected, sanitized)
        assertThat(store.write(store.epoch, key(), combined, ahead = true) { true }).isTrue()
        val reopened = open()
        assertThat(reopened.read(reopened.epoch, key())).isEqualTo(result)
        assertThat(reopened.read(reopened.epoch, canonical(), canonical = true)).isEqualTo(html)
        for (mismatch in listOf(canonical(raw = "Source"), canonical(root = 12), canonical(version = 10),
                canonical(display = policy.copy(generatedPrefix = "")), canonical(display = policy.copy(head = "HEAD")),
                canonical(display = policy.copy(classes = policy.classes.reversed())))) {
            assertThat(reopened.read(reopened.epoch, mismatch, canonical = true)).isNull()
        }
        combined[combined.lastIndex - 4] = (combined[combined.lastIndex - 4].toInt() xor 1).toByte()
        File(temp.root, key().fileName + ".ahead").writeBytes(combined)
        assertThat(reopened.read(reopened.epoch, canonical(), canonical = true)).isNull()
        assertThat(reopened.read(reopened.epoch, key())).isEqualTo(result)
        File(temp.root, key().fileName + ".ahead").writeBytes(projected)
        assertThat(reopened.read(reopened.epoch, canonical(), canonical = true)).isNull()
        assertThat(reopened.read(reopened.epoch, key())).isEqualTo(result)
    }

    @Test fun onlyDisplacedAheadRowsAreRetiredAndZeroFencesQueuedWrites() {
        val store = open(bytes = 12288)
        assertThat(store.put(key(1))).isTrue()
        assertThat(store.put(key(2), ahead = true)).isTrue()
        assertThat(store.put(key(3), ahead = true)).isTrue()
        store.retainAhead(ProjectionRecord.folderPrefix("synthetic", 1), setOf(key(3).fileName))
        assertThat(store.read(store.epoch, key(1))).isEqualTo(result)
        assertThat(store.read(store.epoch, key(2))).isNull()
        assertThat(store.read(store.epoch, key(3))).isEqualTo(result)
        val old = store.epoch
        store.trim(0)
        assertThat(store.bytes()).isEqualTo(0L)
        store.trim(4096)
        assertThat(store.write(old, key(), checkNotNull(ProjectionRecord.encode(key(), result))) { true }).isFalse()
        assertThat(store.put(key())).isTrue()
        assertThat(store.put(key(5), ahead = true)).isTrue()
        assertThat(store.page(null, 10).size).isEqualTo(1)
    }

    @Test fun storageReflectsSystemEvictionAndNeverListsUnexpectedNames() {
        val store = open()
        assertThat(store.put(key())).isTrue()
        File(temp.root, "private-looking-name").writeText("discard")
        assertThat(store.page(null, 5).map { it.id }).isEqualTo(listOf(key().fileName))
        assertThat(File(temp.root, key().fileName).delete()).isTrue()
        assertThat(store.page(null, 5).isEmpty()).isTrue()
        assertThat(store.bytes()).isEqualTo(0L)
    }

    @Test fun storageRemovalRejectsAReplacedRecordAndOnlyUnlinksTheReviewedFile() {
        val store = open(bytes = 12288)
        val address = key(1)
        val other = key(2)
        assertThat(store.put(address)).isTrue()
        assertThat(store.put(other)).isTrue()
        val file = File(temp.root, address.fileName)
        val selected = checkNotNull(store.page(null, 10).single { it.id == address.fileName }.removalHandle)
        val replacement = temp.newFile("replacement")
        replacement.writeBytes(file.readBytes())
        java.nio.file.Files.move(replacement.toPath(), file.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        assertThat(store.removeEntry(selected)).isFalse()
        val current = checkNotNull(store.page(null, 10).single { it.id == address.fileName }.removalHandle)
        assertThat(store.removeEntry(current)).isTrue()
        assertThat(file.exists()).isFalse()
        assertThat(store.read(store.epoch, other)).isEqualTo(result)
    }

    @Test fun persistedNamesRemainCompatibleAcrossIdentityBufferSizes() {
        val longIdentifier = "a🌊\uD800".repeat(1500)
        val names = listOf(
            ProjectionRecord.fileName("", 0, 0, ""),
            ProjectionRecord.fileName("145", -1, 42, "00042"),
            ProjectionRecord.fileName(longIdentifier, Long.MAX_VALUE, Long.MIN_VALUE, longIdentifier),
        )
        // Golden digest of the three complete names produced by the original 8192-byte buffer implementation.
        val signature = java.security.MessageDigest.getInstance("SHA-256").digest(names.joinToString("\n").toByteArray())
        assertThat(signature.toHexString()).isEqualTo("48fa4e586458415485387bc70417da14ed4b2dc90ff2cbfbb41aeb121d8cfabc")
    }
}
