package app.smallthings.email.legacy.activity

import assertk.assertThat
import assertk.assertions.isEqualTo
import app.smallthings.email.legacy.activity.MessageHomeActivity.DisplayMode
import app.smallthings.email.backend.LaunchBackend
import app.smallthings.email.backend.LaunchBackend.HomeKey
import app.smallthings.email.backend.LaunchBackend.HomeRoute
import org.junit.Test

class MessageHomeActivityTest {
    @Test
    fun shortcutWireKeepsPhysicalKeysAndRecipientsSeparate() {
        fun key(mode: DisplayMode, reader: Boolean, physical: Int, scalar: Int) =
            LaunchBackend.homeKey(mode.wire, reader, physical, scalar)
        assertThat(key(DisplayMode.MESSAGE_LIST, true, 1, 'r'.code)).isEqualTo(HomeKey.LIST_DELETE)
        assertThat(key(DisplayMode.MESSAGE_VIEW, true, 1, 0)).isEqualTo(HomeKey.READER_DELETE)
        assertThat(key(DisplayMode.SPLIT_VIEW, false, 0, 'd'.code)).isEqualTo(HomeKey.CONSUME)
        assertThat(key(DisplayMode.SPLIT_VIEW, true, 0, 'a'.code)).isEqualTo(HomeKey.REPLY_ALL)
        assertThat(key(DisplayMode.MESSAGE_VIEW, true, 0, 'r'.code)).isEqualTo(HomeKey.REPLY)
        assertThat(key(DisplayMode.MESSAGE_VIEW, true, 2, 'd'.code)).isEqualTo(HomeKey.PREVIOUS_ARROW)
        assertThat(key(DisplayMode.SPLIT_VIEW, true, 3, 'd'.code)).isEqualTo(0)
        assertThat(key(DisplayMode.MESSAGE_LIST, true, 0, 0x10064)).isEqualTo(0)
        assertThat(LaunchBackend.homeKey(-1, true, 1, 0)).isEqualTo(0)
    }

    @Test
    fun toolbarAndBackKeepDifferentPriorities() {
        fun route(toolbar: Boolean, pane: DisplayMode, search: Boolean) = LaunchBackend.homeRoute(
            toolbar, pane.wire, true, false, true, false, search, false, true, false,
        )
        assertThat(route(false, DisplayMode.MESSAGE_VIEW, true)).isEqualTo(HomeRoute.LIST)
        assertThat(route(true, DisplayMode.MESSAGE_VIEW, true)).isEqualTo(HomeRoute.BACK)
        assertThat(route(false, DisplayMode.SPLIT_VIEW, true)).isEqualTo(HomeRoute.COLLAPSE)
        assertThat(route(false, DisplayMode.SPLIT_VIEW, false)).isEqualTo(HomeRoute.PLACEHOLDER)
        assertThat(route(true, DisplayMode.SPLIT_VIEW, false)).isEqualTo(HomeRoute.OPEN_DRAWER)
    }

    @Test
    fun `restoring a compact list into a wide host shows both panes`() {
        assertThat(MessageHomeActivity.resolveDisplayMode(
            savedMode = DisplayMode.MESSAGE_LIST,
            isRestoring = true,
            hasMessageView = false,
            hasMessageReference = false,
            split = true,
        )).isEqualTo(DisplayMode.SPLIT_VIEW)
    }

    @Test
    fun `first launch of a deep link in a wide host keeps the mailbox visible`() {
        assertThat(MessageHomeActivity.resolveDisplayMode(
            savedMode = null,
            isRestoring = false,
            hasMessageView = false,
            hasMessageReference = true,
            split = true,
        )).isEqualTo(DisplayMode.SPLIT_VIEW)
    }

    @Test
    fun `first launch with message reference shows message view`() {
        // Act
        val testSubject = MessageHomeActivity.resolveDisplayMode(
            savedMode = null,
            isRestoring = false,
            hasMessageView = false,
            hasMessageReference = true,
        )

        // Assert
        assertThat(testSubject).isEqualTo(DisplayMode.MESSAGE_VIEW)
    }

    @Test
    fun `first launch without message reference shows message list`() {
        // Act
        val testSubject = MessageHomeActivity.resolveDisplayMode(
            savedMode = null,
            isRestoring = false,
            hasMessageView = false,
            hasMessageReference = false,
        )

        // Assert
        assertThat(testSubject).isEqualTo(DisplayMode.MESSAGE_LIST)
    }

    @Test
    fun `restored message view falls back to message list when message view is missing`() {
        // Act
        val testSubject = MessageHomeActivity.resolveDisplayMode(
            savedMode = DisplayMode.MESSAGE_VIEW,
            isRestoring = true,
            hasMessageView = false,
            hasMessageReference = true,
        )

        // Assert
        assertThat(testSubject).isEqualTo(DisplayMode.MESSAGE_LIST)
    }

    @Test
    fun `restored message view remains selected when message view exists`() {
        // Act
        val testSubject = MessageHomeActivity.resolveDisplayMode(
            savedMode = DisplayMode.MESSAGE_VIEW,
            isRestoring = true,
            hasMessageView = true,
            hasMessageReference = false,
        )

        // Assert
        assertThat(testSubject).isEqualTo(DisplayMode.MESSAGE_VIEW)
    }

    @Test
    fun `restored message list remains selected when message view exists`() {
        // Act
        val testSubject = MessageHomeActivity.resolveDisplayMode(
            savedMode = DisplayMode.MESSAGE_LIST,
            isRestoring = true,
            hasMessageView = true,
            hasMessageReference = true,
        )

        // Assert
        assertThat(testSubject).isEqualTo(DisplayMode.MESSAGE_LIST)
    }

    @Test
    fun `restored split view ignores intent message reference when message view is missing`() {
        // Act
        val testSubject = MessageHomeActivity.resolveDisplayMode(
            savedMode = DisplayMode.SPLIT_VIEW,
            isRestoring = true,
            hasMessageView = false,
            hasMessageReference = true,
        )

        // Assert
        assertThat(testSubject).isEqualTo(DisplayMode.MESSAGE_LIST)
    }

    @Test
    fun `restored split view shows message view when message view exists`() {
        // Act
        val testSubject = MessageHomeActivity.resolveDisplayMode(
            savedMode = DisplayMode.SPLIT_VIEW,
            isRestoring = true,
            hasMessageView = true,
            hasMessageReference = false,
        )

        // Assert
        assertThat(testSubject).isEqualTo(DisplayMode.MESSAGE_VIEW)
    }
}
