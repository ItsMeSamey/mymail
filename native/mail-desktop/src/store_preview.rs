//! Inbox excerpts from the current, read-only desktop mirror snapshot.
//! No source-file reads, migration, MIME fetching or external image loads.
use super::{sqlite3_column_int64, sqlite3_column_type, Statement, Store};
use mail_reader_document::ReaderDocument;

// Offline account files can retain stale data beside a non-text state. Do the
// exact, case-sensitive type check before copying anything from that column.
pub(super) fn stored(sql: &mut String, account: bool) {
    sql.push_str(",CASE (CASE WHEN typeof(m.preview_type)='text' THEN m.preview_type END) COLLATE BINARY");
    if account { sql.push_str(" WHEN 'encrypted' THEN 1"); }
    // The stock producer can store 512 UTF-16 units including its final ellipsis.
    // SQLite counts scalars: 512 preserves every complete stock excerpt and
    // still bounds a malformed or oversized stored value before copying it.
    sql.push_str(" WHEN 'text' THEN CASE WHEN typeof(m.preview)='text' THEN substr(m.preview,1,512) END END");
}

// Verified by author_page_pin in the very same read snapshot. Keep the normal
// short body in the page query. Never put a large body in an SQLite result
// register merely to truncate it in Rust. Do not parse a partial HTML document.
const FIELDS: &str = ",CASE WHEN typeof(b.body)='blob' AND b.html IN (0,1)
    THEN CASE WHEN length(b.body)<=8192 THEN b.html WHEN b.html=0 THEN 2 END END,
    CASE WHEN typeof(b.body)='blob' AND b.html IN (0,1) AND length(b.body)<=8192 THEN b.body END";
// A registered IMAP import records either a decoded UTF-8 BLOB or a
// one-based suffix offset in the complete MIME message. Keep inactive epochs,
// header-only imports and large original messages out of the result register.
pub(super) const IMAP_JOIN: &str = " LEFT JOIN main.imap_messages i ON i.id=m.id
    AND i.epoch=(SELECT active FROM main.remote WHERE id=?1)";
// Header-only rows still own flags, never a preview. Gate both result
// registers (and the repair overlay below) before accessing any body.
const IMAP_BODY: &str = "typeof(i.complete)='integer' AND i.complete=1
    AND typeof(i.html)='integer' AND i.html IN (0,1)
    AND (i.text_start IS NULL OR (typeof(i.text_start)='integer' AND typeof(i.raw)='blob'
         AND i.text_start BETWEEN 1 AND min(8193,length(i.raw)+1)
         AND (i.html=0 OR length(i.raw)-i.text_start+1<=8192)))";
const IMAP_KIND: &str = "CASE WHEN i.text_start IS NOT NULL THEN CASE WHEN length(i.raw)<=8192 THEN -i.text_start ELSE 3 END
    WHEN typeof(i.decoded)='blob' THEN CASE WHEN length(i.decoded)<=8192 THEN i.html WHEN i.html=0 THEN 2 END END END";
const IMAP_BYTES: &str = "CASE WHEN i.text_start IS NOT NULL THEN CASE WHEN length(i.raw)<=8192 THEN i.raw ELSE i.text_start END
    WHEN typeof(i.decoded)='blob' AND length(i.decoded)<=8192 THEN i.decoded END END";
const REPAIRED_JOIN: &str = " LEFT JOIN main.imap_repaired_bodies r ON r.id=i.id
    AND typeof(i.complete)='integer' AND i.complete=1 AND typeof(i.html)='integer' AND i.html IN (0,1) AND i.text_start IS NULL AND i.decoded IS NULL
    AND typeof(r.html)='integer' AND r.html IN (0,1) AND typeof(r.body)='blob'";
const REPAIRED_FIELDS: &str = ",CASE WHEN length(r.body)<=8192 THEN r.html WHEN r.html=0 THEN 2 END,
    CASE WHEN length(r.body)<=8192 THEN r.body END";

// NULL means no row. A malformed present row suppresses the legacy body,
// just like a computed-empty result.
const CACHED_FIELD: &str = ",CASE WHEN p.id IS NOT NULL THEN
    CASE WHEN typeof(p.excerpt)='text' AND length(CAST(p.excerpt AS BLOB))<=2048
        THEN p.excerpt ELSE '' END END";
const LEGACY_COLUMN: i32 = 9;
const REPAIRED_COLUMN: i32 = LEGACY_COLUMN + 2;

#[derive(Clone, Copy, PartialEq, Eq)]
enum Legacy { Maildir, Imap, RepairedImap }

#[derive(Clone, Copy)]
pub(super) struct Projection {
    legacy: Option<Legacy>,
    cached: bool,
}

