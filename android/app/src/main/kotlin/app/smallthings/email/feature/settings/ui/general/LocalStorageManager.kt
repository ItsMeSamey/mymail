package app.smallthings.email.legacy.ui.settings.general

import android.content.Context
import android.content.res.Configuration
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.appcompat.R as AppCompatR
import androidx.core.view.ViewCompat
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceViewHolder
import androidx.preference.SeekBarPreference
import app.smallthings.email.android.R
import app.smallthings.email.core.preference.display.DisplaySettings
import app.smallthings.email.core.ui.theme.api.ReverbDropdownOwner
import app.smallthings.email.core.ui.theme.api.nativeReaderPalette
import app.smallthings.email.core.ui.theme.api.nativeSemanticPalette
import app.smallthings.email.core.ui.theme.api.nativeThemeIsDark
import app.smallthings.email.feature.mail.message.list.preferences.MessageListPreferences
import app.smallthings.email.feature.mail.message.list.ui.component.organism.NativeMessageItemView
import app.smallthings.email.feature.mail.message.list.ui.state.Avatar
import app.smallthings.email.feature.mail.message.list.ui.state.MessageItemUi
import app.smallthings.email.legacy.FontSizes
import app.smallthings.email.legacy.contacts.ContactLetterBitmapCreator
import app.smallthings.email.legacy.contacts.ContactLetterExtractor
import app.smallthings.email.legacy.helper.MessageHelper
import app.smallthings.email.legacy.mail.Address
import app.smallthings.email.legacy.provider.AttachmentTempFileProvider
import app.smallthings.email.legacy.ui.helper.RelativeDateTimeFormatter
import app.smallthings.email.legacy.ui.messagelist.MessageListRowSettings
import app.smallthings.email.legacy.ui.messagelist.item.inboxRowFlags
import app.smallthings.email.legacy.ui.messagelist.item.inboxRowProjection
import java.io.File
import java.io.IOException
import java.lang.ref.WeakReference
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.nio.file.attribute.BasicFileAttributes
import java.text.DateFormat
import java.util.Calendar
import java.util.Date
import java.util.TreeMap
import kotlin.coroutines.coroutineContext
import kotlin.math.roundToInt
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import org.smallthingz.ui.MailFormGroup
import org.smallthingz.ui.NativeSettingsLabel
import org.smallthingz.ui.SettingsActionRow
import org.smallthingz.ui.SettingsIntegerSlider

internal enum class StorageCategory {
    APP_CODE, MAIL_DATABASES, ATTACHMENTS, OFFLINE_MESSAGES, REMOTE_IMAGES, OTHER_CACHE, OTHER_DATA, RENDERED_MESSAGES,
}

internal val visibleStorageCategories = StorageCategory.entries.filter { it != StorageCategory.APP_CODE }

internal data class StorageOverview(
    val totalBytes: Long?,
    val estimated: Boolean,
    val categories: Map<StorageCategory, Long?>,
    val cacheBytes: Long? = null,
    val eligibleBytes: Map<StorageCategory, Long?> = emptyMap(),
    val appBytes: Long? = null,
    val dataBytes: Long? = null,
    val breakdownMatchesTotal: Boolean = false,
    val unattributedBytes: Long? = null,
    val otherVolumesBytes: Long? = null,
    val installVolume: PackageBytes? = null,
    val installVolumeTotalBytes: Long? = null,
    val nonCacheDataBytes: Long? = null,
)

internal data class StorageItem(
    val id: String,
    val label: String,
    val detail: String?,
    val bytes: Long?,
    val removable: Boolean,
    val browsable: Boolean = false,
)

internal data class StoragePage(val items: List<StorageItem>, val next: String?)

internal interface LocalStorageManager {
    suspend fun overview(): StorageOverview
    fun overviewUpdates(): Flow<StorageOverview> = flow { emit(overview()) }
    fun cachedOverview(): StorageUsageReport? = null
    suspend fun readApprovedOverview(accounts: Set<String>): StorageOverview
    suspend fun list(category: StorageCategory, after: String? = null): StoragePage
    suspend fun listGroup(category: StorageCategory, id: String, after: String? = null): StoragePage = StoragePage(emptyList(), null)
    suspend fun remove(category: StorageCategory, id: String): Boolean
}

