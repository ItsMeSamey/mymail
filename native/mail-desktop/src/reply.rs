//! A direct reply is a new, unsent, profile-local draft. No identity is
//! inferred from the IMAP login, account label, or the incoming recipient list.
use crate::{draft::{self, DraftFields, DraftSession}, reader_load::ReadRequest, App};
use mail_backend::{compose_quote::{prefix_quote, LineRules}, draft::ReplyTarget};

mod header;
mod forward;
pub(crate) use forward::ForwardState;

/// This account preference changes draft text, never the delivery destination.
#[derive(Clone, Copy, Debug, Default, Eq, PartialEq)]
#[repr(u8)]
pub(crate) enum QuoteStyle { #[default] Prefix = 0, Header = 1 }

#[cfg(windows)]
impl QuoteStyle {
    pub(crate) fn from_index(value: u32) -> Option<Self> {
        match value { 0 => Some(Self::Prefix), 1 => Some(Self::Header), _ => None }
    }
}

#[derive(PartialEq, Eq)]
pub(crate) struct Source {
    pub recipient: String,
    pub subject: Option<String>,
    pub parent: Option<ReplyTarget>,
}

pub(crate) struct Attribution { pub authors: String, pub sent_ms: Option<i64> }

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
        self.reply_evidence(key, false).map(|(offer, _)| offer)
    }

    fn reply_evidence(&self, key: ReadRequest, quote: bool) -> Option<(Offer, Option<Attribution>)> {
        if self.reader_header_key() != Some(key)
            || !draft::still_at(self.source_file.as_ref()?, &self.profile).ok()? {
            return None;
        }
        let (source, origin) = self.store.as_ref()?.reply_evidence(key.folder, key.id, true, quote).ok()??;
        Some((Offer::new(key, source), origin))
    }

    #[cfg(test)]
    pub(crate) fn reply_draft(&self, drawn: &Offer) -> Option<DraftSession> {
        self.reply_draft_with(drawn, |_, _| None)
    }

    pub(crate) fn reply_draft_with(&self, drawn: &Offer, caption: impl FnOnce(&str, Option<i64>) -> Option<String>)
        -> Option<DraftSession> {
        self.compose_reply(drawn, QuoteStyle::Prefix, |text, origin| {
            prefix_body(text, origin.and_then(|a| caption(&a.authors, a.sent_ms)))
        })
    }

    pub(crate) fn reply_draft_styled(&self, drawn: &Offer, style: QuoteStyle, ids: &[&str],
        date: impl FnOnce(i64) -> Option<String>) -> Option<DraftSession> {
        match style {
            QuoteStyle::Prefix => self.reply_draft_with(drawn, |author, ms| {
                let date = ms.and_then(date);
                crate::reply_attribution::caption(ids, author, date.as_deref())
            }),
            QuoteStyle::Header => self.compose_reply(drawn, style, |text, _| {
                header::body(self, drawn, text, ids, date)
            }),
        }
    }

    fn compose_reply(&self, drawn: &Offer, style: QuoteStyle,
        body: impl FnOnce(&str, Option<Attribution>) -> Option<String>) -> Option<DraftSession> {
        let displayed = self.body_text();
        let quote = displayed.len() <= 64 * 1024 && !displayed.contains('\0')
            && (!displayed.is_empty() || style == QuoteStyle::Header);
        let (now, origin) = self.reply_evidence(drawn.key, quote && style == QuoteStyle::Prefix)?;
        if now != *drawn { return None; }
        let subject = mail_backend::draft::reply_subject(now.source.subject.unwrap_or_default());
        let mut fields = DraftFields { to: now.source.recipient, subject, in_reply_to: now.source.parent, ..DraftFields::default() };
        // Verify the displayed projection, including any signature, before formatting either style.
        if quote {
            match self.store.as_ref()?.confirmed_reply_text(drawn.key.folder, drawn.key.id, displayed) {
                Some(text) => fields.body = body(text, origin)?,
                // No loaded document: retain the unquoted reply. Never accept stale nonempty text.
                None if displayed.is_empty() => (),
                None => return None,
            }
        }
        (self.reader_page_current() && draft::still_at(self.source_file.as_ref()?, &self.profile).ok()?)
            .then(|| DraftSession::reply(fields))
    }
}

