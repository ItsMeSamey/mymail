//! Selected-only, read-only fallback for a complete original whose old import
//! has no body projection. This never participates in repair scheduling.
use super::{ReaderKind, ReaderPart, Result, Store, UNAVAILABLE};

impl Store {
    pub(super) fn read_unprojected_imap<T>(&self, folder: i64, id: i64, check: impl Fn() -> Result<()>,
        recipients: Option<&mut Option<crate::reader_envelope::CompactRecipients>>,
        render: impl FnOnce(ReaderPart) -> Result<T>) -> Result<T> {
        if !self.is_mirror() || folder != 1 || id <= 0 { return Err(UNAVAILABLE.into()); }
        check()?;
        if !unsafe { crate::sync::owns_selected_body_cache(self.0) }.unwrap_or(false) {
            return Err(UNAVAILABLE.into());
        }
        check()?;
        // The caller's LEFT JOIN still holds the visible message at ROW, with
        // no root in the verified main.message_parts view (including the v4+
        // repair overlay). No second overlay lookup or cursor read is necessary.
        let mut q = self.prepare(c"SELECT i.raw FROM main.imap_messages i
            JOIN main.remote r ON r.id=?1 AND typeof(r.active)='integer' AND r.active=i.epoch
            WHERE i.id=?2 AND typeof(i.epoch)='integer' AND i.epoch BETWEEN 1 AND 4294967295
            AND typeof(i.uid)='integer' AND i.uid BETWEEN 1 AND 4294967295
            AND typeof(i.complete)='integer' AND i.complete=1 AND i.text_start IS NULL AND i.decoded IS NULL
            AND typeof(i.raw)='blob' AND length(i.raw) BETWEEN 1 AND 1048576", &[folder,id])?;
        if !q.next()? { return Err(UNAVAILABLE.into()); }
        check()?;
        let (html, text) = crate::sync::cached_reader_projection(q.bytes(0)?).ok_or(UNAVAILABLE)?;
        check()?;
        if let Some(slot) = recipients {
            *slot = crate::reader_envelope::CompactRecipients::from_header(crate::sync::HeaderBlock::MessagePrefix(q.bytes(0)?));
        }
        render(ReaderPart { kind: if html { ReaderKind::Html } else { ReaderKind::Plain },
            require_readable: true, bytes: text.into_bytes(), encoding: "8bit".into(), charset: "utf-8".into() })
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::tests::Fixture;

    fn fixture() -> Fixture {
        let f = Fixture::new();
        crate::sync::configure_imap(&f.path(), "cache.invalid", 993, "synthetic", "INBOX").unwrap();
        f.exec(c"UPDATE remote SET active=7,epoch=8,through_uid=1;
            INSERT INTO imap_messages(id,epoch,uid,flags,subject,raw,complete,html) VALUES
            (11,7,1,0,'Older report',CAST('Content-Type: multipart/report; boundary=r

--r
Content-Type: text/html

<p>Human <b>notice</b>.</p><img src=\"cid:local\" alt=\"Label only\">
--r
Content-Type: text/html

<p>Do not substitute machine data.</p>
--r--
' AS BLOB),1,0),
            (12,8,1,0,'Staged replacement',CAST('Subject: Cached replacement

Replacement.' AS BLOB),1,0);
            INSERT INTO imap_dates SELECT id,id FROM imap_messages");
        f
    }

    #[test]
    fn idle_complete_selected_original_supplies_only_its_normal_readable_scene() {
        let f = fixture();
        for legacy_v4 in [false,true] {
            if legacy_v4 {
                f.exec(c"ALTER TABLE imap_messages DROP COLUMN has_attachments; PRAGMA user_version=4");
            }
            let before = std::fs::read(f.path()).unwrap();
            let store = Store::open(&f.path()).unwrap();
            let scene = store.read_scene(1,11).unwrap();
            assert!(scene.text.contains("Human notice.") && !scene.text.contains("machine"));
            assert!(scene.runs().any(|(s,style)| s.contains("notice") && style.contains(mail_reader_document::InlineStyle::BOLD)));
            let (same, plan) = store.read_scene_with_cids(1,11).unwrap();
            assert_eq!(same,scene);
            assert!(!scene.inline_cids.is_empty() && plan.is_none());
            assert!(store.read_scene(1,12).is_err() && store.read_scene(2,11).is_err());
            assert_eq!(std::fs::read(f.path()).unwrap(), before); // No materialization or reopened repair.
        }
    }

    #[test]
    fn pending_repair_does_not_block_reading_or_override_a_published_body() {
        let f = fixture();
        let s = Store::open(&f.path()).unwrap();
        f.exec(c"INSERT INTO imap_body_repair VALUES(1,0,11)");
        let pending = std::fs::read(f.path()).unwrap();
        let human = s.read_scene(1,11).unwrap();
        assert!(human.text.contains("Human notice."));
        assert_eq!(std::fs::read(f.path()).unwrap(), pending);
        f.exec(c"UPDATE imap_body_repair SET after_id=11");
        let exhausted = std::fs::read(f.path()).unwrap();
        assert_eq!(s.read_scene(1,11).unwrap(), human);
        assert_eq!(std::fs::read(f.path()).unwrap(), exhausted);
        f.exec(c"INSERT INTO imap_repaired_bodies VALUES(11,CAST('Published repair' AS BLOB),0)");
        assert_eq!(s.read_scene(1,11).unwrap().text, "Published repair");
        f.exec(c"UPDATE imap_messages SET decoded=CAST('Primary body' AS BLOB) WHERE id=11");
        assert_eq!(s.read_scene(1,11).unwrap().text, "Primary body");
        f.exec(c"UPDATE imap_messages SET decoded=CAST('<script>no readable body</script>' AS BLOB),html=1 WHERE id=11");
        assert!(s.read_scene(1,11).is_err());
        f.exec(c"DELETE FROM imap_repaired_bodies; UPDATE imap_messages SET decoded=NULL,html=0,complete=0 WHERE id=11");
        assert!(s.read_scene(1,11).is_err());
        f.exec(c"UPDATE imap_messages SET complete=1,raw=zeroblob(1048577) WHERE id=11");
        assert!(s.read_scene(1,11).is_err());
        f.exec(c"UPDATE imap_messages SET raw='Subject: Not a stored wire BLOB' WHERE id=11");
        assert!(s.read_scene(1,11).is_err());
        f.exec(c"UPDATE imap_messages SET raw=CAST('Subject: Kept' || char(10,10) || 'Ordinary.' AS BLOB) WHERE id=11;
            DROP TABLE imap_flag_overrides; CREATE VIEW imap_flag_overrides AS SELECT 11 AS id,0 AS flags");
        assert!(s.read_scene(1,11).is_err(), "unverified active-feed layout");
    }

    #[test]
    fn projected_recipients_come_from_the_active_complete_original_not_the_rendered_body() {
        let f = fixture(); // Both epochs contain UID 1, but local IDs differ.
        f.exec(c"UPDATE imap_messages SET raw=CAST('To: Ada <a@example.invalid>, Bo <b@example.invalid>'
               || char(13,10) || 'Cc: Ada <a@example.invalid>' || char(13,10,13,10) || 'Wire body' AS BLOB),
               decoded=CAST('Primary projection' AS BLOB) WHERE id=11;
            UPDATE imap_messages SET raw=CAST('To: Next <next@example.invalid>' || char(13,10,13,10) || 'Next wire body' AS BLOB),
               decoded=CAST('Next projection' AS BLOB) WHERE id=12;
            INSERT INTO imap_body_repair VALUES(1,0,11)");
        let s = Store::open(&f.path()).unwrap();
        let selected = |id| s.read_body_with_metadata(1, id, || Ok(()), crate::reader::project).map(|(doc, meta)| (doc, meta.recipients));
        let original = ["a@example.invalid", "b@example.invalid", "a@example.invalid"];
        let before = std::fs::read(f.path()).unwrap();
        let (body, people) = selected(11).unwrap();
        assert_eq!(body.text, "Primary projection");
        let people = people.unwrap();
        assert_eq!(people.total(), 3);
        assert_eq!(people.names(false, "me").collect::<Vec<_>>(), original);
        assert!(selected(12).is_err());
        assert_eq!(std::fs::read(f.path()).unwrap(), before);

        f.exec(c"UPDATE imap_messages SET decoded=NULL WHERE id=11;
            INSERT INTO imap_repaired_bodies VALUES(11,CAST('To: not-an-envelope@example.invalid' AS BLOB),0)");
        let (body, people) = selected(11).unwrap();
        assert_eq!(body.text, "To: not-an-envelope@example.invalid");
        assert_eq!(people.unwrap().names(false, "me").collect::<Vec<_>>(), original);

        f.exec(c"UPDATE imap_messages SET complete=0 WHERE id=11");
        assert!(selected(11).unwrap().1.is_none());
        f.exec(c"UPDATE imap_messages SET complete=1,raw=CAST('To: first@example.invalid' || char(13,10)
            || 'Cc: unfinished@example.invalid' AS BLOB) WHERE id=11");
        assert!(selected(11).unwrap().1.is_none(), "no complete root-header separator");
        f.exec(c"UPDATE remote SET active=8");
        assert!(selected(11).is_err());
        let (body, people) = selected(12).unwrap();
        assert_eq!(body.text, "Next projection");
        assert_eq!(people.unwrap().names(false, "me").collect::<Vec<_>>(), ["next@example.invalid"]);
    }

    #[test]
    fn selection_cancellation_and_reused_uids_cannot_switch_the_pinned_original() {
        let f = fixture();
        f.exec(c"PRAGMA journal_mode=WAL");
        let s = Store::open(&f.path()).unwrap();
        let calls = std::cell::Cell::new(0);
        for stop in [2,3,4,5] {
            calls.set(0);
            let canceled = s.read_body_while(1,11, || {
                let n = calls.get()+1; calls.set(n);
                if n == stop { Err("selection changed".into()) } else { Ok(()) }
            }, |_| -> Result<()> { panic!("a canceled original cannot reach the renderer") });
            assert_eq!(canceled.unwrap_err(), "selection changed");
        }
        calls.set(0);
        let scene = s.read_body_while(1,11, || {
            let n = calls.get()+1; calls.set(n);
            if n == 2 { f.exec(c"UPDATE remote SET active=8"); }
            Ok(())
        }, crate::reader::project).unwrap();
        assert!(scene.text.contains("Human notice.") && !scene.text.contains("Replacement."));
        assert!(s.read_scene(1,11).is_err());
        assert_eq!(s.read_scene(1,12).unwrap().text,"Replacement.");
        f.exec(c"INSERT INTO imap_flag_overrides VALUES(12,8)");
        assert!(s.read_scene(1,12).is_err());
        f.exec(c"DELETE FROM imap_messages WHERE id=12");
        assert!(s.read_scene(1,12).is_err());
    }
}