impl Projection {
    pub(super) fn from_pin(store: &Store, mirror: crate::sync::AuthorMirror) -> (Option<Self>, bool, bool) {
        match mirror {
            crate::sync::AuthorMirror::Maildir { .. } => {
                let cached = unsafe { crate::sync::owns_maildir_inbox_preview(store.0) }.unwrap_or(false);
                (Some(Self { legacy: Some(Legacy::Maildir), cached }), false, false)
            }
            crate::sync::AuthorMirror::Imap => {
                // The author pin alone does not verify the physical payload or flag overlay.
                let (preview, flags, attachments) = unsafe { crate::sync::imap_page_layout(store.0) }.unwrap_or_default();
                let legacy = preview.map(|repaired| if repaired { Legacy::RepairedImap } else { Legacy::Imap });
                let cached = unsafe { crate::sync::owns_imap_inbox_preview(store.0) }.unwrap_or(false);
                ((legacy.is_some() || cached).then_some(Self { legacy, cached }), flags, attachments)
            }
        }
    }

    pub(super) fn fields(self, sql: &mut String) {
        match self.legacy {
            Some(Legacy::Maildir) => sql.push_str(FIELDS),
            Some(Legacy::Imap | Legacy::RepairedImap) => {
                for value in [IMAP_KIND, IMAP_BYTES] {
                    if self.cached { sql.push_str(",CASE WHEN p.id IS NULL THEN "); }
                    else { sql.push(','); }
                    sql.push_str("CASE WHEN ");
                    sql.push_str(IMAP_BODY);
                    sql.push_str(" THEN ");
                    sql.push_str(value);
                    if self.cached { sql.push_str(" END"); }
                }
                if self.legacy == Some(Legacy::RepairedImap) { sql.push_str(REPAIRED_FIELDS); }
            }
            None => {}
        }
        if self.cached { sql.push_str(CACHED_FIELD); }
    }

    pub(super) fn join(self, sql: &mut String) {
        if self.legacy == Some(Legacy::Maildir) {
            if self.cached { sql.push_str(" LEFT JOIN main.maildir_inbox_previews p ON p.id=m.id"); }
            sql.push_str(" LEFT JOIN main.maildir_bodies b ON b.id=m.id");
            if self.cached { sql.push_str(" AND p.id IS NULL"); }
        } else {
            sql.push_str(IMAP_JOIN);
            if self.cached {
                sql.push_str(" LEFT JOIN main.imap_inbox_excerpts p ON p.id=i.id
                    AND typeof(i.complete)='integer' AND i.complete=1");
            }
            if self.legacy == Some(Legacy::RepairedImap) {
                sql.push_str(REPAIRED_JOIN);
                if self.cached { sql.push_str(" AND p.id IS NULL"); }
            }
        }
    }

    fn cached_column(self) -> i32 {
        LEGACY_COLUMN + match self.legacy {
            Some(Legacy::RepairedImap) => 4,
            Some(_) => 2,
            None => 0,
        }
    }
}

const LIMIT: usize = 8192;

impl Statement<'_> {
    pub(super) fn mirror_preview(&self, id: i64, projection: Projection) -> Option<String> {
        if projection.cached {
            let col = projection.cached_column();
            if unsafe { sqlite3_column_type(self.raw, col) } != 5 {
                return self.column_bytes(col, true).ok()
                    .and_then(|bytes| std::str::from_utf8(bytes).ok())
                    .filter(|text| !text.contains('\0'))
                    .map(|text| super::list_title(text.as_bytes()));
            }
        }
        let legacy = projection.legacy?;
        let col = if legacy == Legacy::RepairedImap
            && unsafe { sqlite3_column_type(self.raw, LEGACY_COLUMN) } == 5 {
            REPAIRED_COLUMN
        } else {
            LEGACY_COLUMN
        };
        if unsafe { sqlite3_column_type(self.raw, col) } != 1 { return None; }
        let kind = unsafe { sqlite3_column_int64(self.raw, col) };
        if legacy != Legacy::Maildir && (kind < 0 || kind == 3) {
            // The header may occupy at most LIMIT bytes before the selected suffix.
            let position = if kind < 0 { kind.checked_neg()? } else {
                if unsafe { sqlite3_column_type(self.raw, col + 1) } != 1 { return None; }
                unsafe { sqlite3_column_int64(self.raw, col + 1) }
            };
            let offset = usize::try_from(position.checked_sub(1)?).ok()?;
            if offset > LIMIT { return None; }
            let prefix;
            let wire = if kind < 0 { self.bytes(col + 1).ok()? } else {
                // Include one lookahead byte: an exact-fit body is complete,
                // a truncated frame must use the plain-root-only path.
                prefix = unsafe { crate::sync::preview_prefix(self._store.0, crate::sync::CachedBody::ImapWire,
                    id, offset + LIMIT + 1) }.ok()?;
                &prefix
            };
            let (text, html) = crate::sync::selected_imap_excerpt(wire, offset, LIMIT)?;
            return excerpt(&text, html);
        }
        let prefix;
        let bytes = match kind {
            0 | 1 => self.bytes(col + 1).ok()?,
            2 => {
                // The page statement is still on this row. Borrow its live DB
                // handle to read only this prefix, even for a 1 MiB body.
                use crate::sync::CachedBody;
                let source = if legacy == Legacy::Maildir { CachedBody::Maildir }
                    else if col == REPAIRED_COLUMN { CachedBody::ImapRepair } else { CachedBody::ImapDecoded };
                prefix = unsafe { crate::sync::preview_prefix(self._store.0, source, id, LIMIT) }.ok()?;
                &prefix
            }
            _ => return None,
        };
        let text = match std::str::from_utf8(bytes) {
            Ok(text) => text,
            Err(e) if kind == 2 && e.error_len().is_none() =>
                std::str::from_utf8(&bytes[..e.valid_up_to()]).ok()?,
            Err(_) => return None,
        };
        excerpt(text, kind == 1)
    }
}

