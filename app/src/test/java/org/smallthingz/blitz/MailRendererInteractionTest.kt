package org.smallthingz.blitz

import android.app.Activity
import android.content.ClipboardManager
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Bundle
import android.os.Looper
import android.text.Spanned
import android.text.style.ClickableSpan
import android.text.style.ImageSpan
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.TableLayout
import android.widget.TableRow
import android.widget.TextView
import androidx.core.view.descendants
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isSameInstanceAs
import assertk.assertions.isTrue
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.util.ReflectionHelpers
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Runs the AAR's actual Android projection decoder, text/image widgets, accessibility and Canvas.
 * The small hand-authored v2 projection stands in for the Android-only JNI CSS stage on Linux.
 * NativeMailBodyAccessibilityTest separately starts from HTML through the actual JNI entry on Android.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w320dp-h640dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MailRendererInteractionTest {
    @Test fun lightNativeRunCanSelectCopyAndStillActivateTheInlineLink() = exercise(false, 1f)
    @Test fun darkNativeRunKeepsLoadedImageAltAndWrapsAtDoubleTextSize() = exercise(true, 2f)

    @Test fun explicitFullWidthTablesFillTheirTextColumnsAndKeepArtworkAndIntrinsicCards() {
        // The adjacent HTML fixture was projected by MailDom and render_dom at 320 CSS pixels.
        val wire = checkNotNull(javaClass.getResourceAsStream("/reader/full-width-columns.bin")).use { it.readBytes() }
        val ctor = EmailHtmlView.Document::class.java.getDeclaredConstructor(ViewTree::class.java, Integer.TYPE)
        Robolectric.buildActivity(Activity::class.java).setup().use { owner ->
            val appInfo = owner.get().applicationInfo
            val flags = appInfo.flags
            try {
                appInfo.flags = flags or android.content.pm.ApplicationInfo.FLAG_SUPPORTS_RTL
                for (width in listOf(320, 480)) {
                    val view = EmailHtmlView(owner.get())
                    owner.get().setContentView(view)
                    view.layoutDirection = View.LAYOUT_DIRECTION_LTR
                    val doc = ctor.apply { isAccessible = true }.newInstance(ViewTree.read(wire), width)
                    view.setDocument(doc, emptyMap())
                    view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
                    view.layout(0, 0, width, view.measuredHeight)
                    val tables = view.descendants.filterIsInstance<TableLayout>().toList()
                    assertThat(tables.size).isEqualTo(6)
                    val wrapper = tables[0].getChildAt(0) as TableRow
                    assertThat(wrapper.getChildAt(0).width).isEqualTo(width)
                    val row = tables[1].getChildAt(0) as TableRow
                    assertThat(row.getChildAt(0).width).isEqualTo(40)
                    assertThat(row.getChildAt(1).right).isEqualTo(width)
                    val spanning = tables[1].getChildAt(1) as TableRow
                    assertThat(spanning.getChildAt(0).width).isEqualTo(width)
                    assertThat(tables[2].isColumnStretchable(0)).isEqualTo(false)
                    assertThat(tables[3].width).isEqualTo(160)
                    assertThat(tables[3].isColumnStretchable(0)).isEqualTo(false)
                    assertThat(tables[4].isColumnStretchable(0)).isEqualTo(false)
                    assertThat(tables[4].isColumnStretchable(1)).isEqualTo(true)
                    val rtl = tables[5].getChildAt(0) as TableRow
                    assertThat(rtl.getChildAt(0).left).isEqualTo(width - 40)
                    assertThat(rtl.getChildAt(1).left).isEqualTo(0)
                }
            } finally {
                appInfo.flags = flags
            }
        }
    }

    @Test fun nestedSingleColumnNeedsAnIntrinsicProbeOnlyWhenItsTableCanShrinkWrap() {
        val wire = checkNotNull(javaClass.getResourceAsStream("/reader/full-width-columns.bin")).use { it.readBytes() }
        val document = EmailHtmlView.Document(ViewTree.read(wire), 320, "")
        Robolectric.buildActivity(Activity::class.java).setup().use { owner ->
            for (mode in listOf(View.MeasureSpec.EXACTLY, View.MeasureSpec.AT_MOST)) {
                val view = EmailHtmlView(owner.get())
                owner.get().setContentView(view)
                view.setDocument(document, emptyMap())
                val table = view.descendants.filterIsInstance<TableLayout>().first()
                val row = table.getChildAt(0) as TableRow
                val cell = row.getChildAt(0) as ViewGroup
                var reachedIntrinsicProbe = false
                var reachedFinalMeasure = false
                cell.addView(object : View(owner.get()) {
                    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                        // TableRow.getColumnsWidths() probes single-span cells before real row measurement.
                        if (Throwable().stackTrace.any { it.className == TableRow::class.java.name &&
                                it.methodName.contains("getColumnsWidths") }) {
                            reachedIntrinsicProbe = true
                        } else {
                            reachedFinalMeasure = true
                        }
                        setMeasuredDimension(0, 0)
                    }
                }, 0, 0)
                view.measure(View.MeasureSpec.makeMeasureSpec(320, mode), View.MeasureSpec.UNSPECIFIED)
                view.layout(0, 0, view.measuredWidth, view.measuredHeight)
                assertThat(reachedIntrinsicProbe).isEqualTo(mode == View.MeasureSpec.AT_MOST)
                assertThat(cell.width > 0 && cell.height > 0).isTrue()
                if (mode == View.MeasureSpec.EXACTLY) {
                    assertThat(reachedFinalMeasure).isTrue()
                    assertThat(cell.width).isEqualTo(320)
                }
            }
        }
    }

    @Test fun nestedItineraryKeepsItsLiveTextLinksAndImageThroughRemeasure() {
        exercise(false, 1f, nested = true)
        val app = org.robolectric.RuntimeEnvironment.getApplication()
        val flags = app.applicationInfo.flags
        try {
            app.applicationInfo.flags = flags or android.content.pm.ApplicationInfo.FLAG_SUPPORTS_RTL
            exercise(true, 2f, nested = true)
        } finally {
            app.applicationInfo.flags = flags
        }
    }

    private fun exercise(dark: Boolean, fontScale: Float, nested: Boolean = false) {
        Robolectric.buildActivity(Activity::class.java).setup().use { owner ->
            val activity = owner.get()
            val config = Configuration(activity.resources.configuration).apply {
                this.fontScale = fontScale
                if (nested && dark) {
                    val locale = java.util.Locale.forLanguageTag("ar")
                    setLocale(locale)
                    setLayoutDirection(locale)
                }
            }
            val context = activity.createConfigurationContext(config)
            val background = if (dark) Color.rgb(21, 22, 28) else Color.WHITE
            val foreground = if (dark) Color.WHITE else Color.rgb(26, 26, 29)
            val view = EmailHtmlView(context)
            activity.setContentView(view)
            if (nested && dark) {
                view.layoutDirection = View.LAYOUT_DIRECTION_RTL
                assertThat(view.layoutDirection).isEqualTo(View.LAYOUT_DIRECTION_RTL)
                assertThat(context.resources.configuration.layoutDirection).isEqualTo(View.LAYOUT_DIRECTION_RTL)
            }
            val projected = projectedFixture(foreground, background)
            val tree = ViewTree.read(if (nested) nestedItinerary(projected, foreground, background) else projected)
            val ctor = EmailHtmlView.Document::class.java.getDeclaredConstructor(ViewTree::class.java, Integer.TYPE)
            val doc = ctor.apply { isAccessible = true }.newInstance(tree, 320)
            val target = "https://example.invalid/itinerary"
            val opened = mutableListOf<String>()
            view.setLinkListener { opened += it }
            view.setDocument(doc, emptyMap())
            fun label() = view.descendants.filterIsInstance<TextView>().single { "Tuesday" in it.text }
            if (nested) layoutItinerary(view, 320)
            assertThat(label().text.toString().contains("Boarding pass")).isTrue()
            val png = ByteArrayOutputStream().use { stream ->
                val bitmap = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
                bitmap.eraseColor(Color.rgb(37, 130, 86))
                try { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)) } finally { bitmap.recycle() }
                stream.toByteArray()
            }
            view.setDocument(doc, mapOf("cid:boarding" to png))
            val beforeImages = label()
            beforeImages.requestFocus()
            val position = beforeImages.text.toString().indexOf("Tuesday")
            val selected = Bundle().apply {
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, position)
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, position + 7)
            }
            assertThat(beforeImages.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, selected)).isTrue()
            if (nested) layoutItinerary(view, 320)
            // Real image decode has been scheduled by setDocument(). Drain its posted update after selecting.
            finishImageWorker(view)
            assertThat(label()).isSameInstanceAs(beforeImages)
            assertThat(label().selectionStart).isEqualTo(position)
            assertThat(label().selectionEnd).isEqualTo(position + 7)
            view.measure(View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
            view.layout(0, 0, 320, view.measuredHeight)
            if (nested) {
                val wide = layoutItinerary(view, 320)
                val narrow = layoutItinerary(view, 240)
                assertThat(narrow.width() < wide.width() && narrow.height() > wide.height()).isTrue()
                assertThat(layoutItinerary(view, 320)).isEqualTo(wide)
                assertThat(label()).isSameInstanceAs(beforeImages)
                assertThat(label().selectionStart).isEqualTo(position)
                assertThat(label().selectionEnd).isEqualTo(position + 7)
            }
            val text = label()
            val contents = text.text as Spanned
            val image = contents.getSpans(0, contents.length, ImageSpan::class.java).single()
            val link = contents.getSpans(0, contents.length, ClickableSpan::class.java).single()
            // Copy the selection that survived image completion. Android returns false for a repeated
            // set-selection action that would only reapply the same range.
            assertThat(text.onTextContextMenuItem(android.R.id.copy)).isTrue()
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            assertThat(clipboard.primaryClip!!.getItemAt(0).text.toString()).isEqualTo("Tuesday")
            val frameDir = System.getProperty("mail.renderer.frames") ?: System.getenv("MAIL_RENDERER_FRAMES")
            val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            try {
                bitmap.eraseColor(background)
                view.draw(Canvas(bitmap))
                if (frameDir != null && !nested) {
                    File(frameDir).mkdirs()
                    val name = if (dark) "native-body-dark-2x.png" else "native-body-light.png"
                    File(frameDir, name).outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
                }
                val pixels = IntArray(bitmap.width * bitmap.height)
                bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
                assertThat(pixels.count { it == foreground } > 20).isTrue()
            } finally { bitmap.recycle() }
            assertThat(text.isTextSelectable).isTrue()
            assertThat(contents.subSequence(contents.getSpanStart(image), contents.getSpanEnd(image)).toString())
                .isEqualTo("Boarding pass")
            val node = text.createAccessibilityNodeInfo()
            assertThat(node.text.toString().contains("Boarding pass")).isTrue()
            assertThat(node.text.toString().contains("東京")).isTrue()
            if (nested) {
                // The two fixed itinerary columns plus their authored insets exceed the viewport.
                // Both normal and enlarged fonts use the same resolved CSS-to-screen fit ratio.
                val density = view.resources.displayMetrics.density
                val intrinsic = Math.round(doc.fixedWidthCss * density)
                assertThat(intrinsic > doc.widthPx).isTrue()
                val expectedPx = Math.round(16f * fontScale * density * doc.widthPx / intrinsic)
                assertThat(text.textSize).isEqualTo(expectedPx.toFloat())
            } else {
                assertThat(text.textSize >= 15f * fontScale).isTrue()
            }
            assertThat(text.lineCount > 1).isTrue()
            link.onClick(text)
            assertThat(opened).isEqualTo(listOf(target))
            view.clearDocument()
            assertThat((view as ViewGroup).childCount).isEqualTo(0)
        }
    }

    @Test fun selectedDocumentRejectsAnAlreadyDecodedRetiredPicture() {
        Robolectric.buildActivity(Activity::class.java).setup().use { owner ->
            val view = EmailHtmlView(owner.get())
            owner.get().setContentView(view)
            val tree = ViewTree.read(projectedFixture(Color.BLACK, Color.WHITE))
            val constructor = EmailHtmlView.Document::class.java.getDeclaredConstructor(ViewTree::class.java, Integer.TYPE)
            val first = constructor.apply { isAccessible = true }.newInstance(tree, 320)
            val next = constructor.newInstance(tree, 320)
            val png = ByteArrayOutputStream().use { bytes ->
                val bitmap = Bitmap.createBitmap(2048, 32, Bitmap.Config.ARGB_8888)
                try {
                    bitmap.eraseColor(Color.BLUE)
                    check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, bytes))
                } finally { bitmap.recycle() }
                bytes.toByteArray()
            }
            val batch = MailImageBatch(first, 1f, true)
            val mainError = runCatching { batch.decode(1, png) }.exceptionOrNull()
            assertThat(mainError is IllegalStateException).isTrue()
            var actualWorker: Thread? = null
            var decoded = false
            view.work.submit {
                actualWorker = Thread.currentThread()
                decoded = batch.decode(1, png)
            }
            worker(view).get(10, TimeUnit.SECONDS)
            assertThat(actualWorker !== Looper.getMainLooper().thread).isTrue()
            assertThat(decoded).isTrue()
            val picture = checkNotNull(batch.pictures[1])
            assertThat(picture.naturalWidth).isEqualTo(2048)
            assertThat(picture.bitmap.width in 320 until 640).isTrue()
            assertThat(picture.bitmap.getPixel(0, 0)).isEqualTo(Color.BLUE)
            view.setDocument(first, mapOf("cid:boarding" to png))
            // Make the old UI callback genuinely ready before publishing the replacement.
            worker(view).get(10, TimeUnit.SECONDS)
            view.setDocument(next, emptyMap())
            shadowOf(Looper.getMainLooper()).idle()
            val text = view.descendants.filterIsInstance<TextView>().single().text as Spanned
            assertThat(text.getSpans(0, text.length, ImageSpan::class.java).isEmpty()).isTrue()
            assertThat(text.toString().contains("Boarding pass")).isTrue()
        }
    }

    @Test fun busySharedQueueEventuallyPaintsAllNewsletterIconsAndDropsRetiredWork() {
        Robolectric.buildActivity(Activity::class.java).setup().use { owner ->
            val active = CountDownLatch(2)
            val release = CountDownLatch(1)
            val fillers = List(18) { MailRenderWork() }
            val icons = 24
            val tree = ViewTree.read(projectedFixture(Color.BLACK, Color.WHITE, icons + 1))
            val constructor = EmailHtmlView.Document::class.java.getDeclaredConstructor(ViewTree::class.java, Integer.TYPE)
            val doc = constructor.apply { isAccessible = true }.newInstance(tree, 320)
            val bytes = ByteArrayOutputStream().use { out ->
                val icon = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
                try {
                    icon.eraseColor(Color.GREEN)
                    check(icon.compress(Bitmap.CompressFormat.PNG, 100, out))
                } finally { icon.recycle() }
                out.toByteArray()
            }
            val pictures = (1..icons).associate { id ->
                (if (id == 1) "cid:boarding" else "cid:stop-" + id.toString().padStart(2, '0')) to bytes
            }
            val current = EmailHtmlView(owner.get())
            val retired = EmailHtmlView(owner.get())
            owner.get().setContentView(current)
            fun loaded(view: EmailHtmlView): Int = view.descendants.filterIsInstance<TextView>().sumOf {
                val text = it.text as Spanned
                text.getSpans(0, text.length, ImageSpan::class.java).size
            }
            try {
                fillers.take(2).forEach { it.submit { active.countDown(); release.await(20, TimeUnit.SECONDS) } }
                check(active.await(5, TimeUnit.SECONDS))
                fillers.drop(2).forEach { it.submit { } }
                current.setDocument(doc, pictures)
                retired.setDocument(doc, pictures)
                assertThat(ReflectionHelpers.getField<Runnable?>(current.work, "retry") != null).isTrue()
                retired.clearDocument()
                release.countDown()
                val deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos()
                while (loaded(current) < icons && System.nanoTime() < deadline) {
                    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(110))
                    Thread.sleep(5)
                }
                assertThat(loaded(current)).isEqualTo(icons)
                // The last requested CID is missing. Its authored alternative survives finalization.
                assertThat(current.descendants.filterIsInstance<TextView>().any {
                    it.text.toString().contains("Stop ${icons + 1}")
                }).isTrue()
                assertThat(loaded(retired)).isEqualTo(0)
                assertThat(ReflectionHelpers.getField<Any?>(current, "activeLayout") == null).isTrue()
                assertThat(ReflectionHelpers.getField<Runnable?>(retired.work, "retry") == null).isTrue()
            } finally {
                release.countDown()
                fillers.forEach { it.cancel() }
                current.clearDocument()
                retired.clearDocument()
            }
        }
    }

    private fun worker(view: EmailHtmlView): Future<*> = ReflectionHelpers.getField(view.work, "pending")

    private fun finishImageWorker(view: EmailHtmlView) {
        worker(view).get(10, TimeUnit.SECONDS)
        shadowOf(Looper.getMainLooper()).idle()
    }

    /** Two common presentation tables around a real two-column itinerary with a spanning detail row.
     * The inner body uses the same link, mixed-script text and asynchronous CID as the selected reader. */
    private fun nestedItinerary(
        document: ByteArray, ink: Int, paper: Int, extraRows: Int = 0, lastRowCells: Int = 2,
        multirowWrapper: Boolean = false,
    ): ByteArray {
        val trailer = java.nio.ByteBuffer.wrap(document, 1, 4).int
        val nodes = ByteArrayOutputStream()
        DataOutputStream(nodes).use { out ->
            fun node(kind: Int, children: Int, root: Boolean = false, span: Int = 1, width: Float? = null) {
                out.writeByte(0x80 or kind)
                out.writeByte(if (span == 1) 0 else 16)
                if (span != 1) out.writeByte(span)
                when {
                    root -> {
                        out.write(byteArrayOf(0xff.toByte(), 0xff.toByte(), 0x1f))
                        out.writeShort(0); out.writeShort(0)
                        out.writeInt(ink); out.writeInt(paper); out.writeInt(0)
                        listOf(16f, 400f, Float.NaN, 0f, 0f, 0f, 0f, 2f, 1f, 2f, 1f,
                            if (multirowWrapper) -1f else Float.NaN, Float.NaN, 0f).forEach(out::writeFloat)
                    }
                    width != null -> {
                        // Style mask 1 << 14 supplies only the cell's width.
                        out.write(byteArrayOf(0x80.toByte(), 0x80.toByte(), 1))
                        out.writeFloat(width)
                    }
                    else -> out.writeByte(0)
                }
                out.writeShort(children)
            }
            fun label(value: String) {
                val bytes = value.toByteArray()
                out.writeByte(1); out.writeInt(bytes.size); out.write(bytes)
            }
            node(ViewTree.TABLE, if (multirowWrapper) 2 else 1, root = true)
            node(ViewTree.TABLE_ROW, 1); node(ViewTree.TABLE_CELL, 1, width = if (multirowWrapper) Float.NaN else null)
            node(ViewTree.TABLE, 1); node(ViewTree.TABLE_ROW, 1); node(ViewTree.TABLE_CELL, 1)
            node(ViewTree.TABLE, 2 + extraRows); node(ViewTree.TABLE_ROW, 2)
            node(ViewTree.TABLE_CELL, 1, width = 145f); label("Date")
            node(ViewTree.TABLE_CELL, 1, width = 175f); label("Time")
            node(ViewTree.TABLE_ROW, 1); node(ViewTree.TABLE_CELL, 1, span = 2)
            out.write(document, 5, trailer - 5)
            repeat(extraRows) { row ->
                val cells = if (row + 1 == extraRows) lastRowCells else 2
                node(ViewTree.TABLE_ROW, cells)
                repeat(cells) { node(ViewTree.TABLE_CELL, 1); label("Deployment check") }
            }
            if (multirowWrapper) {
                node(ViewTree.TABLE_ROW, 1); node(ViewTree.TABLE_CELL, 1, width = Float.NaN); label("Last row")
            }
        }
        return ByteArrayOutputStream().also { bytes ->
            DataOutputStream(bytes).use {
                it.writeByte(2); it.writeInt(5 + nodes.size()); nodes.writeTo(it)
                it.write(document, trailer, document.size - trailer)
            }
        }.toByteArray()
    }

    @Test fun latePictureInMultirowTableMatchesAMountWithThatPictureAlreadyAvailable() {
        val wire = nestedItinerary(projectedFixture(Color.BLACK, Color.WHITE, icons = 2),
            Color.BLACK, Color.WHITE, multirowWrapper = true)
        val document = EmailHtmlView.Document(ViewTree.read(wire), 320, "")
        val replacement = EmailHtmlView.Document(ViewTree.read(wire), 320, "")
        val bitmap = Bitmap.createBitmap(32, 96, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.GREEN) }
        val pictures = arrayOfNulls<MailImageBatch.Picture>(document.images.size).apply {
            this[1] = MailImageBatch.Picture(bitmap, bitmap.width, bitmap.height)
        }
        Robolectric.buildActivity(Activity::class.java).setup().use { owner ->
            val view = EmailHtmlView(owner.get())
            owner.get().setContentView(view)
            fun label() = view.descendants.filterIsInstance<TextView>().single { "Tuesday" in it.text }
            fun spans(): Int {
                val value = label().text as Spanned
                return value.getSpans(0, value.length, ImageSpan::class.java).size
            }
            fun geometry(): List<android.graphics.Rect> {
                view.measure(View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
                view.layout(0, 0, 320, view.measuredHeight)
                return view.descendants.map { child ->
                    android.graphics.Rect(0, 0, child.width, child.height).also {
                        view.offsetDescendantRectToMyCoords(child, it)
                    }
                }.toList()
            }
            try {
                view.displayDocument(document, null)
                val outer = view.descendants.filterIsInstance<TableLayout>().first()
                assertThat(outer.childCount).isEqualTo(2)
                assertThat(outer.isColumnStretchable(0) && outer.isShrinkAllColumns).isTrue()
                assertThat((outer.getChildAt(0) as TableRow).childCount).isEqualTo(1)
                val text = label()
                val empty = geometry()
                view.updatePictures(document, pictures)
                val late = geometry()
                assertThat(label()).isSameInstanceAs(text)
                assertThat(spans()).isEqualTo(1)
                assertThat(late != empty).isTrue()
                assertThat(label().createAccessibilityNodeInfo().text.toString().contains("Stop 2")).isTrue()
                view.displayDocument(replacement, null)
                view.updatePictures(document, pictures)
                assertThat(spans()).isEqualTo(0)
                assertThat(geometry()).isEqualTo(empty)
                view.displayDocument(replacement, pictures)
                assertThat(spans()).isEqualTo(1)
                assertThat(geometry()).isEqualTo(late)
            } finally {
                view.clearDocument()
                bitmap.recycle()
            }
        }
    }

    @Test fun interactiveBudgetCountsOnlyResolvedRowsAndCellsAcrossNestedTables() {
        // Outer table and nested itinerary already contribute nine row/cell views.
        val regular = projectedFixture(Color.BLACK, Color.WHITE, title = "Long paragraph ".repeat(5000))
        fun document(wire: ByteArray) = EmailHtmlView.Document(ViewTree.read(wire), 360, "")
        document(regular).requireInteractiveTableBudget()
        for (lastRowCells in 1..3) {
            val tree = ViewTree.read(nestedItinerary(regular, Color.BLACK, Color.WHITE, extraRows = 197, lastRowCells = lastRowCells))
            assertThat(tree.interactiveTableParts).isEqualTo(598 + lastRowCells)
            val result = EmailHtmlView.Document(tree, 360, "")
            if (lastRowCells <= 2) {
                result.requireInteractiveTableBudget()
            } else {
                org.junit.Assert.assertThrows(UnsupportedDocumentException::class.java) { result.requireInteractiveTableBudget() }
            }
        }
    }

    private fun layoutItinerary(view: EmailHtmlView, width: Int): android.graphics.Rect {
        view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
        view.layout(0, 0, width, view.measuredHeight)
        val labels = view.descendants.filterIsInstance<TextView>().toList()
        assertThat(labels.map { it.text.toString().substringBefore(" ·") }).isEqualTo(listOf("Date", "Time", "Tuesday"))
        assertThat(labels.all { it.width > 0 && it.height > 0 && it.isTextSelectable }).isTrue()
        val body = labels.last()
        val bounds = android.graphics.Rect(0, 0, body.width, body.height)
        view.offsetDescendantRectToMyCoords(body, bounds)
        return bounds
    }

    internal fun projectedFixture(color: Int, background: Int, icons: Int = 1, title: String = "Tuesday · 東京 · שלום. Your current itinerary includes ", leadImage: String = "cid:boarding"): ByteArray {
        fun DataOutputStream.utf8(value: String) {
            val bytes = value.toByteArray()
            writeInt(bytes.size)
            write(bytes)
        }
        fun DataOutputStream.text(value: String) { writeByte(1); utf8(value) }
        val body = ByteArrayOutputStream()
        DataOutputStream(body).use {
            with(it) {
                writeByte(0x80 or ViewTree.BLOCK)
                writeByte(0)
                // Root has a complete computed style. Children inherit it via the zero-mask form.
                write(byteArrayOf(0xff.toByte(), 0xff.toByte(), 0x1f))
                writeShort(0); writeShort(0)
                writeInt(color); writeInt(background); writeInt(0)
                listOf(16f, 400f, Float.NaN, 0f, 0f, 0f, 0f, 12f, 12f, 12f, 12f, Float.NaN,
                    Float.NaN, 0f).forEach(::writeFloat)
                writeShort(4 + icons)
                text(title)
                writeByte(0x90 or ViewTree.INLINE); writeByte(8)
                utf8("https://example.invalid/itinerary"); writeByte(0); writeShort(1); text("platform details")
                text(". Arrive with your ")
                if (icons > 0) {
                    writeByte(0xa0 or ViewTree.INLINE); writeByte(6); writeShort(1); utf8("Boarding pass")
                    writeByte(0); writeShort(0)
                }
                text(" and a valid ticket.")
                for (id in 2..icons) {
                    writeByte(0xa0 or ViewTree.INLINE); writeByte(6); writeShort(id); utf8("Stop $id")
                    writeByte(0); writeShort(0)
                }
            }
        }
        return ByteArrayOutputStream().also { output ->
            DataOutputStream(output).use {
                it.writeByte(2); it.writeInt(5 + body.size()); body.writeTo(it)
                it.writeShort(0); it.writeShort(icons); if (icons > 0) it.utf8(leadImage)
                for (id in 2..icons) it.utf8("cid:stop-" + id.toString().padStart(2, '0'))
            }
        }.toByteArray()
    }
}
