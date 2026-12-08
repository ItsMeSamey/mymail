//! Inbox excerpts from the decoded projection of the *current* owned Maildir.
//! No source-file reads, migration, MIME fetching or external image loads.
use super::{sqlite3_column_int64, sqlite3_column_type, Statement};
use mail_reader_document::ReaderDocument;

// Offline account files can retain stale data beside a non-text state. Do the
// exact, case-sensitive type check before copying anything from that column.
pub(super) const STORED: &str = ",CASE WHEN typeof(m.preview_type)='text'
    AND m.preview_type COLLATE BINARY='text' AND typeof(m.preview)='text' THEN substr(m.preview,1,256) END";

// Verified by author_page_pin in the very same read snapshot. Keep the normal
// short body in the page query. Never put a large body in an SQLite result
// register merely to truncate it in Rust. Do not parse a partial HTML document.
pub(super) const FIELDS: &str = ",CASE WHEN typeof(b.body)='blob' AND b.html IN (0,1)
    THEN CASE WHEN length(b.body)<=8192 THEN b.html WHEN b.html=0 THEN 2 END END,
    CASE WHEN typeof(b.body)='blob' AND b.html IN (0,1) AND length(b.body)<=8192 THEN b.body END";
const LIMIT: usize = 8192;

impl Statement<'_> {
    pub(super) fn maildir_preview(&self, id: i64) -> Option<String> {
        if unsafe { sqlite3_column_type(self.raw, 9) } != 1 { return None; }
        let kind = unsafe { sqlite3_column_int64(self.raw, 9) };
        let prefix;
        let bytes = match kind {
            0 | 1 => self.bytes(10).ok()?,
            2 => {
                // The page statement is still on this row. Borrow its live DB
                // handle to read only this prefix, even for a 1 MiB body.
                prefix = unsafe { crate::sync::maildir_preview_prefix(self._store.0, id, LIMIT) }.ok()?;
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
        let text = text.strip_prefix('\u{feff}').unwrap_or(text);
        if text.contains('\0') || text.trim_start().starts_with("-----BEGIN PGP MESSAGE-----") { return None; }
        mail_backend::inbox_preview(text, kind == 1, |s|
            ReaderDocument::from_html_with_image_label(s, crate::catalog::reader_image_label()).ok().map(|doc| doc.text))
        .map(|s| super::list_title(s.as_bytes()))
    }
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
            let view = row.inbox_presentation("No subject", "To", false);
            assert_eq!((view.excerpt, view.spoken_summary().1), (expected, expected), "{title}");
        }
        assert_eq!(message("huge").2.preview, format!("{}…", "x".repeat(511)));
        let old = message("plain").0;
        // Local synthetic fixture damage: a broken optional excerpt cannot replace
        // the row, fail the Inbox or disclose arbitrary storage as text.
        f.exec(c"UPDATE maildir_bodies SET body=x'ff61' WHERE id=(SELECT id FROM messages WHERE subject='plain')");
        let again = store.message_page(1, PageRequest::Newest).unwrap();
        let damaged = again.rows.iter().find(|r| r.0 == old).unwrap();
        assert_eq!(damaged.1, "plain");
        assert!(damaged.2.preview.is_empty());
        assert!(fs::read_to_string(dir.join("new/plain")).unwrap().contains("Older note"));
    }
}
