//! The shared child/single-summary projection from Kotlin's
//! `SingleMessageNotificationDataCreator`. Account lookup, ID allocation and
//! platform content/action rendering belong to the caller.

/// A single message's presentation, borrowing the caller's content unchanged.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct SingleNotification<'a, C, A> {
    pub notification_id: i32,
    pub is_silent: bool,
    pub timestamp: i64,
    pub content: &'a C,
    pub actions: A,
    /// Legacy data forwarded unchanged for children and false for summaries.
    /// This is not a privacy switch: the renderer ignores it and always
    /// applies the [single-message lock-screen policy](super::privacy::NewMailLockScreenSource::Single).
    pub add_lock_screen_notification: bool,
}

/// Child notifications are always silent. The legacy flag is forwarded only
/// for data parity and does not affect lock-screen presentation.
pub fn project_child<C, A>(
    notification_id: i32,
    timestamp: i64,
    content: &C,
    actions: A,
    add_lock_screen_notification: bool,
) -> SingleNotification<'_, C, A> {
    SingleNotification {
        notification_id,
        is_silent: true,
        timestamp,
        content,
        actions,
        add_lock_screen_notification,
    }
}

/// The summary uses its own allocated ID, forwards the requested silence and
/// uses the first active message's content. Its timestamp is selected by the
/// summary caller. The nested single notification sets the legacy flag to
/// false without affecting lock-screen presentation. An empty active list
/// cannot produce a summary.
pub fn project_summary_single<C, A>(
    summary_notification_id: i32,
    timestamp: i64,
    silent: bool,
    active_content: &[C],
    actions: A,
) -> Option<SingleNotification<'_, C, A>> {
    Some(SingleNotification {
        notification_id: summary_notification_id,
        is_silent: silent,
        timestamp,
        content: active_content.first()?,
        actions,
        add_lock_screen_notification: false,
    })
}
