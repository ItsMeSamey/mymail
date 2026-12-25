package app.smallthings.email.legacy.ui.settings.general

import android.app.usage.StorageStatsManager
import android.content.Context
import android.graphics.Canvas
import android.os.Build
import android.os.Environment
import android.os.Process
import android.os.storage.StorageManager
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.appcompat.R as AppCompatR
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.preference.MultiSelectListPreference
import app.smallthings.email.backend.StorageBackend
import app.smallthings.email.compat.core.android.common.activity.findActivity
import app.smallthings.email.core.ui.dialog.NativeSheetEdge
import app.smallthings.email.core.ui.dialog.PortableDialogWindow
import app.smallthings.email.core.ui.dialog.SheetContentSlots
import app.smallthings.email.core.ui.dialog.SheetDecision
import app.smallthings.email.core.ui.theme.api.ReverbSheetWindowOwner
import app.smallthings.email.core.ui.theme.api.nativeThemeIsDark
import app.smallthings.email.legacy.provider.AttachmentTempFileProvider
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileTime
import java.util.PriorityQueue
import java.util.UUID
import kotlin.coroutines.coroutineContext
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.smallthingz.ui.NativeSettingsLabel
import org.smallthingz.ui.SettingsSwitchMark
import org.smallthingz.ui.SettingsToggleRow
import org.smallthingz.ui.settingsGroupBackground
import smallthingz.ui.components.NativeColorScheme
import smallthingz.ui.email.EmailStorageChart

/** Android's data bytes include its cache bytes. Query the current package and user on each distinct volume. */
internal data class PackageBytes(val code: Long, val data: Long, val cache: Long)

internal data class PackageMeasurements(val allVolumes: PackageBytes?, val installVolume: PackageBytes?)

internal class PackageStorageUsage(private val context: Context) {
    private fun StorageStatsManager.readVolume(volume: UUID): PackageBytes {
        val stats = queryStatsForPackage(volume, context.packageName, Process.myUserHandle())
        require(stats.appBytes >= 0 && stats.dataBytes >= 0 && stats.cacheBytes in 0..stats.dataBytes)
        return PackageBytes(stats.appBytes, stats.dataBytes, stats.cacheBytes)
    }

    fun readInstallVolume(): PackageBytes? = try {
        val manager = requireNotNull(context.getSystemService(StorageStatsManager::class.java))
        manager.readVolume(context.applicationInfo.storageUuid ?: StorageManager.UUID_DEFAULT)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }

