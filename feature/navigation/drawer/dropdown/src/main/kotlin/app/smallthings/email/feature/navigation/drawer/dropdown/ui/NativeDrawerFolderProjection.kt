package app.smallthings.email.feature.navigation.drawer.dropdown.ui

import smallthingz.ui.animation.AnimatedValue
import smallthingz.ui.animation.core.AnimationVector2D
import smallthingz.ui.animation.core.Spring
import smallthingz.ui.animation.core.SpringSpec
import smallthingz.ui.animation.core.VectorConverter
import smallthingz.ui.unit.IntSize

/**
 * The recursive animateContentSize geometry, projected into a flat recycled list.
 * Nodes contain data and native spring samples only; hidden folders never own Views.
 */
internal class NativeDrawerFolderProjection {
    data class Entry(val key: String, val depth: Int, val height: Int)
    data class Identity(val key: String, val spacer: Boolean = false)
    data class Slot(val identity: Identity, val height: Int, val naturalHeight: Int)
    interface Updates {
        fun insert(position: Int, count: Int)
        fun remove(position: Int, count: Int)
        fun resize(position: Int)
    }

    private var roots = emptyList<Node>()
    private var owners = emptyMap<String, Node>()
    private var entries = emptyList<Entry>()
    private val activeRoots = mutableSetOf<Node>()
    private var serial = 0L
    var frame = Frame(emptyList())
        private set
    val running get() = activeRoots.isNotEmpty()

    /** Metadata-only updates retain ongoing geometry; replacement trees can explicitly settle. */
    fun update(next: List<Entry>, animate: Boolean, scale: Float): Boolean {
        if (next == entries) {
            if (scale == 0f && running) finish()
            return false
        }
        val old = owners
        val fresh = linkedMapOf<String, Node>()
        var index = 0
        fun read(depth: Int, parent: String?): List<Node> {
            val result = mutableListOf<Node>()
            while (index < next.size && next[index].depth == depth) {
                val entry = next[index++]
                require(entry.height > 0)
                val children = if (index < next.size && next[index].depth > depth) read(depth + 1, entry.key) else emptyList()
                val retained = old[entry.key]?.takeIf { it.parent == parent && it.entry.height == entry.height }
                val node = retained ?: Node(entry, parent, children)
                node.children = children
                node.entry = entry
                node.measure(animate && retained != null, scale)
                fresh[entry.key] = node
                result += node
            }
            return result
        }
        roots = read(0, null)
        require(index == next.size) { "Folder rows must form a depth-first tree" }
        owners = fresh
        roots.forEachIndexed { i, node -> node.siblingIndex = i }
        activeRoots.clear()
        roots.filterTo(activeRoots) { it.running }
        entries = next
        frame = Frame(roots.map { it.snapshot })
        return true
    }

    /** Raw native frame time; AnimatedValue applies the supplied duration scale exactly once. */
    fun sample(timeNanos: Long, scale: Float): Frame {
        if (scale == 0f) return finish()
        activeRoots.toList().forEach {
            it.sample(timeNanos, scale)
            if (!it.running) activeRoots -= it
        }
        frame = Frame(roots.map { it.snapshot })
        return frame
    }

    fun finish(): Frame {
        roots.forEach { it.settle() }
        activeRoots.clear()
        frame = Frame(roots.map { it.snapshot })
        return frame
    }

    fun admits(key: String): Boolean {
        val path = mutableListOf<Node>()
        var node = owners[key] ?: return false
        while (true) {
            path += node
            node = node.parent?.let(owners::get) ?: break
        }
        var budget = path.last().snapshot.height
        for (i in path.lastIndex downTo 1) {
            val parent = path[i].snapshot
            val child = path[i - 1]
            val position = path[i].children.indexOf(child)
            if (position < 0) return false
            budget = (budget - parent.entry.height - parent.childHeights[position])
                .coerceAtLeast(0).coerceAtMost(child.snapshot.height)
        }
        return budget > 0
    }

    fun ancestors(key: String): List<String> {
        val result = mutableListOf<String>()
        var node = owners[key]
        while (node?.parent != null) {
            result += node.parent!!
            node = owners[node.parent]
        }
        return result
    }

