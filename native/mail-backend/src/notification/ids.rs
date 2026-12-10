//! Portable notification ID allocation. Account numbers come from the host.
use alloc::collections::BTreeMap;
use alloc::string::String;
use alloc::vec::Vec;

pub const PUSH_NOTIFICATION_ID: i32 = 1;
pub const BACKGROUND_WORK_NOTIFICATION_ID: i32 = 2;
pub const MAX_NUMBER_OF_NEW_MESSAGE_NOTIFICATIONS: usize = super::selection::MAX_ACTIVE_ROWS;
const NEW_MAIL_ID_COUNT: usize = MAX_NUMBER_OF_NEW_MESSAGE_NOTIFICATIONS + 1;
const FIRST_ACCOUNT_ID: i32 = 3;
const SINGLE_OFFSET: i32 = 7;
const IDS_PER_ACCOUNT: i32 = SINGLE_OFFSET + MAX_NUMBER_OF_NEW_MESSAGE_NOTIFICATIONS as i32;

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum AccountNotificationKind {
    SendFailed,
    CertificateErrorIncoming,
    CertificateErrorOutgoing,
    AuthenticationErrorIncoming,
    AuthenticationErrorOutgoing,
    Sync,
    NewMailSummary,
    SingleMessage,
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum NotificationIdError {
    UnknownAccount,
    InvalidAccountNumber(i32),
    AccountNumberOutOfRange(i32),
    MissingIndex,
    UnexpectedIndex,
    InvalidIndex(usize),
    NoAvailableSlot,
}

fn account_base(number: i32) -> Result<i32, NotificationIdError> {
    if number < 0 {
        return Err(NotificationIdError::InvalidAccountNumber(number));
    }
    // Require the entire block to fit before allocating any ID for an account.
    if number > (i32::MAX - (FIRST_ACCOUNT_ID + IDS_PER_ACCOUNT - 1)) / IDS_PER_ACCOUNT {
        return Err(NotificationIdError::AccountNumberOutOfRange(number));
    }
    Ok(FIRST_ACCOUNT_ID + number * IDS_PER_ACCOUNT)
}

fn offset(kind: AccountNotificationKind, index: Option<usize>) -> Result<i32, NotificationIdError> {
    use AccountNotificationKind::*;
    match (kind, index) {
        (SingleMessage, None) => Err(NotificationIdError::MissingIndex),
        (SingleMessage, Some(index)) if index < MAX_NUMBER_OF_NEW_MESSAGE_NOTIFICATIONS => {
            Ok(SINGLE_OFFSET + index as i32)
        }
        (SingleMessage, Some(index)) => Err(NotificationIdError::InvalidIndex(index)),
        (_, Some(_)) => Err(NotificationIdError::UnexpectedIndex),
        (SendFailed, None) => Ok(0),
        (CertificateErrorIncoming, None) => Ok(1),
        (CertificateErrorOutgoing, None) => Ok(2),
        (AuthenticationErrorIncoming, None) => Ok(3),
        (AuthenticationErrorOutgoing, None) => Ok(4),
        (Sync, None) => Ok(5),
        (NewMailSummary, None) => Ok(6),
    }
}

pub fn notification_id(
    account_number: i32,
    kind: AccountNotificationKind,
    index: Option<usize>,
) -> Result<i32, NotificationIdError> {
    let offset = offset(kind, index)?;
    Ok(account_base(account_number)? + offset)
}

pub fn single_message_notification_id(
    account_number: i32,
    index: usize,
) -> Result<i32, NotificationIdError> {
    notification_id(
        account_number,
        AccountNotificationKind::SingleMessage,
        Some(index),
    )
}

/// Single-message IDs in slot order, then the summary ID.
pub fn all_new_mail_ids(account_number: i32) -> Result<[i32; NEW_MAIL_ID_COUNT], NotificationIdError> {
    Ok(all_new_mail_ids_for_base(account_base(account_number)?))
}

fn all_new_mail_ids_for_base(base: i32) -> [i32; NEW_MAIL_ID_COUNT] {
    let first = base + SINGLE_OFFSET;
    core::array::from_fn(|index| {
        if index == MAX_NUMBER_OF_NEW_MESSAGE_NOTIFICATIONS {
            first - 1
        } else {
            first + index as i32
        }
    })
}

/// Occupied IDs are compared verbatim; restored IDs need not belong to the
/// account's current block.
pub fn first_available_single_message_id(
    account_number: i32,
    ids_in_use: impl IntoIterator<Item = i32>,
) -> Result<i32, NotificationIdError> {
    let first = account_base(account_number)? + SINGLE_OFFSET;
    let last = first + (MAX_NUMBER_OF_NEW_MESSAGE_NOTIFICATIONS - 1) as i32;
    let mut occupied = 0u16;
    for id in ids_in_use {
        if (first..=last).contains(&id) {
            occupied |= 1 << (id - first);
        }
    }
    let index = occupied.trailing_ones() as usize;
    if index == MAX_NUMBER_OF_NEW_MESSAGE_NOTIFICATIONS {
        return Err(NotificationIdError::NoAvailableSlot);
    }
    Ok(first + index as i32)
}

#[derive(Debug, Default)]
pub struct AccountNotificationIdRegistry {
    last_known_account_numbers: BTreeMap<String, i32>,
}

impl AccountNotificationIdRegistry {
    pub fn get_or_allocate(
        &mut self,
        account_id: &str,
        current_account_number: Option<i32>,
        kind: AccountNotificationKind,
        index: Option<usize>,
    ) -> Result<i32, NotificationIdError> {
        let offset = offset(kind, index)?;
        let base = self
            .account_base(account_id, current_account_number)?
            .ok_or(NotificationIdError::UnknownAccount)?;
        Ok(base + offset)
    }

    /// A deleted account can still cancel its last-known block. An account
    /// whose number was never observed has no fallback IDs.
    pub fn get_all_new_mail_notification_ids(
        &mut self,
        account_id: &str,
        current_account_number: Option<i32>,
    ) -> Result<Vec<i32>, NotificationIdError> {
        match self.account_base(account_id, current_account_number)? {
            Some(base) => Ok(all_new_mail_ids_for_base(base).to_vec()),
            None => Ok(Vec::new()),
        }
    }

    fn account_base(
        &mut self,
        account_id: &str,
        current_account_number: Option<i32>,
    ) -> Result<Option<i32>, NotificationIdError> {
        match current_account_number {
            Some(number) => {
                let base = account_base(number)?;
                match self.last_known_account_numbers.get_mut(account_id) {
                    Some(previous) => *previous = number,
                    None => {
                        self.last_known_account_numbers
                            .insert(String::from(account_id), number);
                    }
                }
                Ok(Some(base))
            }
            None => self
                .last_known_account_numbers
                .get(account_id)
                .copied()
                .map(account_base)
                .transpose(),
        }
    }
}
