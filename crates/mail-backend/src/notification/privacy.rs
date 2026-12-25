//! New-mail lock-screen policy. Legacy visibility preferences are normalized to
//! message count; they are not inputs to this projection.

/// A single-message rendering (including a single-style group summary) always
/// shows one. An inbox-style group summary uses the total new-message count,
/// not the number of additional messages outside its visible lines.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum NewMailLockScreenSource {
    Single,
    InboxSummary { new_messages_count: i32 },
}

/// Keep the original notification private and attach this count-only public
/// version. Render it in a fresh builder on the same messages channel, with
/// the new-mail small icon, email category, and no alert. Use the count for
/// both the notification number and the localized new-messages title.
///
/// The projection cannot carry private text, identities, images, or actions.
/// Android decides when to display the public version.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct PrivateNewMailWithPublicCount {
    pub count: i32,
}

pub const fn project_new_mail_lock_screen(
    source: NewMailLockScreenSource,
) -> PrivateNewMailWithPublicCount {
    let count = match source {
        NewMailLockScreenSource::Single => 1,
        NewMailLockScreenSource::InboxSummary { new_messages_count } => new_messages_count,
    };
    PrivateNewMailWithPublicCount { count }
}
