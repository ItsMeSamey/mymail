//! Replacement replay never treats a missing or unconfirmed draft as a reason
//! to upload. A superseded revision can delegate only its predecessor debt.
use super::{decode, encode, Command, Error, JavaString};
use alloc::string::String;

#[derive(Debug, Clone, Copy, Eq, PartialEq)]
#[repr(i32)]
pub enum Step {
    Stop, FindSuccessor, Retire, Missing, Stale, Probe, Verify, Adopt,
    Unconfirmed, TransferCleanup, MissingBody, Upload,
}

/// A discarded row may have disappeared or become a bodyless placeholder.
/// Look for a dependent replacement only for those two cases.
pub fn inspect(present: bool, deleted: bool, body: bool, successor: Option<bool>,
    identity: bool, local: bool, local_uid_matches: bool) -> Step
{
    if !present || (deleted && !body) {
        match successor {
            None => return Step::FindSuccessor,
            Some(false) => return Step::Retire,
            Some(true) if !present => return Step::Missing,
            Some(true) => {}
        }
    }
    if !identity || (local && !local_uid_matches) { return Step::Stale; }
    if local { Step::Probe } else { Step::Verify }
}

pub fn after_probe(unchanged: bool, found: bool, started: bool, deleted: bool, body: bool) -> Step {
    if !unchanged { Step::Stale }
    else if found { Step::Adopt }
    else if started { Step::Unconfirmed }
    else if deleted { Step::TransferCleanup }
    else if !body { Step::MissingBody }
    else { Step::Upload }
}

pub struct Cleanup {
    pub revision: JavaString,
    pub predecessor: i64,
    pub predecessor_identity: Option<JavaString>,
}

pub enum Successor { Skip, Match, Rewrite(String) }

/// Input is a single later 'replace' record from the same account. The host
/// must prove uniqueness before committing a rewrite inside its transaction.
pub fn successor(id: i64, data: &str, folder: i64, revision: i64, cleanup: Option<Cleanup>)
    -> Result<Successor, Error>
{
    let mut row = decode(id, "replace", data)?;
    let Command::Replace { folder_id, upload_message_id, delete_message_id, delete_message_identity, .. } =
        &mut row.command else { return Err(Error::InvalidField) };
    if *folder_id != folder || *delete_message_id != revision { return Ok(Successor::Skip); }
    let Some(debt) = cleanup else { return Ok(Successor::Match); };
    if *upload_message_id == debt.predecessor ||
        delete_message_identity.as_ref().is_some_and(|proof| proof != &debt.revision)
    {
        return Ok(Successor::Skip);
    }
    *delete_message_id = debt.predecessor;
    *delete_message_identity = debt.predecessor_identity;
    Ok(Successor::Rewrite(encode(&row).data))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_bodyless_revision_cannot_authorize_an_upload() {
        for present in [true, false] {
            assert_eq!(inspect(present, true, false, None, true, true, true), Step::FindSuccessor);
            assert_eq!(inspect(present, true, false, Some(false), true, true, true), Step::Retire);
        }
        assert_eq!(inspect(false, false, false, Some(true), true, true, true), Step::Missing);
        assert_eq!(after_probe(true, false, false, true, false), Step::TransferCleanup);
        assert_eq!(after_probe(true, false, false, false, false), Step::MissingBody);
    }

    #[test]
    fn lost_acknowledgement_never_doubles_an_append() {
        assert_eq!(after_probe(false, true, true, false, true), Step::Stale);
        assert_eq!(after_probe(true, true, true, false, true), Step::Adopt);
        assert_eq!(after_probe(true, false, true, true, true), Step::Unconfirmed);
        assert_eq!(after_probe(true, false, false, false, true), Step::Upload);
        assert_eq!(inspect(true, false, true, None, true, false, false), Step::Verify);
        assert_eq!(inspect(true, false, true, None, false, true, true), Step::Stale);
    }

    #[test]
    fn cleanup_relinks_only_the_matching_successor() {
        let data = r#"{"folderId":2,"uploadMessageId":43,"deleteMessageId":42,"deleteMessageIdentity":"<middle>","uploadLocalUid":"K43"}"#;
        let debt = |revision: &str, predecessor| Some(Cleanup {
            revision: revision.encode_utf16().collect(),
            predecessor,
            predecessor_identity: Some("<old>".encode_utf16().collect()),
        });
        assert!(matches!(successor(7, data, 3, 42, None), Ok(Successor::Skip)));
        assert!(matches!(successor(7, data, 2, 42, debt("<wrong>", 41)), Ok(Successor::Skip)));
        assert!(matches!(successor(7, data, 2, 42, debt("<middle>", 43)), Ok(Successor::Skip)));
        let Ok(Successor::Rewrite(json)) = successor(7, data, 2, 42, debt("<middle>", 41)) else { panic!() };
        let Command::Replace { delete_message_id, upload_message_id, delete_message_identity, upload_local_uid, .. } =
            decode(7, "replace", &json).unwrap().command else { panic!() };
        assert_eq!((delete_message_id, upload_message_id), (41, 43));
        assert_eq!(delete_message_identity, Some("<old>".encode_utf16().collect()));
        assert_eq!(upload_local_uid, Some("K43".encode_utf16().collect()));
        assert!(successor(7, "{", 2, 42, None).is_err());
    }
}
