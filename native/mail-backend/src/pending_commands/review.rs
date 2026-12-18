//! Read-only review projection. The owner performs the compare-and-swap
//! binding or discard in its account transaction. This is not a replay path.
use super::{encode, Command, Flag, FolderMutation, JavaString, Record, Scope, UidList, UidMap};
use alloc::{collections::BTreeSet, string::String};

#[repr(u8)]
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Operation { Delete, Move, Copy, Read, Unread, Flag, Expunge, MarkFolderRead, EmptySpam, EmptyTrash }
#[repr(u8)]
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Disposition { Unconfirmed, Uncertain, Acknowledged, Partial }

/// Held empty operations are reviewable in an unrelated folder only if their
/// original folder key no longer addresses the same mailbox. The caller
/// supplies exact Android string equality (not SQLite collation).
pub fn empty_disposition(displayed: i64, target: i64, found_display: bool, target_matches: bool) -> i32 {
    if !found_display { -1 }
    else if target <= 0 || !target_matches { 5 } // OriginalFolderUnavailable
    else if target == displayed { 4 } // UnreadableMailbox
    else { -1 }
}

/// Digest recipes refer to slots of a host DTO, not to mailbox strings as
/// inputs. 'f' requires byte-length framing; 'r' emits exact raw fields.
/// The platform still implements Unicode conversion and SHA-256.
pub const HELD_PROOF: &str = "rabc";
pub const EMPTY_PROOF: &str = "ffgdceakhijb";

pub enum Review {
    Bind,
    Empty { operation: Operation, folder: i64, server: Option<JavaString> },
    Held {
        operation: Operation,
        disposition: Disposition,
        source: Option<JavaString>,
        destination: Option<JavaString>,
        first_uid: Option<JavaString>,
        count: usize,
        canonical: String,
        archive_as: Option<JavaString>,
    },
}

fn evidence(m: &FolderMutation, expected: Option<&UidMap>) -> Disposition {
    use Disposition::*;
    if !m.transfer_started { return Unconfirmed; }
    if m.transfer_without_uid_map { return Acknowledged; }
    let Some(received) = m.moved_uids.as_ref() else { return Uncertain };
    let Some(expected) = expected else { return Partial };
    if received.is_empty() || expected.len() != received.len() || m.moved_uid_validity.is_none() {
        return Partial;
    }
    let mut sources: BTreeSet<_> = expected.iter().map(|pair| &pair.0).collect();
    let mut destinations = BTreeSet::new();
    for (source, destination) in received {
        if !sources.remove(source) || !destinations.insert(destination) { return Partial; }
    }
    Acknowledged
}

