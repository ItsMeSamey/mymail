// SPDX-License-Identifier: Apache-2.0
// Modified from SmallThingz/native-ui-components 7344e44. Replaced JNI handles with Kotlin state.
package org.smallthingz.ui

/** One window-thread dialog. Readers can retain up to two immutable frames across a rebind. */
class NativeInspection(
    revision: Long,
    selectable: Boolean,
    title: String,
    body: String,
    dismiss: String,
    select: String,
) : AutoCloseable {
    private val owner = Thread.currentThread()
    private var version = revision
    private var canSelect = selectable
    private var labels = listOf(title, body, dismiss, select)
    private var phase = OPEN
    private var serial = 0L
    private var progress = 0f
    private var active = false
    private var bodyAction = false
    private var dismissalAllowed = true
    private var held: Press? = null
    private var pending = NONE
    private var explicitChoice = false

    private data class Press(val target: Int, val kind: Int, val source: Int)

    private fun checkOwner() = check(Thread.currentThread() === owner)
    fun revision() = version
    fun phase() = phase
    fun transition() = if (phase == BACK_PREVIEW || phase == HIDING) serial else 0L
    var isClosed = false
        private set

    fun bind(nextRevision: Long, selectable: Boolean, title: String, body: String, dismiss: String, select: String) {
        checkOwner()
        check(!isClosed && phase != CLOSED && nextRevision.toULong() >= version.toULong())
        check(nextRevision != version || selectable == canSelect)
        if (version != nextRevision) reset(OPEN)
        version = nextRevision
        canSelect = selectable
        labels = listOf(title, body, dismiss, select)
    }

    fun tryLocalizeSelect(originRevision: Long, vararg matchedCatalogs: String): Boolean {
        checkOwner()
        if (isClosed || phase == CLOSED || !canSelect || version != originRevision) return false
        val caption = matchedCatalogs.firstNotNullOfOrNull(::selectCaption) ?: return false
        if (caption != labels[3]) labels = labels.take(3) + caption
        return true
    }

    private fun reset(next: Int) {
        phase = next
        held = null
        pending = NONE
        explicitChoice = false
        progress = 0f
    }

    private fun start(next: Int, effect: Int = NONE, choice: Boolean = false) {
        if (serial == -1L) return reset(CLOSED)
        serial++
        phase = next
        held = null
        pending = effect
        explicitChoice = choice
    }

    private fun interrupt() {
        held = null
        pending = if (explicitChoice) INTERRUPTED else NONE
    }

    fun event(originRevision: Long, transition: Long, kind: Int, target: Int, source: Int, progress: Float): Int {
        checkOwner()
        if (isClosed || phase == CLOSED || originRevision != version) return NONE
        check(target in NO_TARGET..SELECT && kind in ACTIVE..ALLOW_DISMISSAL)
        if (kind in BACK_PROGRESS..BACK_COMMIT || kind == HIDDEN || kind == HIDE_INTERRUPTED) {
            if (transition == 0L || transition != this.transition()) return NONE
        }
        if (kind == BACK_PROGRESS) check(progress.isFinite())
        when (kind) {
            POINTER_DOWN, KEY_DOWN, ACCESSIBILITY_CLICK, ADMITTED_CLICK, CHOOSE, ACTIVATE_NOW -> check(target != NO_TARGET)
        }
        when (kind) {
            PLATFORM_DISMISSED -> {
                reset(CLOSED)
                return DISMISSED
            }
            BLOCK_DISMISSAL, ALLOW_DISMISSAL -> {
                dismissalAllowed = kind == ALLOW_DISMISSAL
                if (!dismissalAllowed) {
                    if (held?.target == DISMISS) held = null
                    if (phase == BACK_PREVIEW || phase == HIDING && (pending == NONE || pending == DISMISSED)) reset(OPEN)
                }
            }
            ACTIVE, INACTIVE -> {
                active = kind == ACTIVE
                if (!active) {
                    interrupt()
                    if (phase == BACK_PREVIEW) reset(OPEN)
                }
            }
            HIDDEN -> if (phase == HIDING) {
                val effect = when {
                    pending == INTERRUPTED -> INTERRUPTED
                    active && pending == SECONDARY -> SECONDARY
                    active && canSelect && pending == SELECTED -> SELECTED
                    else -> DISMISSED
                }
                reset(CLOSED)
                return effect
            }
            HIDE_INTERRUPTED -> if (phase == HIDING) reset(OPEN)
            CANCEL_INPUT -> interrupt()
            MOUNT_BODY_ACTION -> if (!active && phase == OPEN) bodyAction = true
            else -> if (active) return handleActive(kind, target, source, progress)
        }
        return NONE
    }

    private fun handleActive(kind: Int, target: Int, source: Int, progress: Float): Int {
        if (kind in ESCAPE..BACK && dismissalAllowed && (phase == OPEN || phase == BACK_PREVIEW)) {
            start(HIDING, DISMISSED)
        }
        if (phase == BACK_PREVIEW) {
            when (kind) {
                BACK_PROGRESS -> this.progress = progress.coerceIn(0f, 1f)
                BACK_CANCEL -> reset(OPEN)
                BACK_COMMIT -> start(HIDING, DISMISSED)
            }
        }
        if (phase != OPEN) return NONE
        if (target == DISMISS && !dismissalAllowed && (kind in POINTER_DOWN..KEY_UP ||
                kind == ACCESSIBILITY_CLICK || kind == ADMITTED_CLICK)) {
            held = null
            return NONE
        }
        val allowed = target == DISMISS || target == SELECT && canSelect
        val result = if (target == SELECT) SELECTED else DISMISSED
        when (kind) {
            ACTIVATE_NOW -> if (allowed) {
                reset(CLOSED)
                return if (target == SELECT) SELECTED else SECONDARY
            }
            ACTIVATE_BODY -> if (bodyAction) {
                reset(CLOSED)
                return BODY_ACTION
            }
            POINTER_DOWN, KEY_DOWN -> if (allowed && held == null) held = Press(target, kind, source)
            POINTER_UP, KEY_UP -> {
                val down = held ?: return NONE
                if (down.kind + 1 == kind && down.source == source) {
                    held = null
                    if (down.target == target) start(HIDING, result)
                }
            }
            ACCESSIBILITY_CLICK, ADMITTED_CLICK -> if (allowed) start(HIDING, result)
            CHOOSE -> if (allowed) start(HIDING, if (target == SELECT) SELECTED else SECONDARY, choice = true)
            BACK_START -> if (dismissalAllowed) start(BACK_PREVIEW)
        }
        return NONE
    }

    private var outstanding = 0
    private var waiter: Runnable? = null

    @Synchronized
    fun tryAcquire(wakeup: Runnable): Frame? {
        checkOwner()
        if (isClosed) return null
        if (outstanding == 2) {
            waiter = wakeup
            return null
        }
        return acquire()
    }

    @Synchronized
    fun cancelFrameWait(wakeup: Runnable) {
        if (waiter === wakeup) waiter = null
    }

    @Synchronized
    fun acquire(): Frame {
        checkOwner()
        check(!isClosed && outstanding < 2)
        return Frame(this).also { outstanding++ }
    }

    @Synchronized
    private fun release(): Runnable? {
        outstanding--
        return waiter.also { waiter = null }
    }

    class Frame internal constructor(private val scene: NativeInspection) : AutoCloseable {
        private val revision = scene.version
        private val transition = scene.transition()
        private val phase = scene.phase
        private val pressed = scene.held?.target
        private val selectable = scene.canSelect
        private val progress = scene.progress
        private val labels = scene.labels
        private var released = false

        fun revision() = revision
        fun phase() = phase
        fun selectable() = selectable

        @Synchronized
        fun current(): Boolean {
            if (released) return false
            scene.checkOwner()
            return !scene.isClosed && scene.labels === labels && scene.version == revision &&
                scene.transition() == transition && scene.phase == phase && scene.held?.target == pressed &&
                scene.canSelect == selectable && scene.progress == progress
        }

        @Synchronized
        fun text(label: Int): String {
            check(!released && label in labels.indices)
            return labels[label]
        }

        override fun close() {
            val wakeup = synchronized(this) {
                if (released) return
                released = true
                scene.release()
            }
            wakeup?.run()
        }
    }

    @Synchronized
    override fun close() {
        checkOwner()
        isClosed = true
        waiter = null
    }

    companion object {
        const val ACTIVE = 1
        const val INACTIVE = 2
        const val POINTER_DOWN = 3
        const val POINTER_UP = 4
        const val KEY_DOWN = 5
        const val KEY_UP = 6
        const val CANCEL_INPUT = 7
        const val ACCESSIBILITY_CLICK = 8
        const val BACK_START = 9
        const val BACK_PROGRESS = 10
        const val BACK_CANCEL = 11
        const val BACK_COMMIT = 12
        const val ESCAPE = 13
        const val OUTSIDE = 14
        const val SEMANTIC_DISMISS = 15
        const val BACK = 16
        const val HIDDEN = 17
        const val HIDE_INTERRUPTED = 18
        const val ADMITTED_CLICK = 19
        const val PLATFORM_DISMISSED = 20
        const val CHOOSE = 21
        const val ACTIVATE_NOW = 22
        const val MOUNT_BODY_ACTION = 23
        const val ACTIVATE_BODY = 24
        const val BLOCK_DISMISSAL = 25
        const val ALLOW_DISMISSAL = 26
        const val NO_TARGET = 0
        const val DISMISS = 1
        const val SELECT = 2
        const val OPEN = 1
        const val BACK_PREVIEW = 2
        const val HIDING = 3
        const val CLOSED = 4
        const val NONE = 0
        const val DISMISSED = 1
        const val SELECTED = 2
        const val SECONDARY = 3
        const val INTERRUPTED = 4
        const val BODY_ACTION = 5
    }
}

