use super::{staging, Db};

#[test]
fn large_prefix_is_exact_and_leaves_the_database_untouched() {
    let file = staging(&std::env::temp_dir()).unwrap();
    let writer = Db::open(&file.0).unwrap();
    writer.exec(c"CREATE TABLE mail(raw BLOB)").unwrap();
    let expected: Vec<u8> = (0..=255).cycle().take(64 * 1024 + 1).collect();
    {
        let insert = writer
            .prepare(c"INSERT INTO mail(rowid,raw) VALUES(9,CAST(?1 || zeroblob(1048576) AS BLOB))")
            .unwrap();
        insert.bind_blob(1, &expected).unwrap();
        assert!(!insert.row().unwrap());
    }
    let before = std::fs::read(&file.0).unwrap();
    let reader = Db::open_readonly(&file.0).unwrap();
    assert_eq!(
        reader
            .blob_prefix(c"mail", c"raw", 9, expected.len())
            .unwrap(),
        expected
    );
    writer.exec(c"BEGIN EXCLUSIVE; ROLLBACK").unwrap(); // No read handle or lock leaked.
    assert_eq!(std::fs::read(&file.0).unwrap(), before);
}

#[test]
fn prefix_handles_empty_short_and_absent_rows() {
    let file = staging(&std::env::temp_dir()).unwrap();
    let db = Db::open(&file.0).unwrap();
    db.exec(c"CREATE TABLE mail(raw BLOB); INSERT INTO mail VALUES(x'00ff01'),(x'')")
        .unwrap();
    assert_eq!(
        db.blob_prefix(c"mail", c"raw", 1, usize::MAX).unwrap(),
        [0, 255, 1]
    );
    assert!(db.blob_prefix(c"mail", c"raw", 1, 0).unwrap().is_empty());
    assert!(db.blob_prefix(c"mail", c"raw", 2, 17).unwrap().is_empty());
    assert!(db.blob_prefix(c"mail", c"raw", 3, 0).is_err());
    db.exec(c"DROP TABLE mail").unwrap();
}
