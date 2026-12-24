use super::{MessageRow, PageRequest, RowStatus, Store};
use crate::{tests::Fixture, App, FeedChange};
use RowStatus::{Answered, Both, Forwarded, None as NoStatus};

fn check(row: &MessageRow, expected: RowStatus) {
    assert_eq!(row.2.status, expected, "row {}", row.0);
    #[cfg(feature = "legacy-ui")]
    for selected in [false, true] {
        let view = row.inbox_presentation("No subject", "To:", "<Unknown Recipient>", selected);
        assert_eq!(RowStatus::from_plan(view.plan), expected);
    }
}

#[test]
fn current_table_status_survives_selection_but_changes_the_retained_publication() {
    let f = Fixture::new();
    f.populate();
    let mut app = App::open(&f.path());
    app.select_message(10);
    check(&app.messages[0], NoStatus);
    f.exec(c"ALTER TABLE messages ADD COLUMN forwarded; UPDATE messages SET forwarded='0x100000001tail'");
    assert_eq!(app.reload_comparing_rows(true), FeedChange::SameFolder);
    assert_eq!(app.message_id, Some(10));
    check(&app.messages[0], Forwarded);
    assert_eq!(app.reload_comparing_rows(true), FeedChange::Unchanged);
    f.exec(c"ALTER TABLE messages ADD COLUMN answered;
        UPDATE messages SET answered=-4294967295;
        INSERT INTO messages(id,folder_id,subject,empty,deleted,answered,forwarded)
        VALUES (20,1,'Answered',0,0,1,0),(21,1,'Text forward',0,0,2,'1'),
            (22,1,'Real forward',0,0,x'31',1.0),(23,1,'Empty',1,0,1,1),(24,1,'Deleted',0,1,1,1),
            (25,1,'Octal reply',0,0,'0100000000001tail',x'31'),(26,1,'Unknown',0,0,1e999,NULL)");
    assert_eq!(app.reload_comparing_rows(true), FeedChange::SameFolder);
    assert_eq!(app.message_id, Some(10));
    assert_eq!(app.messages.len(), 6);
    for row in &app.messages {
        check(row, match row.0 { 10 => Both, 20 | 25 => Answered, 21 | 22 => Forwarded, 26 => NoStatus, id => panic!("unexpected row {id}") });
    }
    f.exec(c"UPDATE messages SET answered=x'31' WHERE id=10");
    assert_eq!(app.reload_comparing_rows(true), FeedChange::SameFolder);
    assert_eq!(app.message_id, Some(10));
    assert_eq!(app.body_text(), "Fixture body.");
    check(app.messages.iter().find(|row| row.0==10).unwrap(), Forwarded);
    // Losing the account marker leaves a readable physical export with strict integer bits.
    f.exec(c"ALTER TABLE folders RENAME COLUMN server_id TO original_server;
        UPDATE messages SET forwarded=1 WHERE id=22");
    let store=Store::open(&f.path()).unwrap();
    for row in &store.message_page(1, PageRequest::Newest).unwrap().rows {
        check(row, match row.0 { 20 => Answered, 22 => Forwarded, _ => NoStatus });
    }
    f.exec(c"ALTER TABLE folders RENAME COLUMN original_server TO server_id;
        ALTER TABLE messages RENAME TO original; CREATE VIEW messages AS SELECT * FROM original");
    assert!(app.select_folder(1));
    for row in &app.messages { check(row, NoStatus); }
}

#[test]
fn registered_maildir_uses_only_the_producers_filename_status_flags() {
    let f = Fixture::new();
    let source = f.path().with_file_name("status-maildir");
    for leaf in ["cur", "new", "tmp"] { std::fs::create_dir_all(source.join(leaf)).unwrap(); }
    for (subject, flags) in [("none", "S"), ("reply", "R"), ("forward", "P"), ("both", "PRF")] {
        std::fs::write(source.join("cur").join(format!("{subject}!2,{flags}")),
            format!("Subject: {subject}\r\n\r\nRe: Fwd: not flag metadata.")).unwrap();
    }
    crate::sync::configure_maildir(&f.path(), &source).unwrap();
    crate::sync::run_pending(&f.path()).unwrap();
    let store = Store::open(&f.path()).unwrap();
    let page = store.message_page(1, PageRequest::Newest).unwrap();
    assert_eq!(page.rows.len(), 4);
    for row in &page.rows {
        check(row, match row.1.as_str() {
            "none" => NoStatus, "reply" => Answered, "forward" => Forwarded, "both" => Both, s => panic!("{s}")
        });
    }
    f.exec(c"UPDATE maildir_messages SET flags=CASE subject WHEN 'both' THEN 67 ELSE x'33' END");
    for row in store.message_page(1, PageRequest::Newest).unwrap().rows { check(&row, NoStatus); }
}

#[test]
fn imap_status_uses_published_effective_flags_even_without_a_body() {
    let f = Fixture::new();
    crate::sync::configure_imap(&f.path(), "test.invalid", 993, "status", "INBOX").unwrap();
    f.exec(c"UPDATE remote SET active=7,epoch=8,through_uid=1;
        INSERT INTO imap_messages(id,epoch,uid,flags,subject,raw,complete,html,decoded) VALUES
        (10,7,1,2,'Header only',x'',0,0,NULL),(11,7,2,1,'Reply override',x'',1,0,x'62617365'),
        (12,7,3,2,'Forward override',x'',1,0,NULL),(13,7,4,0,'Both override',x'',1,0,NULL),
        (14,8,1,3,'Not yet published',x'',0,0,NULL),(15,7,5,3,'Deleted override',x'',0,0,NULL),
        (16,7,6,3,'Damaged override',x'',0,0,NULL);
        INSERT INTO imap_dates SELECT id,NULL FROM imap_messages;
        INSERT INTO imap_flag_overrides VALUES(11,2),(12,1),(13,3),(15,8),(16,'bad');
        INSERT INTO imap_repaired_bodies VALUES(10,x'7374616c65',0),(13,x'726570616972',0)");
    let store = Store::open(&f.path()).unwrap();
    let page = store.message_page(1, PageRequest::Newest).unwrap();
    assert_eq!(page.rows.iter().map(|r| r.0).collect::<Vec<_>>(), [16,13,12,11,10]);
    for r in &page.rows {
        let (status, excerpt) = match r.0 {
            10 => (Answered, ""), 11 => (Answered, "base"), 12 => (Forwarded, ""),
            13 => (Both, "repair"), 16 => (NoStatus, ""), id => panic!("unexpected row {id}"),
        };
        check(r, status);
        assert_eq!(r.2.preview, excerpt);
    }
    f.exec(c"UPDATE remote SET active=8");
    assert!(store.check_page_version().is_err());
    let page = store.message_page(1, PageRequest::Newest).unwrap();
    assert_eq!(page.rows.len(), 1);
    assert_eq!(page.rows[0].0, 14);
    check(&page.rows[0], Both);
    f.exec(c"DROP VIEW message_parts");
    check(&store.message_page(1, PageRequest::Newest).unwrap().rows[0], Both);
    f.exec(c"DROP TABLE imap_flag_overrides;
        CREATE VIEW imap_flag_overrides AS SELECT 14 AS id,2 AS flags");
    let page = store.message_page(1, PageRequest::Newest).unwrap();
    assert_eq!(page.rows.len(), 1);
    check(&page.rows[0], NoStatus);
}