    fun positionOf(identity: Identity): Int {
        val path = mutableListOf<Node>()
        var node = owners[identity.key] ?: return -1
        while (true) {
            path += node
            node = node.parent?.let(owners::get) ?: break
        }
        val root = path.last()
        var position = frame.rootOffset(root.siblingIndex)
        var budget = root.snapshot.height
        for (i in path.lastIndex downTo 1) {
            val parent = path[i].snapshot
            val child = path[i - 1]
            position += 1 + parent.childrenBefore(child.siblingIndex, budget)
            budget = parent.childBudget(child.siblingIndex, budget)
        }
        if (budget <= 0) return -1
        if (!identity.spacer) return position
        val piece = path.first().snapshot
        return if (piece.spacerHeight(budget) > 0) position + 1 + piece.childrenCountAt(budget) else -1
    }

    private inner class Node(var entry: Entry, val parent: String?, var children: List<Node>) {
        var siblingIndex = 0
        private val activeChildren = mutableSetOf<Node>()
        private val initial: Int = entry.height + children.sumOf { it.snapshot.height }
        private val value = AnimatedValue(
            IntSize(0, initial), IntSize.VectorConverter,
            SpringSpec<IntSize>(stiffness = Spring.StiffnessMediumLow, visibilityThreshold = IntSize(1, 1)),
            { AnimationVector2D(0f, 0f) },
        )
        var snapshot: Piece = Piece(entry, children.map { it.snapshot }, initial, ++serial, 0L, emptySet())
            private set
        var running = false
            private set

        fun measure(animate: Boolean, scale: Float) {
            children.forEachIndexed { i, child -> child.siblingIndex = i }
            activeChildren.clear()
            children.filterTo(activeChildren) { it.running }
            val target = IntSize(0, entry.height + children.sumOf { it.snapshot.height })
            if (animate && scale > 0f) value.target(target, scale) else value.snap(target)
            publish(children.map { it.snapshot })
        }

        fun sample(time: Long, scale: Float) {
            if (!running) return
            // Sample the old target first; a child's new measured height must not be backdated.
            value.frame(time, scale)
            var changed: MutableList<Piece>? = null
            var natural = entry.height + snapshot.childHeights.last()
            activeChildren.toList().forEach { child ->
                val before = child.snapshot
                child.sample(time, scale)
                if (before !== child.snapshot) {
                    if (changed == null) changed = snapshot.children.toMutableList()
                    changed!![child.siblingIndex] = child.snapshot
                    natural += child.snapshot.height - before.height
                }
                if (!child.running) activeChildren -= child
            }
            value.target(IntSize(0, natural), scale)
            publish(changed ?: snapshot.children)
        }

        fun settle() {
            children.forEach { it.settle() }
            value.snap(IntSize(0, entry.height + children.sumOf { it.snapshot.height }))
            activeChildren.clear()
            publish(children.map { it.snapshot })
        }

        private fun publish(nextChildren: List<Piece>) {
            running = value.running || activeChildren.isNotEmpty()
            val previous = snapshot
            val changed = if (nextChildren === previous.children) emptySet() else nextChildren.indices.filterTo(mutableSetOf()) {
                previous.children.getOrNull(it) !== nextChildren[it]
            }
            val height = value.value.height.coerceAtLeast(0)
            if (entry == previous.entry && height == previous.height &&
                changed.isEmpty() && nextChildren.size == previous.children.size) return
            snapshot = Piece(entry, nextChildren, height, ++serial, previous.version, changed, previous)
        }
    }

    internal class Frame internal constructor(internal val roots: List<Piece>) {
        private val counts = prefix(roots.map { it.count })
        val count get() = counts.last()
        internal fun rootOffset(index: Int) = counts[index]
        operator fun get(position: Int): Slot {
            require(position in 0 until count)
            val index = containing(counts, position)
            return roots[index].slot(position - counts[index], roots[index].height)
        }

        /** During frames the logical tree is unchanged; shared subtrees skip whole row ranges. */
        fun dispatchFrom(previous: Frame, updates: Updates) {
            require(roots.map { it.entry.key } == previous.roots.map { it.entry.key })
            roots.indices.forEach { i ->
                diff(previous.roots[i], previous.roots[i].height, roots[i], roots[i].height, counts[i], updates)
            }
        }
    }

