package app.smallthings.email.legacy.ui.settings.general

import android.app.Application
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.BackEventCompat
import androidx.core.view.descendants
import androidx.core.graphics.ColorUtils
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.PreferenceViewHolder
import androidx.preference.PreferenceGroup.PreferencePositionCallback
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.test.core.app.ApplicationProvider
import app.smallthings.email.android.R
import app.smallthings.email.core.featureflag.FeatureFlagProvider
import app.smallthings.email.core.featureflag.FeatureFlagResult
import app.smallthings.email.core.ui.theme.manager.ThemeManager
import app.smallthings.email.core.ui.theme.api.nativeSemanticPalette
import app.smallthings.email.legacy.LegacyUiRobolectricTest
import app.smallthings.email.legacy.ReaderTestApp
import app.smallthings.email.legacy.ui.base.toolbar.NativeMailToolbar
import app.smallthings.email.legacy.controller.push.PushController
import java.io.File
import java.io.IOException
import java.time.Duration
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.flow
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isNotNull
import assertk.assertions.isNull
import assertk.assertions.isSameInstanceAs
import assertk.assertions.isTrue
import org.junit.Test
import org.koin.core.context.loadKoinModules
import org.koin.dsl.module
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowViewRootImpl
import org.robolectric.util.ReflectionHelpers
import android.app.Dialog
import org.smallthingz.ui.NativeChoiceField
import android.widget.Button
import org.smallthingz.ui.SettingsActionRow
import org.smallthingz.ui.SettingsToggleRow
import org.smallthingz.ui.ToolbarIconAction
import kotlin.coroutines.Continuation
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine
import kotlin.math.cos
import kotlin.math.sin