internal data class MailQuotaPlan(val eligibleBytes: Long, val candidates: List<StorageItem>)

internal interface MailPartQuotaStore {
    suspend fun plan(category: StorageCategory, limit: Int = 32, targetBytes: Long = 0L): MailQuotaPlan
    suspend fun remove(category: StorageCategory, id: String, stillAllowed: () -> Boolean = { true }): Boolean
}

/** Shows one fictional, already-read conversation without accessing the account or contact stores. */
class MessageListPreviewPreference(context: Context, attrs: AttributeSet) : Preference(context, attrs) {
    private var sample: MessageListSample? = null
    private val address = Address("garden@example.invalid", context.getString(R.string.settings_sample_sender))
    private val letters = ContactLetterExtractor()
    private val receivedAt = Calendar.getInstance().apply {
        clear()
        set(2025, Calendar.MAY, 16, 10, 30)
    }.timeInMillis
    // Both preview screens show the same Friday message as seen the following day.
    private val formatter = RelativeDateTimeFormatter(context, object : Clock {
        override fun now() = Instant.fromEpochMilliseconds(receivedAt) + 1.days
    })

    init {
        layoutResource = R.layout.preference_reverb
        isPersistent = false
        isSelectable = false
    }

    internal fun update(display: DisplaySettings, fonts: FontSizes) {
        val grouped = display.inboxSettings.isThreadedViewEnabled
        val options = MessageListRowSettings(fonts, showAccountIndicator = false).apply { update(display) }
            .forGrouping(grouped)
        val names = display.visualSettings.messageListSettings
        val sender = MessageHelper.toFriendly(address, names.isShowCorrespondentNames, contactRepository = null)
        val color = ContactLetterBitmapCreator(letters, context).calcUnknownContactColor(address)
        val next = MessageListSample(
            options, sender, Avatar.Monogram(letters.extractContactLetter(address)), color,
            formatter.formatDate(receivedAt, options.dateTimeFormat),
        )
        if (next == sample) return
        sample = next
        notifyChanged()
    }

    override fun onBindViewHolder(holder: PreferenceViewHolder) {
        super.onBindViewHolder(holder)
        holder.isDividerAllowedAbove = false
        holder.isDividerAllowedBelow = false
        holder.itemView.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        val container = holder.findViewById(R.id.reverb_preference_content) as FrameLayout
        val content = container.getChildAt(0) as? MessageListSampleView ?: MessageListSampleView(context).also {
            container.removeAllViews()
            container.addView(it, FrameLayout.LayoutParams(-1, -2))
        }
        sample?.let(content::bind)
    }
}

private data class MessageListSample(
    val options: MessageListPreferences, val sender: CharSequence, val avatar: Avatar.Monogram, val color: Int, val date: String,
)

private class MessageListSampleView(context: Context) : LinearLayout(context) {
    private var row: NativeMessageItemView? = null
    private val projection = inboxRowProjection()
    private val subject = context.getString(R.string.settings_sample_subject)
    private val excerpt = context.getString(R.string.settings_sample_excerpt)
    private val label = context.getString(R.string.settings_message_list_sample)

    init {
        isScreenReaderFocusable = true
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        descendantFocusability = FOCUS_BLOCK_DESCENDANTS
        orientation = VERTICAL
        addView(ReverbSectionTitle(context, label).apply {
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }, LayoutParams(-1, -2))
    }

    // The pictured star and avatar document the inbox appearance. Gestures belong to the settings list.
    override fun onInterceptTouchEvent(event: MotionEvent): Boolean = true

