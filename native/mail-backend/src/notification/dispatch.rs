//! Effects of a delivered notification action, separate from pending-intent
//! construction. The host decodes and authenticates the payload, resolves live
//! spam prerequisites and executes the resulting effects in order.

use super::actions::ServiceTarget;

#[derive(Clone, Copy, PartialEq, Eq)]
pub enum Action {
    Service(ServiceTarget),
    /// Open the existing reply composer. This does not send or cancel mail.
    Reply,
}

#[derive(Clone, Copy, PartialEq, Eq)]
pub struct MessageRef<'a> {
    pub account_id: &'a str,
    pub folder_id: i64,
    pub uid: &'a str,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Flag {
    Seen,
    Flagged,
}

/// Snapshot only: the adapter owns account lookup, move-capability checks and
/// checking that the configured destination exists. Do not cache across actions.
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub struct SpamState {
    pub folder_id: Option<i64>,
    pub confirm_spam: bool,
    pub can_move: bool,
    pub folder_exists: bool,
}

#[derive(Clone, Copy, PartialEq, Eq)]
pub enum Operation<'a> {
    None,
    SetFlag { flag: Flag, messages: &'a [MessageRef<'a>] },
    Delete(&'a [MessageRef<'a>]),
    Archive(&'a [MessageRef<'a>]),
    MoveToSpam { message: &'a MessageRef<'a>, folder_id: i64 },
    OpenReply(&'a MessageRef<'a>),
}

#[derive(Clone, Copy, PartialEq, Eq)]
pub enum Cancellation<'a> {
    None,
    Account,
    Message(&'a MessageRef<'a>),
    Batch(&'a [MessageRef<'a>]),
}

#[derive(Clone, Copy, PartialEq, Eq)]
pub struct DispatchPlan<'a> {
    pub operation: Operation<'a>,
    /// Execute after the operation is accepted; a rejected action retains its notification.
    pub cancellation: Cancellation<'a>,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Rejection {
    MissingAccount,
    InvalidReference,
    AccountMismatch,
    MissingSpamFolder,
    SpamConfirmationRequired,
    MoveUnavailable,
    SpamFolderUnavailable,
}

/// `single` distinguishes absent from present-but-malformed. For cancellation,
/// a present single payload takes precedence over the batch; only an explicit
/// dismissal without message extras targets the entire account. The host supplies
/// the canonical account ID and already-decoded batch members (legacy drops
/// malformed entries).
pub fn plan<'a>(
    action: Action,
    account_id: &str,
    single: Option<Option<&'a MessageRef<'a>>>,
    batch: Option<&'a [MessageRef<'a>]>,
    spam: SpamState,
) -> Result<DispatchPlan<'a>, Rejection> {
    if account_id.is_empty() {
        return Err(Rejection::MissingAccount);
    }

    let require_single = || {
        let message = single.flatten().ok_or(Rejection::InvalidReference)?;
        validate(message, account_id)?;
        Ok::<_, Rejection>(message)
    };
    let require_batch = || {
        let messages = batch.ok_or(Rejection::InvalidReference)?;
        for message in messages {
            validate(message, account_id)?;
        }
        Ok::<_, Rejection>(messages)
    };

    let operation = match action {
        Action::Service(ServiceTarget::MarkAsRead) => {
            Operation::SetFlag { flag: Flag::Seen, messages: require_batch()? }
        }
        Action::Service(ServiceTarget::Star) => {
            Operation::SetFlag { flag: Flag::Flagged, messages: require_batch()? }
        }
        Action::Service(ServiceTarget::Delete) => Operation::Delete(require_batch()?),
        Action::Service(ServiceTarget::Archive) => Operation::Archive(require_batch()?),
        Action::Service(ServiceTarget::Spam) => {
            let message = require_single()?;
            let folder_id = spam.folder_id.ok_or(Rejection::MissingSpamFolder)?;
            if spam.confirm_spam {
                return Err(Rejection::SpamConfirmationRequired);
            }
            if !spam.can_move {
                return Err(Rejection::MoveUnavailable);
            }
            if !spam.folder_exists {
                return Err(Rejection::SpamFolderUnavailable);
            }
            Operation::MoveToSpam { message, folder_id }
        }
        Action::Service(ServiceTarget::Dismiss) => Operation::None,
        Action::Reply => {
            return Ok(DispatchPlan {
                operation: Operation::OpenReply(require_single()?),
                cancellation: Cancellation::None,
            });
        }
    };

    let cancellation = match single {
        Some(Some(message)) => {
            validate(message, account_id)?;
            Cancellation::Message(message)
        }
        Some(None) => Cancellation::None,
        None if batch.is_some() => Cancellation::Batch(require_batch()?),
        None => Cancellation::Account, // Only Dismiss reaches this branch.
    };
    Ok(DispatchPlan { operation, cancellation })
}

fn validate(message: &MessageRef<'_>, account_id: &str) -> Result<(), Rejection> {
    if message.account_id != account_id {
        return Err(Rejection::AccountMismatch);
    }
    Ok(())
}
