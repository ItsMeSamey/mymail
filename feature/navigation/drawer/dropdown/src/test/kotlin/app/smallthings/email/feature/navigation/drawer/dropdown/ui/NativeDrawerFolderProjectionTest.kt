package app.smallthings.email.feature.navigation.drawer.dropdown.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NativeDrawerFolderProjectionTest {
    private fun row(key: String, depth: Int = 0) = NativeDrawerFolderProjection.Entry(key, depth, 56)
    private fun NativeDrawerFolderProjection.slots() = (0 until frame.count).map { frame[it] }
    private fun NativeDrawerFolderProjection.height() = frame.roots.sumOf { it.height }

    @Test fun `expansion reveals a prefix and one naturally sized clipped row`() {
        val model = NativeDrawerFolderProjection()
        model.update(listOf(row("a")), false, 1f)
        model.update(listOf(row("a"), row("b", 1), row("c", 1)), true, 1f)
        assertEquals(listOf("a"), model.slots().map { it.identity.key })
        assertFalse(model.admits("b"))
        model.sample(0L, 1f)
        model.sample(32_000_000L, 1f)
        val slots = model.slots()
        assertTrue(slots.size > 1)
        assertTrue(slots.last().height in 1..55)
        assertEquals(56, slots.last().naturalHeight)
        assertFalse(slots.any { it.identity.spacer })
        assertTrue(model.admits(slots.last().identity.key))
    }

    @Test fun `collapse immediately removes child authority and leaves shrinking blank extent`() {
        val model = NativeDrawerFolderProjection()
        model.update(listOf(row("a"), row("b", 1)), false, 1f)
        model.update(listOf(row("a")), true, 1f)
        assertFalse(model.admits("b"))
        assertEquals(-1, model.positionOf(NativeDrawerFolderProjection.Identity("b")))
        assertEquals(2, model.frame.count)
        assertTrue(model.frame[1].identity.spacer)
        assertEquals(56, model.frame[1].height)
        model.sample(0L, 1f)
        model.sample(80_000_000L, 1f)
        assertTrue(model.frame[1].height in 1..55)
        settle(model, 80_000_000L)
        assertEquals(1, model.frame.count)
        assertEquals(56, model.height())
    }

    @Test fun `rapid collapse and reopen retain the presented extent at identical time`() {
        val model = NativeDrawerFolderProjection()
        val expanded = listOf(row("a"), row("b", 1), row("c", 1))
        model.update(listOf(row("a")), false, 1f)
        model.update(expanded, true, 1f)
        model.sample(0L, 1f)
        model.sample(64_000_000L, 1f)
        val presented = model.height()
        model.update(listOf(row("a")), true, 1f)
        assertEquals(presented, model.height())
        assertFalse(model.admits("b"))
        model.sample(64_000_000L, 1f)
        assertEquals(presented, model.height())
        model.update(expanded, true, 1f)
        assertEquals(presented, model.height())
        assertFalse(model.slots().any { it.identity.spacer })
        settle(model, 64_000_000L)
        assertEquals(168, model.height())
    }

    @Test fun `nested retarget never backdates a new parent target across a child frame`() {
        val model = NativeDrawerFolderProjection()
        model.update(listOf(row("a"), row("b", 1), row("d", 1)), false, 1f)
        model.update(listOf(row("a"), row("b", 1), row("c", 2), row("d", 1)), true, 1f)
        model.sample(0L, 1f)
        val before = model.height()
        model.sample(80_000_000L, 1f)
        assertTrue(model.frame.roots.single().children.first().height > 56)
        assertEquals(before, model.height())
        model.sample(80_000_000L, 1f)
        assertEquals(before, model.height())
        model.sample(96_000_000L, 1f)
        assertTrue(model.height() > before)
        settle(model, 96_000_000L)
        assertEquals(224, model.height())
    }

    @Test fun `two roots animate independently and metadata refresh preserves motion`() {
        val model = NativeDrawerFolderProjection()
        val collapsed = listOf(row("a"), row("x"))
        val expanded = listOf(row("a"), row("b", 1), row("x"), row("y", 1))
        model.update(collapsed, false, 1f)
        model.update(expanded, true, 1f)
        model.sample(0L, 1f)
        model.sample(48_000_000L, 1f)
        val before = model.frame.roots.map { it.height }
        assertFalse(model.update(expanded.toList(), false, 1f))
        assertEquals(before, model.frame.roots.map { it.height })
        assertTrue(model.running)
        model.update(listOf(row("a"), row("x"), row("y", 1)), true, 1f)
        assertTrue(model.frame.roots.first().children.isEmpty())
        assertEquals(before, model.frame.roots.map { it.height })
        settle(model, 48_000_000L)
        assertEquals(listOf(56, 112), model.frame.roots.map { it.height })
    }

    @Test fun `native scale is applied once and zero scale produces final rows immediately`() {
        val normal = NativeDrawerFolderProjection()
        val half = NativeDrawerFolderProjection()
        for (model in listOf(normal, half)) model.update(listOf(row("a")), false, 1f)
        normal.update(listOf(row("a"), row("b", 1)), true, 1f)
        half.update(listOf(row("a"), row("b", 1)), true, 0.5f)
        normal.sample(0L, 1f)
        half.sample(0L, 0.5f)
        normal.sample(80_000_000L, 1f)
        half.sample(40_000_000L, 0.5f)
        assertEquals(normal.height(), half.height())
        half.update(listOf(row("a")), true, 0f)
        assertEquals(1, half.frame.count)
        assertFalse(half.running)
        half.update(listOf(row("a"), row("b", 1)), true, 0f)
        assertEquals(2, half.frame.count)
        assertTrue(half.admits("b"))
        assertFalse(half.running)
    }

    @Test fun `frontier deltas replay exact nested and reversal geometry without whole-list refresh`() {
        val model = NativeDrawerFolderProjection()
        val base = listOf(row("a"), row("b", 1), row("x"))
        val expanded = listOf(row("a"), row("b", 1), row("c", 2), row("d", 1), row("x"), row("y", 1))
        model.update(base, false, 1f)
        model.update(expanded, true, 1f)
        replayFrames(model, 0L, 30)
        model.update(base, true, 1f)
        replayFrames(model, 480_000_000L, 70)
        model.update(expanded, true, 1f)
        replayFrames(model, 1_600_000_000L, 300)
        assertFalse(model.running)
    }

    @Test fun `large subtree projection omits zero-height rows and spacer IDs stay distinct`() {
        val model = NativeDrawerFolderProjection()
        model.update(listOf(row("root")), false, 1f)
        model.update(listOf(row("root")) + (1..10_000).map { row("child$it", 1) }, true, 1f)
        assertEquals(1, model.frame.count)
        model.sample(0L, 1f)
        model.sample(16_000_000L, 1f)
        assertTrue(model.frame.count in 2..10_000)
        assertTrue(model.slots().all { it.height > 0 })
        assertEquals(model.frame.count, model.slots().map { it.identity }.toSet().size)
        model.update(listOf(row("root")), true, 1f)
        assertEquals(2, model.frame.count)
        assertTrue(model.frame[1].identity != model.frame[0].identity)
    }

    @Test fun `finish preserves logical expansion and removes every transient spacer`() {
        val model = NativeDrawerFolderProjection()
        model.update(listOf(row("a"), row("b", 1), row("x"), row("y", 1)), false, 1f)
        model.update(listOf(row("a"), row("x"), row("y", 1)), true, 1f)
        assertTrue(model.running)
        model.finish()
        assertFalse(model.running)
        assertEquals(listOf("a", "x", "y"), model.slots().map { it.identity.key })
        assertFalse(model.slots().any { it.identity.spacer })
        assertEquals(2, model.positionOf(NativeDrawerFolderProjection.Identity("y")))
        assertEquals(listOf("x"), model.ancestors("y"))
    }

    private fun replayFrames(model: NativeDrawerFolderProjection, start: Long, frames: Int) {
        var previous = model.frame
        val rendered = model.slots().toMutableList()
        repeat(frames) { step ->
            val current = model.sample(start + step * 16_000_000L, 1f)
            current.dispatchFrom(previous, object : NativeDrawerFolderProjection.Updates {
                override fun insert(position: Int, count: Int) {
                    rendered.addAll(position, (position until position + count).map { current[it] })
                }
                override fun remove(position: Int, count: Int) { repeat(count) { rendered.removeAt(position) } }
                override fun resize(position: Int) { rendered[position] = current[position] }
            })
            assertEquals(model.slots(), rendered)
            previous = current
        }
    }

    private fun settle(model: NativeDrawerFolderProjection, start: Long = 0L) {
        var time = start
        var remaining = 500
        while (model.running && remaining-- > 0) {
            time += 16_000_000L
            model.sample(time, 1f)
        }
        assertFalse(model.running)
    }
}
