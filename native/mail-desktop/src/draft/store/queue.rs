//! A durable editing hold, not an envelope, sender selection or delivery authorization.
//! The body, hidden recipients and thread headers remain single-owned by drafts.
use super::*;
use crate::draft::{Binding, Drafts, preference_file_tag};
use crate::sync::RefreshSource;

pub(super) const TABLE: &CStr = c"CREATE TABLE offline_outbox(
    draft_id INTEGER PRIMARY KEY,
    revision INTEGER NOT NULL CHECK(typeof(revision)='integer' AND revision>0),
    source BLOB NOT NULL CHECK(typeof(source)='blob' AND length(source)>0),
    held INTEGER NOT NULL CHECK(held IN(0,1))
)";

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub(crate) enum QueueState {
    Unavailable, Ready, Held, Locked, Cancelled, Detached,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub(crate) enum QueueAction {
    Enqueue(DraftKey), Cancel(DraftKey), Retry(DraftKey),
}

impl QueueAction {
    pub(crate) fn label(self) -> &'static str {
        match self {
            Self::Enqueue(_) => "Queue offline",
            Self::Cancel(_) => "Cancel hold",
            Self::Retry(_) => "Retry hold",
        }
    }

    pub(crate) fn prompt(self) -> &'static str {
        match self {
            Self::Enqueue(_) => "Hold this saved draft in the offline outbox? This locks it for editing until you cancel. Nothing will be sent. Older versions of Mail will no longer open local drafts.",
            Self::Cancel(_) => "Cancel this offline hold? The draft will stay saved and editable. Nothing will be sent.",
            Self::Retry(_) => "Hold the same saved draft again? This locks it for editing until you cancel. Nothing will be sent.",
        }
    }
}

impl QueueState {
    pub(crate) fn action(self, key: DraftKey) -> Option<QueueAction> {
        match self {
            Self::Ready => Some(QueueAction::Enqueue(key)),
            Self::Held => Some(QueueAction::Cancel(key)),
            Self::Cancelled => Some(QueueAction::Retry(key)),
            Self::Unavailable | Self::Detached | Self::Locked => None,
        }
    }

    pub(crate) fn editable(self) -> bool { !matches!(self, Self::Held | Self::Locked) }

    pub(crate) fn prefix(self) -> &'static str {
        match self {
            Self::Held => "Held offline · ",
            Self::Locked => "Held offline (open mailbox to cancel) · ",
            Self::Cancelled => "Hold cancelled · ",
            Self::Detached => "Hold cancelled (source changed) · ",
            Self::Unavailable | Self::Ready => "",
        }
    }
}

impl Binding {
    // Only an equality witness for retry. No sender, password or provider lookup.
    // Preserve native path units; paths that differ only by separators are distinct.
    pub(super) fn queue_source(&self) -> Result<Vec<u8>> {
        fn part(buf: &mut Vec<u8>, value: &[u8]) {
            buf.extend_from_slice(&(value.len() as u64).to_le_bytes());
            buf.extend_from_slice(value);
        }
        let mut bytes = vec![1];
        let tag = preference_file_tag(&self.file).map_err(|_| CONFLICT)?;
        part(&mut bytes, tag.as_bytes());
        match self.registration.as_ref().map(|r| &r.expected) {
            None | Some(RefreshSource::LocalAccount) => bytes.push(0),
            Some(RefreshSource::Maildir(path)) => {
                bytes.push(1);
                #[cfg(unix)] {
                    use std::os::unix::ffi::OsStrExt;
                    bytes.extend_from_slice(path.as_bytes());
                }
                #[cfg(windows)] {
                    use std::os::windows::ffi::OsStrExt;
                    bytes.extend(path.encode_wide().flat_map(u16::to_le_bytes));
                }
            }
            Some(RefreshSource::Imap { mailbox, instance, .. }) => {
                bytes.push(2);
                bytes.extend_from_slice(&instance.to_le_bytes());
                part(&mut bytes, mailbox.host.as_bytes());
                bytes.extend_from_slice(&mailbox.port.to_le_bytes());
                part(&mut bytes, mailbox.account.as_bytes());
                part(&mut bytes, mailbox.mailbox.as_bytes());
            }
        }
        Ok(bytes)
    }
}

impl Drafts {
    pub(crate) fn offline_queue(&self, action: QueueAction, confirmed: bool) -> Result<()> {
        if !confirmed { return Err("Offline hold was not confirmed.".into()); }
        self.store.transition(&self.profile, action)
    }
}

