//! Pure new-mail summary and base presentation. The store supplies active rows
//! in display order and the adapter retains ownership of content and effects.

use alloc::string::String;

use super::grouping::new_mail_group_key;

const MAX_INBOX_LINES: usize = 5;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct NotificationCounts {
    pub active: usize,
    pub inactive: usize,
}

impl NotificationCounts {
    pub const fn total(self) -> usize {
        self.active.saturating_add(self.inactive)
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum SummaryPhoneAction {
    MarkAsRead,
    Delete,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum SummaryWearAction {
    MarkAsRead,
    Delete,
    Archive,
}

#[derive(Clone, Copy, PartialEq, Eq)]
pub enum SummaryStyle<'a, Row> {
    Single {
        row: &'a Row,
        /// Legacy data flag, not a privacy switch. The renderer still supplies
        /// the private single summary with a one-message public version.
        add_lock_screen_notification: bool,
    },
    Inbox {
        /// Prefix used to display summary text.
        lines: &'a [(i64, Row)],
        /// Include every active row, not just the visible lines, in action targets.
        action_rows: &'a [(i64, Row)],
        additional_messages_count: usize,
        phone_actions: &'static [SummaryPhoneAction],
        wear_actions: &'static [SummaryWearAction],
    },
}

#[derive(Clone, Copy, PartialEq, Eq)]
pub struct SummaryNotification<'a, Row> {
    pub notification_id: i32,
    pub is_silent: bool,
    pub timestamp: i64,
    pub style: SummaryStyle<'a, Row>,
}

/// Kotlin's legacy account-number ID layout: three reserved IDs, sixteen
/// IDs per account (seven miscellaneous plus nine individual mail slots),
/// and the summary at offset six. JVM Int arithmetic wraps.
pub const fn legacy_summary_notification_id(account_number: i32) -> i32 {
    account_number.wrapping_mul(16).wrapping_add(9)
}

fn summary_wear_actions(
    has_archive_folder: bool,
    confirm_delete: bool,
) -> &'static [SummaryWearAction] {
    use SummaryWearAction::{Archive, Delete, MarkAsRead};

    match (has_archive_folder, confirm_delete) {
        (false, true) => &[MarkAsRead],
        (false, false) => &[MarkAsRead, Delete],
        (true, true) => &[MarkAsRead, Archive],
        (true, false) => &[MarkAsRead, Delete, Archive],
    }
}

/// A single active row uses the registry ID and the ordinary single-message
/// action plan. The caller supplies the registry lookup lazily; an inbox or
/// empty result must not allocate through the registry. Row content and
/// reference values remain opaque, including any platform text spans.
pub fn create_summary_notification<Row>(
    active_rows: &[(i64, Row)],
    inactive_count: usize,
    account_number: i32,
    single_summary_id: impl FnOnce() -> i32,
    silent: bool,
    has_archive_folder: bool,
    confirm_delete: bool,
) -> Option<SummaryNotification<'_, Row>> {
    let (timestamp, first_row) = active_rows.first()?;
    let (notification_id, style) = if active_rows.len() == 1 {
        (
            single_summary_id(),
            SummaryStyle::Single {
                row: first_row,
                add_lock_screen_notification: false,
            },
        )
    } else {
        let counts = NotificationCounts {
            active: active_rows.len(),
            inactive: inactive_count,
        };
        (
            legacy_summary_notification_id(account_number),
            SummaryStyle::Inbox {
                lines: &active_rows[..active_rows.len().min(MAX_INBOX_LINES)],
                action_rows: active_rows,
                // Legacy SDK counts over five total, not over the displayed lines.
                additional_messages_count: counts.total().saturating_sub(MAX_INBOX_LINES),
                phone_actions: &[SummaryPhoneAction::MarkAsRead, SummaryPhoneAction::Delete],
                wear_actions: summary_wear_actions(has_archive_folder, confirm_delete),
            },
        )
    };

    Some(SummaryNotification {
        notification_id,
        is_silent: silent,
        timestamp: *timestamp,
        style,
    })
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum NotificationLight {
    Disabled,
    AccountColor,
    SystemDefaultColor,
    White,
    Red,
    Green,
    Blue,
    Yellow,
    Cyan,
    Magenta,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum LedColor {
    /// The adapter maps this to its own default color sentinel.
    SystemDefault,
    Argb(i32),
}

impl NotificationLight {
    const fn color(self, account_color: i32) -> Option<LedColor> {
        let rgb = match self {
            Self::Disabled => return None,
            Self::SystemDefaultColor => return Some(LedColor::SystemDefault),
            Self::AccountColor => account_color,
            Self::White => 0xFFFFFF,
            Self::Red => 0xFF0000,
            Self::Green => 0x00FF00,
            Self::Blue => 0x0000FF,
            Self::Yellow => 0xFFFF00,
            Self::Cyan => 0x00FFFF,
            Self::Magenta => 0xFF00FF,
        };
        Some(LedColor::Argb(rgb | 0xFF00_0000_u32 as i32))
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct NotificationAppearancePreferences<'a> {
    pub ring_enabled: bool,
    pub ringtone: Option<&'a str>,
    pub vibration_enabled: bool,
    /// Already-expanded delays in milliseconds from the vibration setting.
    pub vibration_pattern: &'a [i64],
    pub light: NotificationLight,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct NotificationAppearance<'a> {
    pub ringtone: Option<&'a str>,
    pub vibration_pattern: Option<&'a [i64]>,
    pub led_color: Option<LedColor>,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum LockScreenNotification {
    MessageCount,
}

#[derive(Clone, Copy, PartialEq, Eq)]
pub struct NotificationAccount<'a, AccountId> {
    pub id: AccountId,
    pub number: i32,
    pub name: Option<&'a str>,
    pub email: &'a str,
    pub messages_channel_version: i32,
    pub color: i32,
    pub appearance: NotificationAppearancePreferences<'a>,
}

#[derive(Clone, PartialEq, Eq)]
pub struct BaseNotification<'a, AccountId> {
    pub account_id: AccountId,
    pub account_name: &'a str,
    pub messages_channel_version: i32,
    pub group_key: String,
    pub color: i32,
    pub new_messages_count: usize,
    pub lock_screen_notification: LockScreenNotification,
    pub appearance: NotificationAppearance<'a>,
}

pub fn create_base_notification<AccountId>(
    account: NotificationAccount<'_, AccountId>,
    counts: NotificationCounts,
) -> BaseNotification<'_, AccountId> {
    let settings = account.appearance;
    let account_name = account
        .name
        .filter(|name| {
            // Kotlin/JVM isBlank combines Character.isWhitespace and isSpaceChar.
            name.chars().any(|c| {
                !((c.is_whitespace() && c != '\u{0085}') || matches!(c, '\u{001c}'..='\u{001f}'))
            })
        })
        .unwrap_or(account.email);

    BaseNotification {
        account_id: account.id,
        account_name,
        messages_channel_version: account.messages_channel_version,
        group_key: new_mail_group_key(account.number),
        color: account.color,
        new_messages_count: counts.total(),
        lock_screen_notification: LockScreenNotification::MessageCount,
        appearance: NotificationAppearance {
            ringtone: if settings.ring_enabled {
                settings.ringtone
            } else {
                None
            },
            vibration_pattern: settings.vibration_enabled.then_some(settings.vibration_pattern),
            led_color: settings.light.color(account.color),
        },
    }
}
