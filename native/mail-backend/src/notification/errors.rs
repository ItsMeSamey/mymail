//! Error notification plans for the server-error and send-failure controllers.
//! Account lookup, ID allocation, clock reads, intents and delivery stay in
//! the host. Deliver error posts using the ID-only helper (no recursive fallback).

use super::actions::ServerDirection;
use super::labels::{self, ChannelLabels, ErrorLabels, NotificationLabel, OutboxDeliveryStatus};

#[derive(Clone, Copy, PartialEq, Eq)]
pub struct Account<'a> {
    pub name: &'a str,
    pub color: i32,
    pub channel_version: i32,
}

/// Stable account-scoped registry slots; not numeric notification IDs.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Kind {
    CertificateErrorIncoming,
    CertificateErrorOutgoing,
    AuthenticationErrorIncoming,
    AuthenticationErrorOutgoing,
    SendFailed,
    /// The helper deliberately replaces the account new-mail summary.
    NewMailSummary,
}

#[derive(Clone, Copy, PartialEq, Eq)]
pub enum Event<'a> {
    ShowServerError(labels::ServerError, ServerDirection),
    ShowSendFailure(SendFailure<'a>),
    ClearServerError(labels::ServerError, ServerDirection),
    ClearSendFailure,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct SendFailure<'a> {
    pub outbox_status: Option<OutboxDeliveryStatus>,
    /// Already resolved to the original throwable's root cause by the caller.
    pub root_cause_message: Option<&'a str>,
}

#[derive(Clone, Copy, PartialEq, Eq)]
pub enum Effect<'a> {
    Ignore,
    /// Get or allocate the account's slot, even for a removed account.
    Cancel(Kind),
    /// Get or allocate the slot and post using the ID-only notify overload.
    Post { kind: Kind, notification: ErrorPost<'a> },
    /// Get or allocate the SendFailed slot first, then look up the outbox and
    /// use `send_failure` to finish preparing the post.
    ResolveSendFailureOutbox { account: Account<'a>, failure: SendFailure<'a> },
}

#[derive(Clone, Copy, PartialEq, Eq)]
pub enum ContentTarget {
    EditServerSettings(ServerDirection),
    ViewFolder { folder_id: i64 },
    ViewFolderList,
    OpenMessagesChannelSettings,
}

/// Both renditions use a warning icon, the miscellaneous channel, the account
/// color and private visibility. Take fresh clock samples (private first,
/// then public if a public title is present).
/// Only the private rendition has ticker (title), body (big text), content
/// target, auto-cancel, error category, and silent fast-red-LED appearance.
#[derive(Clone, Copy, PartialEq, Eq)]
pub struct ErrorPost<'a> {
    pub channel: ChannelLabels,
    pub channel_version: i32,
    pub color: i32,
    pub title: NotificationLabel<'a>,
    pub body: NotificationLabel<'a>,
    pub public_title: Option<NotificationLabel<'static>>,
    pub content_target: ContentTarget,
}

pub const ERROR_LED_ARGB: u32 = 0xffff0000;
pub const ERROR_LED_ON_MS: i32 = 100;
pub const ERROR_LED_OFF_MS: i32 = 100;

pub fn reduce<'a>(event: Event<'a>, account: Option<Account<'a>>) -> Effect<'a> {
    match event {
        Event::ClearServerError(error, direction) => Effect::Cancel(server_kind(error, direction)),
        Event::ClearSendFailure => Effect::Cancel(Kind::SendFailed),
        Event::ShowServerError(error, direction) => {
            account.map_or(Effect::Ignore, |account| Effect::Post {
                kind: server_kind(error, direction),
                notification: post(
                    account,
                    labels::server_error_labels(error, account.name),
                    ContentTarget::EditServerSettings(direction),
                ),
            })
        }
        Event::ShowSendFailure(failure) => account.map_or(Effect::Ignore, |account| {
            Effect::ResolveSendFailureOutbox { account, failure }
        }),
    }
}

pub fn send_failure<'a>(
    account: Account<'_>,
    failure: SendFailure<'a>,
    outbox_folder_id: i64,
) -> ErrorPost<'a> {
    let target = if outbox_folder_id == -1 {
        ContentTarget::ViewFolderList
    } else {
        ContentTarget::ViewFolder { folder_id: outbox_folder_id }
    };
    post(
        account,
        labels::send_failure_labels(failure.outbox_status, failure.root_cause_message),
        target,
    )
}

const fn server_kind(error: labels::ServerError, direction: ServerDirection) -> Kind {
    use labels::ServerError::{Authentication, Certificate};
    use ServerDirection::{Incoming, Outgoing};
    match (error, direction) {
        (Certificate, Incoming) => Kind::CertificateErrorIncoming,
        (Certificate, Outgoing) => Kind::CertificateErrorOutgoing,
        (Authentication, Incoming) => Kind::AuthenticationErrorIncoming,
        (Authentication, Outgoing) => Kind::AuthenticationErrorOutgoing,
    }
}

fn post<'a>(
    account: Account<'_>,
    labels: ErrorLabels<'a>,
    content_target: ContentTarget,
) -> ErrorPost<'a> {
    ErrorPost {
        channel: ChannelLabels::Miscellaneous,
        channel_version: account.channel_version,
        color: account.color,
        title: labels.title,
        body: labels.body,
        public_title: Some(labels.public_title),
        content_target,
    }
}


/// Plan NotificationHelper's fallback for the account-aware notify overload,
/// called only when that overload catches a security exception. The host resolves
/// the Messages settings channel from the same account/channel version; a
/// fallback post must not invoke the account-aware overload again.
pub fn sound_permission_fallback<'a>(
    platform_has_notification_channels: bool,
    security_exception_message: Option<&str>,
    account: Option<Account<'a>>,
) -> Effect<'a> {
    if !platform_has_notification_channels
        || !security_exception_message.is_some_and(|message| message.contains("does not have permission to"))
    {
        return Effect::Ignore;
    }
    account.map_or(Effect::Ignore, |account| Effect::Post {
        kind: Kind::NewMailSummary,
        notification: ErrorPost {
            channel: ChannelLabels::Miscellaneous,
            channel_version: account.channel_version,
            color: account.color,
            title: NotificationLabel::NotifyErrorTitle,
            body: NotificationLabel::NotifyErrorText,
            public_title: None,
            content_target: ContentTarget::OpenMessagesChannelSettings,
        },
    })
}