    fun bind(sample: MessageListSample) {
        setPaddingRelative(0, 0, 0, (8 * resources.displayMetrics.density).roundToInt())
        val options = sample.options
        val threadCount = 3
        val flags = options.inboxRowFlags(isRead = true, subject = subject, preview = excerpt)
        val state = MessageItemUi(
            sender = sample.sender, avatar = sample.avatar, contactColor = sample.color,
            subject = subject, excerpt = excerpt, formattedReceivedAt = sample.date,
            threadCount = threadCount,
        )
        val colors = context.nativeSemanticPalette()
        val plan = projection.project(flags, threadCount, options.excerptLines)
        val displayed = row?.apply {
            bindProjected(state, options, null, colors, plan)
        } ?: NativeMessageItemView(context, state, options, null, {}, {}, {}, {},
            initialColors = colors, initialPlan = plan, projection = projection,
        ).also {
            it.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            addView(it, LayoutParams(-1, -2))
            row = it
        }
        val first = if (displayed.senderFirst) sample.sender else subject
        val second = if (displayed.senderFirst) subject else sample.sender
        val messageCount = if (displayed.showCount) {
            resources.getQuantityString(R.plurals.account_setup_options_email_display_count_messages, threadCount, threadCount)
        } else null
        contentDescription = listOfNotNull(label, first, messageCount, second, sample.date, excerpt.takeIf { displayed.appendExcerpt })
            .joinToString("\n")
    }
}

/** Mail owns the stored enum, translated entries, validation and accepted writes. */
class PortableChoicePreference @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : ReverbDropdownPreference(context, attrs) {
    private var bound: WeakReference<ReverbPreferenceContent>? = null
    internal var ownsRoute: () -> Boolean = { true }

    override fun onBindViewHolder(holder: PreferenceViewHolder) {
        val container = holder.findViewById(R.id.reverb_preference_content) as FrameLayout
        // Standalone preference adapters have no screen-level dropdown group.
        if (holder.reverbDropdownOwner() == null) {
            val owner = ReverbDropdownOwner(holder.itemView) {
                (container.getChildAt(0) as? ReverbPreferenceContent)?.allowsPortableInput() == true
            }
            bindReverbDropdownOwner(holder, owner, PreferenceRowBindings(holderOwned = true))
        }
        super.onBindViewHolder(holder)
        val row = container.getChildAt(0) as ReverbPreferenceContent
        currentRow?.takeUnless { it === row }?.retireDropdownForExit()
        bound = WeakReference(row)
    }

    private val currentRow: ReverbPreferenceContent?
        get() = bound?.get()?.takeIf { it.isBoundTo(this) }

    internal val isExpanded: Boolean get() = currentRow?.isDropdownExpanded == true

    override fun onClick() {
        currentRow?.takeIf { it.allowsPortableInput() }?.openDropdown()
    }

    internal fun bindEdges(first: Boolean, last: Boolean) {
        currentRow?.bindEdges(first, last)
    }
}

