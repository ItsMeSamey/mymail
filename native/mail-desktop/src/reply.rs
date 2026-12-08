//! A direct reply is a new, unsent, profile-local draft. No identity is
//! inferred from the IMAP login, account label, or the incoming recipient list.
use crate::{draft::{self, DraftFields, DraftSession}, reader_load::ReadRequest, App};
use mail_backend::{compose_quote::{prefix_quote, LineRules}, draft::ReplyTarget};

#[derive(PartialEq, Eq)]
pub(crate) struct Source {
    pub recipient: String,
    pub subject: String,
    pub parent: Option<ReplyTarget>,
}

#[derive(PartialEq, Eq)]
pub(crate) struct Offer {
    key: ReadRequest,
    source: Source,
}

impl Offer {
    pub(crate) fn new(key: ReadRequest, source: Source) -> Self {
        Self { key, source }
    }
}
impl App {
    pub(crate) fn drawn_reply(&self) -> Option<&Offer> {
        let key = self.reader_header_key()?;
        self.reply.as_ref().filter(|r| r.key == key)
    }

    pub(crate) fn reply_offer(&self, key: ReadRequest) -> Option<Offer> {
        if self.reader_header_key() != Some(key)
            || !draft::still_at(self.source_file.as_ref()?, &self.profile).ok()? {
            return None;
        }
        let source = self.store.as_ref()?.direct_reply(key.folder, key.id, true).ok()??;
        Some(Offer::new(key, source))
    }