    internal class Piece(
        val entry: Entry,
        val children: List<Piece>,
        val height: Int,
        val version: Long,
        val previousVersion: Long,
        val changedChildren: Set<Int>,
        previous: Piece? = null,
    ) {
        val childHeights: IntArray = if (previous != null && previous.children === children) previous.childHeights else prefix(children.map { it.height })
        private val childCounts: IntArray = if (previous != null && previous.children === children) previous.childCounts else prefix(children.map { it.count })
        val count: Int = countAt(height)
        private fun available(budget: Int) = (budget - entry.height).coerceAtLeast(0)
        private fun fullChildren(budget: Int) = fullyWithin(childHeights, available(budget))

        fun childrenCountAt(budget: Int): Int {
            val available = available(budget)
            val full = fullChildren(budget)
            return childCounts[full] + if (full < children.size) {
                children[full].countAt((available - childHeights[full]).coerceAtLeast(0))
            } else 0
        }

        fun countAt(budget: Int): Int = if (budget <= 0) 0 else {
            1 + childrenCountAt(budget) + if (available(budget) > childHeights.last()) 1 else 0
        }

        fun childBudget(index: Int, budget: Int) =
            (available(budget) - childHeights[index]).coerceIn(0, children[index].height)

        fun childrenBefore(index: Int, budget: Int): Int {
            val full = fullChildren(budget)
            return if (index <= full) childCounts[index] else childrenCountAt(budget)
        }

        fun spacerHeight(budget: Int) = (available(budget) - childHeights.last()).coerceAtLeast(0)

        fun slot(position: Int, budget: Int): Slot {
            if (position == 0) return Slot(Identity(entry.key), minOf(entry.height, budget), entry.height)
            val childrenCount = childrenCountAt(budget)
            if (position > childrenCount) return Slot(Identity(entry.key, spacer = true), spacerHeight(budget), 0)
            val index = containing(childCounts, position - 1)
            return children[index].slot(position - 1 - childCounts[index], childBudget(index, budget))
        }

        fun boundary(budget: Int) = fullChildren(budget)
    }

    companion object {
        private fun prefix(values: List<Int>): IntArray = IntArray(values.size + 1).also { result ->
            values.forEachIndexed { i, value -> result[i + 1] = result[i] + value }
        }

        /** Number of completely included children, including zero-height children. */
        private fun fullyWithin(prefix: IntArray, limit: Int): Int {
            var low = 0
            var high = prefix.lastIndex
            while (low < high) {
                val middle = (low + high + 1) ushr 1
                if (prefix[middle] <= limit) low = middle else high = middle - 1
            }
            return low
        }

        private fun containing(prefix: IntArray, position: Int): Int {
            var low = 0
            var high = prefix.lastIndex - 1
            while (low < high) {
                val middle = (low + high) ushr 1
                if (prefix[middle + 1] <= position) low = middle + 1 else high = middle
            }
            return low
        }

        private fun diff(old: Piece, oldBudget: Int, next: Piece, budget: Int, start: Int, out: Updates) {
            val oldCount = old.countAt(oldBudget)
            val count = next.countAt(budget)
            if (oldCount == 0) { if (count > 0) out.insert(start, count); return }
            if (count == 0) { out.remove(start, oldCount); return }
            if (old === next && oldBudget == budget) return
            require(old.entry.key == next.entry.key && old.children.size == next.children.size)
            if (minOf(old.entry.height, oldBudget) != minOf(next.entry.height, budget)) out.resize(start)

            val candidates = if (next.previousVersion == old.version) next.changedChildren.toMutableSet()
                else mutableSetOf<Int>()
            // Identical child arrays are common when only this parent's clip frontier moves.
            if (old !== next && next.previousVersion != old.version) {
                next.children.indices.filterTo(candidates) { old.children[it] !== next.children[it] }
            }
            val first = minOf(old.boundary(oldBudget), next.boundary(budget))
            val last = maxOf(old.boundary(oldBudget), next.boundary(budget))
            for (i in first..last) if (i < next.children.size) candidates += i
            candidates.sorted().forEach { i ->
                diff(old.children[i], old.childBudget(i, oldBudget),
                    next.children[i], next.childBudget(i, budget),
                    start + 1 + next.childrenBefore(i, budget), out)
            }
            val oldSpacer = old.spacerHeight(oldBudget)
            val spacer = next.spacerHeight(budget)
            val position = start + 1 + next.childrenCountAt(budget)
            when {
                oldSpacer == 0 && spacer > 0 -> out.insert(position, 1)
                oldSpacer > 0 && spacer == 0 -> out.remove(position, 1)
                oldSpacer != spacer -> out.resize(position)
            }
        }
    }
}
