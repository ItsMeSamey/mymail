//! Portable decisions for account synchronization and background-work notifications.
//! The host owns account snapshots, ID allocation, clocks and delivery.

use super::actions::{self, ActionPlan};

#[derive(Clone, Copy, PartialEq, Eq)]
pub struct Account<'a> {
    pub name: &'a str,
    pub color: i32,
    pub channel_version: i32,
}

#[derive(Clone, Copy, PartialEq, Eq)]
pub struct Folder<'a> {
    pub id: i64,
    pub name: &'a str,
}

#[derive(Clone, Copy, PartialEq, Eq)]
pub enum Event<'a> {
    ShowSending,
    ShowFetching(Option<Folder<'a>>),
    ClearSending,
    ClearFetching,
}

#[derive(Clone, Copy, PartialEq, Eq)]
pub enum Effect<'a> {
    Ignore,
    /// Get or allocate the same account Sync ID used for both kinds of post,
    /// even when account lookup failed or the account was removed.
    CancelSync,
    /// Get or allocate the account Sync ID, then resolve the outbox; only post
    /// after `sending` successfully completes this plan.
    ResolveSendingOutbox(Account<'a>),
    /// Get or allocate the account Sync ID and post with the helper's
    /// ID-only overload (no account notification-sound fallback).
    PostSync(SyncPost<'a>),
}

/// ID allocation and all other side effects are performed by the host.
pub fn reduce<'a>(event: Event<'a>, account: Option<Account<'a>>) -> Effect<'a> {
    match event {
        Event::ClearSending | Event::ClearFetching => Effect::CancelSync,
        Event::ShowSending => account.map_or(Effect::Ignore, Effect::ResolveSendingOutbox),
        Event::ShowFetching(folder) => {
            account.map_or(Effect::Ignore, |account| Effect::PostSync(fetching(account, folder)))
        }
    }
}

#[derive(Clone, Copy, PartialEq, Eq)]
pub enum Title {
    SendingMail,
    CheckingMail,
}

#[derive(Clone, Copy, PartialEq, Eq)]
pub enum Icon {
    SendingMail,
    Push,
    CheckingMail,
    BackgroundWork,
}

#[derive(Clone, Copy, PartialEq, Eq)]
pub enum Body<'a> {
    AccountName(&'a str),
    /// Join with the localized checking-mail separator.
    AccountAndFolder { account: &'a str, folder: &'a str },
}

#[derive(Clone, Copy, PartialEq, Eq)]
pub enum Ticker<'a> {
    SendingMail { account: &'a str },
    CheckingMail { account: &'a str, folder: &'a str },
}

/// Both versions use the account's miscellaneous channel and color, private
/// visibility and a fresh clock sample (private first, then public). The private
/// notification is ongoing. The public version contains only the title and
/// its own icon and has neither service category nor ongoing status.
#[derive(Clone, Copy, PartialEq, Eq)]
pub struct SyncPost<'a> {
    pub channel_version: i32,
    pub color: i32,
    pub title: Title,
    pub icon: Icon,
    pub public_icon: Icon,
    pub body: Body<'a>,
    pub ticker: Option<Ticker<'a>>,
    pub content_action: Option<ActionPlan>,
    pub service_category: bool,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct OutboxNotConfigured;

/// The legacy controller rejects the exact sentinel -1 after allocating the
/// ID. Do not suppress this error or reject otherwise valid folder values.
pub fn sending(account: Account<'_>, outbox_id: i64) -> Result<SyncPost<'_>, OutboxNotConfigured> {
    if outbox_id == -1 {
        return Err(OutboxNotConfigured);
    }
    Ok(SyncPost {
        channel_version: account.channel_version,
        color: account.color,
        title: Title::SendingMail,
        icon: Icon::SendingMail,
        public_icon: Icon::SendingMail,
        body: Body::AccountName(account.name),
        ticker: Some(Ticker::SendingMail { account: account.name }),
        content_action: Some(actions::folder(outbox_id)),
        service_category: false,
    })
}

fn fetching<'a>(account: Account<'a>, folder: Option<Folder<'a>>) -> SyncPost<'a> {
    SyncPost {
        channel_version: account.channel_version,
        color: account.color,
        title: Title::CheckingMail,
        icon: Icon::Push,
        public_icon: Icon::CheckingMail,
        body: folder.map_or(Body::AccountName(account.name), |folder| Body::AccountAndFolder {
            account: account.name,
            folder: folder.name,
        }),
        ticker: folder.map(|folder| Ticker::CheckingMail {
            account: account.name,
            folder: folder.name,
        }),
        content_action: folder.map(|folder| actions::folder(folder.id)),
        service_category: true,
    }
}

pub const BACKGROUND_WORK_NOTIFICATION_ID: i32 = 2;

#[derive(Clone, Copy, PartialEq, Eq)]
pub enum Priority {
    Minimum,
}

/// Construct on the global miscellaneous channel without posting. Only the
/// supplied title is displayed; no account, content action or public version.
#[derive(Clone, Copy, PartialEq, Eq)]
pub struct BackgroundWork<'a> {
    pub notification_id: i32,
    pub title: &'a str,
    pub icon: Icon,
    pub ongoing: bool,
    pub silent: bool,
    pub priority: Priority,
    pub badge_icon_enabled: bool,
    pub local_only: bool,
    pub show_when: bool,
}

pub const fn background_work(title: &str) -> BackgroundWork<'_> {
    BackgroundWork {
        notification_id: BACKGROUND_WORK_NOTIFICATION_ID,
        title,
        icon: Icon::BackgroundWork,
        ongoing: true,
        silent: true,
        priority: Priority::Minimum,
        badge_icon_enabled: false,
        local_only: true,
        show_when: false,
    }
}
