package app.smallthings.email.compat.html.cleaner

import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isNull
import assertk.assertions.isTrue
import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

class ProjectionPurgeTest {
    @get:Rule val temp = TemporaryFolder()

    private val budget = 64L * 1024
    private val style = ReaderHtmlCache.ProjectionStyle(false, false, 1, 2, 3, 4, "quote", "canvas")
    private val result = ReaderHtmlCache.ProjectionResult("synthetic", false)
    private fun key(account: String): ProjectionRecord.Address {
        val owner = ReaderHtmlCache.ProjectionOwner(1, account, 2, 3, "uid", 4, 100, true)
        return ProjectionRecord.address(owner, style, "source", 9)
    }
    private fun packed(address: ProjectionRecord.Address) = checkNotNull(ProjectionRecord.encode(address, result))

    @Test fun purgeRevokesAlreadyOpenedRecordsAndPreviouslyAdmittedWrites() {
        for (mode in listOf("clear", "account", "orphan", "disable")) {
            val files = ProjectionFiles(temp.newFolder(mode), budget, 4096) {}
            val address = key("A")
            val other = key("B")
            val epoch = files.epoch
            check(files.write(epoch, address, packed(address)) { true })
            check(files.write(epoch, other, packed(other)) { true })
            files.removeMissingAccounts(setOf(ProjectionRecord.accountPrefix("A"), ProjectionRecord.accountPrefix("B")))
            assertThat(files.epoch).isEqualTo(epoch)
            val opened = CountDownLatch(1)
            val encoded = CountDownLatch(1)
            val finish = CountDownLatch(1)
            val blocked = mock<ProjectionRecord.Address>()
            whenever(blocked.fileName).thenReturn(address.fileName)
            whenever(blocked.signature).thenAnswer {
                // The production decoder has opened and read this file's gzip header and signature.
                opened.countDown()
                check(finish.await(15, TimeUnit.SECONDS))
                address.signature
            }
            val workers = Executors.newFixedThreadPool(2)
            try {
                val reader = workers.submit<ReaderHtmlCache.ProjectionResult?> { files.read(epoch, blocked) }
                val writer = workers.submit<Boolean> {
                    val bytes = packed(address)
                    encoded.countDown()
                    check(finish.await(15, TimeUnit.SECONDS))
                    files.write(epoch, address, bytes) { true }
                }
                check(opened.await(15, TimeUnit.SECONDS) && encoded.await(15, TimeUnit.SECONDS))
                when (mode) {
                    "clear" -> files.remove()
                    "account" -> files.remove(ProjectionRecord.accountPrefix("A"))
                    "orphan" -> files.removeMissingAccounts(setOf(ProjectionRecord.accountPrefix("B")))
                    "disable" -> {
                        files.trim(0)
                        files.trim(budget)
                    }
                }
                finish.countDown()
                assertThat(reader.get(15, TimeUnit.SECONDS)).isNull()
                assertThat(writer.get(15, TimeUnit.SECONDS)).isFalse()
                assertThat(files.read(files.epoch, address)).isNull()
                if (mode == "account" || mode == "orphan") {
                    assertThat(files.read(files.epoch, other)).isEqualTo(result)
                }
                assertThat(files.write(files.epoch, other, packed(other)) { true }).isTrue()
            } finally {
                finish.countDown()
                workers.shutdownNow()
            }
        }
    }

    @Test fun unsuccessfulDeletionAlsoFencesThePreviousTicket() {
        val directory = temp.newFolder()
        val files = ProjectionFiles(directory, budget, 4096) {}
        val address = key("A")
        val epoch = files.epoch
        check(files.write(epoch, address, packed(address)) { true })
        val entry = File(directory, address.fileName)
        check(entry.delete() && entry.mkdir())
        File(entry, "occupant").writeText("synthetic")
        val failure = runCatching { files.remove() }.exceptionOrNull()
        assertThat(failure is IOException).isTrue()
        assertThat(files.write(epoch, address, packed(address)) { true }).isFalse()
    }

