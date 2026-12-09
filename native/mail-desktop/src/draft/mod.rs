//! Local, unsent desktop drafts. The viewed mailbox is never writable here.
mod file_identity;
pub(crate) use mail_backend::draft::mailto;
mod model;
mod recipients;
mod store;
mod usage;
#[cfg(windows)]
pub(crate) use file_identity::part_id_if_linked;
#[cfg(windows)]
pub(crate) use file_identity::{reader_still_at, same_reader_file};
#[cfg(unix)]
pub(crate) use file_identity::{still_at as reader_still_at, still_at as reader_source_still_at, same_open_file as same_reader_source};
#[cfg(windows)]
pub(crate) use file_identity::{same_reader_source, reader_source_still_at};
pub(crate) use file_identity::{file_id_for_storage, preference_file_tag, same_open_file, still_at, StorageFileId};
pub(crate) use usage::registered_for_storage;
pub(crate) use mail_backend::draft::{DraftFields, Field};
pub(crate) use model::{DraftId, DraftKey, DraftSession, Revision};
pub(crate) use store::DraftSummary;
use crate::profile_path::profile_key;
use std::{fs, io, path::Path};

impl DraftSummary {
    /// The native chooser exposes only Subject and To. A blank To does not mean
    /// there are no recipients: the draft may have only Cc or Bcc.
    pub(crate) fn picker_title(&self, limit: usize, no_subject: &str) -> String {
        let mut title = String::new();
        let append = |out: &mut String, text: &str| {
            out.extend(text.chars().take(limit).map(|c|
                if c.is_control() || matches!(c, '\u{2028}' | '\u{2029}') { ' ' } else { c }));
        };
        append(&mut title, if self.subject.trim().is_empty() { no_subject } else { &self.subject });
        if !self.to.trim().is_empty() {
            title.push_str(" — ");
            append(&mut title, &self.to);
        }
        title
    }
}

const DRAFT_DIR: &str = "drafts";
const DRAFT_DB: &str = "local.sqlite3";
const DRAFT_RECEIPT: &str = "local.owner";

#[derive(Clone, Copy, PartialEq, Eq)]
pub(crate) enum SaveKind { Automatic, Explicit }

pub(crate) struct Drafts {
    store: store::DraftStore,
    profile: Vec<u8>,
}

fn owned_directory(path: &Path) -> Result<(), String> {
    let mut dirs = fs::DirBuilder::new();
    dirs.recursive(true);
    #[cfg(unix)] {
        use std::os::unix::fs::DirBuilderExt;
        dirs.mode(0o700);
    }
    dirs.create(path).map_err(|_| "Cannot create the local drafts directory.")?;
    let meta = fs::symlink_metadata(path).map_err(|_| "Cannot inspect the local drafts directory.")?;
    if !meta.is_dir() {
        return Err("The local drafts directory is not an app folder.".into());
    }
    #[cfg(unix)] {
        use std::os::unix::fs::PermissionsExt;
        if meta.permissions().mode() & 0o077 != 0 {
            return Err("The local drafts directory is not private.".into());
        }
    }
    Ok(())
}

impl Drafts {
    pub(crate) fn open(profile: &Path) -> Result<Self, String> {
        Self::in_app_data(&crate::app_data_dir()?, profile)
    }

    fn in_app_data(root: &Path, source: &Path) -> Result<Self, String> {
        let folder = root.join(DRAFT_DIR);
        let path = folder.join(DRAFT_DB);
        let source = profile_key(source).map_err(|_| "Cannot identify the open mailbox.")?;
        let reserved = profile_key(&folder).map_err(|_| "Cannot identify local drafts storage.")?;
        if source.starts_with(reserved) {
            return Err("Choose a mailbox, not Mail’s local drafts store.".into());
        }
        match fs::symlink_metadata(&path) {
            Ok(meta) if !meta.is_file() => return Err("Unexpected file in local drafts storage.".into()),
            Ok(_) => {
                if file_identity::is_same_file(&path, &source).map_err(|_| "Cannot identify the open mailbox.")? {
                    return Err("Choose a mailbox, not Mail’s local drafts store.".into());
                }
            }
            Err(e) if e.kind() == io::ErrorKind::NotFound => {}
            Err(_) => return Err("Cannot inspect local drafts storage.".into()),
        }
        owned_directory(&folder)?;
        // Preserve non-Unicode profile paths; keys never cross OSes.
        #[cfg(unix)]
        let key = {
            use std::os::unix::ffi::OsStringExt;
            source.into_os_string().into_vec()
        };
        #[cfg(windows)]
        let key = {
            use std::os::windows::ffi::OsStrExt;
            source.as_os_str().encode_wide().flat_map(u16::to_le_bytes).collect()
        };
        Ok(Self { store: store::DraftStore::open(&path)?, profile: key })
    }

