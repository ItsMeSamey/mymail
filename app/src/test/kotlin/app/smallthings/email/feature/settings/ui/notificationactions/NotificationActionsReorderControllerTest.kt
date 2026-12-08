package app.smallthings.email.legacy.ui.settings.notificationactions

import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isTrue
import kotlin.test.Test

class NotificationActionsReorderControllerTest {
    private val initialActions = listOf(
        MessageNotificationAction.Reply,
        MessageNotificationAction.Archive,
        MessageNotificationAction.MarkAsRead,
        MessageNotificationAction.Spam,
        MessageNotificationAction.Star,
        MessageNotificationAction.Delete,
    )

    @Test
    fun `moveByStep crossing into full visible section kicks previous last visible below cutoff`() {
        val controller = createController()

        val moved = controller.moveByStep(
            itemKey = controller.keyForAction(MessageNotificationAction.Spam),
            delta = -1,
        )

        assertThat(moved).isTrue()
        assertThat(controller.cutoffIndex).isEqualTo(3)
        assertThat(controller.actionOrder()).isEqualTo(
            listOf(
                MessageNotificationAction.Reply,
                MessageNotificationAction.Archive,
                MessageNotificationAction.Spam,
                MessageNotificationAction.MarkAsRead,
                MessageNotificationAction.Star,
                MessageNotificationAction.Delete,
            ),
        )
    }

    @Test
    fun `RecyclerView drag commits one reordered catalog after crossing a full cutoff`() {
        val commits = mutableListOf<Pair<List<MessageNotificationAction>, Int>>()
        val controller = NotificationActionsReorderController(initialActions, 3) { actions, cutoff ->
            commits += actions to cutoff
        }
        controller.startDrag(controller.keyForAction(MessageNotificationAction.Spam))

        assertThat(controller.moveDraggedTo(-1)).isEqualTo(false)
        assertThat(controller.actionOrder()).isEqualTo(initialActions)
        assertThat(controller.moveDraggedTo(controller.cutoffIndex)).isTrue()

        val expected = listOf(
            MessageNotificationAction.Reply,
            MessageNotificationAction.Archive,
            MessageNotificationAction.Spam,
            MessageNotificationAction.MarkAsRead,
            MessageNotificationAction.Star,
            MessageNotificationAction.Delete,
        )
        assertThat(controller.actionOrder()).isEqualTo(expected)
        assertThat(controller.cutoffIndex).isEqualTo(3)
        assertThat(commits.toList()).isEqualTo(emptyList())

        controller.endDrag()
        controller.endDrag()
        assertThat(commits.toList()).isEqualTo(listOf(expected to 3))
    }

    private fun createController(): NotificationActionsReorderController {
        return NotificationActionsReorderController(
            initialActions = initialActions,
            initialCutoff = 3,
            onStateChanged = { _, _ -> },
        )
    }

    private fun NotificationActionsReorderController.actionOrder(): List<MessageNotificationAction> {
        return items
            .filterIsInstance<NotificationListItem.Action>()
            .map { it.action }
    }

    private fun NotificationActionsReorderController.keyForAction(action: MessageNotificationAction): String {
        return items
            .filterIsInstance<NotificationListItem.Action>()
            .first { it.action == action }
            .key
    }
}