@Config(application = ReaderTestApp::class, sdk = [28], qualifiers = "w360dp-h800dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class StorageCategoryScreenTest : LegacyUiRobolectricTest() {
    private val mb = 1_048_576L
    private val owner = object : LocalStorageManager {
        var renderedMiB = 4
        var expiredPreview = false
        var failNextPage = true
        val removed = mutableListOf<String>()
        val rows = mutableListOf(
            StorageItem("first", "Invoice.pdf", "Inbox", 2 * mb, true),
            StorageItem("original", "Draft photo.jpg", "Local original", mb, false),
            StorageItem("second", "Map.pdf", "Inbox", mb, true),
        )
        override suspend fun readApprovedOverview(accounts: Set<String>): StorageOverview = error("Unexpected protocol read in UI test")
        override suspend fun overview(): StorageOverview {
            val sizes = listOf(80, 440, 100 - 2 * removed.size, 0, 60, 4, 52, renderedMiB).map { it * mb }
            return StorageOverview(sizes.drop(1).sum(), false, StorageCategory.entries.zip(sizes).toMap(),
                cacheBytes = 68 * mb, eligibleBytes = mapOf(StorageCategory.ATTACHMENTS to rows.filter { it.removable }.sumOf { it.bytes!! }),
                appBytes = 80 * mb, dataBytes = sizes.sum() - 80 * mb, breakdownMatchesTotal = true)
        }
        override suspend fun list(category: StorageCategory, after: String?): StoragePage {
            if (category == StorageCategory.RENDERED_MESSAGES) return StoragePage(
                if (renderedMiB == 0) emptyList() else listOf(StorageItem("rendered-layouts", "Saved message layouts", null,
                    renderedMiB * mb, removable = true, browsable = true)),
                null,
            )
            if (category == StorageCategory.OTHER_CACHE) return StoragePage(listOf(
                StorageItem(ProtectedStorageFiles.CACHE, "Application cache", null, 8 * mb, removable = false, browsable = true)
            ), null)
            if (category != StorageCategory.ATTACHMENTS) return StoragePage(emptyList(), null)
            if (after != null && failNextPage) {
                failNextPage = false
                throw IOException()
            }
            return if (after == null) StoragePage(rows.take(2), "more".takeIf { rows.size > 2 })
            else StoragePage(rows.drop(2), null)
        }
        override suspend fun listGroup(category: StorageCategory, id: String, after: String?): StoragePage {
            if (category == StorageCategory.RENDERED_MESSAGES && id == "rendered-layouts") {
                val rows = if (renderedMiB == 0) emptyList() else
                    listOf(StorageItem("opaque", "Layout 123456abcdef", null, renderedMiB * mb, removable = true))
                return StoragePage(rows, null)
            }
            require(category == StorageCategory.OTHER_CACHE && id == ProtectedStorageFiles.CACHE)
            val expired = if (expiredPreview) listOf(
                StorageItem("expired", "Expired temporary attachment copy", null, 1024, true),
            ) else emptyList()
            return if (after == null) StoragePage(expired + StorageItem("page1", "Preview cache", null, 3 * mb, false), "next")
            else StoragePage(listOf(StorageItem("page2", "Rendered thumbnail", null, 5 * mb, false)), null)
        }
        override suspend fun remove(category: StorageCategory, id: String): Boolean {
            if (category == StorageCategory.RENDERED_MESSAGES && (id == "rendered-layouts" || id == "opaque") && renderedMiB > 0) {
                renderedMiB = 0
                return true
            }
            if (category == StorageCategory.OTHER_CACHE && id == "expired" && expiredPreview) {
                expiredPreview = false
                removed += id
                return true
            }
            if (category != StorageCategory.ATTACHMENTS || id != "first") return false
            if (!rows.removeAll { it.id == id && it.removable }) return false
            removed += id
            return true
        }
    }

    @Test
    @Config(qualifiers = "en-rUS-ldltr-w360dp-h800dp")
    fun inspectionSelectUsesEnglishAction() = checkInspectionSelect("Select", dark = false)

    @Test
    @Config(qualifiers = "ar-rSA-ldrtl-w320dp-h640dp-night")
    fun inspectionSelectUsesArabicAction() = checkInspectionSelect("حدد", dark = true)

    private fun checkInspectionSelect(expected: String, dark: Boolean) = withScreen(dark = dark) { activity ->
        activity.screen().clickRow("storage_ATTACHMENTS")
        val detail = activity.screen()
        await { detail.findPreference<Preference>("item:first") != null }
        detail.clickRow("item:first")
        val sheet = focusedSheet()
        val actions = sheet.buttons().toList()
        assertThat(actions.map { it.text.toString() })
            .isEqualTo(listOf(activity.getString(android.R.string.cancel), expected))
        assertThat(actions.last().createAccessibilityNodeInfo()?.text?.toString()).isEqualTo(expected)
        sheet.choose(expected)
        await { detail.pref("storage_detail_remove").isVisible }
        assertThat(owner.removed.isEmpty()).isTrue()
    }

    @Test
    fun overviewToSelectionRetryThenConfirmedPartialCleanupRefreshesUsage() = verifyCategoryCleanup(arabic = false)

    @Test
    @Config(qualifiers = "ar-rSA-ldrtl-w360dp-h800dp")
    fun arabicStorageCategoryShowsUsageRetryAndPartialRemovalInTheActiveLocale() = verifyCategoryCleanup(arabic = true)

    private fun verifyCategoryCleanup(arabic: Boolean) = withScreen { activity ->
        val observed = mutableListOf<String>()
        val framePrefix = if (arabic) "ar-" else ""
        val home = activity.screen()
        await { home.findPreference<StorageUsagePreference>("storage_usage")?.usage?.totalBytes == 660 * mb }
        assertThat(home.findPreference<Preference>("storage_APP_CODE")).isNull()
        visibleStorageCategories.forEach { category ->
            val row = checkNotNull(home.findPreference<Preference>("storage_${category.name}"))
            assertThat(row.isSelectable && row.onPreferenceClickListener != null).isTrue()
            assertThat(row.summary.toString().contains(activity.storageSize(listOf(80, 440, 100, 0, 60, 4, 52, 4)[category.ordinal] * mb))).isTrue()
        }
        capture(framePrefix + "light-overview", activity.window.decorView)
        if (arabic) {
            home.clickRow("storage_MAIL_DATABASES")
            val databases = activity.screen()
            val status = databases.pref("storage_detail_status")
            await { status.title == activity.getString(R.string.storage_aggregate_only) }
            observed += databases.pref("storage_detail_usage").title.toString()
            observed += databases.pref("storage_detail_items").title.toString()
            observed += status.title.toString()
            capture("ar-database-category", activity.window.decorView)
            activity.onBackPressedDispatcher.onBackPressed()
        }
        activity.screen().clickRow("storage_ATTACHMENTS")
        val detail = activity.screen() as StorageCategoryFragment
        await { detail.findPreference<Preference>("item:first") != null }
        val notice = detail.pref("storage_detail_policy_info")
        val cap = detail.pref(StorageCategory.ATTACHMENTS.policyKey) as PortableChoicePreference
        assertThat(cap.value).isEqualTo("0")
        assertThat(notice.order < cap.order).isTrue()
        assertThat(detail.showRow("storage_detail_policy_info").titleView.text.toString())
            .isEqualTo(activity.getString(R.string.storage_target_explanation))
        assertThat(notice.summary).isEqualTo(null)
        detail.showRow("item:first")
        capture(framePrefix + "attachment-files", activity.window.decorView)
        detail.showRow("storage_detail_usage")
        capture(framePrefix + "light-attachments", activity.window.decorView)
        detail.clickRow("item:original")
        val inspect = focusedSheet()
        assertThat(inspect.buttons().any { it.text == activity.getString(R.string.storage_select_item) }).isFalse()
        inspect.choose(activity.getString(android.R.string.ok))
        detail.clickRow("item:first")
        focusedSheet().choose(activity.getString(R.string.storage_select_item))
        await { detail.pref("storage_detail_remove").isVisible }
        detail.clickRow("storage_detail_page")
        await { detail.pref("storage_detail_page").title == activity.getString(R.string.storage_retry) }
        if (arabic) {
            observed += detail.pref("storage_detail_status").title.toString()
            observed += detail.pref("storage_detail_page").title.toString()
        }
        detail.showRow("storage_detail_page")
        capture(framePrefix + "page-retry", activity.window.decorView)
        detail.clickRow("storage_detail_page")
        await { detail.findPreference<Preference>("item:second") != null }
        detail.pref("item:second").performClick()
        val twoCopies = activity.resources.getQuantityString(R.plurals.storage_remove_count, 2, 2)
        await { detail.pref("storage_detail_remove").title.toString() == twoCopies }
        if (arabic) observed += twoCopies
        detail.showRow("storage_detail_remove")
        capture(framePrefix + "selected-local-copies", activity.window.decorView)
        detail.clickRow("storage_detail_remove")
        val cancelled = focusedSheet()
        val modalDecor = requireNotNull(cancelled.window).decorView
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(420))
        await {
            cancelled.buttons().all { button ->
                val visible = Rect()
                button.isShown && button.getGlobalVisibleRect(visible) &&
                    visible.height() == button.height && visible.width() == button.width
            }
        }
        capture(framePrefix + "confirm-copy-removal", modalDecor)
        cancelled.choose(activity.getString(android.R.string.cancel))
        assertThat(owner.removed.isEmpty()).isTrue()
        detail.clickRow("storage_detail_remove")
        focusedSheet().choose(activity.getString(R.string.storage_remove))
        await { detail.findPreference<Preference>("item:first") == null && detail.pref("storage_detail_feedback").isVisible }
        assertThat(owner.removed).isEqualTo(listOf("first"))
        val result = detail.pref("storage_detail_feedback").title.toString()
        if (arabic) {
            observed += result
            assertThat(observed).isEqualTo(listOf(
                "المساحة المستخدمة", "العناصر المحلية", "لا تتوفر قائمة بالملفات التي يشملها هذا الإجمالي",
                "تعذّر تحميل العناصر المحلية", "إعادة المحاولة", "إزالة نسختين محليتين",
                "أُزيلت نسخة محلية واحدة · تعذّرت إزالة عنصر واحد",
            ))
            val forms = listOf(0, 1, 2, 3, 11, 100).map { count ->
                activity.resources.getQuantityString(R.plurals.storage_remove_count, count, count)
            }
            assertThat(forms).isEqualTo(listOf(
                "لا توجد نسخ محلية لإزالتها", "إزالة نسخة محلية واحدة", "إزالة نسختين محليتين",
                "إزالة ٣ نسخ محلية", "إزالة ١١ نسخة محلية", "إزالة ١٠٠ نسخة محلية",
            ))
        } else {
            assertThat(result.contains("Removed 1") && result.contains("1 item could not")).isTrue()
        }
        assertThat(detail.findPreference<Preference>("item:original")).isNotNull()
        activity.onBackPressedDispatcher.onBackPressed()
        val again = activity.screen()
        await { again.findPreference<StorageUsagePreference>("storage_usage")?.usage?.totalBytes == 658 * mb }
    }

    @Test
    fun readyFilesCanBeInspectedAndPagedWhileCategoryTotalsArePending() {
        val totals = CompletableDeferred<StorageOverview>()
        var overviewCalls = 0
        val storage = object : LocalStorageManager by owner {
            override fun overviewUpdates() = flow { emit(owner.overview()) }
            override suspend fun overview(): StorageOverview {
                overviewCalls++
                return when (overviewCalls) {
                    1 -> totals.await()
                    2 -> throw IOException("Synthetic measurement still unavailable")
                    else -> StorageOverview(null, true, mapOf(StorageCategory.ATTACHMENTS to null))
                }
            }
        }
        withScreen(storage = storage) { activity ->
            activity.screen().clickRow("storage_ATTACHMENTS")
            val detail = activity.screen()
            await { detail.findPreference<Preference>("item:first") != null }
            val usage = detail.pref("storage_detail_usage")
            assertThat(usage.summary).isEqualTo(activity.getString(R.string.email_storage_calculating))
            detail.pref("item:original").performClick()
            val inspection = focusedSheet()
            assertThat(inspection.buttons().any { it.text == activity.getString(R.string.storage_select_item) }).isFalse()
            inspection.choose(activity.getString(android.R.string.ok))

            totals.completeExceptionally(IOException("Synthetic measurement unavailable"))
            val usageError = activity.getString(R.string.storage_usage_error)
            await { usage.summary.toString().contains(usageError) }
            detail.pref("storage_detail_refresh").performClick()
            await { overviewCalls == 2 && usage.summary.toString().contains(usageError) }
            val paging = detail.pref("storage_detail_page")
            assertThat(paging.isVisible).isTrue()
            assertThat(paging.title).isEqualTo(activity.getString(R.string.storage_more))
            paging.performClick()
            await { paging.title == activity.getString(R.string.storage_retry) }
            paging.performClick()
            await { detail.findPreference<Preference>("item:second") != null }
            assertThat(overviewCalls).isEqualTo(2)
            assertThat(usage.summary.toString().contains(usageError)).isTrue()

            detail.pref("storage_detail_refresh").performClick()
            await { usage.summary == activity.getString(R.string.email_storage_unavailable) }
            assertThat(overviewCalls).isEqualTo(3)
            assertThat(detail.findPreference<Preference>("item:second")).isNotNull()
        }
    }

    @Test
    fun replacedCategoryReadsCannotPublishAfterTheNewPageAndTotals() {
        var oldUsage: Continuation<StorageOverview>? = null
        var oldPage: Continuation<StoragePage>? = null
        val newPage = CompletableDeferred<StoragePage>()
        val category = StorageCategory.ATTACHMENTS
        val storage = object : LocalStorageManager by owner {
            override fun overviewUpdates() = flow { emit(owner.overview()) }
            override suspend fun overview(): StorageOverview = if (oldUsage == null) {
                suspendCoroutine { oldUsage = it }
            } else StorageOverview(null, true, mapOf(category to 7L))
            override suspend fun list(category: StorageCategory, after: String?): StoragePage = if (oldPage == null) {
                suspendCoroutine { oldPage = it }
            } else newPage.await()
        }
        withScreen(storage = storage) { activity ->
            activity.screen().clickRow("storage_ATTACHMENTS")
            val detail = activity.screen()
            val usage = detail.pref("storage_detail_usage")
            try {
                await { oldUsage != null && oldPage != null }
                detail.pref("storage_detail_refresh").performClick()
                await { usage.summary == activity.storageSize(7L) }
                assertThat(detail.findPreference<Preference>("item:new")).isNull()
                newPage.complete(StoragePage(listOf(StorageItem("new", "Current", null, 7L, false)), null))
                await { detail.findPreference<Preference>("item:new") != null }
            } finally {
                // These owner doubles deliberately return even after their original caller was cancelled.
                oldUsage?.resume(StorageOverview(null, true, mapOf(category to 99L)))
                oldPage?.resume(StoragePage(listOf(StorageItem("stale", "Previous", null, 99L, true)), null))
            }
            shadowOf(Looper.getMainLooper()).idle()
            assertThat(usage.summary).isEqualTo(activity.storageSize(7L))
            assertThat(detail.findPreference<Preference>("item:new")).isNotNull()
            assertThat(detail.findPreference<Preference>("item:stale")).isNull()
        }
    }

    @Test
    @Config(qualifiers = "ar-rSA-ldrtl-w320dp-h640dp-night")
    fun arabicInspectionDistinguishesRemovableAndProtectedItems() = withScreen(dark = true) { activity ->
        activity.screen().clickRow("storage_ATTACHMENTS")
        val detail = activity.screen()
        await { detail.findPreference<Preference>("item:original") != null }
        for ((id, expectedStatus) in listOf("first" to "نسخة محلية قابلة للإزالة", "original" to "عنصر محمي")) {
            val item = owner.rows.single { it.id == id }
            detail.clickRow("item:$id")
            val sheet = focusedSheet()
            val expected = listOf(activity.storageSize(item.bytes), item.detail, expectedStatus).joinToString("\n\n")
            val paragraphs = (requireNotNull(sheet.window).decorView as ViewGroup).descendants
                .filterIsInstance<android.widget.TextView>().filter { it.isShown }.toList()
            assertThat(paragraphs.any { it.text.toString() == item.label }).isTrue()
            val body = paragraphs.single { it.text.toString() == expected }
            assertThat(body.createAccessibilityNodeInfo()?.text?.toString()).isEqualTo(expected)
            sheet.choose(activity.getString(if (item.removable) android.R.string.cancel else android.R.string.ok))
        }
        assertThat(owner.removed.isEmpty()).isTrue()
    }

    @Test
    fun renderedLayoutsCanBeInspectedClearedAndDisabled() = withScreen { activity ->
        activity.screen().clickRow("storage_RENDERED_MESSAGES")
        val detail = activity.screen() as StorageCategoryFragment
        val limit = detail.pref(StorageCategory.RENDERED_MESSAGES.policyKey) as PortableChoicePreference
        assertThat(limit.value).isEqualTo("512")
        await { detail.findPreference<Preference>("item:rendered-layouts") != null }
        detail.clickRow("item:rendered-layouts")
        val group = activity.screen()
        await { group.findPreference<Preference>("item:opaque") != null }
        activity.onBackPressedDispatcher.onBackPressed()
        val reopened = activity.screen()
        val key = "item:rendered-layouts"
        val browse = activity.getString(R.string.storage_cache_group_browse)
        val removable = activity.getString(R.string.storage_item_removable)
        assertThat(reopened.showRow(key).detailView.text.toString().endsWith(browse)).isTrue()
        reopened.clickRow("storage_detail_select")
        val toggle = reopened.findRow<SettingsToggleRow>(key) { true }
        val info = toggle.createAccessibilityNodeInfo()
        assertThat(info.isCheckable).isTrue()
        assertThat(info.isChecked).isFalse()
        assertThat(info.text.toString().contains(removable)).isTrue()
        assertThat(info.text.toString().contains(browse)).isFalse()
        activity.onBackPressedDispatcher.onBackPressed()
        assertThat(activity.screen()).isSameInstanceAs(reopened)
        assertThat(reopened.showRow(key).detailView.text.toString().endsWith(browse)).isTrue()
        assertThat(owner.renderedMiB).isEqualTo(4)
        reopened.clickRow("storage_detail_select")
        assertThat(reopened.findRow<SettingsToggleRow>(key) { true }.performClick()).isTrue()
        await { reopened.pref("storage_detail_remove").isVisible }
        reopened.clickRow("storage_detail_remove")
        focusedSheet().choose(activity.getString(R.string.storage_remove))
        await { owner.renderedMiB == 0 && reopened.findPreference<Preference>("item:rendered-layouts") == null }
        val setting = reopened.pref(StorageCategory.RENDERED_MESSAGES.policyKey) as PortableChoicePreference
        setting.callChangeListener("0")
        await { setting.value == "0" }
    }

    @Test
    fun absentRenderedGroupClearsItsOldSizeAfterRemovalAndMeasurementRetry() {
        var failNextParentRead = false
        val storage = object : LocalStorageManager by owner {
            override suspend fun list(category: StorageCategory, after: String?): StoragePage {
                if (category == StorageCategory.RENDERED_MESSAGES && failNextParentRead) {
                    failNextParentRead = false
                    throw IOException("Synthetic parent read unavailable")
                }
                return owner.list(category, after)
            }
            override suspend fun remove(category: StorageCategory, id: String): Boolean {
                val removed = owner.remove(category, id)
                if (removed) failNextParentRead = true
                return removed
            }
        }
        withScreen(storage = storage) { activity ->
            activity.screen().clickRow("storage_RENDERED_MESSAGES")
            val category = activity.screen()
            category.clickRow("item:rendered-layouts")
            val group = activity.screen()
            val usage = group.pref("storage_detail_usage")
            val originalSize = activity.storageSize(4 * mb)
            await { usage.summary == originalSize }

            group.clickRow("item:opaque")
            focusedSheet().choose(activity.getString(R.string.storage_select_item))
            group.clickRow("storage_detail_remove")
            focusedSheet().choose(activity.getString(R.string.storage_remove))
            val usageError = activity.getString(R.string.storage_usage_error)
            await { group.findPreference<Preference>("item:opaque") == null && usage.summary == "$originalSize\n$usageError" }
            group.clickRow("storage_detail_refresh")
            await { usage.summary == activity.getString(R.string.email_storage_unavailable) }
            assertThat(group.pref("storage_detail_page").isVisible).isFalse()
        }
    }

    @Test
    @Config(sdk = [35])
    fun storageTitlesFollowCommittedBackAcrossGroupCategoryAndOverview() = withScreen { activity ->
        val overview = activity.screen()
        val overviewTitle = overview.preferenceScreen.title.toString()
        overview.clickRow("storage_OTHER_CACHE")
        val category = activity.screen()
        val categoryTitle = activity.getString(StorageCategory.OTHER_CACHE.titleRes)
        category.clickRow("item:${ProtectedStorageFiles.CACHE}")
        val group = activity.screen()
        val dispatcher = activity.onBackPressedDispatcher
        val looper = shadowOf(Looper.getMainLooper())

        fun checkBack(current: PreferenceFragmentCompat, covered: PreferenceFragmentCompat, title: String) {
            val depth = activity.supportFragmentManager.backStackEntryCount
            fun seek() {
                assertThat(activity.title.toString()).isEqualTo(title)
                dispatcher.dispatchOnBackStarted(BackEventCompat(0f, 20f, 0f, BackEventCompat.EDGE_LEFT))
                await { covered.view?.isAttachedToWindow == true }
                dispatcher.dispatchOnBackProgressed(BackEventCompat(0f, 20f, .6f, BackEventCompat.EDGE_LEFT))
                looper.idleFor(Duration.ofMillis(16))
                assertThat(activity.title.toString()).isEqualTo(title)
            }
            seek()
            dispatcher.dispatchOnBackCancelled()
            assertThat(activity.screen()).isSameInstanceAs(current)
            assertThat(activity.supportFragmentManager.backStackEntryCount).isEqualTo(depth)
            seek()
            dispatcher.onBackPressed()
            assertThat(activity.screen()).isSameInstanceAs(covered)
            assertThat(activity.supportFragmentManager.backStackEntryCount).isEqualTo(depth - 1)
        }

        checkBack(group, category, "Application cache")
        checkBack(category, overview, categoryTitle)
        assertThat(activity.title.toString()).isEqualTo(overviewTitle)
    }

    @Test
    fun protectedCacheGroupPagesItsFilesAndBackReturnsToItsCategory() = withScreen { activity ->
        activity.screen().clickRow("storage_OTHER_CACHE")
        val category = activity.screen()
        await { category.findPreference<Preference>("item:${ProtectedStorageFiles.CACHE}") != null }
        category.clickRow("item:${ProtectedStorageFiles.CACHE}")
        val group = activity.screen()
        assertThat(activity.title.toString()).isEqualTo("Application cache")
        await { group.findPreference<Preference>("item:page1") != null }
        assertThat(group.pref(StorageCategory.OTHER_CACHE.policyKey).isVisible).isFalse()
        assertThat(group.pref("storage_detail_remove").isVisible).isFalse()
        group.clickRow("storage_detail_page")
        await { group.findPreference<Preference>("item:page2") != null }
        group.showRow("item:page2")
        capture("protected-cache-files", activity.window.decorView)
        group.clickRow("item:page2")
        focusedSheet().choose(activity.getString(android.R.string.ok))
        activity.onBackPressedDispatcher.onBackPressed()
        assertThat(activity.screen()).isSameInstanceAs(category)
        assertThat(activity.title.toString()).isEqualTo(activity.getString(StorageCategory.OTHER_CACHE.titleRes))
        assertThat(category.pref(StorageCategory.OTHER_CACHE.policyKey).isVisible).isTrue()
        assertThat(owner.removed.isEmpty()).isTrue()
    }

    @Test
    fun explicitlyConfirmedExpiredTemporaryFileRefreshesTheSameCacheGroup() = withScreen { activity ->
        owner.expiredPreview = true
        activity.screen().clickRow("storage_OTHER_CACHE")
        val category = activity.screen()
        await { category.findPreference<Preference>("item:${ProtectedStorageFiles.CACHE}") != null }
        assertThat(category.pref("item:${ProtectedStorageFiles.CACHE}").summary.toString()
            .endsWith(activity.getString(R.string.storage_cache_group_browse))).isTrue()
        category.clickRow("item:${ProtectedStorageFiles.CACHE}")
        val group = activity.screen()
        await { group.findPreference<Preference>("item:expired") != null }
        assertThat(group.pref("storage_detail_description").title).isEqualTo(activity.getString(R.string.storage_cache_group_explanation))
        group.clickRow("item:expired")
        focusedSheet().choose(activity.getString(R.string.storage_select_item))
        await { group.pref("storage_detail_remove").isVisible }
        group.clickRow("storage_detail_remove")
        focusedSheet().choose(activity.getString(android.R.string.cancel))
        assertThat(owner.expiredPreview).isTrue()
        group.clickRow("storage_detail_remove")
        focusedSheet().choose(activity.getString(R.string.storage_remove))
        await { group.findPreference<Preference>("item:expired") == null && group.pref("storage_detail_feedback").isVisible }
        assertThat(owner.removed).isEqualTo(listOf("expired"))
        assertThat(group.findPreference<Preference>("item:page1")).isNotNull()
        activity.onBackPressedDispatcher.onBackPressed()
        assertThat(activity.screen()).isSameInstanceAs(category)
    }

    @Test
    fun chartRoutesOnlyPaintedSlicesAndRowsAlsoOpenZeroByteGroups() = withScreen { activity ->
        val sizes = listOf(80L, 440L, 100L, 0L, 60L, 4L, 52L, 4L)
        fun chart(): StorageChartView {
            val home = activity.screen()
            await { home.findPreference<StorageUsagePreference>("storage_usage")?.usage?.breakdownMatchesTotal == true }
            home.showHeadline()
            return (home.requireView() as ViewGroup).descendants.filterIsInstance<StorageChartView>().single()
        }
        chart().let { tap(it, it.width * .5f, it.height * .5f) }
        assertThat(activity.screen() is GeneralSettingsFragment).isTrue()
        var end = 0L
        visibleStorageCategories.forEach { category ->
            val size = sizes[category.ordinal]
            if (category == StorageCategory.OTHER_CACHE) {
                val row = activity.screen().showRow("storage_${category.name}")
                val inactive = activity.getString(R.string.storage_preview_target_at, activity.limitLabel(0))
                assertThat(row.detailView.text.toString().contains(inactive)).isFalse()
            }
            if (size == 0L) {
                val row = activity.screen().showRow("storage_${category.name}")
                assertThat(row.findViewWithTag<View>("storageCategoryMarker")?.isShown == true).isFalse()
                assertThat(row.detailView.text.toString()).isEqualTo(activity.storageSize(0L))
                assertThat(row.performClick()).isTrue()
            } else {
                val chart = chart()
                val angle = 2 * Math.PI * (end + size * .5) / sizes.drop(1).sum() - Math.PI / 2
                val radius = minOf(chart.width, chart.height) * .405
                tap(chart, (chart.width * .5 + radius * cos(angle)).toFloat(),
                    (chart.height * .5 + radius * sin(angle)).toFloat())
            }
            val detail = activity.screen()
            assertThat(detail is StorageCategoryFragment).isTrue()
            assertThat(activity.title.toString()).isEqualTo(activity.getString(category.titleRes))
            assertThat(detail.pref(category.policyKey).title).isEqualTo(activity.getString(category.policyLabel))
            await { detail.pref("storage_detail_usage").summary.toString().contains(activity.storageSize(size * mb)) }
            activity.onBackPressedDispatcher.onBackPressed()
            end += size
        }
    }

    @Test
    fun newClassificationDuringPressRequiresAnotherTap() = withScreen { activity ->
        val home = activity.screen()
        val preference = requireNotNull(home.findPreference<StorageUsagePreference>("storage_usage"))
        await { preference.usage?.categorySlices() != null }
        home.showHeadline()
        val positions = home.listView.adapter as PreferencePositionCallback
        val holder = home.listView.findViewHolderForAdapterPosition(positions.getPreferenceAdapterPosition("storage_usage"))
            as PreferenceViewHolder
        val chart = (holder.itemView as ViewGroup).descendants.filterIsInstance<StorageChartView>().single()
        val x = chart.width * .5f
        val y = chart.height * .5f - (chart.height - chart.paddingTop - chart.paddingBottom) * .405f
        val downTime = SystemClock.uptimeMillis()
        fun deliver(action: Int) {
            val event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, x, y, 0)
            try { chart.dispatchTouchEvent(event) } finally { event.recycle() }
        }
        deliver(MotionEvent.ACTION_DOWN)
        preference.usage = syntheticOverview(260, 160, 10)
        preference.onBindViewHolder(holder)
        deliver(MotionEvent.ACTION_UP)
        assertThat(activity.screen()).isSameInstanceAs(home)

        home.showHeadline()
        val rebound = (home.requireView() as ViewGroup).descendants.filterIsInstance<StorageChartView>().single()
        tap(rebound, x, y)
        assertThat(activity.screen() is StorageCategoryFragment).isTrue()
        assertThat(activity.title.toString()).isEqualTo(activity.getString(StorageCategory.MAIL_DATABASES.titleRes))
    }

    @Test
    fun aReboundChartCannotOpenTheNewCategoryBeforePaintingIt() = withScreen { activity ->
        val home = activity.screen()
        val pref = requireNotNull(home.findPreference<StorageUsagePreference>("storage_usage"))
        await { pref.usage?.categorySlices() != null }
        home.showHeadline()
        val positions = home.listView.adapter as PreferencePositionCallback
        val holder = home.listView.findViewHolderForAdapterPosition(positions.getPreferenceAdapterPosition("storage_usage"))
            as PreferenceViewHolder
        val chart = (holder.itemView as ViewGroup).descendants.filterIsInstance<StorageChartView>().single()
        fun show(database: Long, attachments: Long) {
            pref.usage = syntheticOverview(database, attachments, 0)
            pref.onBindViewHolder(holder)
        }
        show(100, 0)
        drawChart(chart)
        val old = requireNotNull(chart.drawnFrame)
        val x = old.cx + (old.outer + old.inner) / 2
        val y = old.cy
        show(0, 100) // The same pixel now denotes Attachments instead of Mail databases.
        assertThat(chart.drawnFrame).isSameInstanceAs(old)
        assertThat(requireNotNull(pref.presentation?.frame).revision).isNotEqualTo(old.revision)
        tap(chart, x, y, paint = false)
        assertThat(activity.screen()).isSameInstanceAs(home)
        tap(chart, x, y)
        assertThat(activity.screen() is StorageCategoryFragment).isTrue()
        assertThat(activity.title.toString()).isEqualTo(activity.getString(StorageCategory.ATTACHMENTS.titleRes))
    }

    @Test
    fun unavailableSceneHidesOtherRowsAfterHolderBindAndRejectsAnOldClickImmediately() = withScreen { activity ->
        val home = activity.screen()
        val preference = requireNotNull(home.findPreference<StorageUsagePreference>("storage_usage"))
        await { preference.usage?.categorySlices() != null && preference.presentation?.frame != null }
        val headline = home.showHeadline()
        val positions = home.listView.adapter as PreferencePositionCallback
        val holder = home.listView.findViewHolderForAdapterPosition(positions.getPreferenceAdapterPosition("storage_usage"))
            as PreferenceViewHolder
        val chart = (holder.itemView as ViewGroup).descendants.filterIsInstance<StorageChartView>().single()
        val row = home.pref("storage_MAIL_DATABASES")
        val click = requireNotNull(row.onPreferenceClickListener)
        drawChart(chart)
        check(chart.drawnFrame != null)

        requireNotNull(preference.presentation).close()
        preference.onBindViewHolder(holder)
        assertThat(row.isVisible).isTrue() // The synchronous holder bind cannot change another adapter row.
        assertThat(click.onPreferenceClick(row)).isFalse()
        assertThat(activity.screen()).isSameInstanceAs(home)
        assertThat(chart.drawnFrame).isNull()
        assertThat(chart.visibility).isEqualTo(View.GONE)
        assertThat(headline.titleView.text.toString()).isEqualTo(activity.storageSize(null))
        await {
            !row.isVisible && !row.isSelectable &&
                home.pref("refresh_storage_usage").summary.toString().startsWith(activity.storageSize(null))
        }
    }

    @Test
    fun eightHundredMiBIsVisibleBeforeClassificationAndItsRingOpensTheMatchingCategory() = verifyEightHundredMiB(rtl = false)

    @Test
    @Config(qualifiers = "ar-rSA-ldrtl-w320dp-h640dp-night")
    fun eightHundredMiBRendersInRtlAtDoubleTextSize() = verifyEightHundredMiB(rtl = true)

    private fun verifyEightHundredMiB(rtl: Boolean) {
        val platform = PackageBytes(code = 20 * mb, data = 800 * mb, cache = 150 * mb)
        val files = visibleStorageCategories.associateWith {
            when (it) {
                StorageCategory.MAIL_DATABASES -> 300 * mb
                StorageCategory.ATTACHMENTS -> 100 * mb
                StorageCategory.REMOTE_IMAGES -> 25 * mb
                else -> 0L
            }
        }
        val first = settingsStorageOverview(platform)
        val classified = settingsStorageOverview(platform, files)
        val complete = CompletableDeferred<Unit>()
        val staged = object : LocalStorageManager by owner {
            override suspend fun overview() = classified
            override fun overviewUpdates() = flow {
                emit(first)
                complete.await()
                emit(classified)
            }
        }
        withScreen(dark = rtl, storage = staged) { activity ->
            val home = activity.screen()
            val suffix = if (rtl) "-rtl-2x" else ""
            if (rtl) {
                assertThat(home.listView.layoutDirection).isEqualTo(View.LAYOUT_DIRECTION_RTL)
                assertThat(activity.resources.configuration.fontScale).isEqualTo(2f)
            }
            val colors = activity.nativeSemanticPalette()
            val palette = StorageOverviewPresentation().use { model ->
                check(model.sync(activity))
                check(model.scene.summary[0] == org.smallthingz.ui.NativeStorageOverview.TITLE_LOADING)
                check(model.scene.summary[1] and org.smallthingz.ui.NativeStorageOverview.REFRESH_CALCULATING != 0)
                model.update(settingsStorageOverview(platform, visibleStorageCategories.associateWith { mb }),
                    calculating = false, refreshFailed = false) { null }
                check(model.sync(activity))
                List(8) { slot -> model.scene.rows[slot * 2 + 1] }
            }
            val backdrops = listOf(colors.background, colors.surfaceContainerHigh).map { ColorUtils.setAlphaComponent(it, 255) }
            assertThat(palette.distinct().size).isEqualTo(8)
            assertThat(palette.all { ink -> backdrops.all { ColorUtils.calculateContrast(ink, it) >= 3 } }).isTrue()
            val labs = palette.map { DoubleArray(3).also { lab -> ColorUtils.colorToLAB(it, lab) } }
            assertThat(labs.indices.all { a ->
                (a + 1 until labs.size).all { b -> ColorUtils.distanceEuclidean(labs[a], labs[b]) >= 24 }
            }).isTrue()
            val overview = checkNotNull(home.findPreference<StorageUsagePreference>("storage_usage"))
            fun verifyHeadline() {
                val row = home.showHeadline()
                val expected = activity.getString(R.string.storage_data_and_cache, activity.storageSize(800 * mb))
                val labels = activity.getString(R.string.storage_android_data_breakdown,
                    activity.storageSize(650 * mb), activity.storageSize(150 * mb))
                assertThat(row.titleView.text.toString()).isEqualTo(expected)
                assertThat(row.titleView.createAccessibilityNodeInfo().text.toString()).isEqualTo(expected)
                val packageTotal = activity.getString(R.string.storage_android_package_total,
                    activity.storageSize(820 * mb), activity.storageSize(20 * mb))
                assertThat(row.detailView.createAccessibilityNodeInfo().text.toString().startsWith("$labels\n$packageTotal")).isTrue()
            }
            fun chart() = (home.requireView() as ViewGroup).descendants.filterIsInstance<StorageChartView>().single()

            await { overview.usage == first }
            val model = requireNotNull(overview.presentation)
            await { model.frame != null && model.scene.totals[0] == 800 * mb }
            check(model.scene.summary[0] == org.smallthingz.ui.NativeStorageOverview.TITLE_DATA)
            check(model.scene.rows[14] == 0)
            check(model.scene.totals[1] == 650 * mb && model.scene.totals[3] == 820 * mb)
            verifyHeadline()
            val firstChart = chart()
            assertThat(firstChart.visibility).isEqualTo(View.VISIBLE)
            assertThat(firstChart.parent is android.widget.LinearLayout).isTrue()
            val initialHeight = firstChart.height
            fun chartBounds() = Rect().also { bounds -> check(chart().getGlobalVisibleRect(bounds)) }
            val partialChartBounds = chartBounds()
            val partialText = activity.getString(R.string.storage_partial_breakdown)
            fun headlineDetail() = home.showHeadline().detailView.createAccessibilityNodeInfo().text.toString()
            assertThat(headlineDetail().contains(partialText)).isTrue()
            assertThat(home.findPreference<Preference>("storage_APP_CODE")).isNull()
            assertThat(home.pref("storage_unassigned").isVisible).isFalse()
            assertThat(visibleStorageCategories.none {
                home.pref("storage_${it.name}").summary.toString().contains(activity.getString(R.string.email_storage_calculating))
            }).isTrue()
            val decor = activity.window.decorView
            val frameName = "800-mib-partial-overview$suffix"
            capture(frameName, decor) { frame ->
                val chartPosition = IntArray(2).also(firstChart::getLocationInWindow)
                val decorPosition = IntArray(2).also(decor::getLocationInWindow)
                val cx = chartPosition[0] - decorPosition[0] + firstChart.width / 2
                val cy = chartPosition[1] - decorPosition[1] + firstChart.height / 2
                val radius = ((firstChart.height - firstChart.paddingTop - firstChart.paddingBottom) * .405).toInt()
                val contrasts = (-2..2).map { dx ->
                    ColorUtils.calculateContrast(frame.getPixel(cx + dx, cy - radius), frame.getPixel(cx + dx, cy))
                }
                val median = contrasts.sorted()[2]
                println("$frameName neutral track contrast $median, samples $contrasts at ($cx, $cy), radius $radius")
                org.junit.Assert.assertTrue("$frameName neutral track contrast $median", median >= 3.0)
            }

            complete.complete(Unit)
            await { overview.usage == classified && home.pref("storage_unassigned").isVisible }
            verifyHeadline()
            assertThat(chart().height).isEqualTo(initialHeight)
            assertThat(chartBounds()).isEqualTo(partialChartBounds)
            assertThat(headlineDetail().contains(partialText)).isFalse()
            assertThat(classified.categorySlices()?.sum()).isEqualTo(800 * mb)
            assertThat(home.pref("storage_unassigned").summary.toString().startsWith(activity.storageSize(375 * mb))).isTrue()
            assertThat(home.pref("storage_unassigned").isSelectable).isFalse()
            capture("800-mib-classified-overview$suffix", activity.window.decorView)

            check(model.scene.rows[15] == palette[7] && model.scene.rows[5] == 0)
            check(model.select(2) == StorageCategory.OFFLINE_MESSAGES && model.select(7) == null)
            check(model.frame != null)
            val renderedChart = chart()
            val angle = 2 * Math.PI * 150 / 800 - Math.PI / 2
            val radius = minOf(renderedChart.width - renderedChart.paddingLeft - renderedChart.paddingRight,
                renderedChart.height - renderedChart.paddingTop - renderedChart.paddingBottom) * .405
            tap(renderedChart, (renderedChart.width * .5 + radius * cos(angle)).toFloat(),
                (renderedChart.height * .5 + radius * sin(angle)).toFloat())
            val detail = activity.screen()
            assertThat(detail is StorageCategoryFragment).isTrue()
            assertThat(activity.title.toString()).isEqualTo(activity.getString(StorageCategory.MAIL_DATABASES.titleRes))
        }
    }

    private fun drawChart(chart: StorageChartView) {
        val bitmap = Bitmap.createBitmap(chart.width, chart.height, Bitmap.Config.ARGB_8888)
        try { chart.draw(Canvas(bitmap)) } finally { bitmap.recycle() }
    }

    private fun tap(view: View, x: Float, y: Float, paint: Boolean = true) {
        if (paint && view is StorageChartView) drawChart(view)
        val time = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(time, time + action, action, x, y, 0)
            try { view.dispatchTouchEvent(event) } finally { event.recycle() }
        }
    }

    @Test
    @Config(qualifiers = "en-rUS-w320dp-h640dp-night")
    fun narrowEnglishToolbarShowsCompleteStorageCategory() =
        checkCategoryHeading(StorageCategory.ATTACHMENTS, View.LAYOUT_DIRECTION_LTR, large = true)

    @Test
    @Config(qualifiers = "ar-rSA-ldrtl-w320dp-h640dp-night")
    fun narrowArabicToolbarShowsCompleteStorageCategory() =
        checkCategoryHeading(StorageCategory.MAIL_DATABASES, View.LAYOUT_DIRECTION_RTL, large = true)

    @Test
    @Config(qualifiers = "en-rUS-w480dp-h640dp")
    fun fittingStorageCategoryKeepsSingleLineToolbarHeight() =
        checkCategoryHeading(StorageCategory.ATTACHMENTS, View.LAYOUT_DIRECTION_LTR, large = false)

    private fun checkCategoryHeading(category: StorageCategory, direction: Int, large: Boolean) = withScreen(dark = large) { activity ->
        val home = activity.screen()
        val toolbar = activity.findViewById<NativeMailToolbar>(R.id.toolbar)
        fun actions() = toolbar.descendants.filterIsInstance<ToolbarIconAction>().filter { it.isShown }.toList()
        fun bounds(view: View) = Rect().also { visible ->
            check(view.getGlobalVisibleRect(visible) && visible.width() == view.width && visible.height() == view.height)
        }
        await { actions().size == 2 && actions().all { it.width > 0 } && !toolbar.isLayoutRequested }
        val actionSizes = actions().map { bounds(it).run { width() to height() } }
        val homeHeight = toolbar.height

        home.clickRow("storage_${category.name}")
        val detail = activity.screen()
        val title = activity.getString(category.titleRes)
        val label = toolbar.descendants.filterIsInstance<android.widget.TextView>().single { it.isShown && it.text.toString() == title }
        await { !toolbar.isLayoutRequested && label.layout != null && detail.listView.height > 0 }
        val paragraph = requireNotNull(label.layout)
        val labelBounds = bounds(label)
        val toolbarBounds = bounds(toolbar)
        val last = paragraph.lineCount - 1
        assertThat(label.layoutDirection).isEqualTo(direction)
        assertThat(requireNotNull(label.createAccessibilityNodeInfo()).text.toString()).isEqualTo(title)
        assertThat((0..last).any { paragraph.getEllipsisCount(it) > 0 }).isFalse()
        assertThat(paragraph.getLineVisibleEnd(last)).isEqualTo(title.length)
        assertThat(paragraph.getLineBottom(last) <= label.height).isTrue()
        assertThat(toolbarBounds.contains(labelBounds)).isTrue()
        assertThat(toolbarBounds.bottom <= bounds(detail.listView).top).isTrue()
        assertThat(last > 0).isEqualTo(large)
        if (large) assertThat(toolbar.height > homeHeight).isTrue() else assertThat(toolbar.height).isEqualTo(homeHeight)

        val back = toolbar.navigationAnchor as ToolbarIconAction
        val search = actions().single { it !== back }
        val backBounds = bounds(back)
        val searchBounds = bounds(search)
        assertThat(actions().map { bounds(it).run { width() to height() } }).isEqualTo(actionSizes)
        if (direction == View.LAYOUT_DIRECTION_RTL) {
            assertThat(searchBounds.right <= labelBounds.left && labelBounds.right <= backBounds.left).isTrue()
        } else {
            assertThat(backBounds.right <= labelBounds.left && labelBounds.right <= searchBounds.left).isTrue()
        }
        capture("storage-heading-${category.name}-$direction-$large", activity.window.decorView)
        activity.onBackPressedDispatcher.onBackPressed()
        assertThat(activity.screen()).isSameInstanceAs(home)
        await { toolbar.height == homeHeight }
    }

    @Test
    @Config(qualifiers = "w320dp-h640dp-night")
    fun protectedCategoryAndLargestWarningPersistAtDoubleTextSize() = verifyBoundWarningPolicy(arabic = false)

    @Test
    @Config(qualifiers = "ar-rSA-ldrtl-w320dp-h640dp-night")
    fun arabicStoragePolicyKeepsItsBoundWarningAndLocalizedAmount() = verifyBoundWarningPolicy(arabic = true)

    private fun verifyBoundWarningPolicy(arabic: Boolean) = withScreen(dark = true) { activity ->
        val home = activity.screen()
        await { home.findPreference<StorageUsagePreference>("storage_usage")?.usage != null }
        assertThat(kotlin.math.abs(activity.resources.configuration.fontScale - 2f) <= 0.01f).isTrue()
        capture("dark-large-overview", activity.window.decorView)
        home.clickRow("storage_MAIL_DATABASES")
        val detail = activity.screen()
        val policy = detail.pref(StorageCategory.MAIL_DATABASES.policyKey) as PortableChoicePreference
        assertThat(listOf(policy.entryValues.first().toString(), policy.entryValues.last().toString())).isEqualTo(listOf("0", "4096"))
        val list = detail.listView
        val position = (list.adapter as PreferencePositionCallback).getPreferenceAdapterPosition(policy.key)
        (list.layoutManager as LinearLayoutManager).scrollToPositionWithOffset(position, list.height / 4)
        fun field() = (list.findViewHolderForAdapterPosition(position)?.itemView as? ViewGroup)?.descendants
            ?.filterIsInstance<NativeChoiceField>()?.singleOrNull { it.isShown }?.getChildAt(0)
        await {
            val anchor = field()
            val visible = Rect()
            anchor != null && anchor.isAttachedToWindow && anchor.getGlobalVisibleRect(visible) &&
                visible.width() == anchor.width && visible.height() == anchor.height &&
                !list.isLayoutRequested && !list.hasPendingAdapterUpdates() && anchor.hasWindowFocus()
        }
        val anchor = requireNotNull(field())
        assertThat(anchor.performClick()).isTrue()
        val window = activity.window.decorView as ViewGroup
        fun pane() = window.descendants.filterIsInstance<ViewGroup>().singleOrNull {
            it.accessibilityPaneTitle?.toString() == policy.title.toString() && it.isShown && it.windowToken === window.windowToken
        }
        await { policy.isExpanded && pane() != null }
        val popup = requireNotNull(pane())
        val wheel = popup.descendants.filterIsInstance<ViewGroup>().single {
            it.createAccessibilityNodeInfo().className == "android.widget.NumberPicker"
        }
        val scrim = (0 until popup.childCount).map(popup::getChildAt).single {
            it.isClickable && it.importantForAccessibility == View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        fun atAnchor() = wheel.descendants.filter { it.createAccessibilityNodeInfo().className == "android.widget.Button" }.singleOrNull {
            val a = IntArray(2).also(anchor::getLocationOnScreen)
            val b = IntArray(2).also(it::getLocationOnScreen)
            it.isShown && it.isEnabled && it.isFocusable &&
                it.importantForAccessibility == View.IMPORTANT_FOR_ACCESSIBILITY_YES && a.contentEquals(b)
        }?.createAccessibilityNodeInfo()?.contentDescription?.toString()
        await { atAnchor() == activity.limitLabel(0) }
        assertThat(wheel.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, null)).isTrue()
        await { atAnchor() == activity.limitLabel(64) }
        assertThat(policy.value).isEqualTo("0")
        capture(if (arabic) "ar-open-warning-options" else "dark-large-open-warning-options", activity.window.decorView)
        assertThat(scrim.performClick()).isTrue()
        await { !policy.isExpanded && !popup.isAttachedToWindow && policy.value == "64" &&
            !list.hasPendingAdapterUpdates() && !list.isLayoutRequested }
        val warning = detail.pref("storage_detail_policy_info")
        assertThat(warning.summary).isEqualTo(null)
        if (arabic) {
            assertThat(detail.listView.layoutDirection).isEqualTo(View.LAYOUT_DIRECTION_RTL)
            assertThat(activity.limitLabel(64)).isEqualTo("٦٤ MiB")
            capture("ar-bound-warning", activity.window.decorView)
            assertThat(policy.title.toString()).isEqualTo("تنبيه استخدام المساحة")
            assertThat(warning.title.toString()).isEqualTo("تجاوز الاستخدام حد التنبيه")
        }
        assertThat(warning.title.isNullOrBlank()).isFalse()
        assertThat(warning.title.toString().contains(activity.limitLabel(64))).isFalse()
        assertThat(detail.pref("storage_detail_feedback").isVisible).isFalse()
        policy.callChangeListener("4096")
        await { policy.value == "4096" }
        assertThat(detail.pref("storage_detail_select").isVisible).isFalse()
        assertThat(detail.pref("storage_detail_remove").isVisible).isFalse()
        assertThat(detail.pref("storage_detail_policy_info").isVisible).isFalse()
        assertThat(warning.summary).isEqualTo(null)
        assertThat(detail.pref("storage_detail_feedback").isVisible).isFalse()
        capture(if (arabic) "ar-protected-warning" else "dark-large-protected-warning", activity.window.decorView)
        activity.onBackPressedDispatcher.onBackPressed()
        activity.screen().clickRow("storage_MAIL_DATABASES")
        val reopened = activity.screen()
        val restored = reopened.pref(StorageCategory.MAIL_DATABASES.policyKey) as PortableChoicePreference
        assertThat(restored.value).isEqualTo("4096")
        restored.callChangeListener("0")
        await { restored.value == "0" }
    }

    private fun GeneralSettingsActivity.screen(): PreferenceFragmentCompat {
        supportFragmentManager.executePendingTransactions()
        val fragment = supportFragmentManager.findFragmentById(R.id.generalSettingsContainer) as PreferenceFragmentCompat
        await { fragment.isResumed && fragment.view?.isAttachedToWindow == true }
        return fragment
    }

    private fun PreferenceFragmentCompat.pref(key: String) = requireNotNull(findPreference<Preference>(key))

    private fun PreferenceFragmentCompat.showRow(key: String) = findRow<SettingsActionRow>(key) {
        it.titleView.text.toString() == pref(key).title.toString()
    }

    private fun PreferenceFragmentCompat.showHeadline() = findRow<SettingsActionRow>("storage_usage") { true }

    private inline fun <reified T : View> PreferenceFragmentCompat.findRow(key: String, crossinline matches: (T) -> Boolean): T {
        val list = listView
        val positions = list.adapter as PreferencePositionCallback
        await { positions.getPreferenceAdapterPosition(key) >= 0 && !list.hasPendingAdapterUpdates() }
        val position = positions.getPreferenceAdapterPosition(key)
        list.scrollToPosition(position)
        var row: T? = null
        await {
            val holder = list.findViewHolderForAdapterPosition(position)
            row = (holder?.itemView as? ViewGroup)?.descendants?.filterIsInstance<T>()?.firstOrNull {
                    it.isShown && matches(it)
                }
            row != null
        }
        return requireNotNull(row)
    }

    private fun PreferenceFragmentCompat.clickRow(key: String) = assertThat(showRow(key).performClick()).isTrue()

    private fun focusedSheet(): Dialog {
        val dialog = requireNotNull(ShadowDialog.getLatestDialog())
        val decor = requireNotNull(dialog.window).decorView
        await { decor.isAttachedToWindow }
        val root = requireNotNull(ReflectionHelpers.callInstanceMethod<Any>(decor, "getViewRootImpl"))
        val shadowRoot: ShadowViewRootImpl = Shadow.extract(root)
        shadowRoot.callDispatchResized()
        val display = decor.resources.displayMetrics
        decor.measure(View.MeasureSpec.makeMeasureSpec(display.widthPixels, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(display.heightPixels, View.MeasureSpec.AT_MOST))
        decor.layout(0, 0, decor.measuredWidth, decor.measuredHeight)
        shadowRoot.callWindowFocusChanged(true)
        await { decor.hasWindowFocus() }
        return dialog
    }

    private fun Dialog.buttons() =
        (requireNotNull(window).decorView as ViewGroup).descendants.filterIsInstance<Button>()

    private fun Dialog.choose(label: String) {
        assertThat(buttons().single { it.text == label }.performClick()).isTrue()
        await { !isShowing }
    }

    private fun await(ready: () -> Boolean) {
        repeat(180) {
            if (ready()) return
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
            Thread.yield()
        }
        assertThat(ready(), name = "Storage screen did not reach its expected state").isTrue()
    }

    private fun capture(name: String, view: View, inspect: ((Bitmap) -> Unit)? = null) {
        val dir = System.getProperty("mail.storage.captureDir")
        if (dir == null && inspect == null) return
        val lists = (view as? ViewGroup)?.descendants?.filterIsInstance<RecyclerView>()?.toList().orEmpty()
        var stableFrames = 0
        await {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
            val ready = lists.all { !it.isLayoutRequested && !it.hasPendingAdapterUpdates() &&
                !it.isComputingLayout && it.itemAnimator?.isRunning != true }
            stableFrames = if (ready) stableFrames + 1 else 0
            stableFrames >= 3
        }
        check(view.width > 0 && view.height > 0)
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        try {
            view.draw(Canvas(bitmap))
            if (dir != null) {
                File(dir).mkdirs()
                File(dir, "$name.png").outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            }
            inspect?.invoke(bitmap)
        } finally {
            bitmap.recycle()
        }
    }

    @Suppress("DEPRECATION")
    private fun withScreen(dark: Boolean = false, storage: LocalStorageManager = owner, test: (GeneralSettingsActivity) -> Unit) {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val before = Configuration(app.resources.configuration)
        if (dark) app.resources.updateConfiguration(Configuration(before).apply { fontScale = 2f }, app.resources.displayMetrics)
        val theme = if (dark) R.style.Theme_Email_Dark else R.style.Theme_Email_Light
        loadKoinModules(module {
            single<LocalStorageManager> { storage }
            single<PushController> { mock() }
            single<ThemeManager> { mock { on { appThemeResourceId } doReturn theme } }
            single<FeatureFlagProvider> { FeatureFlagProvider { FeatureFlagResult.Disabled } }
        })
        val controller = Robolectric.buildActivity(GeneralSettingsActivity::class.java,
            GeneralSettingsActivity.getIntent(app, "storage_preferences"))
        val previousPause = ShadowChoreographer.isPaused()
        val previousDelay = ShadowChoreographer.getFrameDelay()
        try {
            ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
            ShadowChoreographer.setPaused(false)
            try { controller.setup().visible().windowFocusChanged(true) } finally { ShadowChoreographer.setPaused(true) }
            test(controller.get())
        } finally {
            controller.close()
            ShadowChoreographer.setPaused(previousPause)
            ShadowChoreographer.setFrameDelay(previousDelay)
            if (dark) app.resources.updateConfiguration(before, app.resources.displayMetrics)
        }
    }
}