    pub(crate) fn list(&self) -> Result<Vec<DraftSummary>, String> {
        self.store.list(&self.profile)
    }
    pub(crate) fn resume(&self, id: DraftId) -> Result<DraftSession, String> {
        let draft = self.store.load(&self.profile, id)?;
        let mut session = DraftSession::resume(draft.key, draft.fields);
        session.set_autosaved(draft.autosaved);
        Ok(session)
    }
    pub(crate) fn persist(&self, session: &mut DraftSession, kind: SaveKind) -> Result<(), String> {
        let fields = session.fields();
        if (session.key().is_none() && fields.is_empty()) || (!session.is_dirty() &&
            (kind == SaveKind::Automatic || (session.key().is_some() && !session.was_autosaved() && !session.receipt_changed()))) {
            return Ok(());
        }
        let key = self.store.save(&self.profile, session.key(), fields, kind == SaveKind::Automatic)?;
        // The edit session is exclusively borrowed through the whole commit.
        if !session.mark_saved(key) {
            return Err("Draft saved; reopen it to continue editing.".into());
        }
        session.set_autosaved(kind == SaveKind::Automatic);
        Ok(())
    }
    /// Explicit recovery: a stale editor never overwrites the newer draft.
    pub(crate) fn save_copy(&self, session: &mut DraftSession) -> Result<(), String> {
        let key = self.store.save(&self.profile, None, session.fields(), false)?;
        session.accept_saved_copy(key);
        Ok(())
    }
    pub(crate) fn discard(&self, session: &mut DraftSession, confirmed: bool) -> Result<(), String> {
        if !confirmed {
            return Err("Discard was not confirmed.".into());
        }
        if let Some(key) = session.key() {
            self.store.discard(&self.profile, key, true)?;
        }
        *session = DraftSession::new();
        Ok(())
    }
}

