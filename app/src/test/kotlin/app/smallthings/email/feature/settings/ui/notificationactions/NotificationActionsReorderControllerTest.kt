package app.smallthings.email.legacy.ui.settings.notificationactions

import app.smallthings.email.legacy.notification.NotificationAction
import app.smallthings.email.legacy.notification.NotificationActionPlan
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isTrue
import kotlin.test.Test

class NotificationActionsReorderControllerTest {
    private val initialActions = listOf(
        NotificationAction.Reply,
        NotificationAction.Archive,
        NotificationAction.MarkAsRead,
        NotificationAction.Spam,
        NotificationAction.Star,
        NotificationAction.Delete,
    )

    @Test
    fun `Settings fills missing actions without changing the persisted phone selection`() {
        val tokens = listOf("spam", "obsolete", "star", "spam")
        val rows = NotificationAction.settingsOrder(tokens)
        assertThat(rows.map { it.token }).isEqualTo(listOf("spam", "star", "reply", "mark_as_read", "delete", "archive"))
        assertThat(rows.map { it.nativeId }).isEqualTo(listOf(6, 4, 1, 2, 3, 5))
        val plan = NotificationActionPlan.single(
            order = tokens,
            cutoff = 2,
            hasArchive = false,
            hasSpam = true,
            phoneDelete = false,
            confirmDelete = true,
            confirmSpam = false,
        )
        assertThat(plan.phone).isEqualTo(rows.take(2))
    }

    @Test
    fun `moveByStep crossing into full visible section kicks previous last visible below cutoff`() {
        val controller = createController()

        val moved = controller.moveByStep(
            itemKey = controller.keyForAction(NotificationAction.Spam),
            delta = -1,
        )

        assertThat(moved).isTrue()
        assertThat(controller.cutoffIndex).isEqualTo(3)
        assertThat(controller.actionOrder()).isEqualTo(
            listOf(
                NotificationAction.Reply,
                NotificationAction.Archive,
                NotificationAction.Spam,
                NotificationAction.MarkAsRead,
                NotificationAction.Star,
                NotificationAction.Delete,
            ),
        )
    }

    @Test
    fun `RecyclerView drag commits one reordered catalog after crossing a full cutoff`() {
        val commits = mutableListOf<Pair<List<NotificationAction>, Int>>()
        val controller = NotificationActionsReorderController(initialActions, 3) { actions, cutoff ->
            commits += actions to cutoff
        }
        controller.selectDrag(controller.keyForAction(NotificationAction.Spam))

        assertThat(controller.moveDraggedTo(-1)).isEqualTo(false)
        assertThat(controller.actionOrder()).isEqualTo(initialActions)
        assertThat(controller.moveDraggedTo(controller.cutoffIndex)).isTrue()

        val expected = listOf(
            NotificationAction.Reply,
            NotificationAction.Archive,
            NotificationAction.Spam,
            NotificationAction.MarkAsRead,
            NotificationAction.Star,
            NotificationAction.Delete,
        )
        assertThat(controller.actionOrder()).isEqualTo(expected)
        assertThat(controller.cutoffIndex).isEqualTo(3)
        assertThat(commits.toList()).isEqualTo(emptyList())

        controller.selectDrag(null)
        controller.selectDrag(null)
        assertThat(commits.toList()).isEqualTo(listOf(expected to 3))
    }

    @Test
    fun `switching drag owners commits each moved order exactly once`() {
        val commits = mutableListOf<List<NotificationAction>>()
        val controller = NotificationActionsReorderController(initialActions, 3) { rows, _ -> commits.add(rows) }
        val spam = controller.keyForAction(NotificationAction.Spam)
        val star = controller.keyForAction(NotificationAction.Star)
        controller.selectDrag(spam)
        assertThat(controller.moveDraggedTo(controller.cutoffIndex)).isTrue()
        val first = controller.actionOrder()
        controller.selectDrag(spam)
        assertThat(controller.moveByStep(star, -1)).isEqualTo(false)
        assertThat(commits.size).isEqualTo(0)
        controller.selectDrag(star)
        assertThat(commits.toList()).isEqualTo(listOf(first))
        assertThat(controller.moveDraggedTo(0)).isTrue()
        val second = controller.actionOrder()
        controller.selectDrag(null)
        controller.selectDrag(null)
        assertThat(commits.toList()).isEqualTo(listOf(first, second))
    }

    @Test
    fun `legacy above-cap selection stays until an accepted move and rebinding retires the drag`() {
        val commits = mutableListOf<Pair<List<NotificationAction>, Int>>()
        val controller = NotificationActionsReorderController(initialActions, 6) { actions, cutoff ->
            commits += actions to cutoff
        }
        assertThat(controller.cutoffIndex).isEqualTo(6)
        assertThat(controller.canMove("cutoff", -1)).isEqualTo(false)
        assertThat(controller.moveByStep("cutoff", -1)).isEqualTo(false)
        assertThat(controller.cutoffIndex).isEqualTo(6)

        controller.selectDrag(controller.keyForAction(NotificationAction.Archive))
        assertThat(controller.moveDraggedTo(0)).isTrue()
        assertThat(controller.cutoffIndex).isEqualTo(3)
        assertThat(commits.isEmpty()).isTrue()

        controller.setState(initialActions, 6)
        controller.selectDrag(null)
        assertThat(controller.cutoffIndex).isEqualTo(6)
        assertThat(controller.actionOrder()).isEqualTo(initialActions)
        assertThat(commits.isEmpty()).isTrue()
    }

    private fun createController(): NotificationActionsReorderController {
        return NotificationActionsReorderController(
            initialActions = initialActions,
            initialCutoff = 3,
            onStateChanged = { _, _ -> },
        )
    }

    private fun NotificationActionsReorderController.actionOrder(): List<NotificationAction> {
        return items
            .filterIsInstance<NotificationListItem.Action>()
            .map { it.action }
    }

    private fun NotificationActionsReorderController.keyForAction(action: NotificationAction): String {
        return items
            .filterIsInstance<NotificationListItem.Action>()
            .first { it.action == action }
            .key
    }
}