/** One-level detail for files with an established Mail owner. Input cursors are compared, never resolved as paths. */
internal class ProtectedStorageFiles(
    private val cache: File,
    private val data: File,
    private val resolveString: (Int) -> String,
) {
    private data class Source(val key: String, val directory: File, val labelRes: (String) -> Int?)

    suspend fun page(category: StorageCategory, group: String, after: String?): StoragePage {
        require(after == null || after.length <= 240)
        val sources = when {
            category == StorageCategory.OTHER_CACHE && group == CACHE -> listOf(
                Source("cache", cache) { name ->
                    when {
                        EXPORTED.matches(name) -> R.string.storage_files_attachment_preview
                        TEMP_ATTACHMENT.matches(name) -> R.string.storage_files_attachment_in_progress
                        TEMP_BODY.matches(name) -> R.string.storage_files_temporary_body
                        else -> null
                    }
                },
                Source("preview", AttachmentTempFileProvider.existingCacheDirectory(cache)) { name ->
                    if (PREVIEW.matches(name)) R.string.storage_files_viewer_copy else null
                },
                Source("camera", File(cache, "captureImage")) { name -> if (CAMERA.matches(name)) R.string.storage_files_camera_image else null },
            )
            category == StorageCategory.OTHER_DATA && group == DATA -> listOf(
                Source("data", data) { name -> if (name == "email-sync-debug.txt") R.string.storage_files_sync_debug else null },
                Source("avatar", File(data, "account_avatars")) { name -> if (AVATAR.matches(name)) R.string.storage_files_account_image else null },
            )
            else -> throw IllegalArgumentException("Unknown storage group")
        }
        if (Files.isSymbolicLink(cache.toPath()) || Files.isSymbolicLink(data.toPath())) throw IOException("Storage unavailable")
        val next = TreeMap<String, StorageItem>()
        for (source in sources) {
            val root = source.directory.toPath()
            if (Files.notExists(root, NOFOLLOW_LINKS)) continue
            if (!Files.isDirectory(root, NOFOLLOW_LINKS)) throw IOException("Storage group unavailable")
            Files.newDirectoryStream(root).use { entries ->
                for (path in entries) {
                    coroutineContext.ensureActive()
                    val name = path.fileName.toString()
                    val label = source.labelRes(name) ?: continue
                    val key = "${source.key}/$name"
                    if ((after != null && key <= after) || (next.size == 41 && key >= next.lastKey())) continue
                    val stat = try { Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS) }
                        catch (_: NoSuchFileException) { continue }
                    if (!stat.isRegularFile) continue
                    val date = DateFormat.getDateTimeInstance().format(Date(stat.lastModifiedTime().toMillis()))
                    val expiredId = if (source.key == "preview" && name.endsWith(".pending")) {
                        AttachmentTempFileProvider.expiredCopyId(cache, name, stat)
                    } else null
                    val title = if (expiredId != null) R.string.storage_files_expired_copy else label
                    next[key] = StorageItem(expiredId ?: key, resolveString(title), "$name · $date", stat.size(), expiredId != null)
                    if (next.size > 41) next.pollLastEntry()
                }
            }
        }
        val rows = next.values.take(40)
        return StoragePage(rows, if (next.size > 40) next.keys.elementAt(39) else null)
    }

    companion object {
        const val CACHE = "owned-cache-files"
        const val DATA = "owned-data-files"
        private val EXPORTED = Regex("attachment_[0-9a-f]{64}_[0-9a-f]{64}")
        private val TEMP_ATTACHMENT = Regex("attachment-?[0-9]+[.](?:partial|tmp)")
        private val PREVIEW = Regex("(?:attachment--?[0-9]+[.]pending|complete-attachment--?[0-9]+)")
        private val TEMP_BODY = Regex("body-?[0-9]+[.]tmp")
        private val CAMERA = Regex("IMG_[0-9]+[.]jpg")
        private val AVATAR = Regex("[0-9A-Fa-f-]{36}(?:-[0-9A-Fa-f-]{36})?[.](?:jpg|png)")
    }
}

class ReverbPreferenceCategory @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null,
    defStyleAttr: Int = androidx.preference.R.attr.preferenceCategoryStyle, defStyleRes: Int = 0,
) : PreferenceCategory(context, attrs, defStyleAttr, defStyleRes) {
    init { layoutResource = R.layout.preference_reverb }
    override fun onBindViewHolder(holder: PreferenceViewHolder) {
        super.onBindViewHolder(holder)
        holder.isDividerAllowedAbove = false
        holder.isDividerAllowedBelow = false
        holder.itemView.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        val container = holder.findViewById(R.id.reverb_preference_content) as FrameLayout
        val value = title?.toString().orEmpty()
        val content = container.getChildAt(0) as? ReverbSectionTitle
        if (content == null) {
            container.removeAllViews()
            container.addView(ReverbSectionTitle(container.context, value), FrameLayout.LayoutParams(-1, -2))
        } else {
            content.bind(value)
        }
    }
}

internal class ReverbSectionTitle(context: Context, title: String, labelId: Int = View.NO_ID) : FrameLayout(context) {
    private val label = NativeSettingsLabel(context, NativeSettingsLabel.Role.SECTION_TITLE,
        androidx.appcompat.R.attr.isLightTheme).apply { id = labelId }
    private var configuration: Configuration? = null
    private var dark = false
    private var refreshOnAttach = false

    init {
        addView(label, LayoutParams(-1, -2))
        ViewCompat.setAccessibilityHeading(label, true)
        label.setLabel(title)
        bindAppearance()
    }

    fun bind(value: String) {
        label.setLabel(value)
        bindAppearance()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (refreshOnAttach) {
            refreshOnAttach = false
            bindAppearance()
        }
    }

    override fun onDetachedFromWindow() {
        refreshOnAttach = true
        super.onDetachedFromWindow()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        bindAppearance()
    }

    private fun bindAppearance() {
        val next = resources.configuration
        val nextDark = context.nativeThemeIsDark()
        if (configuration == next && dark == nextDark) return
        configuration = Configuration(next)
        dark = nextDark
        label.refreshAppearance()
        val density = resources.displayMetrics.density
        val side = (16 * density).roundToInt()
        setPaddingRelative(side, side, side, (8 * density).roundToInt())
    }
}

