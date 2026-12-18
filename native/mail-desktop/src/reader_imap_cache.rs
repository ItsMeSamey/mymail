//! Selected-only, read-only fallback for a complete original whose old import
//! has no body projection. This never participates in repair scheduling.
use super::{ReaderKind, ReaderPart, Result, Store, UNAVAILABLE};

use super::super::{ForwardSource, SelectedMetadata, Statement};

impl Store {
    // Callers keep the admitted visible message row at SQLITE_ROW. Verify
    // the complete payload, active view and repair overlay before opening raw.
    pub(super) fn selected_imap_entry(&self, folder: i64, id: i64, unprojected: bool,
                                     materialize: bool) -> Result<Statement<'_>> {
        if !self.is_mirror() || folder != 1 || id <= 0 { return Err(UNAVAILABLE.into()); }
        if !unsafe { crate::sync::owns_selected_body_cache(self.0) }.unwrap_or(false) {
            return Err(UNAVAILABLE.into());
        }
        let mut q = self.prepare(c"SELECT CASE WHEN ?4 THEN i.raw END,
            typeof(coalesce(o.flags,i.flags))='integer' AND coalesce(o.flags,i.flags) BETWEEN 0 AND 63
                AND (coalesce(o.flags,i.flags) & 24)=0,
            ?3 OR (SELECT user_version>=3 FROM pragma_user_version), i.epoch, i.uid, i.text_start IS NULL
            FROM main.imap_messages i JOIN main.remote r ON r.id=?1 AND typeof(r.active)='integer' AND r.active=i.epoch
            LEFT JOIN main.imap_flag_overrides o ON o.id=i.id
            WHERE i.id=?2 AND typeof(i.epoch)='integer' AND i.epoch BETWEEN 1 AND 4294967295
            AND typeof(i.uid)='integer' AND i.uid BETWEEN 1 AND 4294967295
            AND typeof(i.complete)='integer' AND i.complete=1
            AND (?3=0 OR (i.text_start IS NULL AND i.decoded IS NULL))
            AND typeof(i.raw)='blob' AND length(i.raw) BETWEEN 1 AND 1048576",
            &[folder,id,i64::from(unprojected),i64::from(materialize)])?;
        if !q.next()? { return Err(UNAVAILABLE.into()); }
        Ok(q)
    }

    pub(super) fn projected_imap_metadata(&self, folder: i64, id: i64, selected: &[u8]) -> Option<SelectedMetadata> {
        let q = self.selected_imap_entry(folder, id, false, true).ok()?;
        Some(imap_metadata(&q, q.bytes(0).ok()?, Some(selected)))
    }

    pub(super) fn read_unprojected_imap<T>(&self, folder: i64, id: i64, check: impl Fn() -> Result<()>,
        metadata: Option<&mut SelectedMetadata>,
        render: impl FnOnce(ReaderPart, bool) -> Result<T>) -> Result<T> {
        check()?;
        let q = self.selected_imap_entry(folder, id, true, true)?;
        check()?;
        let raw = q.bytes(0)?;
        let (html, text, related) = crate::sync::cached_reader_projection(raw).ok_or(UNAVAILABLE)?;
        check()?;
        if let Some(slot) = metadata {
            *slot = imap_metadata(&q, raw, (!html).then_some(text.as_bytes()));
        }
        render(ReaderPart { kind: if html { ReaderKind::Html } else { ReaderKind::Plain },
            require_readable: true, bytes: text.into_bytes(), encoding: "8bit".into(), charset: "utf-8".into() }, related)
    }
}

