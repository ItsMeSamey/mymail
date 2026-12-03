package app.smallthings.email.legacy.view

import app.smallthings.email.compat.html.cleaner.*
import java.nio.file.Files
import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import assertk.assertThat
import assertk.assertions.*
import org.junit.Test
import org.mockito.kotlin.*
import org.smallthingz.blitz.EmailHtmlView.LayoutWire
import smallthingz.ui.components.NativeColorScheme

class HotProjectionWireTest {
    @Test fun freshSelectionRestoresTheExactWindowedLayoutAfterRetiringOnlyItsRamWire() = exercise(false)

    @Test fun premeasuredSelectedPaneCanRestoreAPersistedWireThatNeverFitRam() = exercise(true)

    private fun exercise(pressure: Boolean) {
        val dir = Files.createTempDirectory("hot-windowed-projection").toFile()
        val disk = RenderedMessageCache
        val cache = ReaderHtmlCache.shared
        val backend = disk.javaClass.getDeclaredField("backend").apply { isAccessible = true }
        val previous = backend.get(disk)
        val observer = disk.observeForQa
        val baseStored = CountDownLatch(1)
        val budget = 512L * 1024
        val files = spy(ProjectionFiles(dir, budget, 4096) {})
        try {
            cache.clear()
            backend.set(disk, backend.type.declaredConstructors.single().apply { isAccessible = true }
                .newInstance(files, 17L, { budget }))
            val owner = ReaderHtmlCache.ProjectionOwner(cache.currentProjectionEpoch(), "A", 1, 43, "43", 2, 100, true)
            val source = "<table>" +
                "<tr><td>Harbor station worksheet and observations for this round.</td><td>Low water</td><td>0.57</td><td>Survey</td><td>Observed</td></tr>".repeat(250) +
                "</table>"
            val msg = checkNotNull(cache.message(owner.account, owner.folder, owner.id, owner.uid))
            val canonical = cache.render(msg, source, HtmlDisplayPolicy("<meta name=reader>", null, listOf("mail")), false) { source }
            val colors = NativeColorScheme.fallback(false)
            fun selection() = NativeReaderProjection(canonical, colors, false, "--quote", true).apply { selectedOwner = owner }
            disk.observeForQa = { if (it == "disk-store") baseStored.countDown() }
            val first = selection()
            assertThat(first.compactSource()).isEqualTo(source)
            assertThat(baseStored.await(10, TimeUnit.SECONDS)).isTrue()
            // Genuine compact output of the pinned renderer for exactly this document and geometry.
            val packed = Base64.getDecoder().decode(GOLDEN_WIRE)
            val original = checkNotNull(LayoutWire.importRecord(packed, ByteArray(32), 1080, 2390, 2.625f, 1f, false))
            if (pressure) {
                // Leave room for the real projected HTML and less than one authentic wire.
                val chars = ((2L * 1024 * 1024 - 2L * canonical.length - 2L * source.length -
                    original.retainedBytes() / 2) / 8).toInt()
                val filler = "x".repeat(chars)
                val display = HtmlDisplayPolicy("<meta name=reader>", null, listOf("mail"))
                for (i in 1..4) {
                    val other = checkNotNull(cache.message(owner.account, owner.folder, i.toLong(), "filler-$i"))
                    cache.render(other, filler, display, false) { filler }
                }
            }
            assertThat(cache.hasCommittedWire(owner, canonical)).isFalse()
            first.rememberSelected(owner, original, cache.currentWireEpoch(), 1f)
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
            // Observe the ordinary atomic update independently of the selected consumer's read count.
            val firstSize = dir.resolve(ProjectionRecord.fileName(owner.account, owner.folder, owner.id, owner.uid))
            var bytes: ByteArray
            while (true) {
                bytes = firstSize.readBytes()
                if (java.io.DataInputStream(bytes.inputStream()).use(ProjectionRecord::wireLength) > 0) break
                check(System.nanoTime() < deadline)
                Thread.sleep(5)
            }
            if (pressure) assertThat(first.previousWire(cache.currentWireEpoch(), owner)).isNull()
            cache.retireSelectedWire()
            val epoch = cache.currentWireEpoch()
            val fresh = selection()
            assertThat(fresh.compactSource()).isEqualTo(source)
            assertThat(fresh.previousWire(epoch, owner)).isNull()
            assertThat(cache.hasCommittedWire(owner.copy(account = "other"), canonical)).isFalse()
            assertThat(cache.hasCommittedWire(owner, String(canonical.toCharArray()))).isFalse()
            clearInvocations(files)
            // This is the sole UI scheduling predicate in displayMessageViewContainer().
            assertThat(cache.hasCommittedWire(owner, canonical)).isTrue()
            verifyNoInteractions(files)
            assertThat(fresh.portableWire(epoch, owner.copy(uid = "different"), 1080, 2390, 2.625f, 1f)).isNull()
            verify(files, never()).readWire(any(), any())
            val restored = checkNotNull(fresh.portableWire(epoch, owner, 1080, 2390, 2.625f, 1f))
            verify(files, times(1)).readWire(any(), any())
            assertThat(restored.exportRecord(ByteArray(32), 1f)?.contentEquals(packed)).isEqualTo(true)
            fresh.rememberSelected(owner, restored, epoch, 1f)
            if (pressure) {
                assertThat(fresh.previousWire(epoch, owner)).isNull()
            } else {
                assertThat(fresh.previousWire(epoch, owner)).isSameInstanceAs(restored)
            }
            verify(files, times(1)).readWire(any(), any())
            assertThat(firstSize.readBytes().contentEquals(bytes)).isTrue()
            assertThat(fresh.portableWire(epoch, owner, 810, 2390, 2.625f, 1f)).isNull()
            assertThat(firstSize.delete()).isTrue()
            assertThat(fresh.portableWire(epoch, owner, 1080, 2390, 2.625f, 1f)).isNull()
            files.trim(0)
            assertThat(fresh.portableWire(epoch, owner, 1080, 2390, 2.625f, 1f)).isNull()
            cache.clear()
            assertThat(fresh.portableWire(epoch, owner, 1080, 2390, 2.625f, 1f)).isNull()
        } finally {
            disk.observeForQa = observer
            backend.set(disk, previous)
            cache.clear()
            dir.deleteRecursively()
        }
    }

