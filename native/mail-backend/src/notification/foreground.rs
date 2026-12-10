//! Notification admission and read-on-open decisions. Android supplies lifecycle
//! snapshots and performs delivery; the mail controller owns ordered flag writes.

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum Severity {
    Fatal,
    Critical,
    Temporary,
    Warning,
    Information,
}

/// The existing sender reports `ForegroundOrUnknown` when no background
/// signal has been wired. Unknown must not make a dual-surface notice louder.
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum AppVisibility {
    ForegroundOrUnknown,
    Background,
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum DisplayDecision {
    Show,
    DisabledOrUnavailable,
    SuppressedByInAppDelivery,
}

/// Policy for an existing system display command. The feature gate must win
/// even for critical notices. Android permission/channel handling is separate.
pub const fn system_delivery(
    enabled: bool,
    severity: Severity,
    visibility: AppVisibility,
    also_in_app: bool,
) -> DisplayDecision {
    if !enabled {
        DisplayDecision::DisabledOrUnavailable
    } else if matches!(severity, Severity::Fatal | Severity::Critical)
        || matches!(visibility, AppVisibility::Background)
        || !also_in_app
    {
        DisplayDecision::Show
    } else {
        DisplayDecision::SuppressedByInAppDelivery
    }
}

/// Current in-app command admission intentionally does not depend on visibility:
/// the host handles presentation, and the old command's background check was a TODO.
pub const fn in_app_delivery(enabled: bool) -> DisplayDecision {
    if enabled {
        DisplayDecision::Show
    } else {
        DisplayDecision::DisabledOrUnavailable
    }
}

/// Folder synchronization suppresses new-mail delivery when the caller did not
/// request it or when there is no timestamp from a previous sync. An established
/// folder still has to pass the ordinary per-message eligibility policy.
pub const fn sync_can_notify(notify_requested: bool, previously_checked: bool) -> bool {
    notify_requested && previously_checked
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct ReaderState {
    pub message_loaded: bool,
    pub reader_active: bool,
    pub reader_resumed: bool,
    pub already_opened: bool,
    /// Active parent reader exists and its selected reference matches this reader.
    pub selected_in_active_parent: bool,
}

/// Only actual activation of the loaded reader opens the message. Adjacent
/// preloads do not, and a later manual unread must not open the same reader again.
pub const fn should_mark_opened(reader: ReaderState) -> bool {
    reader.message_loaded
        && reader.reader_active
        && reader.reader_resumed
        && !reader.already_opened
        && reader.selected_in_active_parent
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum OpenedReadDecision {
    /// The account is missing. Notification removal is still requested.
    SkipRead,
    /// Queue a fresh store read behind flag writes and set seen only if still unread.
    VerifyInFlagQueue,
    /// Update the loaded message and queue the ordered seen write.
    MarkRead,
}

/// For an admitted open, the caller always schedules notification removal,
/// independently of this read decision. Do not pass an account preference:
/// read-on-open is fixed on.
pub const fn opened_read_decision(
    account_exists: bool,
    metadata_seen: bool,
    pending_seen: Option<bool>,
) -> OpenedReadDecision {
    if !account_exists {
        OpenedReadDecision::SkipRead
    } else if metadata_seen && !matches!(pending_seen, Some(false)) {
        OpenedReadDecision::VerifyInFlagQueue
    } else {
        OpenedReadDecision::MarkRead
    }
}