// Exact catalog identifiers from the pinned shared action translations.
private fun selectCaption(catalog: String): String? = when (catalog) {
    "en" -> "Select"
    "ar" -> "حدد"
    "be" -> "Абраць"
    "bg" -> "Избери"
    "br" -> "Diuzañ"
    "ca" -> "Selecciona"
    "co" -> "Selezziunà"
    "cs" -> "Vybrat"
    "cy" -> "Dewis"
    "da" -> "Vælg"
    "de" -> "Auswählen"
    "el" -> "Επιλογή"
    "en-GB", "en_GB" -> "Select"
    "eo" -> "Elekti"
    "es" -> "Seleccionar"
    "et" -> "Vali"
    "eu" -> "Hautatu"
    "fa" -> "انتخاب"
    "fi" -> "Valitse"
    "fr" -> "Sélectionner"
    "fy" -> "Selektearje"
    "ga" -> "Roghnaigh"
    "gd" -> "Tagh"
    "gl" -> "Seleccionar"
    "hr" -> "Označi"
    "hu" -> "Kijelölés"
    "in", "id" -> "Pilih"
    "is" -> "Velja"
    "it" -> "Seleziona"
    "iw", "he" -> "בחר"
    "ja" -> "選択"
    "ko" -> "선택"
    "lt" -> "Pasirinkti"
    "lv" -> "Atzīmēt"
    "nb" -> "Velg"
    "nl" -> "Selecteren"
    "nn" -> "Vel"
    "pl" -> "Wybierz"
    "pt-BR", "pt_BR" -> "Marcar"
    "pt-PT", "pt_PT" -> "Selecionar"
    "ro" -> "Selectează"
    "ru" -> "Выбрать"
    "sk" -> "Vybrať"
    "sl" -> "Izberi"
    "sq" -> "Përzgjidhni"
    "sr" -> "Изабери"
    "sv" -> "Välj"
    "ta-IN", "ta_IN" -> "தேர்தெடு"
    "tr" -> "Seç"
    "uk" -> "Вибрати"
    "vi" -> "Chọn"
    "zh-CN", "zh_CN" -> "选择"
    "zh-TW", "zh_TW" -> "選擇"
    else -> null
}