    private companion object {
        const val GOLDEN_WIRE = "AACDkXgB7dzNSiNREAXgivj7FN6lK3EzjK5U3MwiMIIwriNpUYQ0dLcGVxMQHH0rlz6Tm8y9bYKZ1bzA19C/99I0IV1dp845NbyMQfx3WT+M2Pl1shdxPPtn8tP5WsTTcBbz+W4ZmK+Mns4izt4jfr9FnObrq+vKtP6wzClrvwye421rcfy1G/zJxx8vebPxmjeD8thHP0bNVd2ktht1t/UkTevmrr2pqi6NJuNUX7VV89CPtOk6T+tubtvU1PeT8f5r+rzDzrCepumoq5rllfWD/W/flyebF/fNQ/W4PN3+2d+yGr8kT+G38L8oL6F3RLxYRFOx03ckZwq+qfILuVbJSOWdcnB4BDaDU2H2UoxQOciAURVFRakv36kcqByoHEDL0DK0DC1jrLB3mEysLm4ZQqQ5+JRnQIgQIoQIIUKIECKECCFCiBAihAghQogQIoSYIyHFLcUtxS1HD3cTpxfXGwcgNyRnKJVpsSVSmVKZUplCiLz9JRryZOr5oP+FXiD6ougRo1+O3kE6GEGIOlstpIVUplSmVKZUplSmVKZUplSmVKZUplSmVKY4RCpTKlMqU/3BeyIdh4hDxCHiEHGIOEQcIg4Rh4hDxCHiEEsk5EPkQ6Qy5UPkQ+RD5EPkQ+RD5EPkQyyZMR8iHyIfIoTIh1iiIQ4Rh4hDxCHiEHGIOEQcIg5xBSHm/Cj+AsV3POU="
    }
}
