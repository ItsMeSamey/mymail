//! Typed schema for the existing persisted pending-command rows.

use alloc::{string::String, vec::Vec};
use core::fmt;

use super::scope::Scope;

/// A Java string, including isolated UTF-16 surrogates admitted by the old JSON reader.
pub type JavaString = Vec<u16>;
pub type UidList = Vec<Option<JavaString>>;
/// Encounter order is preserved; a map value can be null in a historical row.
pub type UidMap = Vec<(JavaString, Option<JavaString>)>;

#[derive(Clone, Default, Eq, PartialEq)]
pub struct FolderMutation {
    pub mailbox_scope: Option<Scope>,
    pub source_server_id: Option<JavaString>,
    pub destination_server_id: Option<JavaString>,
    pub uid_validity: Option<i64>,
    pub needs_review: bool,
    pub review_id: Option<JavaString>,
    pub reported_folders: Option<Vec<Option<i64>>>,
    pub transfer_started: bool,
    pub transfer_without_uid_map: bool,
    pub moved_uid_validity: Option<i64>,
    pub moved_uids: Option<UidMap>,
}

#[derive(Clone, Eq, PartialEq)]
pub enum Command {
    Append {
        folder_id: i64,
        uid: Option<JavaString>,
    },
    Replace {
        folder_id: i64,
        upload_message_id: i64,
        delete_message_id: i64,
        upload_local_uid: Option<JavaString>,
        upload_message_identity: Option<JavaString>,
        delete_message_identity: Option<JavaString>,
    },
    MarkAllAsRead {
        folder_id: i64,
        local_only: bool,
        mutation: FolderMutation,
    },
    SetFlag {
        folder_id: i64,
        new_state: bool,
        flag: Option<Flag>,
        uids: Option<UidList>,
        mutation: FolderMutation,
    },
    Delete {
        folder_id: i64,
        uids: Option<UidList>,
        mutation: FolderMutation,
    },
    Expunge {
        folder_id: i64,
        mutation: FolderMutation,
    },
    MoveOrCopy {
        src_folder_id: i64,
        dest_folder_id: i64,
        is_copy: bool,
        uids: Option<UidList>,
        new_uid_map: Option<UidMap>,
        mutation: FolderMutation,
    },
    MoveAndMarkAsRead {
        src_folder_id: i64,
        dest_folder_id: i64,
        new_uid_map: Option<UidMap>,
        mutation: FolderMutation,
    },
    EmptySpam {
        folder_id: i64,
        folder_server_id: Option<JavaString>,
        mailbox_scope: Option<Scope>,
    },
    EmptyTrash {
        folder_id: i64,
        folder_server_id: Option<JavaString>,
        mailbox_scope: Option<Scope>,
    },
}

impl Command {
    pub const fn command_name(&self) -> &'static str {
        match self {
            Self::Append { .. } => "append",
            Self::Replace { .. } => "replace",
            Self::MarkAllAsRead { .. } => "mark_all_as_read",
            Self::SetFlag { .. } => "set_flag",
            Self::Delete { .. } => "delete",
            Self::Expunge { .. } => "expunge",
            Self::MoveOrCopy { .. } => "move_or_copy",
            Self::MoveAndMarkAsRead { .. } => "move_and_mark_as_read",
            Self::EmptySpam { .. } => "empty_spam",
            Self::EmptyTrash { .. } => "empty_trash",
        }
    }
}

macro_rules! flags {
    ($($variant:ident = $name:literal),+ $(,)?) => {
        #[derive(Clone, Copy, Debug, Eq, PartialEq)]
        pub enum Flag { $($variant),+ }

        impl Flag {
            pub const fn name(self) -> &'static str {
                match self { $(Self::$variant => $name),+ }
            }

            pub fn from_name(name: &str) -> Option<Self> {
                match name { $($name => Some(Self::$variant),)+ _ => None }
            }
        }
    };
}

flags! {
    Deleted = "DELETED",
    Seen = "SEEN",
    Answered = "ANSWERED",
    Flagged = "FLAGGED",
    Draft = "DRAFT",
    Recent = "RECENT",
    Forwarded = "FORWARDED",
    XDestroyed = "X_DESTROYED",
    XSendFailed = "X_SEND_FAILED",
    XSendInProgress = "X_SEND_IN_PROGRESS",
    XDownloadedFull = "X_DOWNLOADED_FULL",
    XDownloadedPartial = "X_DOWNLOADED_PARTIAL",
    XRemoteCopyStarted = "X_REMOTE_COPY_STARTED",
    XMigratedFromV50 = "X_MIGRATED_FROM_V50",
    XDraftOpenpgpInline = "X_DRAFT_OPENPGP_INLINE",
    XSubjectDecrypted = "X_SUBJECT_DECRYPTED",
}

#[derive(Clone, Eq, PartialEq)]
pub struct Record {
    /// Authoritative SQLite row ID, not the historical JSON field.
    pub database_id: i64,
    pub command: Command,
}

/// Command payload produced by the typed encoder. Database queue ownership and
/// row insertion remain with the caller.
#[non_exhaustive]
pub struct EncodedCommand {
    pub name: &'static str,
    pub data: String,
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum Error {
    UnknownCommand,
    InvalidJson,
    InvalidField,
    InvalidFlag,
    DuplicateKey,
    LimitExceeded,
}

impl fmt::Display for Error {
    fn fmt(&self, out: &mut fmt::Formatter<'_>) -> fmt::Result {
        out.write_str(match self {
            Self::UnknownCommand => "Unsupported pending command type",
            Self::InvalidJson => "Invalid pending command JSON",
            Self::InvalidField => "Invalid pending command field",
            Self::InvalidFlag => "Invalid pending command flag",
            Self::DuplicateKey => "Duplicate pending command map key",
            Self::LimitExceeded => "Pending command JSON limit exceeded",
        })
    }
}

impl core::error::Error for Error {}