impl DraftStore {
    fn transition(&self, profile: &[u8], action: QueueAction) -> Result<()> {
        use QueueAction::*;
        let (Enqueue(key) | Cancel(key) | Retry(key)) = action;
        let next = key.revision.0.checked_add(1).ok_or(CONFLICT)?;
        self.transaction(true, profile, |db, schema| {
            let source = self.1.as_ref().ok_or(CONFLICT)?.queue_source()?;
            // Claim the exact picker snapshot, fencing stale editors even after
            // a subsequent cancellation. A failed second CAS rolls this back.
            let claim = db.prepare(c"UPDATE drafts SET revision=?4,
                changed=(SELECT coalesce(max(changed),0)+1 FROM drafts WHERE profile=?1)
                WHERE profile=?1 AND id=?2 AND revision=?3 AND autosaved=0")?;
            claim.bind_blob(1, profile)?;
            claim.bind_int(2, key.id.0)?;
            claim.bind_int(3, key.revision.0)?;
            claim.bind_int(4, next)?;
            claim.row()?;
            changed_one(db)?;
            drop(claim);
            if schema < Schema::WithOutbox {
                if !matches!(action, Enqueue(_)) { return Err(CONFLICT.into()); }
                if schema < Schema::Threaded { db.exec(THREADS)?; }
                if schema < Schema::WithReferences { db.exec(ANCESTORS)?; }
                if schema < Schema::WithReplyTo { db.exec(REPLY_TO)?; }
                if schema < Schema::WithReadReceipts { db.exec(READ_RECEIPTS)?; }
                db.exec(TABLE)?;
                db.exec(c"PRAGMA user_version=6")?;
            }
            let q = db.prepare(match action {
                Enqueue(_) => c"INSERT INTO offline_outbox(draft_id,revision,source,held) VALUES(?1,?2,?3,1)",
                Cancel(_) => c"UPDATE offline_outbox SET revision=?2,held=0 WHERE draft_id=?1 AND revision=?3 AND held=1",
                Retry(_) => c"UPDATE offline_outbox SET revision=?2,held=1 WHERE draft_id=?1 AND revision=?3 AND held=0 AND source=?4",
            })?;
            q.bind_int(1, key.id.0)?;
            q.bind_int(2, next)?;
            match action {
                Enqueue(_) => q.bind_blob(3, &source)?,
                Cancel(_) => q.bind_int(3, key.revision.0)?,
                Retry(_) => {
                    q.bind_int(3, key.revision.0)?;
                    q.bind_blob(4, &source)?;
                }
            }
            q.row()?;
            changed_one(db)
        })
    }
}

// A cancelled draft becomes ordinary again on edit. A held draft cannot be
// changed or deleted, even by another process that has its current revision.
pub(super) fn editable(db: &Db, schema: Schema, key: DraftKey, writing: bool) -> Result<()> {
    if schema < Schema::WithOutbox { return Ok(()); }
    let q = db.prepare(c"SELECT revision,held FROM offline_outbox WHERE draft_id=?")?;
    q.bind_int(1, key.id.0)?;
    if !q.row()? { return Ok(()); }
    if q.integer(0) != key.revision.0 || q.integer(1) != 0 { return Err(CONFLICT.into()); }
    drop(q);
    if writing {
        let clear = db.prepare(c"DELETE FROM offline_outbox WHERE draft_id=? AND revision=? AND held=0")?;
        clear.bind_int(1, key.id.0)?;
        clear.bind_int(2, key.revision.0)?;
        clear.row()?;
        changed_one(db)?;
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::draft::{DraftSession, Field, SaveKind};
    use crate::tests::Fixture;
    use QueueAction::*;

    #[test]
    fn confirmation_only_upgrade_preserves_the_exact_draft_across_restarts() {
        for version in 1..=5 {
            let fixture = Fixture::new();
            let profile = fixture.path();
            crate::sync::configure_imap(&profile, "example.invalid", 993, "one", "INBOX").unwrap();
            let target = crate::App::open(&profile).draft_target();
            let open = || target.open_at(profile.parent().unwrap()).unwrap();
            let drafts = open();
            let mut fields = match version {
                1 => DraftFields::default(),
                2 => mail_backend::draft::mailto::parse("mailto:?in-reply-to=%3Cp%40id%3E").unwrap(),
                _ => {
                    let parent = mail_backend::draft::ReplyId::from_message_id("<p@id>").unwrap();
                    DraftFields { in_reply_to: Some(ReplyTarget::direct(parent, "<root@id>")), ..Default::default() }
                }
            };
            fields.bcc = "private@example.invalid".into();
            fields.body = "Exact body\r\n第二行".into();
            if version >= 4 { fields.reply_to = "reply@example.invalid".into(); }
            fields.request_read_receipt = version >= 5;
            let save = |automatic| drafts.store.save(&drafts.profile, None, &fields, automatic).unwrap();
            let auto = save(true);
            let key = save(false);
            assert!(drafts.offline_queue(Enqueue(auto), true).is_err());
            assert!(drafts.offline_queue(Enqueue(key), false).is_err());
            assert!(drafts.offline_queue(Retry(key), true).is_err());
            assert_eq!(scalar(&drafts.store.0, c"PRAGMA user_version").unwrap(), version);
            let mut stale = drafts.resume_selection(key).unwrap();
            drafts.offline_queue(Enqueue(key), true).unwrap();
            assert_eq!(scalar(&drafts.store.0, c"PRAGMA user_version").unwrap(), 6);
            drop(drafts);

            let db = open();
            let row = &db.list().unwrap()[0];
            assert_eq!(row.queue, QueueState::Held);
            assert!(!row.picker_title(120, "none").contains("private"));
            let held = row.key;
            assert!(db.resume_selection(held).is_err());
            assert!(db.offline_queue(Cancel(key), true).is_err());
            assert!(db.offline_queue(Retry(held), true).is_err());
            assert!(db.offline_queue(Enqueue(held), true).is_err());
            assert!(db.store.discard(&db.profile, held, true).is_err());
            assert!(db.store.save(&db.profile, Some(held), &fields, true).is_err());
            assert!(db.store.transition(b"other", Cancel(held)).is_err());
            assert_eq!(db.list().unwrap()[0].key, held);
            db.offline_queue(Cancel(held), true).unwrap();
            stale.set(Field::Body, "older edit".into());
            assert!(db.persist(&mut stale, SaveKind::Explicit).is_err());
            let cancelled = db.list().unwrap()[0].key;
            assert_eq!(db.resume_selection(cancelled).unwrap().fields(), &fields);
            assert!(db.offline_queue(Retry(cancelled), false).is_err());
            db.offline_queue(Retry(cancelled), true).unwrap();
            db.offline_queue(Cancel(db.list().unwrap()[0].key), true).unwrap();
            let saved = db.list().unwrap()[0].key;
            let mut edit: DraftSession = db.resume_selection(saved).unwrap();
            edit.set(Field::Subject, "new version".into());
            db.persist(&mut edit, SaveKind::Explicit).unwrap();
            assert!(db.offline_queue(Retry(saved), true).is_err());
            assert_eq!(db.list().unwrap()[0].queue, QueueState::Ready);
            assert_eq!(scalar(&db.store.0, c"SELECT count(*) FROM offline_outbox").unwrap(), 0);
            assert_eq!(db.resume_selection(auto).unwrap().fields(), &fields);
        }
    }

    #[test]
    fn changing_registration_does_not_reassign_a_hold_or_grant_retry() {
        let fixture = Fixture::new();
        let profile = fixture.path();
        crate::sync::configure_imap(&profile, "example.invalid", 993, "one", "INBOX").unwrap();
        let open = || crate::App::open(&profile).draft_target().open_at(profile.parent().unwrap()).unwrap();
        let db = open();
        let fields = DraftFields { to: "example@example.invalid".into(), ..Default::default() };
        let key = db.store.save(&db.profile, None, &fields, false).unwrap();
        db.offline_queue(Enqueue(key), true).unwrap();
        let held = db.list().unwrap()[0].key;
        fixture.exec(c"UPDATE remote SET instance=instance+1");
        assert!(db.offline_queue(Cancel(held), true).is_err());
        let current = open();
        current.offline_queue(Cancel(held), true).unwrap();
        let row = &current.list().unwrap()[0];
        assert_eq!(row.queue, QueueState::Detached);
        assert!(current.offline_queue(Retry(row.key), true).is_err());
        assert_eq!(current.resume_selection(row.key).unwrap().fields(), &fields);
        current.store.discard(&current.profile, row.key, true).unwrap();
        assert!(current.list().unwrap().is_empty());
    }
}
