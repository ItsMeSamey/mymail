package app.smallthings.email.core.preference

import app.smallthings.email.legacy.ui.settings.general.SettingsSearchNative

internal enum class Control {
    Correspondents, SenderFirst, ContactName, ContactPicture, Threaded, AutoFit, Incognito, Debug, SyncDebug,
    Theme, RemoteImages, PreviewLines, DateFormat, Confirmations, SwipeRight, SwipeLeft, AfterRemoval, AfterUnread,
}

/** Static descriptors only. Android owns storage, typed copies and native font scaling. */
internal object LiveSettings {
    class Font(val key: String, val storage: String, val default: Int, val affectsRow: Boolean, val zoom: Boolean)
    class Limit(val key: String, val defaultMiB: Int, val mailTarget: Boolean)

    private val controls: Map<String, Control>
    private val fontIndices: Map<String, Int>
    private val chipFirst: Int
    private val chipDefault: Int
    private val chipSizes: IntArray
    val zoomKey: String
    private val toggles: BooleanArray
    val themes: List<String>
    val confirmation: List<String>
    val fonts: List<Font>
    val limits: List<Limit>
    val sizes: List<Int>
    val images: Set<Int>
    val sections: List<String>
    val debugKeys: List<String>
    val connectedApps: String
    private val aliases: Map<String, String>
    private val moves: List<List<String>>

    init {
        val data = SettingsSearchNative.controlsV1().lineSequence().filter { it.isNotEmpty() }
            .map { it.split('\t') }.groupBy { it.first() }
        fun tokens(group: String, count: Int) = data.getValue(group).map { it[1] }.also { check(it.size == count) }
        controls = tokens("field", Control.entries.size).withIndex().associate { it.value to Control.entries[it.index] }
        check(controls.size == Control.entries.size)
        toggles = BooleanArray(controls.size) { data.getValue("field")[it][2].toBooleanStrict() }
        themes = tokens("theme", AppTheme.entries.size)
        confirmation = tokens("confirm", 6)
        fonts = data.getValue("font").map { Font(it[1], it[2], it[3].toInt(), it[4].toBooleanStrict(), it[5].toBooleanStrict()) }
        limits = data.getValue("limit").map { Limit(it[1], it[2].toInt(), it[3].toBooleanStrict()) }
        check(fonts.size == 11 && limits.size == 8)
        zoomKey = fonts.single { it.zoom }.key
        fontIndices = fonts.withIndex().filterNot { it.value.zoom }.associate { it.value.key to it.index }
        val chips = data.getValue("compose-chip").single()
        chipFirst = chips[1].toInt()
        chipDefault = chips[2].toInt()
        chipSizes = IntArray(chips.size - 3) { chips[it + 3].toInt() }
        sizes = data.getValue("size").map { it[1].toInt() }.toTypedArray().asList()
        sections = java.util.Collections.unmodifiableList(tokens("section", 5))
        debugKeys = java.util.Collections.unmodifiableList(tokens("debug", 5))
        connectedApps = tokens("connected", 1).single()
        aliases = data.getValue("alias").associate { it[1] to it[2] }
        moves = data.getValue("moved")
        images = data.getValue("image").mapTo(linkedSetOf()) { it[1].toInt() }
    }

    fun resolve(root: String, target: String?): String {
        if (target != null) moves.firstOrNull { it[1] == root && it[2] == target }?.let { return it[3] }
        return aliases[root] ?: root
    }

    operator fun get(key: String) = controls[key]
    fun toggle(key: String) = controls[key]?.takeIf { toggles[it.ordinal] }
    fun font(key: String) = fontIndices[key]
    fun composerChipSp(input: Int): Int = chipSizes.getOrElse(input - chipFirst) { chipDefault }
}
