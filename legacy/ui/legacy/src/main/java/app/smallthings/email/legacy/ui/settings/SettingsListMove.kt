package app.smallthings.email.legacy.ui.settings

import com.mikepenz.fastadapter.IItemAdapter

/**
 * Keep the adjacent move notifications used by FastAdapter 5.7.0's drag helper.
 * Moving each neighbour past the dragged row preserves the attached drag handle.
 */
internal fun moveSettingsListItem(itemAdapter: IItemAdapter<*, *>, oldPosition: Int, newPosition: Int) {
    if (oldPosition < newPosition) {
        for (position in (oldPosition + 1)..newPosition) {
            itemAdapter.move(position, position - 1)
        }
    } else {
        for (position in (oldPosition - 1) downTo newPosition) {
            itemAdapter.move(position, position + 1)
        }
    }
}