fn prefix_body(text: &str, header: Option<String>) -> Option<String> {
    let text: Vec<_> = text.encode_utf16().collect();
    let mut intro = Vec::new();
    if let Some(header) = header.filter(|s| !s.is_empty() && !s.contains(['\r','\n','\0','\u{2028}','\u{2029}'])) {
        intro.extend([10, 10]);
        intro.extend(header.encode_utf16());
    }
    let mut quoted = prefix_quote(&intro, &text, &[62], LineRules { prefix_empty: false, vertical_breaks: true }).ok()?;
    // Normalize the shared formatter's separator alone; preserve all original body line breaks.
    if intro.is_empty() { quoted[0] = 10; } else { quoted.remove(intro.len()); }
    String::from_utf16(&quoted).ok()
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
        // No Message-ID in the selected source: only the actual Reply action names the editor.
        assert!(draft.fields().in_reply_to.is_none());
        assert!(matches!(draft.title(), crate::catalog::StockLabel::ReplyTitle));
        assert_eq!(draft.fields().to, "sender@example.invalid");
        assert_eq!(draft.fields().subject, "Re: Fixture subject");
        assert_eq!(draft.fields().body, "\n\n>Fixture body.");
        let compose = app.sender_draft(app.reader_header_key().unwrap(), "sender@example.invalid").unwrap();
        assert_eq!(compose.fields().to, draft.fields().to);
        assert!(matches!(compose.title(), crate::catalog::StockLabel::ComposeTitle));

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
            assert_eq!(draft.fields().body, "\n\n>softwrap\n> indented\n>> older\n");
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
        assert_eq!(app.reply_draft(&drawn).unwrap().fields().body, "\n\n>正文\n");
        f.exec(c"UPDATE message_parts SET data=CAST(replace(CAST(data AS TEXT),'original','replaced') AS BLOB) WHERE id=20");
        assert!(app.reply_draft(&drawn).is_none());
        app.reload();
        app.select_message(10);
        assert_eq!(app.body_text(), "正文\n-- \nreplaced");
        assert_eq!(app.reply_draft(app.drawn_reply().unwrap()).unwrap().fields().body, "\n\n>正文\n");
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
    fn draft_uses_the_entire_selected_reply_to_and_rechecks_it_before_activation() {
        let f = Fixture::new();
        f.populate();
        f.exec(c"UPDATE message_parts SET header=CAST('From: Source <from@example.invalid>'||char(13,10)||
            'Reply-To: Desk <\"west,team\"@example.invalid>,'||char(13,10)||
            ' a@example.invalid, a@example.invalid'||char(13,10)||
            'To: me@example.invalid'||char(13,10)||'Cc: cc@example.invalid'||char(13,10)||
            'Bcc: hidden@example.invalid'||char(13,10)||'Message-ID: <first@thread>'||char(13,10) AS BLOB)");
        let mut app = App::open(&f.path());
        app.select_message(10);
        let offer = app.reply_offer(app.reader_header_key().unwrap()).unwrap();
        let mut reply = app.reply_draft(&offer).unwrap();
        assert_eq!(reply.fields().to, "\"west,team\"@example.invalid, a@example.invalid, a@example.invalid");
        // Like Android's already-added recipients, this verified list goes straight to the body.
        let routed = reply.fields().to.clone();
        assert_eq!(reply.focus(), draft::Field::Body);
        reply.set(draft::Field::To, routed.clone()); // Native widget echoes the seed.
        reply.set(draft::Field::Subject, String::new());
        assert_eq!(reply.focus(), draft::Field::Subject);
        reply.set(draft::Field::To, "unfinished@".into());
        assert_eq!(reply.focus(), draft::Field::To);
        reply.set(draft::Field::To, routed); // User-edited text no longer carries the reader's proof.
        assert_eq!(reply.focus(), draft::Field::To);
        assert!(reply.fields().cc.is_empty() && reply.fields().bcc.is_empty() && reply.key().is_none());
        assert_eq!(reply.fields().in_reply_to.as_ref().unwrap().message_id(), "<first@thread>");
        f.exec(c"UPDATE message_parts SET header=CAST(replace(CAST(header AS TEXT),' a@example.invalid,',' b@example.invalid,') AS BLOB)");
        assert!(app.reply_draft(&offer).is_none());
        app.reload();
        app.select_message(10);
        let reply = app.reply_draft(app.drawn_reply().unwrap()).unwrap();
        assert_eq!(reply.fields().to, "\"west,team\"@example.invalid, b@example.invalid, a@example.invalid");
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
        assert_eq!(fields.body, "\n\n>Fixture body.");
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

#[cfg(test)]
mod attribution_tests {
    use super::*;
    use crate::tests::Fixture;

    fn fixture() -> Fixture {
        let f = Fixture::new();
        f.populate();
        f.exec(c"ALTER TABLE messages ADD COLUMN sender_list TEXT;
            UPDATE messages SET sender_list='first@example.invalid;'||char(1)||'Field, Port,'||char(1)||'second@example.invalid';
            UPDATE message_parts SET header=CAST('From: Wire <wire@example.invalid>, Other <other@example.invalid>'||char(13,10)||
                'Reply-To: route@example.invalid'||char(13,10)||'Bcc: private@example.invalid'||char(13,10)||
                'Date: Thu, 1 Jan 1970 00:00:00 +0000'||char(13,10) AS BLOB),
                data=CAST('Visible'||char(10)||'-- '||char(10)||'Signature' AS BLOB)");
        f
    }

    #[test]
    fn local_message_quotes_only_first_packed_from_without_leaking_date_route_or_signature() {
        let f = fixture();
        let mut app = App::open(&f.path());
        app.select_message(10);
        let offer = app.drawn_reply().unwrap();
        let edit = app.reply_draft_with(offer, |authors, sent_ms| {
            assert_eq!(authors, "\"Field, Port\" <first@example.invalid>");
            assert_eq!(sent_ms, None);
            Some(format!("{authors} wrote:"))
        }).unwrap();
        assert_eq!(edit.fields().to, "route@example.invalid");
        assert_eq!(edit.fields().body, "\n\n\"Field, Port\" <first@example.invalid> wrote:\n>Visible\n");
        assert!(edit.fields().cc.is_empty() && edit.fields().bcc.is_empty());

        // With no packed From, read the actual original field (not the reply address).
        f.exec(c"UPDATE messages SET sender_list=NULL");
        app.reload();
        app.select_message(10);
        let edit = app.reply_draft_with(app.drawn_reply().unwrap(), |authors, sent_ms| {
            assert_eq!(sent_ms, None);
            Some(authors.to_owned())
        }).unwrap();
        assert_eq!(edit.fields().body, "\n\nWire <wire@example.invalid>, Other <other@example.invalid>\n>Visible\n");

        f.exec(c"UPDATE messages SET sender_list='display only,'||char(1)||'valid@example.invalid'");
        app.reload();
        app.select_message(10);
        let edit = app.reply_draft_with(app.drawn_reply().unwrap(), |_,_| panic!("not a verified first From")).unwrap();
        assert_eq!(edit.fields().body, "\n\n>Visible\n");
    }

    #[test]
    fn stale_during_attribution_cannot_publish_and_a_missing_body_does_not_request_a_caption() {
        let f = fixture();
        let mut app = App::open(&f.path());
        app.select_message(10);
        let edit = app.reply_draft_with(app.drawn_reply().unwrap(), |_,_| {
            f.exec(c"UPDATE messages SET subject='Replacement subject' WHERE id=10");
            Some("Old author:".into())
        });
        assert!(edit.is_none());
        f.exec(c"UPDATE message_parts SET data=CAST('' AS BLOB)");
        app.reload();
        app.select_message(10);
        assert!(app.body_text().is_empty());
        let offer = app.reply_offer(app.reader_header_key().unwrap()).unwrap();
        let edit = app.reply_draft_with(&offer, |_,_| panic!("no displayed text")).unwrap();
        assert!(edit.fields().body.is_empty());
    }

    #[test]
    fn quote_style_changes_only_the_local_draft_body_and_rechecks_the_source_after_formatting() {
        let f = fixture();
        let mut app = App::open(&f.path());
        app.select_message(10);
        let offer = app.drawn_reply().unwrap();
        let prefix = app.reply_draft_styled(offer, QuoteStyle::Prefix, &["en"], |_| None).unwrap();
        let header = app.reply_draft_styled(offer, QuoteStyle::Header, &["en"], |_| Some("Local date".into())).unwrap();
        let (p, h) = (prefix.fields(), header.fields());
        assert_eq!(p.to, "route@example.invalid");
        assert_eq!((&p.to, &p.subject), (&h.to, &h.subject));
        assert!(p.in_reply_to == h.in_reply_to);
        assert!(p.body.contains(" wrote:") && p.body.contains(">Visible"));
        assert!(h.body.starts_with("\n-------- Original Message --------\nFrom: \"Field, Port\" <first@example.invalid>\nSent: Local date\n"));
        assert!(h.body.ends_with("\n\nVisible\n"));
        assert!(!h.body.contains("private@example.invalid") && !h.body.contains("Signature"));
        let stale = app.reply_draft_styled(offer, QuoteStyle::Header, &["en"], |_| {
            f.exec(c"UPDATE messages SET subject='Different subject' WHERE id=10");
            Some("old date".into())
        });
        assert!(stale.is_none());
    }
}
