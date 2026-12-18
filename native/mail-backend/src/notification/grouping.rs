//! Stable new-mail group keys and the ordered legacy notification eligibility policy.

use alloc::string::String;

const GROUP_KEY_PREFIX: &[u8] = b"newMailNotifications-";
pub const MAX_GROUP_KEY_LEN: usize = GROUP_KEY_PREFIX.len() + 11;

/// Writes the Android new-mail group key as ASCII without a terminator. An
/// undersized output is left unchanged. Uses the signed legacy account number,
/// not the account UUID or a process-local notification ID.
pub fn write_group_key(account_number: i32, output: &mut [u8]) -> Option<usize> {
    let mut digits = [0_u8; 11];
    let mut start = digits.len();
    let mut magnitude = account_number.unsigned_abs();
    loop {
        start -= 1;
        digits[start] = b'0' + (magnitude % 10) as u8;
        magnitude /= 10;
        if magnitude == 0 {
            break;
        }
    }
    if account_number < 0 {
        start -= 1;
        digits[start] = b'-';
    }
    let len = GROUP_KEY_PREFIX.len() + digits.len() - start;
    let (prefix, number) = output.get_mut(..len)?.split_at_mut(GROUP_KEY_PREFIX.len());
    prefix.copy_from_slice(GROUP_KEY_PREFIX);
    number.copy_from_slice(&digits[start..]);
    Some(len)
}

/// Returns the Android new-mail group key as an owned string.
pub fn new_mail_group_key(account_number: i32) -> String {
    let mut bytes = [0; MAX_GROUP_KEY_LEN];
    let len = write_group_key(account_number, &mut bytes).expect("group key fits maximum length");
    String::from(core::str::from_utf8(&bytes[..len]).expect("group key is ASCII"))
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct AccountNotificationPolicy {
    pub notify_new_mail: bool,
    pub notify_self: bool,
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct NotificationCandidate {
    pub account: Option<AccountNotificationPolicy>,
    pub folder_visible: bool,
    pub folder_notifications_enabled: bool,
    pub old_message: bool,
    pub seen_message: bool,
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum Eligibility {
    Eligible,
    MissingAccount,
    NotificationsDisabled,
    HiddenFolder,
    FolderNotificationsDisabled,
    OldMessage,
    SeenMessage,
    SelfNotificationsDisabled,
    NeedsSenderIdentityCheck,
}

/// Returns the first rejection in legacy order. When the result requests an
/// identity comparison, the caller can perform it locally and call
/// `resolve_sender_identity`; addresses need not cross the policy boundary.
pub const fn notification_eligibility(candidate: NotificationCandidate) -> Eligibility {
    let Some(account) = candidate.account else {
        return Eligibility::MissingAccount;
    };
    if !account.notify_new_mail {
        Eligibility::NotificationsDisabled
    } else if !candidate.folder_visible {
        Eligibility::HiddenFolder
    } else if !candidate.folder_notifications_enabled {
        Eligibility::FolderNotificationsDisabled
    } else if candidate.old_message {
        Eligibility::OldMessage
    } else if candidate.seen_message {
        Eligibility::SeenMessage
    } else if account.notify_self {
        Eligibility::Eligible
    } else {
        Eligibility::NeedsSenderIdentityCheck
    }
}

impl Eligibility {
    /// Resolves the deferred identity check without overriding previous results.
    pub const fn resolve_sender_identity(self, sender_matches_identity: bool) -> Self {
        match self {
            Self::NeedsSenderIdentityCheck if sender_matches_identity => {
                Self::SelfNotificationsDisabled
            }
            Self::NeedsSenderIdentityCheck => Self::Eligible,
            decision => decision,
        }
    }
}
