# ItemTouchHelper

The swipe engine is derived from the `ItemTouchHelper` class in [AndroidX RecyclerView](https://developer.android.com/jetpack/androidx/releases/recyclerview) 1.2.1.

It was modified to support swipe actions that don't remove the item from the list, i.e. our swipe actions "toggle selection", "mark as read/unread", "add/remove star". For those actions the view is animated back into its original position instead of off the screen.

The callback inherits movement flags, thresholds, row elevation, translation, cleanup and animation defaults from the app’s AndroidX RecyclerView dependency. Mail owns the action dispatch and return animation.

The full 1.2.1 Java fork is retired. Its Android Open Source Project notice
is retained on the derived `InboxSwipeHost` adapter. It uses public RecyclerView
1.4.0 callbacks and ValueAnimator, not a private ItemTouchHelper field or a
replacement drawing engine. The inbox never enabled velocity/drag, vertical
actions or relative START/END directions. `inbox_session::swipe` owns horizontal
capture, distance bounds, release and one-shot dispatch. Cancellation, lost
ownership and disagreement between a recovery rectangle and the actual touched
child never authorize a new command.