fn imap_metadata(q: &Statement<'_>, raw: &[u8], selected: Option<&[u8]>) -> SelectedMetadata {
    let recipients = if super::number(q,2) == 1 {
        crate::reader_envelope::CompactRecipients::from_header(crate::sync::HeaderBlock::MessagePrefix(raw))
    } else { None };
    let forward = selected.filter(|_| super::number(q,1) == 1).and_then(|text| ForwardSource::imap(raw,text));
    SelectedMetadata { recipients, forward }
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

    fn illustrated() -> Fixture {
        let f = fixture();
        f.exec(c"UPDATE imap_messages SET raw=CAST('Content-Type: multipart/related; boundary=rel; start=\"<Page>\"

--rel
Content-Type: image/png
Content-ID: <logo>

wrong case
--rel
Content-Type: image/png
Content-ID: <Logo>
Content-Transfer-Encoding: base64

aW1hZ2U=
--rel
Content-Type: text/html
Content-ID: <Page>

<p>Letter</p><img src=\"cid:Logo\" alt=\"Badge\"><img src=\"cid:Logo\" alt=\"Second\">
--rel--
' AS BLOB) WHERE id=11");
        f
    }

    fn images(store: &Store) -> Vec<(String, String, Vec<u8>)> {
        let (scene, plan) = store.read_scene_with_cids(1,11).unwrap();
        assert!(scene.text.contains("Letter"));
        assert_eq!(scene.inline_cids.len(),2);
        let mut seen = Vec::new();
        if let Some(plan) = plan {
            let read = store.read_cids(plan, || true, |cid, enc, wire| {
                seen.push((cid.to_owned(), enc.to_owned(), wire.to_vec()));
            });
            if read.is_err() { assert!(seen.is_empty()); }
        }
        seen
    }

    #[test]
    fn active_original_supplies_only_exact_selected_html_without_writing_a_projection() {
        let f = illustrated();
        let store = Store::open(&f.path()).unwrap();
        let expected = [("Logo".to_owned(),"base64".to_owned(),b"aW1hZ2U=".to_vec())];
        let before = std::fs::read(f.path()).unwrap();
        assert_eq!(images(&store), expected);
        assert_eq!(std::fs::read(f.path()).unwrap(),before);
        f.exec(c"INSERT INTO imap_repaired_bodies VALUES(11,
            CAST('<p>Letter</p><img src=\"cid:Logo\" alt=\"Badge\"><img src=\"cid:Logo\" alt=\"Second\">' AS BLOB),1)");
        assert_eq!(images(&store), expected);
        f.exec(c"UPDATE imap_messages SET decoded=(SELECT body FROM imap_repaired_bodies WHERE id=11),html=1 WHERE id=11;
            UPDATE imap_repaired_bodies SET body=x'61' WHERE id=11");
        assert_eq!(images(&store), expected);
        // Identical visible text and slot IDs do not prove identical source.
        f.exec(c"UPDATE imap_messages SET decoded=CAST(decoded||'<!-- other -->' AS BLOB) WHERE id=11");
        assert!(images(&store).is_empty());
        f.exec(c"UPDATE imap_messages SET decoded=NULL,complete=0 WHERE id=11;
            UPDATE imap_repaired_bodies SET body=CAST('<p>Letter</p><img src=\"cid:Logo\" alt=\"Badge\"><img src=\"cid:Logo\" alt=\"Second\">' AS BLOB) WHERE id=11");
        assert!(images(&store).is_empty());
        f.exec(c"UPDATE imap_messages SET complete=1 WHERE id=11;
            INSERT INTO imap_flag_overrides VALUES(11,16)");
        assert!(images(&store).is_empty());
        f.exec(c"DELETE FROM imap_flag_overrides;
            UPDATE imap_messages SET raw=CAST(replace(CAST(raw AS TEXT),'<logo>','<Logo>') AS BLOB) WHERE id=11");
        assert!(images(&store).is_empty(), "duplicate sibling identities are ambiguous");
    }

    #[test]
    fn image_plan_is_bound_to_connection_activation_and_reader_revision() {
        let f = illustrated();
        let first = Store::open(&f.path()).unwrap();
        let second = Store::open(&f.path()).unwrap();
        let plan = || first.read_scene_with_cids(1,11).unwrap().1.unwrap();
        assert!(second.read_cids(plan(), || true, |_,_,_| panic!("different connection")).is_err());
        assert!(first.read_cids(plan(), || false, |_,_,_| panic!("canceled")).is_err());
        let stale = plan();
        f.exec(c"UPDATE remote SET active=8");
        assert!(first.read_cids(stale, || true, |_,_,_| panic!("retired epoch")).is_err());
        assert!(first.read_scene_with_cids(1,11).is_err());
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

    #[test]
    fn original_fold_spacing_is_preserved_in_both_forward_editor_fields() {
        let f = fixture();
        f.exec(c"UPDATE imap_messages SET raw=CAST('X-Valid.42!: unknown'||char(13,10)||
            'Subject:   first  '||char(13,10)||'   second   '||char(13,10,13,10)||'Body' AS BLOB) WHERE id=11");
        let mut app = crate::App::open(&f.path());
        app.select_message(11);
        let visit = app.drawn_forward_visit().unwrap();
        let draft = app.forward_draft(&visit, &[], |_| None).unwrap();
        assert_eq!(draft.fields().subject,"Fwd: first     second");
        assert!(draft.fields().body.contains("\nSubject: first     second\n"));
    }

    #[test]
    fn forward_uses_only_the_complete_active_original_matching_the_selected_plain_body() {
        let f = fixture();
        f.exec(c"UPDATE imap_messages SET raw=CAST('Subject: =?UTF-8?Q?Caf=C3=A9?='||char(13,10)||
            'From: A <a@example.invalid>'||char(13,10)||'Cc: b@example.invalid'||char(13,10)||
            'Bcc: private@example.invalid'||char(13,10)||'Message-ID: <own@example.invalid>'||char(13,10)||
            'References: <ancestor@example.invalid>'||char(13,10)||'Date: Thu, 1 Jan 1970 00:00:00 +0000'||
            char(13,10,13,10)||'Text'||char(13,10)||'-- '||char(13,10)||'Signed by Author' AS BLOB)
            WHERE id=11");
        let store = Store::open(&f.path()).unwrap();
        let read = |id| store.read_body_with_metadata(1,id,|| Ok(()),crate::reader::project);
        let (body, metadata) = read(11).unwrap();
        assert_eq!(body.text,"Text\n-- \nSigned by Author");
        let source = metadata.forward.unwrap();
        assert_eq!(source.thread.as_ref().map(|target| target.message_id()),Some("<own@example.invalid>"));
        assert_eq!(source.headers.subject.as_deref(),Some("Café"));
        assert_eq!(source.headers.sent_ms,Some(0));
        assert_eq!(source.headers.from_to_cc.map(|group| group.len()),[1,0,1]);
        assert_eq!(metadata.recipients.unwrap().total(),2);
        assert!(read(12).is_err());

        f.exec(c"UPDATE imap_messages SET text_start=instr(raw,CAST('Text'||char(13,10) AS BLOB)) WHERE id=11");
        assert!(read(11).unwrap().1.forward.is_some());
        f.exec(c"UPDATE imap_messages SET text_start=text_start+1 WHERE id=11");
        let (shifted, metadata) = read(11).unwrap();
        assert!(shifted.text.starts_with("ext") && metadata.forward.is_none() && metadata.recipients.is_some());

        f.exec(c"UPDATE imap_messages SET text_start=NULL, decoded=CAST('Cached text' AS BLOB) WHERE id=11");
        let (cached, metadata) = read(11).unwrap();
        assert_eq!(cached.text,"Cached text");
        assert!(metadata.forward.is_none());
        f.exec(c"UPDATE imap_messages SET decoded=NULL WHERE id=11;
            INSERT INTO imap_repaired_bodies SELECT 11,substr(raw,instr(raw,CAST('Text'||char(13,10) AS BLOB))),0 FROM imap_messages WHERE id=11");
        assert!(read(11).unwrap().1.forward.is_some());
        f.exec(c"UPDATE imap_messages SET complete=0 WHERE id=11");
        assert!(read(11).unwrap().1.forward.is_none());
        f.exec(c"UPDATE imap_messages SET complete=1 WHERE id=11; INSERT INTO imap_flag_overrides VALUES(11,16)");
        assert!(read(11).unwrap().1.forward.is_none());
        f.exec(c"UPDATE remote SET active=8");
        assert!(read(11).is_err());
        let staged = read(12).unwrap().1.forward.unwrap();
        assert_eq!(staged.headers.subject.as_deref(),Some("Cached replacement"));
        assert!(staged.headers.sent_ms.is_none() && staged.message_id.is_none());
    }
}