    @Test fun cancellationDuringProjectedEncodingSkipsCanonicalEncodingAndPreservesExistingRecord() {
        val cache = RenderedMessageCache
        val files = ProjectionFiles(temp.newFolder(), budget, 4096) {}
        val backendField = cache.javaClass.getDeclaredField("backend").apply { isAccessible = true }
        val previousBackend = backendField.get(cache)
        val constructor = backendField.type.declaredConstructors.single().apply { isAccessible = true }
        try {
            backendField.set(cache, constructor.newInstance(files, 9L, { budget }))
            val owner = ReaderHtmlCache.ProjectionOwner(
                ReaderHtmlCache.shared.currentProjectionEpoch(), "A", 2, 3, "uid", 4, 100, true,
            )
            val ticket = checkNotNull(cache.ticket(owner, style, "source"))
            check(cache.storeAhead(ticket, result, null, "") { true })
            var eligible = true
            val first = mock<ProjectionRecord.Address>()
            whenever(first.fileName).thenReturn(ticket.address.fileName)
            whenever(first.signature).thenAnswer {
                // The first gzip is writing its header. Deterministically interrupt this preparation.
                eligible = false
                ticket.address.signature
            }
            val interruptible = RenderedMessageCache.Ticket(first, ticket.epoch, ticket.selectionEpoch, ticket.revisionEpoch)
            val second = mock<ProjectionRecord.Address>()
            whenever(second.fileName).thenReturn(ticket.address.fileName)
            whenever(second.signature).thenAnswer { error("Cancelled canonical compression started") }
            val replacement = ReaderHtmlCache.ProjectionResult("replacement", false)
            assertThat(cache.storeAhead(interruptible, replacement, second, "canonical") { eligible }).isFalse()
            assertThat(eligible).isFalse()
            assertThat(cache.read(ticket)).isEqualTo(result)
        } finally {
            backendField.set(cache, previousBackend)
        }
    }

    @Test fun optionalExportDoesNotSuppressAnotherMessagesProjection() {
        val cache = RenderedMessageCache
        val files = ProjectionFiles(temp.newFolder(), budget, 4096) {}
        val field = cache.javaClass.getDeclaredField("backend").apply { isAccessible = true }
        val previous = field.get(cache)
        val constructor = field.type.declaredConstructors.single().apply { isAccessible = true }
        val exporting = CountDownLatch(1)
        val resume = CountDownLatch(1)
        val stored = CountDownLatch(1)
        val observer = cache.observeForQa
        try {
            field.set(cache, constructor.newInstance(files, 9L, { budget }))
            val owner = ReaderHtmlCache.ProjectionOwner(
                ReaderHtmlCache.shared.currentProjectionEpoch(), "A", 2, 3, "uid", 4, 100, true,
            )
            val first = checkNotNull(cache.ticket(owner, style, "first"))
            val second = checkNotNull(cache.ticket(owner.copy(id = 5), style, "second"))
            check(cache.storeAhead(first, result, null, "") { true })
            val wire = mock<org.smallthingz.blitz.EmailHtmlView.LayoutWire>()
            whenever(wire.exportRecord(first.address.signature, 1f)).thenAnswer {
                exporting.countDown()
                check(resume.await(15, TimeUnit.SECONDS))
                byteArrayOf(1)
            }
            cache.observeForQa = { if (it == "disk-store") stored.countDown() }
            cache.offerWire(first, wire, 1f)
            check(exporting.await(15, TimeUnit.SECONDS))
            cache.offer(second, result)
            check(stored.await(15, TimeUnit.SECONDS))
            assertThat(cache.read(second)).isEqualTo(result)
            resume.countDown()
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15)
            while (files.readWire(first.epoch, first.address) == null) {
                check(System.nanoTime() < deadline)
                Thread.sleep(5)
            }
        } finally {
            resume.countDown()
            cache.observeForQa = observer
            field.set(cache, previous)
        }
    }
}
