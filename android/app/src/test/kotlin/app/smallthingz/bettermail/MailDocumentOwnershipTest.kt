package app.smallthingz.bettermail

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Looper
import java.time.Duration
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Mounted actual app and registry, synthetic document URI and no personal mail. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h640dp-mdpi")
class MailDocumentOwnershipTest {
    @Test fun staleDraftResultCannotAttachToSuccessorAndExactRecreatedDraftConsumesOnce() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        fun settle() = shadowOf(Looper.getMainLooper()).idle()
        val uri = Uri.parse("content://fixture.invalid/owned-attachment")
        try {
            var owner = controller.get()
            val model = owner.model
            settle()
            val first = Composer(owner, JSONObject().put("subject", "Fixture draft A"))
            owner.editor = first
            owner.pickFile()
            val launchA = requireNotNull(shadowOf(owner).nextStartedActivityForResult)
            assertEquals(Intent.ACTION_OPEN_DOCUMENT, launchA.intent.action)
            val tokenA = (requireNotNull(model.documentPicker.pending).owner as MailDocumentRequest.Attach).draftToken
            first.close()
            val second = Composer(owner, JSONObject().put("subject", "Fixture draft B"))
            owner.editor = second
            assertNotEquals(tokenA, second.attachmentPickerToken())
            owner.activityResultRegistry.dispatchResult(launchA.requestCode, Activity.RESULT_OK, Intent().setData(uri))
            assertNull(model.documentPicker.pending)
            assertNull(model.draftAttachment)
            assertEquals("Fixture draft B", model.draft?.getString("subject"))
            owner.pickFile()
            val launchB = requireNotNull(shadowOf(owner).nextStartedActivityForResult)
            val receiptB = requireNotNull(model.documentPicker.pending)
            assertNotEquals(launchA.requestCode, launchB.requestCode)
            owner.activityResultRegistry.dispatchResult(launchA.requestCode, Activity.RESULT_OK, Intent().setData(uri))
            assertSame(receiptB, model.documentPicker.pending)
            assertNull(model.draftAttachment)
            // The ViewModel holds only the exact request token; recreation registers its
            // same nonce after restoring the editor, not a new launch.
            controller.recreate()
            owner = controller.get()
            settle()
            assertSame(model, owner.model)
            assertSame(receiptB, model.documentPicker.pending)
            assertEquals((receiptB.owner as MailDocumentRequest.Attach).draftToken, owner.editor?.attachmentPickerToken())
            assertNull(shadowOf(owner).nextStartedActivityForResult)
            // Cancellation must consume even a restored picker. An old duplicate cannot
            // consume the next request, irrespective of native delivery timing.
            owner.activityResultRegistry.dispatchResult(launchB.requestCode, Activity.RESULT_CANCELED, null)
            assertNull(model.documentPicker.pending)
            owner.pickFile()
            val launchC = requireNotNull(shadowOf(owner).nextStartedActivityForResult)
            val receiptC = requireNotNull(model.documentPicker.pending)
            owner.activityResultRegistry.dispatchResult(launchB.requestCode, Activity.RESULT_OK, Intent().setData(uri))
            assertSame(receiptC, model.documentPicker.pending)
            assertNull(model.draftAttachment)
            // Actual mounted editor attachment reader, with an owned synthetic byte stream.
            val reads = java.util.concurrent.atomic.AtomicInteger()
            val bytes = byteArrayOf(11, 22, 33)
            shadowOf(owner.contentResolver).registerInputStreamSupplier(uri) {
                reads.incrementAndGet()
                java.io.ByteArrayInputStream(bytes)
            }
            owner.activityResultRegistry.dispatchResult(launchC.requestCode, Activity.RESULT_OK, Intent().setData(uri))
            assertNull(model.documentPicker.pending)
            val admitted = requireNotNull(model.draftAttachment)
            assertEquals((receiptC.owner as MailDocumentRequest.Attach).draftToken, admitted.first)
            owner.activityResultRegistry.dispatchResult(launchC.requestCode, Activity.RESULT_OK, Intent().setData(uri))
            assertSame(admitted, model.draftAttachment)
            val deadline = System.nanoTime() + 5_000_000_000L
            while (model.draftAttachment != null && System.nanoTime() < deadline) {
                settle(); Thread.sleep(10)
            }
            assertNull(model.draftAttachment)
            checkNotNull(owner.editor).persistOnStop()
            val files = checkNotNull(model.draft).getJSONArray("attachments")
            assertEquals(1, files.length())
            assertEquals(1, reads.get())
            assertArrayEquals(bytes, android.util.Base64.decode(files.getJSONObject(0).getString("data"), android.util.Base64.DEFAULT))
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test fun mountedReaderPickerUsesExactOwnerAndImmutablePartOnce() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val owner = controller.get()
        val model = owner.model
        val received = mutableListOf<MailDocumentRequest.Save>()
        val picker = MailDocumentPicker(owner) { request, _ -> received += request }
        try {
            val part = JSONObject().put("id", 11L).put("name", "one.txt").put("size", 3L)
            val original = JSONObject().put("files", org.json.JSONArray().put(JSONObject(part.toString())))
            model.page.value = original
            model.reading = true
            val first = requireNotNull(model.captureReaderDocument(original))
            val selected = MailAttachmentPart.capture(part)
            picker.launch(MailDocumentRequest.Save(first, listOf(selected), false))
            val launchA = requireNotNull(shadowOf(owner).nextStartedActivityForResult)
            // A reader which leaves and returns to the same object still has a new route epoch.
            model.route = "attachments"
            model.route = ""
            owner.activityResultRegistry.dispatchResult(launchA.requestCode, Activity.RESULT_OK,
                Intent().setData(Uri.parse("content://fixture.invalid/a")))
            assertTrue(received.isEmpty())
            val second = requireNotNull(model.captureReaderDocument(original))
            picker.launch(MailDocumentRequest.Save(second, listOf(selected), true))
            val launchB = requireNotNull(shadowOf(owner).nextStartedActivityForResult)
            assertEquals(Intent.ACTION_OPEN_DOCUMENT_TREE, launchB.intent.action)
            part.put("id", 99L).put("name", "changed.txt")
            owner.activityResultRegistry.dispatchResult(launchA.requestCode, Activity.RESULT_OK,
                Intent().setData(Uri.parse("content://fixture.invalid/stale")))
            assertTrue(received.isEmpty())
            owner.activityResultRegistry.dispatchResult(launchB.requestCode, Activity.RESULT_OK,
                Intent().setData(Uri.parse("content://fixture.invalid/b")))
            owner.activityResultRegistry.dispatchResult(launchB.requestCode, Activity.RESULT_OK,
                Intent().setData(Uri.parse("content://fixture.invalid/duplicate")))
            assertEquals(1, received.size)
            assertEquals(listOf(MailAttachmentPart(11L, "one.txt", 3L)), received.single().parts)
            assertNull(model.documentPicker.pending)
            val third = requireNotNull(model.captureReaderDocument(original))
            picker.launch(MailDocumentRequest.Save(third, listOf(selected), false))
            val launchC = requireNotNull(shadowOf(owner).nextStartedActivityForResult)
            original.getJSONArray("files").getJSONObject(0).put("id", 22L)
            owner.activityResultRegistry.dispatchResult(launchC.requestCode, Activity.RESULT_OK,
                Intent().setData(Uri.parse("content://fixture.invalid/changed-parts")))
            assertEquals(1, received.size)
            assertNull(model.documentPicker.pending)
        } finally {
            picker.close()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1))
            controller.pause().stop().destroy()
        }
    }

    @Test fun mountedReaderOwnerRetiresLateOpenWithoutChangingSuccessor() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val ui = controller.get()
        val model = ui.model
        val root = java.nio.file.Files.createTempDirectory("mail-owned-open-").toFile()
        try {
            val first = MailAttachmentPart(11, "first.bin", 1)
            val second = MailAttachmentPart(22, "second.bin", 2)
            fun page(part: MailAttachmentPart) = JSONObject().put("files", org.json.JSONArray().put(part.metadata()))
            val a = page(first)
            val b = page(second)
            model.page.value = a
            model.reading = true
            model.route = "attachments"
            val original = requireNotNull(model.captureReaderDocument(a))
            val views = mutableListOf<java.io.File>()
            runBlocking {
                val started = kotlinx.coroutines.CompletableDeferred<Unit>()
                val release = kotlinx.coroutines.CompletableDeferred<Unit>()
                val staleRoot = root.resolve("cache")
                val task = async {
                    smallthingz.ui.email.handOffTemporaryMailAttachment(staleRoot, first.name, fetch = {
                        started.complete(Unit); release.await(); byteArrayOf(1)
                    }, prepare = { it }, handOff = { views += it }, owns = {
                        model.ownsReaderDocument(original) && original.ownsParts(listOf(first), false)
                    })
                }
                kotlinx.coroutines.withTimeout(5000) { started.await() }
                model.page.value = b
                model.route = ""
                model.route = "attachments"
                val successor = requireNotNull(model.captureReaderDocument(b))
                release.complete(Unit)
                kotlinx.coroutines.withTimeout(5000) { task.await() }
                assertFalse(staleRoot.exists())
                assertTrue(views.isEmpty())
                smallthingz.ui.email.handOffTemporaryMailAttachment(staleRoot, second.name,
                    fetch = { byteArrayOf(2, 3) }, prepare = { it }, handOff = { views += it },
                    owns = { model.ownsReaderDocument(successor) && successor.ownsParts(listOf(second), false) })
                assertSame(b, model.page.value)
                assertEquals("second.bin", views.single().name)
                assertArrayEquals(byteArrayOf(2, 3), views.single().readBytes())
            }
        } finally {
            root.deleteRecursively()
            controller.pause().stop().destroy()
        }
    }

    // The only replacement is the JNI boundary in this test process. Actual
    // activity, attached row, route, lifecycle, worker and ACTION_VIEW are live.
    @Test
    @Config(shadows = [SyntheticAttachmentNative::class],
        instrumentedPackages = ["app.smallthingz.bettermail"])
    fun mountedAttachmentOpenRetiresOnFocusLossAndPauseEvenWhenSamePageReturns() {
        val controller = Robolectric.buildActivity(MainActivity::class.java)
        val activity = controller.get()
        val factory = androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory(
            org.robolectric.RuntimeEnvironment.getApplication())
        androidx.lifecycle.ViewModelProvider(activity.viewModelStore, factory)[MailModel::class.java]
        controller.setup().visible()
        val ui = controller.get()
        val model = ui.model
        val bytes = byteArrayOf(4, 8, 15)
        val gates = java.util.concurrent.LinkedBlockingQueue<Pair<
            java.util.concurrent.CountDownLatch, java.util.concurrent.CountDownLatch>>()
        val reads = java.util.concurrent.atomic.AtomicInteger()
        fun settle() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(35))
        fun await(condition: () -> Boolean) {
            val deadline = System.nanoTime() + 5_000_000_000L
            while (!condition() && System.nanoTime() < deadline) { settle(); Thread.sleep(5) }
            assertTrue("bounded fixture deadline", condition())
        }
        fun focus() {
            controller.windowFocusChanged(true)
            val info = org.robolectric.util.ReflectionHelpers.getField<Any>(ui.window.decorView, "mAttachInfo")
            org.robolectric.util.ReflectionHelpers.setField(info, "mWindowVisibility", android.view.View.VISIBLE)
            settle()
            assertTrue(ui.hasWindowFocus())
        }
        fun views(v: android.view.View): Sequence<android.view.View> = sequence {
            yield(v)
            if (v is android.view.ViewGroup) for (i in 0 until v.childCount) yieldAll(views(v.getChildAt(i)))
        }
        fun row(name: String) = views(ui.motion.surface().front)
            .filterIsInstance<smallthingz.ui.components.NativeSettingsRow>()
            .single { it.titleView.text.toString() == name }
        fun launchGate() = Pair(java.util.concurrent.CountDownLatch(1), java.util.concurrent.CountDownLatch(1))
            .also { gates.add(it) }
        val released = mutableListOf<java.util.concurrent.CountDownLatch>()
        val root = ui.cacheDir.resolve("view-attachments")
        SyntheticAttachmentNative.fetch = { id, size ->
            check(id == 77L && size == 3L)
            reads.incrementAndGet()
            val gate = checkNotNull(gates.poll())
            gate.first.countDown()
            check(gate.second.await(5, java.util.concurrent.TimeUnit.SECONDS))
            bytes
        }
        try {
            assertTrue(model.accounts.value.isEmpty())
            val fixture = JSONObject().put("files", org.json.JSONArray()
                .put(JSONObject().put("id", 77L).put("name", "fixture.bin").put("size", 3L))
                .put(JSONObject().put("id", "invalid").put("name", "invalid.bin").put("size", 1L)))
            model.page.value = fixture
            model.reading = true
            focus()
            ui.attachments(fixture)
            settle()
            val decor = ui.window.decorView
            decor.measure(android.view.View.MeasureSpec.makeMeasureSpec(360, android.view.View.MeasureSpec.EXACTLY),
                android.view.View.MeasureSpec.makeMeasureSpec(640, android.view.View.MeasureSpec.EXACTLY))
            decor.layout(0, 0, 360, 640)
            settle()
            assertTrue(row("fixture.bin").isAttachedToWindow)
            assertTrue(row("invalid.bin").performClick())
            settle()
            assertEquals(0, reads.get())
            assertNull(shadowOf(ui).nextStartedActivity)
            assertTrue(views(ui.window.decorView).filterIsInstance<android.widget.TextView>()
                .any { it.text.toString() == "Cannot open attachment: Invalid attachment metadata." })
            for (pause in listOf(false, true)) {
                val gate = launchGate()
                released += gate.second
                assertTrue(row("fixture.bin").performClick())
                await { gate.first.count == 0L }
                // A duplicate on the same mounted row must not queue another JNI read.
                assertTrue(row("fixture.bin").performClick())
                if (pause) controller.pause().resume().visible()
                else controller.windowFocusChanged(false)
                focus()
                assertSame(fixture, model.page.value)
                assertEquals("attachments", model.route)
                gate.second.countDown()
                // Drain the actual serialized native worker after the blocked read.
                runBlocking { kotlinx.coroutines.withContext(MailEngine.worker) { } }
                settle()
                assertNull(shadowOf(ui).nextStartedActivity)
                assertTrue(root.listFiles().orEmpty().isEmpty())
            }
            assertEquals(2, reads.get())
            val current = launchGate()
            released += current.second
            assertTrue(row("fixture.bin").performClick())
            await { current.first.count == 0L }
            current.second.countDown()
            var intent: Intent? = null
            await { intent = intent ?: shadowOf(ui).nextStartedActivity; intent != null }
            val opened = requireNotNull(intent)
            assertEquals(Intent.ACTION_VIEW, opened.action)
            assertEquals(3, reads.get())
            assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION,
                opened.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION)
            val uri = requireNotNull(opened.data)
            controller.windowFocusChanged(false)
            settle()
            ui.contentResolver.openInputStream(uri)!!.use { assertArrayEquals(bytes, it.readBytes()) }
            assertNull(shadowOf(ui).nextStartedActivity)
        } finally {
            released.forEach { it.countDown() }
            SyntheticAttachmentNative.fetch = null
            controller.pause().stop().destroy()
            root.deleteRecursively()
        }
    }

    @Test fun ownedNewDocumentsDistinguishWriteAndCloseAndReportDeleteFalse() = runBlocking {
        val parts = listOf(MailAttachmentPart(1, "write.txt", 1), MailAttachmentPart(2, "success.txt", 1),
            MailAttachmentPart(3, "close.txt", 1))
        val files = linkedMapOf("existing" to byteArrayOf(9))
        val removed = mutableListOf<String>()
        var bulkWrites = 0
        val outcome = saveMailDocuments(parts) { part ->
            val target = part.name
            smallthingz.ui.email.writeNewMailAttachmentDocument(
                fetch = { byteArrayOf(part.id.toByte()) },
                create = { files[target] = byteArrayOf(); target },
                open = { key ->
                    mailDocumentOutput(object : java.io.OutputStream() {
                        override fun write(value: Int) = error("Must keep bulk write")
                        override fun write(bytes: ByteArray) {
                            bulkWrites++
                            files[key] = bytes.copyOf()
                            if (part.id == 1L) throw java.io.IOException("No space left on device")
                        }
                        override fun close() {
                            if (part.id != 2L) throw java.io.IOException("Stream closed")
                        }
                    })
                },
                remove = { key -> removePartialMailDocument {
                    removed += key
                    if (part.id == 1L) false else { files.remove(key); true }
                } },
            )
        }
        assertEquals(1, outcome.saved)
        assertEquals(3, bulkWrites)
        assertEquals(listOf("write.txt", "close.txt"), removed)
        assertArrayEquals(byteArrayOf(9), files.getValue("existing"))
        assertArrayEquals(byteArrayOf(1), files.getValue("write.txt"))
        assertArrayEquals(byteArrayOf(2), files.getValue("success.txt"))
        assertFalse(files.containsKey("close.txt"))
        assertTrue(outcome.message().contains("write.txt: Write destination: IOException: No space left on device"))
        assertTrue(outcome.message().contains("Close destination: IOException: Stream closed"))
        assertTrue(outcome.message().contains("Remove incomplete document: IllegalStateException: Provider did not delete the incomplete document."))
        assertTrue(outcome.message().contains("close.txt: Close destination: IOException: Stream closed"))
    }

    @Test fun cancelledCleanupReportsButRethrowsExactCancellation() = runBlocking {
        val part = MailAttachmentPart(1, "partial.txt", 1)
        val primary = CancellationException("exact cancellation")
        val notices = mutableListOf<String>()
        val thrown = runCatching {
            saveMailDocuments(listOf(part), cancelledCleanup = { notices += it }) {
                smallthingz.ui.email.writeNewMailAttachmentDocument(
                    fetch = { byteArrayOf(1) }, create = { "owned" }, open = { throw primary },
                    remove = { removePartialMailDocument { false } },
                )
            }
        }.exceptionOrNull()
        assertSame(primary, thrown)
        assertTrue(primary.suppressed.isNotEmpty())
        assertEquals(1, notices.size)
        assertTrue(notices.single().contains("partial.txt: Remove incomplete document"))
    }

    @Test fun actualAttachmentReaderSeparatesLimitFromProviderReadAndPermission() = runBlocking {
        val resolver = org.robolectric.RuntimeEnvironment.getApplication().contentResolver
        val bytes = byteArrayOf(4, 5, 6)
        val exact = Uri.parse("content://fixture.invalid/limit")
        shadowOf(resolver).registerInputStreamSupplier(exact) { java.io.ByteArrayInputStream(bytes) }
        val valid = readMailAttachment(resolver, exact, 3)
        assertEquals(3, valid.getInt("size"))
        assertArrayEquals(bytes, android.util.Base64.decode(valid.getString("data"), android.util.Base64.DEFAULT))
        val limit = requireNotNull(runCatching { readMailAttachment(resolver, exact, 2) }.exceptionOrNull())
        assertTrue(limit is MailAttachmentLimit)
        assertEquals("Total attachment limit is 12 MiB.", mailDocumentReason(limit))
        val read = Uri.parse("content://fixture.invalid/read")
        shadowOf(resolver).registerInputStreamSupplier(read) {
            object : java.io.InputStream() {
                override fun read(): Int = throw java.io.IOException("Input/output error")
            }
        }
        val readFailure = requireNotNull(runCatching { readMailAttachment(resolver, read, 12) }.exceptionOrNull())
        assertEquals("Read attachment: IOException: Input/output error", mailDocumentReason(readFailure))
        val denied = Uri.parse("content://fixture.invalid/permission")
        shadowOf(resolver).registerInputStreamSupplier(denied) { throw SecurityException("content://private/path") }
        val permission = requireNotNull(runCatching { readMailAttachment(resolver, denied, 12) }.exceptionOrNull())
        assertEquals("Open attachment: Permission denied", mailDocumentReason(permission))
    }

    @Test fun partialSaveReportsExactStageAndContinuesWithoutOpaqueProviderPath() = runBlocking {
        val parts = listOf(MailAttachmentPart(1, "first.txt", 1), MailAttachmentPart(2, "second.txt", 1),
            MailAttachmentPart(3, "third.txt", 1))
        val attempted = mutableListOf<Long>()
        val report = saveMailDocuments(parts) {
            attempted += it.id
            when (it.id) {
                1L -> mailDocumentStage("Read attachment") { throw IllegalStateException("Attachment unavailable. Reopen the message.") }
                3L -> mailDocumentStage("Open destination") { throw SecurityException("content://fixture.invalid/private/path") }
                else -> Unit
            }
        }
        assertEquals(listOf(1L, 2L, 3L), attempted)
        assertEquals(1, report.saved)
        assertEquals(3, report.total)
        assertTrue(report.message().contains("first.txt: Read attachment: IllegalStateException: Attachment unavailable. Reopen the message."))
        assertTrue(report.message().contains("third.txt: Open destination: Permission denied"))
        assertFalse(report.message().contains("fixture.invalid"))
        assertTrue(runCatching { saveMailDocuments(parts) { throw CancellationException("cancel") } }
            .exceptionOrNull() is CancellationException)
    }
}

/** Synthetic app-local JNI replacement, compiled only in the host test APK. */
@org.robolectric.annotation.Implements(MailEngine::class, isInAndroidSdk = false)
class SyntheticAttachmentNative {
    companion object {
        @Volatile internal var fetch: ((Long, Long) -> ByteArray)? = null
        @JvmStatic @org.robolectric.annotation.Implementation
        fun attachmentBytes(id: Long, expectedSize: Long): ByteArray =
            checkNotNull(fetch)(id, expectedSize)
    }
}
