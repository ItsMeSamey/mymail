package app.smallthings.email.core.preference

import app.smallthings.email.core.preference.network.NETWORK_SETTINGS_REMOTE_IMAGE_CACHE_SIZES_MIB
import app.smallthings.email.core.preference.network.StorageLimitKey
import app.smallthings.email.core.preference.network.StorageLimits
import app.smallthings.email.core.preference.storage.InMemoryStorage
import app.smallthings.email.core.preference.storage.StorageEditor
import app.smallthings.email.legacy.FontSizes
import assertk.assertThat
import assertk.assertions.contains
import assertk.assertions.doesNotContain
import assertk.assertions.isEqualTo
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import net.thunderbird.components.core.logging.testing.TestLogger

class DefaultPreferenceChangeBrokerTest {

    @Test
    fun `subscribe should add subscriber`() {
        val subscriber = PreferenceChangeSubscriber { }
        val subscribers = mutableSetOf<PreferenceChangeSubscriber>()
        val broker = DefaultPreferenceChangeBroker(subscribers)

        broker.subscribe(subscriber)

        assertThat(subscribers.size).isEqualTo(1)
        assertThat(subscribers).contains(subscriber)
    }

    @Test
    fun `unsubscribe should remove subscriber`() {
        val subscriber = PreferenceChangeSubscriber { }
        val subscribers = mutableSetOf<PreferenceChangeSubscriber>(subscriber)
        val broker = DefaultPreferenceChangeBroker(subscribers)

        broker.unsubscribe(subscriber)

        assertThat(subscribers.size).isEqualTo(0)
        assertThat(subscribers).doesNotContain(subscriber)
    }

    @Test
    fun `publish should notify subscribers`() {
        var received = false
        val subscriber = PreferenceChangeSubscriber { received = true }
        var receivedOther = false
        val otherSubscriber = PreferenceChangeSubscriber { receivedOther = true }
        val subscribers = mutableSetOf<PreferenceChangeSubscriber>(subscriber, otherSubscriber)
        val broker = DefaultPreferenceChangeBroker(subscribers)

        broker.publish()

        assertThat(received).isEqualTo(true)
        assertThat(receivedOther).isEqualTo(true)
    }

    @Test
    fun `publish should notify subscribers with correct scope`() {
        var receivedScope: PreferenceScope? = null

        val subscriber = PreferenceChangeSubscriber { scope ->
            receivedScope = scope
        }

        val broker = DefaultPreferenceChangeBroker(mutableSetOf(subscriber))

        broker.publish(PreferenceScope.NOTIFICATION)

        assertThat(receivedScope).isEqualTo(PreferenceScope.NOTIFICATION)
    }

    @Test
    fun `subscribe should not duplicate subscriber`() {
        val subscriber = PreferenceChangeSubscriber { }
        val subscribers = mutableSetOf<PreferenceChangeSubscriber>()
        val broker = DefaultPreferenceChangeBroker(subscribers)

        broker.subscribe(subscriber)
        broker.subscribe(subscriber)

        assertThat(subscribers.size).isEqualTo(1)
    }

    @Test
    fun `unsubscribe should not fail if subscriber not present`() {
        val subscriber = PreferenceChangeSubscriber { }
        val broker = DefaultPreferenceChangeBroker(mutableSetOf())

        broker.unsubscribe(subscriber)

        assertThat(true).isEqualTo(true)
    }

    @Test
    fun `publish should handle subscriber removal during iteration`() {
        val subscribers = mutableSetOf<PreferenceChangeSubscriber>()

        lateinit var subscriber: PreferenceChangeSubscriber
        subscriber = PreferenceChangeSubscriber {
            subscribers.remove(subscriber)
        }

        subscribers.add(subscriber)

        val broker = DefaultPreferenceChangeBroker(subscribers)

        broker.publish()

        assertThat(true).isEqualTo(true)
    }
}

class LiveSettingsTest {
    @Test fun wireTypesAndAliases() {
        val controls = linkedMapOf(
            "messagelist_show_correspondent_names" to Control.Correspondents,
            "messagelist_sender_above_subject" to Control.SenderFirst,
            "messagelist_show_contact_name" to Control.ContactName,
            "messagelist_show_contact_picture" to Control.ContactPicture,
            "threaded_view" to Control.Threaded,
            "messageview_autofit_width" to Control.AutoFit,
            "privacy_incognito_keyboard" to Control.Incognito,
            "debug_logging" to Control.Debug,
            "sync_debug_logging" to Control.SyncDebug,
            "theme" to Control.Theme,
            "remoteImageCacheSizeMiB" to Control.RemoteImages,
            "messagelist_preview_lines" to Control.PreviewLines,
            "message_list_date_time_format" to Control.DateFormat,
            "confirm_actions" to Control.Confirmations,
            "swipe_action_right" to Control.SwipeRight,
            "swipe_action_left" to Control.SwipeLeft,
            "post_remove_navigation" to Control.AfterRemoval,
            "post_mark_as_unread_navigation" to Control.AfterUnread,
        )
        controls.entries.forEachIndexed { index, (key, expected) ->
            assertEquals(expected, LiveSettings[key])
            assertEquals(expected.takeIf { index < 9 }, LiveSettings.toggle(key))
        }
        assertNull(LiveSettings["THEME"])
        assertNull(LiveSettings["theme\u0000"])
        assertEquals(AppTheme.entries.map { it.name.lowercase() }, LiveSettings.themes)
        assertEquals(listOf("delete","delete_starred","delete_notif","spam","discard","mark_all_read"),
            LiveSettings.confirmation)
        assertEquals("message_view_content_font_slider", LiveSettings.zoomKey)
        assertNull(LiveSettings.font(LiveSettings.zoomKey))
    }

