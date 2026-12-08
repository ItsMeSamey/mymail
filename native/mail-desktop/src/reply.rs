//! A direct reply is a new, unsent, profile-local draft. No identity is
//! inferred from the IMAP login, account label, or the incoming recipient list.
use crate::{draft::{self, DraftFields, DraftSession}, reader_load::ReadRequest, App};
use mail_backend::compose_quote::{prefix_quote, LineRules};

#[derive(PartialEq, Eq)]
pub(crate) struct Offer {
    key: ReadRequest,
    recipient: String,
    subject: String,
}

impl Offer {
    pub(crate) fn new(key: ReadRequest, (recipient, subject): (String,String)) -> Self {
        Self { key, recipient, subject }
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
        let (recipient, subject) = self.store.as_ref()?.direct_reply(key.folder, key.id, true).ok()??;
        Some(Offer { key, recipient, subject })
    }

    pub(crate) fn reply_draft(&self, drawn: &Offer) -> Option<DraftSession> {
        let now = self.reply_offer(drawn.key)?;
        if now != *drawn { return None; }
        let subject = now.subject.trim_start();
        // Consume one German reply marker, including its delimiter before trimming.
        let subject = if subject.get(..2).is_some_and(|p| p.eq_ignore_ascii_case("aw")) {
            subject[2..].strip_prefix(|c: char| c == ':' || c.is_whitespace()).unwrap_or(subject)
        } else { subject }.trim();
        let subject = if subject.get(..3).is_some_and(|p| p.eq_ignore_ascii_case("re:")) {
            subject.to_owned()
        } else if subject.is_empty() { "Re:".into() } else { format!("Re: {subject}") };
        let mut fields = DraftFields { to: now.recipient, subject, ..DraftFields::default() };
        // Quote only already displayed text from the current, unencrypted reader.
        // Never insert the MIME envelope, private header fields, or raw HTML.
        let text = self.body_text();
        if !text.is_empty() && text.len() <= 64 * 1024 && !text.contains('\0') {
            if !self.store.as_ref()?.confirms_quote(drawn.key.folder, drawn.key.id, text) { return None; }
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
    fn german_reply_subjects_reach_local_drafts() {
        let fixture = Fixture::new();
        fixture.populate();
        fixture.exec(c"UPDATE message_parts SET header=CAST('From: Source <source@example.invalid>'||char(13,10) AS BLOB);
            WITH subjects(id, subject) AS (VALUES (21,'AW: hello'),(22,'  aw:'||char(0x2009)||'rE: hello  '),
                (23,'Awesome'),(24,'Aw'),(25,'aW'||char(0xa0)),(26,'AW : hello'),
                (27,'AW: AW: hello'),(28,'AW'||char(0x200b)||'hello'),(29,'aW'||char(0x202f)||'hello'),
                (30,'AW:: hello'))
            INSERT INTO messages(id,folder_id,subject,deleted,empty,date,message_part_id)
            SELECT id,1,subject,0,0,id,20 FROM subjects");
        let mut app = App::open(&fixture.path());
        for (id, expected) in [
            (21,"Re: hello"), (22,"rE: hello"), (23,"Re: Awesome"), (24,"Re: Aw"), (25,"Re:"),
            (26,"Re: : hello"), (27,"Re: AW: hello"), (28,"Re: AW\u{200b}hello"), (29,"Re: hello"),
            (30,"Re: : hello"),
        ] {
            app.select_message(id);
            let reply = app.reply_draft(app.drawn_reply().unwrap()).unwrap();
            assert_eq!(reply.fields().subject, expected);
            assert_eq!(reply.fields().to, "source@example.invalid");
            assert!(reply.key().is_none() && !reply.is_dirty());
        }
    }

    #[test]
    fn selected_incoming_reply_stays_local_and_rejects_retired_publications() {
        let f = Fixture::new();
        f.populate();
        f.exec(c"UPDATE message_parts SET header=CAST('From: Source <source@example.invalid>'||char(13,10)||
            'Reply-To: replies@example.invalid'||char(13,10)||'Cc: never@example.invalid'||char(13,10)||
            'Bcc: blind@example.invalid'||char(13,10) AS BLOB)");
        let mut app = App::open(&f.path());
        app.select_message(10);
        let key = app.reader_header_key().unwrap();
        let drawn = app.reply_offer(key).unwrap();
        let reply = app.reply_draft(&drawn).unwrap();
        let fields = reply.fields();
        assert_eq!(fields.to, "replies@example.invalid");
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