    fun read(): PackageMeasurements {
        var install: PackageBytes? = null
        val aggregate = try {
            val storage = requireNotNull(context.getSystemService(StorageManager::class.java))
            val statistics = requireNotNull(context.getSystemService(StorageStatsManager::class.java))
            val installVolume = context.applicationInfo.storageUuid ?: StorageManager.UUID_DEFAULT
            val volumes = linkedSetOf(installVolume)
            val external = context.getExternalFilesDirs(null).toList() + context.externalCacheDirs.toList() + context.obbDirs.toList()
            require(external.none { it == null })
            for (path in listOf(context.dataDir, context.createDeviceProtectedStorageContext().dataDir) + installedApks()) {
                volumes += storage.getUuidForPath(path)
            }
            for (path in external.filterNotNull()) {
                // Emulated /storage paths are aliases for a private volume, not additional allocations.
                val volume = checkNotNull(storage.getStorageVolume(path))
                require(volume.state == Environment.MEDIA_MOUNTED || volume.state == Environment.MEDIA_MOUNTED_READ_ONLY)
                val uuid = when {
                    Build.VERSION.SDK_INT >= 31 -> volume.storageUuid
                    volume.uuid != null -> UUID.fromString(volume.uuid)
                    volume.isPrimary && volume.isEmulated -> StorageManager.UUID_DEFAULT
                    else -> null
                }
                volumes += checkNotNull(uuid ?: if (volume.isPrimary && volume.isEmulated) StorageManager.UUID_DEFAULT else null)
            }
            sumPackageVolumes(volumes) { volume ->
                statistics.readVolume(volume).also { if (volume == installVolume) install = it }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
        return PackageMeasurements(aggregate, install ?: readInstallVolume())
    }

    fun installedApks(): List<File> = context.applicationInfo.let { app ->
        (listOf(File(app.sourceDir)) + app.splitSourceDirs.orEmpty().map(::File)).distinct()
    }
}

internal fun sumPackageVolumes(volumes: Iterable<UUID>, query: (UUID) -> PackageBytes): PackageBytes =
    StorageBackend.sum(volumes.toSet().map(query))

/** Logical SQLite and file lengths belong to the historical whole-app protocol response. */
internal fun reconcileStorage(
    platform: PackageBytes?, apkBytes: Long?, databases: Long?, attachments: Long?, bodies: Long?, images: Long?,
    eligible: Map<StorageCategory, Long?>, rendered: Long? = 0L, installVolume: PackageBytes? = null, inline: Long? = 0L,
): StorageOverview = StorageBackend.logical(platform, installVolume, mapOf(
    StorageCategory.APP_CODE to apkBytes, StorageCategory.MAIL_DATABASES to databases,
    StorageCategory.ATTACHMENTS to attachments, StorageCategory.OFFLINE_MESSAGES to bodies,
    StorageCategory.REMOTE_IMAGES to images, StorageCategory.RENDERED_MESSAGES to rendered,
), eligible, inline)

/** A retained editor for compound choices with explicit confirmation. */
internal class ReverbPreferenceSheet(
    anchor: View,
    private val preference: MultiSelectListPreference,
    restoredDraft: Set<String>?,
    restoredMultiChanged: Boolean,
    private val onMultiChanged: () -> Unit,
    private val onDraftChanged: (Set<String>) -> Unit,
    private val onClosed: () -> Unit,
) : AutoCloseable {
    private val activity = requireNotNull(anchor.context.findActivity())
    private val lifecycle = (activity as LifecycleOwner).lifecycle
    private val light = AppCompatR.attr.isLightTheme
    private val values = preference.entryValues.map(CharSequence::toString)
    private val labels = preference.entries.map(CharSequence::toString)
    private val pending = (restoredDraft ?: preference.values).filterTo(linkedSetOf()) { it in values }
    private var closed = false
    private var multiChanged = restoredMultiChanged
    private val group = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; clipToOutline = true }
    private val toggles = mutableListOf<Pair<String, SettingsToggleRow>>()
    private lateinit var window: PortableDialogWindow
    private val observer = LifecycleEventObserver { _, event ->
        window.setOwnerResumed(event.targetState.isAtLeast(Lifecycle.State.RESUMED))
    }

    init {
        require(labels.size == values.size)
        values.forEachIndexed { index, id ->
            val label = NativeSettingsLabel(activity, NativeSettingsLabel.Role.ACTION_TITLE, light).apply { setLabel(labels[index]) }
            val row = SettingsToggleRow(activity, label, null, SettingsSwitchMark(activity, id in pending, darkTheme = activity.nativeThemeIsDark())) { checked ->
                if (!closed && window.acceptsContentAction() && preference.isEnabled) {
                    val changed = if (checked) pending.add(id) else pending.remove(id)
                    if (changed) {
                        multiChanged = true
                        onMultiChanged()
                    }
                    onDraftChanged(pending.toSet())
                    refresh()
                }
            }
            row.filterTouchesWhenObscured = true
            toggles += id to row
            group.addView(row)
        }
        val slots = SheetContentSlots.withWindowActions(group, ::refresh) { preference.isEnabled }
        val title = preference.dialogTitle?.toString() ?: preference.title.toString()
        window = PortableDialogWindow(activity, activity.window, title, "",
            activity.getString(android.R.string.cancel), activity.getString(android.R.string.ok), light,
            edge = NativeSheetEdge.fromTrigger(anchor),
            takeover = (activity as? ReverbSheetWindowOwner)?.sheetWindowListener,
            contentSlots = slots,
        ) { decision ->
            if (!closed && decision == SheetDecision.PRIMARY && preference.isEnabled) {
                val next = pending.toSet()
                if (multiChanged && preference.callChangeListener(next)) preference.values = next
            }
        }
        if (activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0) {
            window.dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
        window.dialog.setOnDismissListener { dispose() }
        lifecycle.addObserver(observer)
        window.setOwnerResumed(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
        refresh()
    }

    fun show() = window.dialog.show()

    fun refresh() {
        if (closed) return
        val dark = activity.nativeThemeIsDark()
        group.background = settingsGroupBackground(activity, light)
        toggles.forEach { (id, row) -> row.bindToggle(id in pending, preference.isEnabled, dark) }
        if (::window.isInitialized) window.setPrimaryEnabled(preference.isEnabled)
    }

    override fun close() {
        if (closed) return
        window.dialog.dismiss()
        dispose()
    }

    private fun dispose() {
        if (closed) return
        closed = true
        lifecycle.removeObserver(observer)
        toggles.forEach { it.second.close() }
        window.close()
        onClosed()
    }
}

internal data class RemovalResult(val removed: Int, val skipped: Int)

internal data class StorageCategoryState(
    val usage: StorageOverview? = null,
    val group: StorageItem? = null,
    val items: List<StorageItem> = emptyList(),
    val next: String? = null,
    val loading: Boolean = true,
    val measuring: Boolean = true,
    val usageFailed: Boolean = false,
    val listFailed: Boolean = false,
    val failedMore: Boolean = false,
    val selecting: Boolean = false,
    val selected: Set<String> = emptySet(),
    val removing: Boolean = false,
    val result: RemovalResult? = null,
)

/** Retains the selected owner IDs and an admitted cleanup across view recreation. */
internal class StorageCategoryModel : ViewModel() {
    private val current = MutableStateFlow(StorageCategoryState())
    val state = current.asStateFlow()
    private var reading: Job? = null
    private var measurement: Job? = null

    fun load(owner: LocalStorageManager, category: StorageCategory, groupId: String? = null) {
        measure(owner, category, groupId)
        readPage(owner, category, false, groupId)
    }

    fun measure(owner: LocalStorageManager, category: StorageCategory, groupId: String?) {
        if (current.value.removing) return
        measurement?.cancel()
        current.update { it.copy(measuring = true, usageFailed = false) }
        measurement = viewModelScope.launch {
            val usage = if (groupId == null) attempt { owner.overview() } else null
            val groups = if (groupId != null) attempt { owner.list(category) } else null
            val group = groups?.items?.firstOrNull { it.id == groupId && it.browsable }
            ensureActive()
            current.update {
                it.copy(
                    usage = usage ?: it.usage,
                    group = if (groups == null) it.group else group,
                    measuring = false,
                    usageFailed = usage == null && groups == null,
                )
            }
        }
    }

    fun readPage(owner: LocalStorageManager, category: StorageCategory, more: Boolean, groupId: String?) {
        val before = current.value
        if (before.removing || (more && before.loading)) return
        val cursor = if (more) before.next ?: return else null
        reading?.cancel()
        current.update { it.copy(loading = true, listFailed = false) }
        reading = viewModelScope.launch {
            val page = attempt {
                if (groupId == null) owner.list(category, cursor) else owner.listGroup(category, groupId, cursor)
            }
            ensureActive()
            current.update { old ->
                val items = when {
                    page == null -> old.items
                    more -> (old.items + page.items).distinctBy { it.id }
                    else -> page.items
                }
                val selected = if (!more && page != null) {
                    old.selected.intersect(items.filter { it.removable }.map { it.id }.toSet())
                } else old.selected
                old.copy(items = items, next = if (page == null) old.next else page.next,
                    loading = false, listFailed = page == null, failedMore = more && page == null, selected = selected)
            }
        }
    }

    fun select(id: String? = null) {
        current.update { old ->
            if (old.removing || (id != null && old.items.none { it.id == id && it.removable })) old
            else old.copy(selecting = true, selected = when {
                id == null -> old.selected
                id in old.selected -> old.selected - id
                else -> old.selected + id
            }, result = null)
        }
    }

    fun cancelSelection() {
        current.update { if (it.removing) it else it.copy(selecting = false, selected = emptySet()) }
    }

    fun remove(owner: LocalStorageManager, category: StorageCategory, confirmed: Set<String>, groupId: String? = null) {
        val before = current.value
        if (before.removing || confirmed.isEmpty() || confirmed != before.selected) return
        reading?.cancel()
        measurement?.cancel()
        current.update { it.copy(removing = true, loading = false, measuring = false, result = null) }
        viewModelScope.launch {
            var removed = 0
            for (id in confirmed) {
                if (attempt { owner.remove(category, id) } == true) removed++
            }
            current.update { it.copy(removing = false, selecting = false, selected = emptySet(),
                result = RemovalResult(removed, confirmed.size - removed)) }
            load(owner, category, groupId = groupId)
        }
    }

    private suspend fun <T> attempt(action: suspend () -> T): T? = try {
        action()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }
}

/** Track the frame actually drawn by the shared chart so a queued rebind cannot redirect a tap. */
internal class StorageChartView(context: Context) : FrameLayout(context) {
    data class Geometry(val cx: Float = 0f, val cy: Float = 0f, val diameter: Float = 0f)

    class Frame(
        val revision: Long,
        val geometry: Geometry,
        val slices: List<Long>,
        val scheme: NativeColorScheme,
        val colors: List<Int>,
    ) {
        val cx = geometry.cx
        val cy = geometry.cy
        val outer = geometry.diameter / 2
        val inner = outer - geometry.diameter * .19f

        fun marker(slot: Int) = if ((slices.getOrNull(slot) ?: 0) > 0) colors[slot] else 0

        fun hit(x: Float, y: Float): StorageCategory? {
            val radius = hypot(x - cx, y - cy)
            if (radius !in inner..outer || slices.isEmpty()) return null
            val angle = ((Math.toDegrees(atan2((y - cy).toDouble(), (x - cx).toDouble())) + 450) % 360).toFloat()
            val total = slices.sumOf { it.toDouble() }
            var cumulative = 0.0
            for ((slot, bytes) in slices.withIndex()) {
                cumulative += bytes
                if (angle < (360.0 * (cumulative / total)).toFloat()) return visibleStorageCategories.getOrNull(slot)
            }
            return null
        }
    }

    private val chart = EmailStorageChart(context)
    private var frame: Frame? = null
    var drawnFrame: Frame? = null
        private set

    init {
        addView(chart, LayoutParams(-1, -2))
    }

    fun geometry(): Geometry {
        val w = (width - paddingLeft - paddingRight).coerceAtLeast(0)
        val h = (height - paddingTop - paddingBottom).coerceAtLeast(0)
        val diameter = minOf(w, h, (128 * resources.displayMetrics.density).roundToInt())
        return Geometry(paddingLeft + w / 2f, paddingTop + h / 2f, diameter.toFloat())
    }

    fun bindFrame(value: Frame?) {
        if (frame === value) return
        frame = value
        if (value == null) drawnFrame = null else chart.bind(value.slices, value.scheme, value.colors)
        invalidate()
    }

    override fun onDetachedFromWindow() {
        drawnFrame = null
        super.onDetachedFromWindow()
    }

    override fun dispatchDraw(canvas: Canvas) {
        drawnFrame = null
        val current = frame ?: return
        super.dispatchDraw(canvas)
        if (current.outer > 0 && current.geometry == geometry()) drawnFrame = current
    }
}

internal object StorageDetailRows {
    enum class Size { Unknown, Known, Calculating }
    enum class Status { Listed, Loading, Failed, Empty, Aggregate, Removing }
    enum class Page { Hidden, More, RetryFirst, RetryMore }
    enum class Item { Disabled, Inspect, Browse, Select }

    data class Usage(
        val size: Size, val eligible: Boolean, val failed: Boolean, val policy: Boolean,
        val targetNote: Boolean, val unavailableLimit: Boolean, val aboveWarning: Boolean,
    )

    data class Rows(
        val status: Status, val page: Page, val select: Boolean, val cancelSelection: Boolean,
        val remove: Boolean, val itemsEnabled: Boolean, val editPolicy: Boolean,
        val refresh: Boolean, val retryUsage: Boolean,
    )

    fun usage(
        group: Boolean, hasReading: Boolean, measuring: Boolean, failed: Boolean, bytes: Long?,
        hasEligible: Boolean, warning: Boolean, target: Boolean, limitMiB: Int?,
    ) = Usage(
        size = when {
            measuring && !hasReading -> Size.Calculating
            bytes != null && bytes >= 0 -> Size.Known
            else -> Size.Unknown
        },
        eligible = !group && hasEligible,
        failed = failed,
        policy = !group,
        targetNote = !group && target,
        unavailableLimit = !group && limitMiB == null,
        aboveWarning = !group && warning && limitMiB != null && limitMiB > 0 &&
            bytes != null && bytes > limitMiB * (1L shl 20),
    )

    fun rows(
        group: Boolean, warning: Boolean, hasItems: Boolean, hasRemovable: Boolean, selecting: Boolean,
        hasSelection: Boolean, removing: Boolean, loading: Boolean, listFailed: Boolean, failedMore: Boolean,
        hasNext: Boolean, usageFailed: Boolean,
    ) = Rows(
        status = when {
            removing -> Status.Removing
            loading -> Status.Loading
            listFailed -> Status.Failed
            hasItems -> Status.Listed
            warning && !group -> Status.Aggregate
            else -> Status.Empty
        },
        page = when {
            loading || removing -> Page.Hidden
            listFailed && failedMore -> Page.RetryMore
            listFailed -> Page.RetryFirst
            hasNext -> Page.More
            else -> Page.Hidden
        },
        select = !selecting && hasRemovable,
        cancelSelection = selecting,
        remove = !removing && hasSelection,
        itemsEnabled = !removing,
        editPolicy = !removing && !group && !selecting,
        refresh = !removing && !usageFailed && !selecting,
        retryUsage = !removing && usageFailed,
    )

    fun item(group: Boolean, selecting: Boolean, removing: Boolean, removable: Boolean, browsable: Boolean) = when {
        removing -> Item.Disabled
        selecting && removable -> Item.Select
        browsable && !group -> Item.Browse
        else -> Item.Inspect
    }
}

/** Only the attachment owner can establish that a preview is unpublished, inactive and expired. */
internal class TemporaryPreviewQuota(private val cache: File) : MailPartQuotaStore {
    private data class Preview(val token: String, val name: String, val bytes: Long, val modified: FileTime)

    override suspend fun plan(category: StorageCategory, limit: Int, targetBytes: Long): MailQuotaPlan =
        withContext(Dispatchers.IO) {
            require(category == StorageCategory.OTHER_CACHE && limit in 1..100 && targetBytes >= 0)
            val root = AttachmentTempFileProvider.existingCacheDirectory(cache).toPath()
            if (!Files.isDirectory(root, NOFOLLOW_LINKS)) return@withContext MailQuotaPlan(0, emptyList())
            val order = compareBy<Preview> { it.modified }.thenBy { it.name }
            val oldest = PriorityQueue(order.reversed())
            var bytes = 0L
            Files.newDirectoryStream(root, "*.pending").use { entries ->
                for (path in entries) {
                    coroutineContext.ensureActive()
                    val stat = try {
                        Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
                    } catch (_: NoSuchFileException) {
                        continue
                    }
                    val name = path.fileName.toString()
                    val token = AttachmentTempFileProvider.expiredCopyId(cache, name, stat) ?: continue
                    val size = stat.size()
                    if (size <= 0) continue
                    bytes = Math.addExact(bytes, size)
                    oldest.add(Preview(token, name, size, stat.lastModifiedTime()))
                    if (oldest.size > limit) oldest.remove()
                }
            }
            val candidates = if (bytes <= targetBytes) emptyList() else oldest.sortedWith(order)
                .map { StorageItem(it.token, it.name, null, it.bytes, true) }
            MailQuotaPlan(bytes, candidates)
        }

    override suspend fun remove(category: StorageCategory, id: String, stillAllowed: () -> Boolean): Boolean =
        withContext(Dispatchers.IO) {
            category == StorageCategory.OTHER_CACHE &&
                AttachmentTempFileProvider.removeExpiredCopy(cache, id) { stillAllowed() }
        }
}
