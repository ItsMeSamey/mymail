use super::{MessageCursor, PageRequest, Store};
use crate::tests::Fixture;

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
            date: Some((1_670_000_000 + if same_date { 0 } else { id / 4 }) * 1000), id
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
            assert!(page.older.is_some() && page.newer.is_some());
        }
    }
    let before_dates = PageRequest::Older(MessageCursor { date: Some(i64::MIN), id: i64::MIN });
    let tail = store.message_page(1, before_dates).unwrap();
    assert_eq!(tail.rows.iter().map(|r| r.0).collect::<Vec<_>>(), [i64::MAX, i64::MIN]);
    assert!(tail.older.is_none());
    assert!(store.message_page(2, before_dates).unwrap().rows.is_empty());
}