/** AndroidX owns persistence and keyboard increments. The shared slider owns input and placement. */
class ReverbSeekBarPreference @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null,
    defStyleAttr: Int = androidx.preference.R.attr.seekBarPreferenceStyle, defStyleRes: Int = 0,
) : SeekBarPreference(context, attrs, defStyleAttr, defStyleRes) {
    init { layoutResource = R.layout.preference_reverb }

    override fun onBindViewHolder(holder: PreferenceViewHolder) {
        val container = holder.findViewById(R.id.reverb_preference_content) as FrameLayout
        val content = (container.getChildAt(0) as? ReverbSliderPreferenceView) ?: ReverbSliderPreferenceView(container.context).also {
            container.removeAllViews()
            container.addView(it, FrameLayout.LayoutParams(-1, -2))
        }
        super.onBindViewHolder(holder)
        holder.isDividerAllowedAbove = false
        holder.isDividerAllowedBelow = false
        holder.itemView.isFocusable = false
        holder.itemView.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        content.refreshAppearance()
    }
}

private class ReverbSliderPreferenceView(context: Context) : FrameLayout(context), ReverbPanelContent {
    private val light = AppCompatR.attr.isLightTheme
    private val group = MailFormGroup(context)
    private val row = SettingsActionRow(context, light)
    private val slider = SettingsIntegerSlider(context, light)
    private var first = true
    private var last = true

    init {
        row.bind("", null, null)
        row.titleView.id = android.R.id.title
        row.detailView.id = android.R.id.summary
        val value = NativeSettingsLabel(context, NativeSettingsLabel.Role.ACTION_DETAIL, light).apply {
            id = androidx.preference.R.id.seekbar_value
        }
        row.setAccessory(value, LayoutParams(-2, -2))
        slider.id = androidx.preference.R.id.seekbar
        row.titleView.labelFor = slider.id
        group.addView(row, LinearLayout.LayoutParams(-1, -2))
        group.addView(slider, LinearLayout.LayoutParams(-1, -2))
        addView(group, LayoutParams(-1, -2))
        refreshAppearance()
    }

    override fun bindEdges(first: Boolean, last: Boolean) {
        this.first = first
        this.last = last
        group.setEdges(first, last)
        row.setEdges(first, false)
        bindSpacing()
    }

    private fun bindSpacing() {
        val density = resources.displayMetrics.density
        val side = (16 * density).roundToInt()
        setPaddingRelative(side, 0, side, if (last) (8 * density).roundToInt() else 0)
        val params = slider.layoutParams as LinearLayout.LayoutParams
        if (params.marginStart != side || params.marginEnd != side) {
            params.marginStart = side
            params.marginEnd = side
            slider.layoutParams = params
        }
    }

    fun refreshAppearance() {
        bindEdges(first, last)
        group.bindPalette(context.nativeReaderPalette(), context.nativeThemeIsDark())
        row.refreshMaterial()
        slider.bindAppearance()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        refreshAppearance()
    }
}

/** Keeps the established local search-history keys; never part of account/credential backup. */
internal class SettingsSearchHistory(context: Context) {
    private val preferences = context.getSharedPreferences("preferenceSearch", Context.MODE_PRIVATE)

    private fun snapshot() = Array(preferences.getInt("history_size", 0).coerceIn(0, keys.size)) {
        preferences.getString(keys[it], null)
    }

    fun read(): List<String> = checkNotNull(SettingsSearchNative.historyV1(snapshot(), null)).asList()

    fun remember(query: String) {
        // Don't read or normalize an existing snapshot on an empty commit.
        if (query.isNotEmpty()) SettingsSearchNative.historyV1(snapshot(), query)?.let(::save)
    }

    fun clear() = save(emptyArray())

    private fun save(values: Array<String>) {
        preferences.edit().apply {
            putInt("history_size", values.size)
            keys.forEachIndexed { index, key ->
                val value = values.getOrNull(index)
                if (value == null) remove(key) else putString(key, value)
            }
        }.apply()
    }

    private companion object {
        val keys = Array(5) { "history_$it" }
    }
}