    @Test fun storageLimitsAndTargets() {
        assertEquals(listOf("appCodeWarningMiB", "mailDatabasesWarningMiB", "attachmentCacheTargetMiB",
            "offlineMessageCacheTargetMiB", "otherCacheWarningMiB", "otherDataWarningMiB",
            "expiredPreviewCacheTargetMiB", "renderedMessageCacheSizeMiB"), StorageLimitKey.entries.map { it.key })
        assertEquals(listOf(0,0,0,0,0,0,0,512), StorageLimitKey.entries.map { StorageLimits().value(it) })
        assertEquals(listOf(StorageLimitKey.ATTACHMENTS, StorageLimitKey.OFFLINE_MESSAGES),
            StorageLimitKey.entries.filter { it.isMailCacheTarget })
        assertEquals(listOf(0,64,128,256,512,1024,2048,4096), StorageLimits.CHOICES_MIB)
        assertEquals(listOf(16,32,64,128,256), NETWORK_SETTINGS_REMOTE_IMAGE_CACHE_SIZES_MIB.toList())
    }

    @Test fun composerChipSizesRetainLegacyMappingAndImportedFallback() {
        val sizes = FontSizes()
        val expected = listOf(10, -1, 12, -1, 14, -1, 15, -1, 16, -1, 18, -1, 20)
        assertEquals(expected, (10..22).map(sizes::composerChipSp))
        for (value in listOf(Int.MIN_VALUE, -1, 0, 9, 23, 100, Int.MAX_VALUE)) {
            assertEquals(FontSizes.FONT_DEFAULT, sizes.composerChipSp(value))
        }
    }

    @Test fun storedFontOrderAndCarryOver() {
        val names = listOf("message_list_subject_font", "message_list_sender_font", "message_list_date_font",
            "message_list_preview_font", "message_view_account_name_font", "message_view_sender_font",
            "message_view_recipients_font", "message_view_subject_font", "message_view_date_font",
            "message_view_content_font_slider", "message_compose_input_font")
        val keys = listOf("MessageListSubject","MessageListSender","MessageListDate","MessageListPreview",
            "MessageViewAccountName","MessageViewSender","MessageViewTo","MessageViewSubject","MessageViewDate",
            "MessageViewContentPercent","MessageComposeInput").map { "fontSize" + it }
        val fonts = FontSizes()
        assertEquals(names, LiveSettings.fonts.map { it.key })
        names.forEachIndexed { index, key -> assertEquals(index.takeUnless { it == 9 }, LiveSettings.font(key)) }
        assertEquals(List(9) { -1 } + listOf(100,18), names.indices.map { fonts[it] })
        val raw = keys.withIndex().associate { (index, key) -> key to (index + 40).toString() }
        repeat(2) { fonts.load(InMemoryStorage(raw, TestLogger())) }
        assertEquals(4L, fonts.messageListChanges.value)
        assertEquals(listOf(40,41,42,43,44,45,46,47,48,49,50), listOf(
            fonts.messageListSubject, fonts.messageListSender, fonts.messageListDate, fonts.messageListPreview,
            fonts.messageViewAccountName, fonts.messageViewSender, fonts.messageViewRecipients,
            fonts.messageViewSubject, fonts.messageViewDate, fonts.messageViewContentAsPercent, fonts.messageComposeInput,
        ))
        fonts.load(InMemoryStorage(emptyMap(), TestLogger()))
        val writes = mutableListOf<Pair<String, Int>>()
        fonts.save(object : StorageEditor {
            override fun putInt(key: String, value: Int): StorageEditor = apply { writes.add(key to value) }
            override fun putBoolean(key: String, value: Boolean): StorageEditor = error("not an Int")
            override fun putLong(key: String, value: Long): StorageEditor = error("not an Int")
            override fun putString(key: String, value: String?): StorageEditor = error("not an Int")
            override fun remove(key: String): StorageEditor = error("unexpected removal")
            override fun commit(): Boolean = error("owner commits")
        })
        assertEquals(keys, writes.map { it.first })
        assertEquals(listOf(40,41,42,43,44,45,46,47,48,100,50), writes.map { it.second })
    }
}