    pub(crate) fn reply_draft(&self, drawn: &Offer) -> Option<DraftSession> {
        let now = self.reply_offer(drawn.key)?;
        if now != *drawn { return None; }
        let subject = mail_backend::draft::reply_subject(now.source.subject);
        let mut fields = DraftFields { to: now.source.recipient, subject, in_reply_to: now.source.parent, ..DraftFields::default() };
        // Quote only already displayed text from the current, unencrypted reader.
        // Never insert the MIME envelope, private header fields, or raw HTML.
        let text = self.body_text();
        if !text.is_empty() && text.len() <= 64 * 1024 && !text.contains('\0') {
            let text = self.store.as_ref()?.confirmed_reply_text(drawn.key.folder, drawn.key.id, text)?;
            let text: Vec<_> = text.encode_utf16().collect();
            let mut quoted = prefix_quote(&[], &text, &[62,32], LineRules { prefix_empty: false, vertical_breaks: true }).ok()?;
            // The shared prefix formatter emits CRLF between attribution and body.
            quoted[0] = 10; // Two blank lines above the quote; cursor begins at zero.
            fields.body = String::from_utf16(&quoted).ok()?;
        }
        (draft::still_at(self.source_file.as_ref()?, &self.profile).ok()?).then(|| DraftSession::unsaved(fields))
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::tests::Fixture;

    #[test]
    fn filed_messages_keep_their_reply_but_stale_visits_and_outgoing_roles_do_not() {
        use mail_backend::folder_roles::Role;

        let f = Fixture::new();
        f.populate();
        f.exec(c"UPDATE folders SET name='Posteingang',server_id='iNbOx',type=NULL WHERE id=1;
            UPDATE message_parts SET header=CAST('From: sender@example.invalid'||char(13,10) AS BLOB);");
        let mut app = App::open(&f.path());
        assert_eq!(app.folders[0].role, Some(Role::Inbox));
        assert_eq!(app.folder_id, Some(1));
        app.select_message(10);
        let offer = app.reply_offer(app.reader_header_key().unwrap()).unwrap();
        let draft = app.reply_draft(app.drawn_reply().unwrap()).unwrap();
        assert_eq!(draft.fields().to, "sender@example.invalid");
        assert_eq!(draft.fields().subject, "Re: Fixture subject");
        assert_eq!(draft.fields().body, "\n\n> Fixture body.");

        f.exec(c"UPDATE folders SET type='archive' WHERE id=1");
        assert!(app.reply_draft(&offer).is_none());
        app.reload();
        app.select_folder(1);
        app.select_message(10);
        assert!(app.folders.iter().any(|row| row.id == 1 && row.role == Some(Role::Archive)));
        let archived = app.reply_draft(app.drawn_reply().unwrap()).unwrap();
        assert_eq!(archived.fields(), draft.fields());
        assert!(app.reply_draft(&offer).is_none());

        // File the same message into each known destination, with a misleading
        // localized title. Refiling cannot keep yesterday's command actionable.
        for (role, admitted) in [
            ("regular", true), ("spam", true), ("trash", true),
            ("sent", false), ("drafts", false), ("outbox", false), ("unknown", false),
        ] {
            let old = app.reader_header_key().and_then(|key| app.reply_offer(key));
            let update = std::ffi::CString::new(format!(
                "UPDATE folders SET type='{role}',name='Posteingang',server_id='Filed' WHERE id=2;
                 UPDATE messages SET folder_id=2 WHERE id=10"
            )).unwrap();
            f.exec(&update);
            if let Some(old) = old { assert!(app.reply_draft(&old).is_none()); }
            app.reload();
            app.select_folder(2);
            app.select_message(10);
            assert_eq!(app.drawn_reply().is_some(), admitted, "{role}");
            if let Some(reply) = app.drawn_reply() {
                assert_eq!(app.reply_draft(reply).unwrap().fields(), draft.fields(), "{role}");
            }
        }
        f.exec(c"UPDATE messages SET folder_id=1 WHERE id=10");

        drop(app);
        f.exec(c"ALTER TABLE folders RENAME TO old_folders;
            CREATE TABLE folders(id INTEGER PRIMARY KEY,name,server_id,visible);
            INSERT INTO folders SELECT id,name,server_id,visible FROM old_folders;
            DROP TABLE old_folders;");
        let mut app = App::open(&f.path());
        assert_eq!(app.folder_id, Some(1));
        app.select_message(10);
        assert_eq!(app.reply_draft(app.drawn_reply().unwrap()).unwrap().fields().to, "sender@example.invalid");
    }

    #[test]
    fn reply_quotes_the_displayed_flowed_body_once_from_offline_and_imported_mail() {
        use crate::reader_load::ReaderLoader;
        use std::{ffi::CString, fs, path::Path, sync::mpsc, time::Duration};
        const HEADER: &str = concat!(
            "From: Source <source@example.invalid>\r\nSubject: Flowed fixture\r\n",
            "Content-Type: text/plain; charset=utf-8; format=flowed; delsp=yes\r\n",
            "Content-Transfer-Encoding: quoted-printable",
        );
        const WIRE: &str = "soft=20\r\nwrap\r\n  indented\r\n> old=20\r\n> er\r\n--=20\r\nend";

        fn open_reply(profile: &Path) {
            let mut app = App::open(profile);
            let id = app.messages[0].0;
            let request = app.begin_reader(id).unwrap();
            let (tx, rx) = mpsc::channel();
            let mut loader = ReaderLoader::new(profile.into(), move || { let _ = tx.send(()); });
            loader.request(request).unwrap();
            rx.recv_timeout(Duration::from_secs(5)).unwrap();
            assert!(app.finish_reader(loader.take().unwrap()));
            // A second deflow would remove the remaining space before "indented".
            assert_eq!(app.body_text(), "softwrap\n indented\n> older\n-- \nend");
            let draft = app.reply_draft(app.drawn_reply().unwrap()).unwrap();
            assert_eq!(draft.fields().body, "\n\n> softwrap\n>  indented\n> > older\n");
            assert!(app.body_text().ends_with("-- \nend"));
            assert_eq!(draft.fields().to, "source@example.invalid");
            assert!(draft.key().is_none() && !draft.is_dirty());
        }

        let offline = Fixture::new();
        offline.populate();
        offline.exec(&CString::new(format!("UPDATE message_parts SET header=CAST('{HEADER}' AS BLOB),
            encoding='quoted-printable', data=CAST('{WIRE}' AS BLOB) WHERE id=20")).unwrap());
        let original = fs::read(offline.path()).unwrap();
        open_reply(&offline.path());
        assert_eq!(fs::read(offline.path()).unwrap(), original);

        let imported = Fixture::new();
        let maildir = imported.path().with_file_name("maildir");
        for dir in ["cur", "new", "tmp"] { fs::create_dir_all(maildir.join(dir)).unwrap(); }
        let message = maildir.join("new/flowed");
        let raw = format!("{HEADER}\r\n\r\n{WIRE}");
        fs::write(&message, raw.as_bytes()).unwrap();
        crate::sync::configure_maildir(&imported.path(), &maildir).unwrap();
        crate::sync::run_pending(&imported.path()).unwrap();
        open_reply(&imported.path());
        assert_eq!(fs::read(message).unwrap(), raw.as_bytes());
    }

    #[test]
    fn replacing_only_the_stripped_signature_still_retires_the_original_reply() {
        let f = Fixture::new();
        f.populate();
        f.exec(c"UPDATE message_parts SET header=CAST('From: source@example.invalid'||char(13,10) AS BLOB),
            data=CAST('正文'||char(13,10)||'-- '||char(13,10)||'original' AS BLOB) WHERE id=20");
        let mut app = App::open(&f.path());
        app.select_message(10);
        let drawn = app.reply_offer(app.reader_header_key().unwrap()).unwrap();
        assert_eq!(app.body_text(), "正文\n-- \noriginal");
        assert_eq!(app.reply_draft(&drawn).unwrap().fields().body, "\n\n> 正文\n");
        f.exec(c"UPDATE message_parts SET data=CAST(replace(CAST(data AS TEXT),'original','replaced') AS BLOB) WHERE id=20");
        assert!(app.reply_draft(&drawn).is_none());
        app.reload();
        app.select_message(10);
        assert_eq!(app.body_text(), "正文\n-- \nreplaced");
        assert_eq!(app.reply_draft(app.drawn_reply().unwrap()).unwrap().fields().body, "\n\n> 正文\n");
    }

    #[test]
    fn german_reply_subjects_reach_local_drafts() {
        let fixture = Fixture::new();
        fixture.populate();
        fixture.exec(c"UPDATE message_parts SET header=CAST('From: Source <source@example.invalid>'||char(13,10) AS BLOB);
            WITH subjects(id, subject) AS (VALUES (21,'AW: hello'),(22,'  aw:'||char(0x2009)||'rE: hello  '),
                (23,'Awesome'),(24,'Aw'),(25,'aW'||char(0xa0)),(26,'AW : hello'),
                (27,'AW: AW: hello'),(28,'AW'||char(0x200b)||'hello'),(29,'aW'||char(0x202f)||'hello'),
                (30,'AW:: hello'),(31,'  Re: hello  '),(32,'AW:'||char(0x2009)||'rE: hello  '))
            INSERT INTO messages(id,folder_id,subject,deleted,empty,date,message_part_id)
            SELECT id,1,subject,0,0,id,20 FROM subjects");
        let mut app = App::open(&fixture.path());
        for (id, expected) in [
            (21,"Re: hello"), (22,"Re:   aw:\u{2009}rE: hello  "), (23,"Re: Awesome"), (24,"Re: Aw"), (25,"Re: "),
            (26,"Re: : hello"), (27,"Re: AW: hello"), (28,"Re: AW\u{200b}hello"), (29,"Re: hello"),
            (30,"Re: : hello"), (31,"Re:   Re: hello  "), (32,"rE: hello  "),
        ] {
            app.select_message(id);
            let reply = app.reply_draft(app.drawn_reply().unwrap()).unwrap();
            assert_eq!(reply.fields().subject, expected);
            assert_eq!(reply.fields().to, "source@example.invalid");
            assert!(reply.key().is_none() && !reply.is_dirty());
        }
    }

    #[test]
    fn a_drawn_reply_cannot_silently_change_its_ancestor_chain() {
        let fixture = Fixture::new();
        fixture.populate();
        fixture.exec(c"UPDATE message_parts SET header=CAST('From: source@example.invalid'||char(13,10)||
            'References: <before@id>'||char(13,10)||'Message-ID: <parent@id>'||char(13,10) AS BLOB)");
        let mut app = App::open(&fixture.path());
        app.select_message(10);
        let key = app.reader_header_key().unwrap();
        let original = app.reply_offer(key).unwrap();
        let target = original.source.parent.as_ref().unwrap();
        assert_eq!(target.references().as_deref(),Some("<before@id> <parent@id>"));
        fixture.exec(c"UPDATE message_parts SET header=CAST(replace(CAST(header AS TEXT),'<before@id>','<after@id>') AS BLOB)");
        assert!(app.reply_draft(&original).is_none());
        app.reload();
        app.select_message(10);
        let edit = app.reply_draft(app.drawn_reply().unwrap()).unwrap();
        assert_eq!(edit.fields().in_reply_to.as_ref().unwrap().references().as_deref(),Some("<after@id> <parent@id>"));
    }

    #[test]
    fn selected_incoming_reply_stays_local_and_rejects_retired_publications() {
        let f = Fixture::new();
        f.populate();
        f.exec(c"UPDATE message_parts SET header=CAST('From: Source <source@example.invalid>'||char(13,10)||
            'Reply-To: replies@example.invalid'||char(13,10)||'Cc: never@example.invalid'||char(13,10)||
            'Bcc: blind@example.invalid'||char(13,10)||'Message-ID: (ignored <not@parent>)'||char(13,10)||
            ' <orig@offline>'||char(13,10) AS BLOB)");
        let mut app = App::open(&f.path());
        app.select_message(10);
        let key = app.reader_header_key().unwrap();
        let drawn = app.reply_offer(key).unwrap();
        let reply = app.reply_draft(&drawn).unwrap();
        let fields = reply.fields();
        assert_eq!(fields.to, "replies@example.invalid");
        assert_eq!(fields.in_reply_to.as_ref().unwrap().message_id(), "<orig@offline>");
        assert!(fields.cc.is_empty() && fields.bcc.is_empty() && reply.key().is_none() && !reply.is_dirty());
        assert_eq!(fields.subject, "Re: Fixture subject");
        assert_eq!(fields.body, "\n\n> Fixture body.");
        app.select_folder(2);
        assert!(app.reply_draft(&drawn).is_none());
        app.select_folder(1); app.select_message(10);
        assert!(app.reply_draft(&drawn).is_none());
        let current = app.reply_offer(app.reader_header_key().unwrap()).unwrap();
        f.exec(c"UPDATE messages SET deleted=1 WHERE id=10");
        assert!(app.reply_draft(&current).is_none());
    }
}

#[cfg(all(test, unix))]
#[test]
fn replaced_profile_and_stale_body_cannot_seed_a_quote() {
    use crate::tests::Fixture;
    let f = Fixture::new();
    f.populate();
    f.exec(c"UPDATE message_parts SET header=CAST('From: author@example.invalid'||char(13,10) AS BLOB)");
    let mut app = App::open(&f.path());
    app.select_message(10);
    let offer = app.reply_offer(app.reader_header_key().unwrap()).unwrap();
    app.reader = mail_reader_document::ReaderDocument::from_plain("Unrelated text");
    assert!(app.reply_draft(&offer).is_none());
    std::fs::rename(f.path(), f.path().with_extension("old")).unwrap();
    f.populate();
    assert!(app.reply_offer(app.reader_header_key().unwrap()).is_none());
}