// The source profile and unsent drafts are separate stores. Use this checkpoint
// around the actual Maildir upgrade; no database handle survives the boundary.
#[cfg(test)]
pub(crate) fn saved_before_mirror_upgrade(app_data: &Path, profile: &Path) -> impl FnOnce() {
    let app_data = app_data.to_owned();
    let sibling = app_data.join("independent-profile.sqlite3");
    assert!(!sibling.exists());
    let snapshots = [
        (profile, "Mirror", SaveKind::Automatic),
        (sibling.as_path(), "Independent", SaveKind::Explicit),
    ].map(|(source, label, kind)| {
        let store = Drafts::in_app_data(&app_data, source).unwrap();
        let mut draft = DraftSession::new();
        draft.set(Field::To, format!("{label}@example.invalid"));
        draft.set(Field::Cc, "copy@example.invalid".into());
        draft.set(Field::Bcc, "private@example.invalid".into());
        draft.set(Field::Subject, format!("{label} — unsent"));
        draft.set(Field::Body, format!("Unsent {label}\n第二行"));
        store.persist(&mut draft, kind).unwrap();
        (source.to_owned(), draft.key().unwrap(), draft.fields().clone(), kind == SaveKind::Automatic)
    });

    move || {
        for (i, (source, key, fields, autosaved)) in snapshots.iter().enumerate() {
            let store = Drafts::in_app_data(&app_data, source).unwrap();
            let listed = store.list().unwrap();
            assert_eq!(listed.len(), 1);
            assert_eq!(listed[0].key, *key);
            let resumed = store.resume(key.id).unwrap();
            assert_eq!(resumed.key(), Some(*key));
            assert_eq!(resumed.fields(), fields);
            assert_eq!(resumed.was_autosaved(), *autosaved);
            assert!(store.resume(snapshots[1 - i].1.id).is_err());
        }
        assert!(!sibling.exists()); // Saving either draft must not create a source mailbox.
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::tests::Fixture;

    #[test]
    fn unchanged_explicit_save_does_not_invalidate_another_editor_and_conflict_can_save_a_copy() {
        use crate::catalog::StockLabel::{ComposeTitle, ReplyTitle};
        let fixture = Fixture::new();
        let profile = fixture.path();
        let drafts = Drafts::in_app_data(profile.parent().unwrap(), &profile).unwrap();
        let mut first = DraftSession::reply(DraftFields::default());
        first.set(Field::Subject, "start".into());
        drafts.persist(&mut first, SaveKind::Automatic).unwrap();
        let first_key = first.key().unwrap();
        let mut promoted = drafts.resume(first_key.id).unwrap();
        drafts.persist(&mut promoted, SaveKind::Explicit).unwrap();
        let key = promoted.key().unwrap();
        let mut other = drafts.resume(key.id).unwrap();
        drafts.persist(&mut promoted, SaveKind::Explicit).unwrap();
        assert_eq!(promoted.key(), Some(key));
        other.set(Field::Subject, "newer".into());
        drafts.persist(&mut other, SaveKind::Explicit).unwrap();
        let old_ticket = first.save_ticket();
        first.set(Field::Subject, "my changes".into());
        assert!(drafts.persist(&mut first, SaveKind::Explicit).is_err());
        assert!(first.is_dirty());
        drafts.save_copy(&mut first).unwrap();
        let copy = first.key().unwrap();
        assert_ne!(copy.id, key.id);
        assert_eq!(copy.revision, Revision(1));
        assert!(!first.is_dirty() && !first.was_autosaved());
        assert!(matches!(first.title(), ReplyTitle));
        assert!(!first.acknowledge_saved(old_ticket, DraftKey { id:copy.id, revision:Revision(2) }));
        assert_eq!(drafts.resume(key.id).unwrap().fields().subject,"newer");
        let reopened = drafts.resume(copy.id).unwrap();
        assert_eq!(reopened.fields().subject, "my changes");
        assert!(matches!(reopened.title(), ComposeTitle));
        assert_eq!(drafts.list().unwrap().len(),2);
    }

    #[test]
    fn receipt_survives_reopen_without_creating_an_empty_draft_or_triggering_autosave() {
        let f = Fixture::new();
        let profile = f.path();
        let data = profile.with_file_name("app-data");
        let open = || Drafts::in_app_data(&data, &profile).unwrap();
        let store = open();
        let mut edit = DraftSession::new();
        assert!(edit.set_request_read_receipt(true));
        edit.set(Field::Subject, "temporary".into());
        edit.set(Field::Subject, String::new());
        edit.reset_empty_unsaved();
        assert!(edit.fields().request_read_receipt && edit.fields().is_empty() && !edit.is_dirty());
        for kind in [SaveKind::Automatic, SaveKind::Explicit] {
            store.persist(&mut edit, kind).unwrap();
            assert!(edit.key().is_none());
        }
        assert!(store.list().unwrap().is_empty());
        edit.set(Field::Body, "Local unsent draft".into());
        store.persist(&mut edit, SaveKind::Explicit).unwrap();
        let key = edit.key().unwrap();
        drop(store);

        let store = open();
        let mut reopened = store.resume(key.id).unwrap();
        assert!(reopened.fields().request_read_receipt);
        reopened.set_request_read_receipt(false);
        assert!(!reopened.is_dirty());
        store.persist(&mut reopened, SaveKind::Automatic).unwrap();
        assert_eq!(reopened.key(), Some(key));
        assert!(store.resume(key.id).unwrap().fields().request_read_receipt);
        store.persist(&mut reopened, SaveKind::Explicit).unwrap();
        let next = reopened.key().unwrap();
        assert_eq!(next.id, key.id);
        assert_eq!(next.revision.0, key.revision.0 + 1);
        assert!(!store.resume(key.id).unwrap().fields().request_read_receipt);
        store.persist(&mut reopened, SaveKind::Explicit).unwrap();
        assert_eq!(reopened.key(), Some(next));
        assert!(!profile.exists());
    }

    #[test]
    fn local_draft_survives_restart_without_writing_source_or_crossing_accounts() {
        let fixture = Fixture::new();
        fixture.populate();
        let profile = fixture.path();
        let before = fs::read(&profile).unwrap();
        let root = profile.parent().unwrap().join("app");
        let drafts = Drafts::in_app_data(&root, &profile).unwrap();
        let mut editor = DraftSession::new();
        drafts.persist(&mut editor, SaveKind::Explicit).unwrap();
        assert!(drafts.list().unwrap().is_empty());
        editor.set(Field::To, "not yet complete, λ".into());
        editor.set(Field::Body, "first\nsecond".into());
        drafts.persist(&mut editor, SaveKind::Automatic).unwrap();
        let key = editor.key().unwrap();
        assert!(drafts.list().unwrap()[0].autosaved);
        drop(drafts);
        let other = root.join("other-profile.db");
        let foreign = Drafts::in_app_data(&root, &other).unwrap();
        assert!(!other.exists());
        assert!(foreign.list().unwrap().is_empty());
        assert!(foreign.resume(key.id).is_err());
        let drafts = Drafts::in_app_data(&root, &profile).unwrap();
        let mut latest = drafts.resume(key.id).unwrap();
        assert_eq!(latest.fields(), editor.fields());
        latest.set(Field::Subject, "new title".into());
        drafts.persist(&mut latest, SaveKind::Explicit).unwrap();
        assert!(!drafts.list().unwrap()[0].autosaved);
        editor.set(Field::Subject, "stale edit".into());
        assert!(drafts.persist(&mut editor, SaveKind::Automatic).is_err());
        assert!(editor.is_dirty());
        assert!(drafts.discard(&mut editor, true).is_err());
        assert!(drafts.discard(&mut latest, false).is_err());
        assert_eq!(drafts.list().unwrap().len(), 1);
        drafts.discard(&mut latest, true).unwrap();
        assert!(drafts.list().unwrap().is_empty());
        assert_eq!(fs::read(&profile).unwrap(), before);
        assert!(Drafts::in_app_data(&root,&root.join("drafts/local.sqlite3")).is_err());
    }
}

#[cfg(test)]
#[test]
fn opening_reply_does_not_retarget_blank_compose_or_save_without_an_edit_checkpoint() {
    use crate::{tests::Fixture, App};
    let fixture = Fixture::new();
    fixture.populate();
    fixture.exec(c"UPDATE message_parts SET data=CAST('Fixture body.'||char(13,10)||'-- '||char(13,10)||'Footer' AS BLOB),
        header=CAST('From: author@example.invalid'||char(13,10)||
        'Reply-To: contact@example.invalid'||char(13,10)||'To: me@example.invalid'||char(13,10)||
        'Cc: other@example.invalid'||char(13,10)||'Bcc: blind@example.invalid'||char(13,10)||
        'References: <root@draft> <last@draft>'||char(13,10)||'Message-ID: <source@draft>'||char(13,10) AS BLOB)");
    let profile = fixture.path();
    let before = std::fs::read(&profile).unwrap();
    let mut app = App::open(&profile);
    app.select_message(10);
    let data = profile.with_file_name("synthetic-app-data");
    let drafts = Drafts::in_app_data(&data, &profile).unwrap();
    let mut seeded = app.reply_draft(app.drawn_reply().unwrap()).unwrap();
    let mut blank = DraftSession::new();
    assert_eq!(blank.fields(), &DraftFields::default());
    drafts.persist(&mut blank, SaveKind::Explicit).unwrap();
    // Focus loss or closing the editor may request an automatic checkpoint.
    drafts.persist(&mut seeded, SaveKind::Automatic).unwrap();
    assert!(!seeded.is_dirty() && seeded.key().is_none() && drafts.list().unwrap().is_empty());
    let mut edited = app.reply_draft(app.drawn_reply().unwrap()).unwrap();
    edited.set(Field::Body, "Typed response".into());
    drafts.persist(&mut edited, SaveKind::Automatic).unwrap();
    assert_eq!(drafts.resume(edited.key().unwrap().id).unwrap().fields().body, "Typed response");
    drafts.discard(&mut edited, true).unwrap();
    drafts.persist(&mut seeded, SaveKind::Explicit).unwrap();
    let rows = drafts.list().unwrap();
    assert_eq!(rows.len(), 1);
    drop(drafts);
    let reopened = Drafts::in_app_data(&data, &profile).unwrap();
    let saved = reopened.resume(rows[0].key.id).unwrap();
    assert_eq!(saved.fields().to, "contact@example.invalid");
    let target = saved.fields().in_reply_to.as_ref().unwrap();
    assert_eq!(target.message_id(), "<source@draft>");
    assert_eq!(target.references().as_deref(), Some("<root@draft> <last@draft> <source@draft>"));
    assert!(saved.fields().cc.is_empty() && saved.fields().bcc.is_empty());
    assert_eq!(saved.fields().body, "\n\n>Fixture body.\n");
    assert!(app.body_text().ends_with("-- \nFooter"));
    assert_eq!(blank.fields(), &DraftFields::default());
    assert_eq!(std::fs::read(profile).unwrap(), before);
}

#[cfg(test)]
#[test]
fn picker_title_only_describes_fields_actually_shown() {
    let mut row = DraftSummary { key: DraftKey { id: DraftId(1), revision: Revision(2) },
        subject: " \t".into(), to: " \n".into(), autosaved: true };
    assert_eq!(row.picker_title(64, "Sans objet"), "Sans objet");
    row.subject = "🎯日\u{2028}éZ".into();
    row.to = "名\u{2029}前\tX".into();
    assert_eq!(row.picker_title(4, "Sans objet"), "🎯日 é — 名 前 ");
    assert_eq!(row.subject, "🎯日\u{2028}éZ"); // display only; neither the raw draft nor its identity changes
    assert_eq!(row.key.revision, Revision(2));
}