fn excerpt(text: &str, html: bool) -> Option<String> {
    let text = text.strip_prefix('\u{feff}').unwrap_or(text);
    if text.contains('\0') || text.trim_start().starts_with("-----BEGIN PGP MESSAGE-----") { return None; }
    mail_backend::inbox_preview(text, html, |s|
        ReaderDocument::from_html_with_image_label(s, crate::catalog::reader_image_label()).ok().map(|doc| doc.text))
        .map(|s| super::list_title(s.as_bytes()))
}

#[cfg(test)]
mod tests {
    use super::super::{PageRequest, Store};
    use crate::{sync, tests::Fixture};
    use std::fs;

    #[test]
    fn maildir_publishes_only_the_current_visible_excerpt_without_changing_source_or_identity() {
        let f = Fixture::new();
        let profile = f.path();
        let dir = profile.with_file_name("excerpt-maildir");
        for sub in ["cur", "new", "tmp"] { fs::create_dir_all(dir.join(sub)).unwrap(); }
        let write = |id: &str, kind: &str, text: &str| {
            fs::write(dir.join("new").join(id), format!(
                "Subject: {id}\r\nFrom: Source <from@example.invalid>\r\nContent-Type: {kind}; charset=utf-8\r\n\r\n{text}"
            )).unwrap();
        };
        write("plain", "text/plain", "Actual reply.\r\n\r\nOn Tuesday someone wrote:\r\n> Older note\r\n-- \r\nsignature");
        write("rich", "text/html", "<p>Read <b>this &amp; that</b></p><script>invisible()</script>");
        write("huge", "text/plain", &format!("{}💌{}", "x".repeat(8191), "z".repeat(42_000)));
        write("markup", "text/plain", "A &amp; B\r\n-- \r\nSig");
        write("opaque", "text/html", &format!("<div hidden>{}</div>", "private".repeat(2000)));
        write("asset", "application/octet-stream", "not an excerpt");
        sync::configure_maildir(&profile, &dir).unwrap();
        sync::run_pending(&profile).unwrap();
        let store = Store::open(&profile).unwrap();
        let rows = store.message_page(1, PageRequest::Newest).unwrap().rows;
        let message = |title| rows.iter().find(|r| r.1 == title).unwrap();
        for (title, expected) in [("plain", "Actual reply."), ("rich", "Read this & that"),
            ("markup", "A & B"), ("asset", ""), ("opaque", "")] {
            let row = message(title);
            let view = row.inbox_presentation("No subject", "To:", "<Unknown Recipient>", false);
            assert_eq!((view.excerpt, view.spoken_summary().1), (expected, expected), "{title}");
        }
        assert_eq!(message("huge").2.preview, format!("{}…", "x".repeat(511)));
        let old = message("plain").0;
        // A damaged reader payload cannot overwrite an independently saved excerpt.
        f.exec(c"UPDATE maildir_bodies SET body=x'ff61' WHERE id=(SELECT id FROM messages WHERE subject='plain')");
        let again = store.message_page(1, PageRequest::Newest).unwrap();
        let damaged = again.rows.iter().find(|r| r.0 == old).unwrap();
        assert_eq!(damaged.1, "plain");
        assert_eq!(damaged.2.preview, "Actual reply.");
        // Before this projection existed, the only available excerpt came from
        // the reader. With a damaged legacy body it must stay empty.
        f.exec(c"DELETE FROM maildir_inbox_previews WHERE id=(SELECT id FROM messages WHERE subject='plain')");
        let legacy = store.message_page(1, PageRequest::Newest).unwrap();
        assert!(legacy.rows.iter().find(|r| r.0 == old).unwrap().2.preview.is_empty());
        assert!(fs::read_to_string(dir.join("new/plain")).unwrap().contains("Older note"));
    }
}