pub fn project(mut record: Record, folder: i64, generation: Option<JavaString>) -> Option<Review> {
    use Command::*;
    let spam = matches!(&record.command, EmptySpam { .. });
    let (op, mutation, map, list): (_, _, Option<&UidMap>, Option<&UidList>) = match &mut record.command {
        EmptySpam { folder_id, folder_server_id, mailbox_scope }
        | EmptyTrash { folder_id, folder_server_id, mailbox_scope } => {
            let unreadable = match mailbox_scope {
                Some(Scope::Known(_)) => false,
                Some(Scope::Held(_)) => true,
                None => *folder_id != 0 || folder_server_id.is_some(),
            };
            return unreadable.then(|| Review::Empty {
                operation: if spam { Operation::EmptySpam } else { Operation::EmptyTrash },
                folder: *folder_id, server: folder_server_id.take(),
            });
        }
        MoveOrCopy { src_folder_id, dest_folder_id, is_copy, new_uid_map, uids, mutation }
            if folder == *src_folder_id || folder == *dest_folder_id =>
            (if *is_copy { Operation::Copy } else { Operation::Move }, mutation, new_uid_map.as_ref(), uids.as_ref()),
        MoveAndMarkAsRead { src_folder_id, dest_folder_id, new_uid_map, mutation }
            if folder == *src_folder_id || folder == *dest_folder_id =>
            (Operation::Move, mutation, new_uid_map.as_ref(), None),
        Delete { folder_id, uids, mutation } if *folder_id == folder =>
            (Operation::Delete, mutation, None, uids.as_ref()),
        SetFlag { folder_id, flag, new_state, uids, mutation } if *folder_id == folder => {
            let op = match (flag, *new_state) {
                (Some(Flag::Seen), true) => Operation::Read,
                (Some(Flag::Seen), false) => Operation::Unread,
                _ => Operation::Flag,
            };
            (op, mutation, None, uids.as_ref())
        }
        Expunge { folder_id, mutation } if *folder_id == folder =>
            (Operation::Expunge, mutation, None, None),
        MarkAllAsRead { folder_id, mutation, .. } if *folder_id == folder =>
            (Operation::MarkFolderRead, mutation, None, None),
        _ => return None,
    };
    if !mutation.needs_review { return None; }
    if mutation.review_id.is_none() {
        let Some(generation) = generation else { return Some(Review::Bind) };
        mutation.review_id = Some(generation);
    }
    let (first_uid, count) = match (map, list) {
        (Some(pairs), _) => (pairs.first().map(|pair| pair.0.clone()), pairs.len()),
        (None, Some(ids)) => (ids.first().cloned().flatten(), ids.len()),
        _ => (None, 0),
    };
    Some(Review::Held {
        operation: op, disposition: evidence(mutation, map), first_uid, count,
        source: mutation.source_server_id.clone(), destination: mutation.destination_server_id.clone(),
        archive_as: if mutation.transfer_started { mutation.review_id.clone() } else { None },
        canonical: encode(&record).data,
    })
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::pending_commands::decode;

    #[test]
    fn empty_disposition_does_not_offer_extant_foreign_mailboxes() {
        assert_eq!(empty_disposition(7, 7, false, true), -1);
        assert_eq!(empty_disposition(7, 7, true, true), 4);
        assert_eq!(empty_disposition(7, i64::MAX, true, true), -1);
        assert_eq!(empty_disposition(7, i64::MAX, true, false), 5);
        assert_eq!(empty_disposition(7, 0, true, true), 5);
        assert_eq!(HELD_PROOF, "rabc");
        assert_eq!(EMPTY_PROOF, "ffgdceakhijb");
    }

    #[test]
    fn projection_binds_only_the_requested_folder_and_keeps_its_generation() {
        let row = decode(9, "set_flag", r#"{"folderId":2,"flag":"SEEN","newState":true,"uids":["42"],"needsReview":true}"#).unwrap();
        assert!(project(row.clone(), 3, None).is_none());
        assert!(matches!(project(row.clone(), 2, None), Some(Review::Bind)));
        let Some(Review::Held { operation, count, canonical, .. }) =
            project(row, 2, Some("generation".encode_utf16().collect())) else { panic!() };
        assert_eq!(operation, Operation::Read);
        assert_eq!(count, 1);
        let reopened = decode(9, "set_flag", &canonical).unwrap();
        assert_eq!(encode(&reopened).data, canonical);
        assert!(matches!(project(reopened, 2, None), Some(Review::Held { archive_as: None, .. })));
    }

    #[test]
    fn ambiguous_receipts_are_archived_not_promoted() {
        let row = decode(9, "move_or_copy", r#"{"srcFolderId":2,"destFolderId":5,"isCopy":true,
            "needsReview":true,"reviewId":"k","newUidMap":{"3":"a","4":"b"},"transferStarted":true,
            "movedUids":{"3":"x","4":"x"},"movedUidValidity":1}"#).unwrap();
        for folder in [2, 5] {
            assert!(matches!(project(row.clone(), folder, None), Some(Review::Held {
                operation: Operation::Copy, disposition: Disposition::Partial,
                archive_as: Some(_), count: 2, ..
            })));
        }
        assert!(project(row, 7, None).is_none());
    }

    #[test]
    fn old_targetless_rows_are_not_reviewable() {
        assert!(project(decode(1, "empty_trash", "{}").unwrap(), 5, None).is_none());
        let target = decode(1, "empty_spam", r#"{"folderId":5}"#).unwrap();
        assert!(matches!(project(target, 5, None), Some(Review::Empty { folder: 5, .. })));
    }
}
