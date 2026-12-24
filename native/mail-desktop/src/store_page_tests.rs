use super::{MessageCursor, PageRequest, Store};
use crate::tests::Fixture;

#[cfg(feature = "legacy-ui")]
#[test]
fn inbox_attachment_plan_uses_only_visible_stored_android_counts() {
    use smallthingz_native_ui::mail::inbox_row::{ATTACHMENT, SELECT};
    for packed in [false, true] {
        let f = Fixture::new();
        f.populate();
        if packed { f.exec(c"ALTER TABLE messages ADD COLUMN to_list TEXT"); }
        // No affinity: exercise actual SQLite storage classes, not values
        // that INTEGER affinity has already converted into genuine integers.
        f.exec(c"ALTER TABLE messages ADD COLUMN attachment_count;
            INSERT INTO folders VALUES(3,'Sent','S',1,'sent'),(4,'Hidden','H',0,'regular');
            INSERT INTO messages(id,folder_id,subject,empty,deleted,attachment_count) VALUES
            (20,3,'One',0,0,1),(21,3,'Max',0,0,2147483647),(22,3,'Zero',0,0,0),
            (23,3,'Negative',0,0,-1),(24,3,'Missing',0,0,NULL),(25,3,'Large',0,0,2147483648),
            (26,3,'Real',0,0,1.5),(27,3,'Text',0,0,'3'),(28,3,'Blob',0,0,x'31'),
            (29,3,'Deleted',0,1,2),(30,3,'Empty',1,0,2),(31,4,'Hidden',0,0,2)");
        if packed { f.exec(c"UPDATE messages SET to_list='to@example.org' WHERE folder_id=3"); }
        let store = Store::open(&f.path()).unwrap();
        assert!(store.message_page(4, PageRequest::Newest).unwrap().rows.is_empty());
        let page = store.message_page(3, PageRequest::Newest).unwrap();
        assert_eq!(page.rows.iter().map(|r| r.0).collect::<Vec<_>>(), (20..=28).rev().collect::<Vec<_>>());
        for row in &page.rows {
            let attached = matches!(row.0,20|21|26|27);
            assert_eq!(row.2.has_attachments, attached);
            for selected in [false, true] {
                let view = row.inbox_presentation("No subject", "To:", "<Unknown Recipient>", selected);
                assert_eq!(view.plan & ATTACHMENT != 0, attached);
                assert_eq!(view.plan & SELECT != 0, selected);
                assert_eq!(view.sender.as_ref(), if packed { "To to@example.org" } else { "" });
            }
        }
        f.exec(c"UPDATE messages SET attachment_count=0 WHERE id=20");
        assert!(store.check_page_version().is_err());
        assert!(store.page_at_message(3, 20, Default::default()).is_err());
        // An already-published row is immutable; only a refreshed page reports the new count.
        assert!(page.rows.last().unwrap().2.has_attachments);
        let refreshed = store.message_page(3, PageRequest::Newest).unwrap();
        assert!(!refreshed.rows.last().unwrap().2.has_attachments);
        assert!(store.page_at_message(3, 29, Default::default()).unwrap().is_none());
    }
}

#[test]
fn attachment_availability_tracks_the_current_table_not_an_open_time_view_or_body() {
    let f = Fixture::new();
    f.populate();
    f.exec(c"UPDATE message_parts SET mime_type='application/octet-stream',display_name='fixture.bin' WHERE id=20");
    let store = Store::open(&f.path()).unwrap();
    let check = |s: &Store, attached| {
        let page = s.message_page(1, PageRequest::Newest).unwrap();
        assert_eq!(page.rows.len(), 1);
        assert_eq!((page.rows[0].0, page.rows[0].2.has_attachments), (10, attached));
    };
    check(&store, false);
    f.exec(c"ALTER TABLE messages ADD COLUMN attachment_count INTEGER; UPDATE messages SET attachment_count=2");
    check(&store, true);
    f.exec(c"ALTER TABLE messages RENAME TO originals;
        CREATE VIEW messages AS SELECT id,folder_id,subject,deleted,empty,date,3 AS attachment_count FROM originals");
    check(&store, false);
    check(&Store::open(&f.path()).unwrap(), false);
    f.exec(c"DROP VIEW messages;
        CREATE TABLE messages AS SELECT id,folder_id,subject,deleted,empty,date FROM originals");
    check(&store, false);
}

#[cfg(feature = "legacy-ui")]
#[test]
fn outgoing_rows_use_complete_packed_to_without_changing_from_or_message_identity() {
    let f = Fixture::new();
    f.populate();
    f.exec(c"ALTER TABLE messages ADD COLUMN sender_list TEXT;
        ALTER TABLE messages ADD COLUMN to_list TEXT;
        ALTER TABLE messages ADD COLUMN preview_type TEXT;
        ALTER TABLE messages ADD COLUMN preview TEXT;
        INSERT INTO folders(id,name,server_id,visible,type) VALUES
            (3,'Enviados','S',1,'sent'),(4,'Borradores','D',1,'Drafts'),(5,'Queue',NULL,1,'outbox'),
            (6,'Sent','Local',1,'regular'),(7,'Collision','INBOX',1,'sent'),(8,'Hidden','H',0,'sent');
        INSERT INTO messages(id,folder_id,subject,deleted,empty,sender_list,to_list,preview_type,preview)
            SELECT 100+id,id,'Topic',0,0,'sender@example.org;'||char(1)||'Author',
                'ada@example.org;'||char(1)||'Ada,'||char(1)||'two@example.org,'||char(1)||
                'ada@example.org;'||char(1)||'Ada','text','Excerpt' FROM folders");
    let store = Store::open(&f.path()).unwrap();
    for (folder, outgoing) in [(1, false), (2, false), (3, true), (4, true), (5, true), (6, false), (7, false)] {
        let rows = store.message_page(folder, PageRequest::Newest).unwrap().rows;
        let row = rows.iter().find(|row| row.0 == 100 + folder).unwrap();
        let expected = if outgoing { "À : Ada,two@example.org,Ada" } else { "Author" };
        let display = row.inbox_presentation("Aucun objet", "À :", "<Destinataire inconnu>", false);
        assert_eq!((display.subject.as_ref(), display.sender.as_ref(), display.separator, display.excerpt),
            ("Topic", expected, " – ", "Excerpt"));
        assert_eq!(display.spoken_summary(), (expected, "Excerpt"));
        let mailboxes = if outgoing { "À : ada@example.org,two@example.org,ada@example.org" } else { "sender@example.org" };
        for sender_first in [false, true] {
            let view = row.inbox_presentation_with("Aucun objet", "À :", "<Destinataire inconnu>", "<Expéditeur inconnu>",
                "", false, super::InboxAppearance { show_correspondent_names: false, sender_first, ..Default::default() });
            let (headline, lead) = if sender_first { (mailboxes, "Topic") } else { ("Topic", mailboxes) };
            assert_eq!((view.headline(), view.summary_lead(), view.spoken_summary()), (headline, lead, (lead, "Excerpt")));
            assert_eq!(row.0, 100 + folder);
        }
        let (from, address) = row.2.reader_sender("De");
        assert_eq!((from.as_ref(), address.as_ref()), ("Author", "sender@example.org"));
        assert_eq!(store.reader_envelope(folder, row.0).unwrap().groups[0][0].address, "sender@example.org");
    }
    assert!(store.message_page(8, PageRequest::Newest).unwrap().rows.is_empty());
    f.exec(c"UPDATE messages SET to_list=CASE folder_id WHEN 3 THEN 'good@example.org,'||char(1)||'broken'
        WHEN 4 THEN NULL WHEN 5 THEN printf('%17000s','huge') END");
    for (folder, expected) in [(3, "Author"), (4, "<Unknown Recipient>"), (5, "Author")] {
        let rows = store.message_page(folder, PageRequest::Newest).unwrap().rows;
        assert_eq!(rows[0].inbox_presentation("No subject", "To:", "<Unknown Recipient>", false).sender, expected);
    }
    f.exec(c"ALTER TABLE messages ADD COLUMN bcc_list TEXT;
        UPDATE messages SET bcc_list='private@example.org', to_list=CASE folder_id
            WHEN 4 THEN x'' WHEN 5 THEN ' ' ELSE '' END");
    for (folder, expected) in [(3, "<Destinataire inconnu>"), (4, "Author"), (5, "Author"), (6, "Author"), (7, "Author")] {
        let rows = store.message_page(folder, PageRequest::Newest).unwrap().rows;
        let row = &rows[0];
        let display = row.inbox_presentation("Aucun objet", "À :", "<Destinataire inconnu>", true);
        assert_eq!(display.spoken_summary(), (expected, "Excerpt"));
        let addresses = row.inbox_presentation_with("Aucun objet", "À :", "<Destinataire inconnu>", "<Expéditeur inconnu>",
            "", true, super::InboxAppearance { show_correspondent_names: false, ..Default::default() });
        assert_eq!(addresses.summary_lead(), if folder == 3 { "<Destinataire inconnu>" } else { "sender@example.org" });
        assert_eq!(row.2.address, "sender@example.org");
        assert_eq!(store.reader_envelope(folder, row.0).unwrap().groups[0][0].address, "sender@example.org");
    }
    f.exec(c"ALTER TABLE messages RENAME TO stored_rows;
        CREATE VIEW messages AS SELECT id,folder_id,subject,deleted,empty,date,preview,preview_type,'Mirror author' AS sender_list,
            'visible@example.org' AS to_list FROM stored_rows");
    let updated = store.message_page(3, PageRequest::Newest).unwrap().rows;
    assert_eq!(updated[0].inbox_presentation("No subject", "To:", "<Unknown Recipient>", false).sender, "Mirror author");
    let mirror = Store::open(&f.path()).unwrap();
    let rows = mirror.message_page(3, PageRequest::Newest).unwrap().rows;
    assert_eq!(rows[0].inbox_presentation("No subject", "To:", "<Unknown Recipient>", false).sender, "Mirror author");
    let addresses = rows[0].inbox_presentation_with("Aucun objet", "À :", "<Destinataire inconnu>", "<Expéditeur inconnu>",
        "", false, super::InboxAppearance { show_correspondent_names: false, ..Default::default() });
    assert_eq!(addresses.summary_lead(), "<Expéditeur inconnu>");
}

#[cfg(feature = "legacy-ui")]
#[test]
fn bounded_subject_preserves_presence_and_source_in_each_database_encoding() {
    use smallthingz_native_ui::mail::inbox_row::NO_SUBJECT;
    for init in [
        c"PRAGMA encoding='UTF-8'; CREATE TABLE marker(id)",
        c"PRAGMA encoding='UTF-16le'; CREATE TABLE marker(id)",
        c"PRAGMA encoding='UTF-16be'; CREATE TABLE marker(id)",
    ] {
        let fixture = Fixture::new();
        fixture.exec(init);
        fixture.populate();
        fixture.exec(c"INSERT INTO messages(id,folder_id,subject,deleted,empty) VALUES
            (20,1,NULL,0,0),(21,1,'',0,0),(22,1,'  '||char(160),0,0),
            (23,1,'  Pad  '||char(13,10,9)||'words  here ',0,0),
            (24,1,char(0)||'A'||char(0)||'B'||char(8232,8233),0,0),
            (25,1,char(13,10),0,0),(26,1,'Aucun objet',0,0),
            (27,1,replace(hex(zeroblob(512)),'0','📨')||'tail',0,0),
            (28,1,printf('%1024s','')||'tail',0,0)");
        let rows = Store::open(&fixture.path()).unwrap().message_page(1, PageRequest::Newest).unwrap().rows;
        let astral = "📨".repeat(1024);
        let spaces = " ".repeat(1024);
        for (id, raw, shown) in [
            (20, "", "Aucun objet"), (21, "", "Aucun objet"), (22, "  \u{a0}", "  \u{a0}"),
            (23, "  Pad  \r\n\twords  here ", "  Pad  words  here "),
            (24, "\0A\0B\u{2028}\u{2029}", " A B "), (25, "\r\n", " "), (26, "Aucun objet", "Aucun objet"),
            (27, astral.as_str(), astral.as_str()), (28, spaces.as_str(), spaces.as_str()),
        ] {
            let row = rows.iter().find(|r| r.0 == id).unwrap();
            assert_eq!(row.1, raw);
            let title = row.inbox_presentation("Aucun objet", "To:", "<Unknown Recipient>", false);
            assert_eq!(title.subject, shown);
            assert_eq!(title.plan & NO_SUBJECT != 0, raw.is_empty());
        }
    }
}

#[test]
fn maildir_pages_keep_order_authors_and_null_dates_in_both_directions() {
    let fixture = Fixture::new();
    let source = fixture.path().with_file_name("maildir");
    for folder in ["cur", "new", "tmp"] {
        std::fs::create_dir_all(source.join(folder)).unwrap();
    }
    crate::sync::configure_maildir(&fixture.path(), &source).unwrap();
    fixture.exec(c"WITH RECURSIVE x(n) AS (VALUES(1) UNION ALL SELECT n+1 FROM x WHERE n<3000)
        INSERT INTO maildir_messages(id,source_key,flags,modified,nanos,bytes,subject)
        SELECT n,CAST(n AS BLOB),CASE WHEN n%13=0 THEN 8 ELSE 32 END,1670000000+n/4,0,24,'Mail' FROM x;
        INSERT INTO mail_authors VALUES (1000,0,'author@example.invalid','Author'),(2003,0,'author@example.invalid','Author');
        INSERT INTO maildir_messages(id,source_key,flags,modified,nanos,bytes,subject) VALUES
        (-9223372036854775808,x'00',0,1e999,-1e999,24,'No date'),
        (9223372036854775807,x'01',0,1e999,-1e999,24,'No date');");
    let store = Store::open(&fixture.path()).unwrap();
    let older: Vec<_> = (1..1002).rev().filter(|n| n % 13 != 0).take(500).collect();
    let mut newer: Vec<_> = (2002..=3000).filter(|n| n % 13 != 0).take(500).collect();
    newer.reverse();
    for same_date in [false, true] {
        if same_date {
            fixture.exec(c"UPDATE maildir_messages SET modified=1670000000 WHERE id BETWEEN 1 AND 3000");
        }
        let cursor = |id| MessageCursor {
            date: Some((1_670_000_000 + if same_date { 0 } else { id / 4 }) * 1000), real_bits: None, flag_group: false, id
        };
        for (request, expected, author_id) in [
            (PageRequest::Older(cursor(1002)), &older, 1000),
            (PageRequest::Newer(cursor(2001)), &newer, 2003),
        ] {
            let page = store.message_page(1, request).unwrap();
            assert_eq!(&page.rows.iter().map(|r| r.0).collect::<Vec<_>>(), expected);
            let author = &page.rows.iter().find(|r| r.0 == author_id).unwrap().2;
            assert_eq!(author.address, "author@example.invalid");
            assert_eq!(author.starred, Some(true));
            assert!(!author.has_attachments);
            assert!(page.older.is_some() && page.newer.is_some());
        }
    }
    let before_dates = PageRequest::Older(MessageCursor { date: Some(i64::MIN), real_bits: None, flag_group: false, id: i64::MIN });
    let tail = store.message_page(1, before_dates).unwrap();
    assert_eq!(tail.rows.iter().map(|r| r.0).collect::<Vec<_>>(), [i64::MAX, i64::MIN]);
    assert!(tail.older.is_none());
    assert!(store.message_page(2, before_dates).unwrap().rows.is_empty());
}

#[cfg(feature = "legacy-ui")]
#[test]
fn only_an_exact_stored_text_state_can_supply_an_inbox_excerpt() {
    let f = Fixture::new();
    f.populate();
    f.exec(c"ALTER TABLE messages ADD COLUMN preview_type TEXT COLLATE NOCASE;
        ALTER TABLE messages ADD COLUMN preview TEXT;
        WITH states(id,kind,body) AS (VALUES (30,'text','actual'),(31,'encrypted','old'),
            (32,'none','old'),(33,'error','old'),(34,'future','old'),(35,NULL,'old'),
            (36,'TEXT','old'),(37,'text'||char(0)||'other','old'),(38,'text',x'7374616c65'),
            (39,CAST('text' AS BLOB),'old'),(40,'text',NULL),
            (41,'ENCRYPTED','old'),(42,CAST('encrypted' AS BLOB),'old'),(43,'encrypted'||char(0),'old'),
            (44,'encrypted',NULL),(45,'encrypted',zeroblob(65536)),(46,'text','1'))
        INSERT INTO messages(id,folder_id,subject,empty,deleted,preview_type,preview)
        SELECT id,1,'Fixture',0,0,kind,body FROM states");
    let rows = Store::open(&f.path()).unwrap().message_page(1, PageRequest::Newest).unwrap().rows;
    let rows = rows.iter().filter(|r| (30..=46).contains(&r.0));
    assert_eq!(rows.clone().count(), 17);
    for row in rows {
        assert_eq!(row.2.preview, match row.0 { 30 => "actual", 46 => "1", _ => "" }, "row {}", row.0);
        let encrypted = matches!(row.0, 31 | 44 | 45);
        assert_eq!(row.2.encrypted_preview, encrypted, "row {}", row.0);
        let view = row.inbox_presentation("No subject", "To:", "Unknown", false);
        assert_eq!(view.excerpt, if encrypted { "*Encrypted*" } else { row.2.preview.as_str() }, "row {}", row.0);
    }
}

#[cfg(feature = "legacy-ui")]
#[test]
fn stored_android_preview_reaches_the_last_character_in_the_row_and_its_spoken_summary() {
    let f = Fixture::new();
    f.populate();
    f.exec(c"ALTER TABLE messages ADD COLUMN preview_type TEXT; ALTER TABLE messages ADD COLUMN preview TEXT");
    let store = Store::open(&f.path()).unwrap();
    for (text, end) in [("a".repeat(510) + "📬", '📬'), ("é".repeat(513), '…'), ("界".repeat(512), '界')] {
        let preview = mail_backend::inbox_preview(&text, false, |_| unreachable!()).unwrap();
        assert_eq!(preview.encode_utf16().count(), 512);
        assert!(preview.ends_with(end));
        // Synthetic letters only; no quoted text is interpolated into SQL.
        let sql = std::ffi::CString::new(format!(
            "UPDATE messages SET preview_type='text', preview='{preview}' WHERE id=10"
        )).unwrap();
        f.exec(&sql);
        let page = store.message_page(1, PageRequest::Newest).unwrap();
        let row = &page.rows[0];
        assert_eq!(row.0, 10);
        for selected in [false, true] {
            let view = row.inbox_presentation("No subject", "To:", "Unknown", selected);
            assert_eq!(view.excerpt, preview);
            assert_eq!(view.spoken_summary().1, preview);
        }
    }
}

#[test]
fn a_replaced_message_table_or_unrelated_application_id_cannot_claim_encrypted_preview() {
    let f = Fixture::new();
    f.populate();
    f.exec(c"ALTER TABLE messages ADD COLUMN preview_type; ALTER TABLE messages ADD COLUMN preview;
        UPDATE messages SET preview_type='encrypted',preview='stale'");
    let store = Store::open(&f.path()).unwrap();
    let check = |store: &Store, encrypted| {
        let page = store.message_page(1, PageRequest::Newest).unwrap();
        let row = &page.rows[0];
        assert_eq!(row.2.encrypted_preview, encrypted);
        assert_eq!(row.2.preview, "");
    };
    check(&store, true);
    f.exec(c"PRAGMA application_id=419");
    check(&store, false);
    f.exec(c"PRAGMA application_id=0; ALTER TABLE messages RENAME TO originals;
        CREATE VIEW messages AS SELECT * FROM originals");
    check(&store, false);
    check(&Store::open(&f.path()).unwrap(), false);
}

#[test]
fn unregistered_date_storage_classes_use_the_same_nullable_integer_for_order_and_seeks() {
    use super::DateOrder::*;
    for view in [false, true] {
        let f = Fixture::new();
        f.populate();
        f.exec(c"DELETE FROM messages;
            WITH RECURSIVE n(x) AS (VALUES(1) UNION ALL SELECT x+1 FROM n WHERE x<1754)
            INSERT INTO messages(id,folder_id,date,deleted,empty)
            SELECT x,1,CASE x%7 WHEN 0 THEN NULL WHEN 1 THEN 1.75 WHEN 2 THEN '1tail'
                WHEN 3 THEN -1.875 WHEN 4 THEN '-1tail' WHEN 5 THEN 0 ELSE 'zero' END,0,0 FROM n");
        if view {
            f.exec(c"ALTER TABLE messages RENAME TO original; CREATE VIEW messages AS SELECT * FROM original");
        } else { f.exec(c"PRAGMA application_id=982101"); }
        let store = Store::open(&f.path()).unwrap();
        let key = |id: &i64| match id % 7 { 0 => None, 1|2 => Some(1), 3|4 => Some(-1), _ => Some(0) };
        for order in [EarliestFirst, LatestFirst] {
            let mut expected: Vec<_> = (1..=1754).rev().collect();
            expected.sort_by(|a,b| if order == EarliestFirst { key(a).cmp(&key(b)) } else { key(b).cmp(&key(a)) });
            let mut request = PageRequest::Newest;
            for (index, batch) in expected.chunks(500).enumerate() {
                let page = store.ordered_page(1, request, super::InboxSort::default().with_order(order)).unwrap();
                assert_eq!(page.rows.iter().map(|r| r.0).collect::<Vec<_>>(), batch);
                if let Some(cursor) = page.newer {
                    let prior = store.adjacent_page(1, PageRequest::Newer(cursor), super::InboxSort::default().with_order(order)).unwrap().unwrap();
                    assert_eq!(prior.rows.iter().map(|r| r.0).collect::<Vec<_>>(), &expected[(index-1)*500..index*500]);
                }
                let id = batch[0];
                let (_, recovered) = store.page_at_message(1,id,super::InboxSort::default().with_order(order)).unwrap().unwrap();
                assert_eq!(recovered.rows[0].0,id);
                if let Some(cursor) = page.older { request = PageRequest::Older(cursor); }
            }
        }
    }
}

#[test]
fn registered_maildir_real_date_cursors_survive_boundary_deletion() {
    use super::DateOrder::*;
    let f = Fixture::new();
    let source = f.path().with_file_name("maildir");
    for name in ["cur", "new", "tmp"] { std::fs::create_dir_all(source.join(name)).unwrap(); }
    crate::sync::configure_maildir(&f.path(), &source).unwrap();
    f.exec(c"WITH RECURSIVE n(x) AS (VALUES(1) UNION ALL SELECT x+1 FROM n WHERE x<1800)
        INSERT INTO maildir_messages(id,source_key,flags,modified,nanos,bytes,subject)
        SELECT x,CAST(x AS BLOB),0,
        CASE x%3 WHEN 0 THEN 0.0015 WHEN 1 THEN 9223372036854775807 ELSE 0.00175 END,0,24,'Mail' FROM n");
    let store = Store::open(&f.path()).unwrap();
    for order in [EarliestFirst, LatestFirst] {
        let mut expected: Vec<_> = (1..=1800).rev().collect();
        expected.sort_by_key(|id| {
            let rank = match id%3 { 0 => 0, 2 => 1, _ => 2 };
            if order == LatestFirst { -rank } else { rank }
        });
        let page = store.ordered_page(1, PageRequest::Newest, super::InboxSort::default().with_order(order)).unwrap();
        let cursor = page.older.unwrap();
        assert!(cursor.real_bits.is_some());
        assert_eq!(page.rows.iter().map(|r| r.0).collect::<Vec<_>>(), expected[..500]);
        f.exec(&std::ffi::CString::new(format!("UPDATE maildir_messages SET flags=8 WHERE id={}", cursor.id)).unwrap());
        let page = store.ordered_page(1, PageRequest::Older(cursor), super::InboxSort::default().with_order(order)).unwrap();
        assert_eq!(page.rows.iter().map(|r| r.0).collect::<Vec<_>>(), expected[500..1000]);
        let back = store.ordered_page(1, PageRequest::Newer(page.newer.unwrap()), super::InboxSort::default().with_order(order)).unwrap();
        assert_eq!(back.rows.iter().map(|r| r.0).collect::<Vec<_>>(), expected[..499]);
        f.exec(c"UPDATE maildir_messages SET flags=0 WHERE flags=8");
    }
}

#[test]
fn a_connection_without_subject_collation_keeps_date_and_rejects_subject_preferences() {
    use super::{Handle,InboxSort,SortField::{Date,Subject}};
    use std::ffi::{c_char,c_int,c_void};
    // Remove the real SQLite callback on this one synthetic connection. SQLite
    // can keep a name-only entry after removal, despite rejecting comparisons.
    #[cfg_attr(target_os="linux", link(name="libsqlite3.so.0",kind="dylib",modifiers="+verbatim"))]
    #[cfg_attr(target_os="windows", link(name="winsqlite3",kind="raw-dylib"))]
    unsafe extern "system" {
        fn sqlite3_create_collation(db:Handle,name:*const c_char,encoding:c_int,data:Handle,
            compare:Option<unsafe extern "system" fn(Handle,c_int,*const c_void,c_int,*const c_void)->c_int>)->c_int;
    }
    let f=Fixture::new();
    f.populate();
    let (mut app,_)=crate::App::open_selected(&f.path(),None,|path| {
        let store=Store::open(path)?;
        for encoding in [1,2,3] {
            assert_eq!(unsafe { sqlite3_create_collation(store.0,c"MAIL_SUBJECT_CI".as_ptr(),encoding,
                std::ptr::null_mut(),None) },0);
        }
        assert!(store.prepare(c"SELECT 'i' COLLATE MAIL_SUBJECT_CI = 'I'",&[]).is_err());
        Ok(store)
    });
    assert_eq!(app.messages[0].0,10);
    assert!(!app.sort_field_available(Subject));
    let stored=InboxSort::default().choose(Subject);
    app.set_inbox_sort(stored).unwrap();
    assert_eq!(app.inbox_sort().field(),Date);
    assert!(app.set_inbox_sort_with(stored,None,|| panic!("unavailable Subject was persisted")).is_err());
    assert_eq!(app.messages[0].0,10);
}

fn account_date_membership_fixture() -> Fixture {
    let f = Fixture::new();
    f.populate();
    f.exec(c"DELETE FROM messages; ALTER TABLE messages ADD internal_date INTEGER;
        CREATE TABLE threads(id INTEGER PRIMARY KEY, message_id INTEGER, root INTEGER, parent INTEGER);
        CREATE INDEX threads_message_id ON threads(message_id);
        WITH RECURSIVE n(x) AS (VALUES(1) UNION ALL SELECT x+1 FROM n WHERE x<1420)
        INSERT INTO messages(id,folder_id,date,internal_date,empty,deleted,message_part_id)
        SELECT x,CASE WHEN x%17=0 THEN 2 ELSE 1 END,x%9-4,x%11-5,x%7=0,x%13=0,
            CASE WHEN x=1 THEN 20 END FROM n;
        INSERT INTO threads(id,message_id,root) SELECT id+10000,id,10001 FROM messages WHERE id%5<>0;
        INSERT INTO threads(message_id) VALUES(NULL),(99999)");
    f
}

#[test]
fn physical_date_and_arrival_pages_and_anchors_require_flat_thread_membership_when_present() {
    use super::{DateOrder::*, InboxSort, SortField::{Arrival, Date}};
    let f = account_date_membership_fixture();
    for has_threads in [true, false] {
        if !has_threads { f.exec(c"DROP TABLE threads"); } // Stripped legacy account: no membership relation.
        let store = Store::open(&f.path()).unwrap();
        for field in [Date, Arrival] {
            for direction in [LatestFirst, EarliestFirst] {
                let sort = InboxSort::default().choose(field).with_order(direction);
                let mut expected: Vec<i64> = (1..=1420).filter(|id| id%17!=0 && id%7!=0 && id%13!=0 &&
                    (!has_threads || id%5!=0)).collect();
                expected.sort_by_key(|&id| {
                    let date = if field == Date { id%9-4 } else { id%11-5 };
                    (if direction == EarliestFirst { date } else { -date }, -id)
                });
                let mut request = PageRequest::Newest;
                for (i, wanted) in expected.chunks(500).enumerate() {
                    let page = store.ordered_page(1, request, sort).unwrap();
                    assert_eq!(page.rows.iter().map(|row| row.0).collect::<Vec<_>>(), wanted);
                    if i != 0 {
                        let back = store.adjacent_page(1, PageRequest::Newer(page.newer.unwrap()), sort).unwrap().unwrap();
                        assert_eq!(back.rows.iter().map(|row| row.0).collect::<Vec<_>>(), &expected[(i-1)*500..i*500]);
                    }
                    if let Some(c) = page.older { request = PageRequest::Older(c); }
                    else { assert_eq!(i*500 + wanted.len(), expected.len()); }
                }
                let anchor = expected[500];
                let (_, page) = store.page_at_message(1, anchor, sort).unwrap().unwrap();
                assert_eq!(page.rows.iter().map(|row| row.0).collect::<Vec<_>>(), &expected[500..expected.len().min(1000)]);
                assert_eq!(store.page_at_message(1, 5, sort).unwrap().is_some(), !has_threads);
                for excluded in [7,13,17] { assert!(store.page_at_message(1, excluded, sort).unwrap().is_none()); }
            }
        }
    }
}

#[test]
fn reloading_date_or_arrival_keeps_only_an_open_messages_surviving_membership() {
    use super::{InboxSort, SortField::{Arrival, Date}};
    for field in [Date, Arrival] {
        let f = account_date_membership_fixture();
        f.exec(c"UPDATE messages SET date=1000,internal_date=1000 WHERE id=1;
            INSERT INTO threads(message_id,root) VALUES(1,10001)");
        let mut app = crate::App::open(&f.path());
        let sort = if field == Arrival { InboxSort::default().choose(Arrival) } else { InboxSort::default() };
        app.set_inbox_sort_with(sort, None, || Ok(())).unwrap();
        // Android's message_id index is not UNIQUE. Never publish two native rows with the same ID.
        assert_eq!(app.messages[0].0, 1);
        assert_eq!(app.messages.iter().filter(|r| r.0 == 1).count(), 1);
        app.select_message(1);
        assert_eq!(app.body_text(), "Fixture body.");
        f.exec(c"UPDATE messages SET date=-1000,internal_date=-1000 WHERE id=1;
            DELETE FROM threads WHERE message_id=1 AND id<>10001");
        app.reload_local_account(true).unwrap();
        assert_eq!((app.folder_id,app.message_id), (Some(1),Some(1)));
        assert_eq!(app.messages[app.open_reader_row().unwrap()].0, 1);
        assert!(app.has_newer());
        assert_eq!(app.body_text(), "Fixture body.");

        assert!(app.retained_prior_body && app.reader_header_key().is_none());
        let request = app.begin_reader(1).unwrap();
        let delayed = crate::reader_load::ReadResult {
            request, source: app.source_file.clone(),
            scene: app.store.as_ref().unwrap().read_scene(request.folder, request.id), forward: None, recipients: None, reply: None,
        };
        assert_eq!(delayed.scene.as_ref().unwrap().text, "Fixture body.");
        // Same physical file, message ID, original body and folder. Only the final membership is removed.
        f.exec(c"DELETE FROM threads WHERE message_id=1");
        app.reload_local_account(true).unwrap();
        assert_eq!((app.folder_id,app.message_id), (Some(1),None));
        assert!(!app.messages.is_empty() && app.messages.iter().all(|r| r.0!=1) && app.body_text().is_empty());
        assert!(std::sync::Arc::ptr_eq(delayed.source.as_ref().unwrap(), app.source_file.as_ref().unwrap()));
        assert!(!app.finish_reader(delayed));
        let store = app.store.as_ref().unwrap();
        assert!(store.page_at_message(1,1,sort).unwrap().is_none());
        let mut payload = store.prepare(c"SELECT p.data FROM messages m JOIN message_parts p ON p.id=m.message_part_id
            WHERE m.folder_id=?1 AND m.id=?2 AND m.deleted=0 AND m.empty=0", &[1,1]).unwrap();
        assert!(payload.next().unwrap());
        assert_eq!(payload.bytes(0).unwrap(), b"Fixture body.");
        assert!(app.reader_header_key().is_none() && app.body_text().is_empty());
    }
}

#[test]
fn date_remains_readable_without_exposing_advanced_actions_on_an_incompatible_thread_relation() {
    use super::{InboxSort, SortField::Arrival};
    let f = Fixture::new();
    f.populate();
    f.exec(c"ALTER TABLE messages ADD internal_date INTEGER;
        ALTER TABLE messages ADD uid TEXT;
        ALTER TABLE messages ADD read INTEGER DEFAULT 0;
        ALTER TABLE messages ADD attachment_count INTEGER DEFAULT 0;
        UPDATE messages SET uid='local-10' WHERE id=10");
    let store = Store::open(&f.path()).unwrap();
    let check = |visible: bool, eligible: bool| {
        for sort in [InboxSort::default(), InboxSort::default().choose(Arrival)] {
            let page = store.ordered_page(1, PageRequest::Newest, sort).unwrap();
            assert_eq!(page.rows.iter().any(|r| r.0 == 10), visible);
        }
        assert_eq!(store.has_attachment_key().unwrap(), eligible);
        assert_eq!(store.flag_sort_fields().unwrap() != 0, eligible);
        assert_eq!(store.flag_reader_identity(1,10,true).unwrap().is_some(), eligible && visible);
    };
    check(true, true); // A stripped, otherwise supported physical account.
    f.exec(c"CREATE VIEW threads AS SELECT message_id FROM missing_legacy_table");
    check(true, false); // Do not evaluate the view, even to discover its columns.
    f.exec(c"DROP VIEW threads; CREATE TABLE threads(older_column INTEGER)");
    check(true, false);
    f.exec(c"DROP TABLE threads; CREATE TABLE ThReAdS(MeSsAgE_Id INTEGER)");
    check(false, true);
    f.exec(c"INSERT INTO threads VALUES(10),(10)");
    check(true, true);
}

#[test]
fn epoch_bound_flag_overrides_cannot_move_a_recycled_message_on_the_same_store() {
    use super::{InboxSort, SortField::Unread};
    let f = Fixture::new();
    f.populate();
    f.exec(c"PRAGMA journal_mode=WAL;
        ALTER TABLE messages ADD uid TEXT; ALTER TABLE messages ADD read INTEGER DEFAULT 0;
        CREATE TABLE folder_extra_values(folder_id INTEGER, name TEXT, value_integer INTEGER);
        INSERT INTO folder_extra_values VALUES(1,'imapUidValidity',17),(2,'imapUidValidity',10);
        UPDATE messages SET uid='7',date=10 WHERE id=10;
        INSERT INTO messages(id,folder_id,subject,deleted,empty,date,uid,read) VALUES(12,1,'Other',0,0,1,'8',0)");
    let sort = InboxSort::default().choose(Unread);
    let store = Store::open(&f.path()).unwrap();
    let ids = || store.ordered_page(1,PageRequest::Newest,sort).unwrap().rows.into_iter().map(|r|r.0).collect::<Vec<_>>();
    assert_eq!(ids(), [10,12]);
    let _ = store.remember_flag_visit(1,10,Unread).unwrap();
    f.exec(c"UPDATE messages SET read=1 WHERE id=10; UPDATE folder_extra_values SET value_integer=11 WHERE folder_id=2");
    assert_eq!(ids(), [10,12]);
    f.exec(c"UPDATE folder_extra_values SET value_integer=18 WHERE folder_id=1");
    assert_eq!(ids(), [12,10]); // Can't bind the old unread visit, even without a new Store.
}

#[test]
fn malformed_or_replaced_epoch_metadata_does_not_prove_a_selected_readers_identity() {
    use super::PhysicalReaderIdentity::{Legacy,Unverified,Verified};
    let f = Fixture::new();
    f.populate();
    f.exec(c"ALTER TABLE messages ADD uid TEXT; UPDATE messages SET uid='3' WHERE id=10");
    let store = Store::open(&f.path()).unwrap();
    let identity = || store.physical_reader_identity(1,10,false,false).unwrap();
    assert_eq!(identity(), Legacy);
    f.exec(c"CREATE TABLE folder_extra_values(folder_id INTEGER,name TEXT,value_integer INTEGER)");
    let absent = identity();
    assert!(matches!(absent, Verified(_)));
    f.exec(c"INSERT INTO folder_extra_values VALUES(1,'imapUidValidity',NULL)");
    assert_eq!(identity(), absent);
    f.exec(c"UPDATE folder_extra_values SET value_integer=4294967295");
    let valid = identity();
    assert!(matches!(valid, Verified(_)) && valid != absent);
    for statement in [c"UPDATE folder_extra_values SET value_integer=0",
        c"UPDATE folder_extra_values SET value_integer=4294967296",
        c"UPDATE folder_extra_values SET value_integer='0x11'",
        c"UPDATE folder_extra_values SET value_integer=1.5",
        c"UPDATE folder_extra_values SET value_integer=X'31'",
        c"DELETE FROM folder_extra_values; INSERT INTO folder_extra_values VALUES(1,'imapUidValidity',17),(1,'imapUidValidity',17)",
        c"DROP TABLE folder_extra_values; CREATE VIEW folder_extra_values AS SELECT value_integer FROM unavailable"] {
        f.exec(statement);
        assert_eq!(identity(), Unverified);
    }
}
