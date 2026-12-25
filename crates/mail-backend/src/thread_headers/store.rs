//! Ordered thread graph reconciliation. The caller supplies the active write
//! transaction. No database handles, provider data, or cursor state are retained.
use alloc::{collections::{BTreeMap, BTreeSet}, string::String, vec::Vec};
use core::fmt::Write;

pub mod notifications;
pub mod lifetime;
pub mod parts;
pub mod prune;
pub mod save;
pub mod setup;
pub mod transfer;

pub enum Arg<'a> { Number(i64), Header(&'a [u16]) }
use Arg::{Header, Number};

/// SELECT/WITH return row-major integer fields; INSERT returns a row ID;
/// UPDATE/DELETE return the changed row count. Any error aborts the enclosing write.
pub trait Transaction {
    fn run(&mut self, sql: &str, args: &[Arg<'_>]) -> Option<Vec<i64>>;
}

const WINDOW: usize = 128;
const EMPTY: &str = "SELECT t.id,m.id,t.root,t.parent FROM messages m LEFT JOIN threads t ON t.message_id=m.id WHERE m.folder_id=? AND m.message_id=? AND m.empty=1 ORDER BY m.id,t.id LIMIT 1";
const PLACEHOLDER: &str = "INSERT INTO messages(folder_id,message_id,empty) VALUES(?,?,1)";
const INSERT: &str = "INSERT INTO threads(message_id,root,parent) VALUES(?,nullif(CAST(? AS INTEGER),0),nullif(CAST(? AS INTEGER),0))";
const ATTACH: &str = "UPDATE threads SET root=?1,parent=CASE WHEN id=?2 THEN ?3 ELSE parent END WHERE root=?2 OR id=?2";

fn positive(db: &mut impl Transaction, sql: &str, args: &[Arg<'_>]) -> Option<i64> {
    let data = db.run(sql, args)?;
    match data.as_slice() { &[id] if id > 0 => Some(id), _ => None }
}

pub fn insert(db: &mut impl Transaction, message: i64, root: i64, parent: i64) -> Option<i64> {
    if message <= 0 || root < 0 || parent < 0 { return None; }
    positive(db, INSERT, &[Number(message), Number(root), Number(parent)])
}

fn lookup(db: &mut impl Transaction, folder: i64, keys: &[&[u16]]) -> Option<Vec<i64>> {
    let mut sql = String::from("WITH requested(pos,key) AS (VALUES ");
    let mut args = Vec::with_capacity(keys.len() + 1);
    for (i, &id) in keys.iter().enumerate() {
        if i != 0 { sql.push(','); }
        write!(sql, "({i},?)").ok()?;
        args.push(Header(id));
    }
    args.push(Number(folder));
    // No message_id index is guaranteed. Scan the destination folder once per
    // window, preserving the earliest local message and caller reference order.
    sql.push_str("), matched AS (
 SELECT message_id,MIN(id) AS id FROM messages
 WHERE folder_id=? AND message_id IN (SELECT key FROM requested) GROUP BY message_id
) SELECT m.id,t.id,t.root FROM requested r LEFT JOIN matched m ON m.message_id=r.key
 LEFT JOIN threads t ON t.id=(SELECT id FROM threads WHERE message_id=m.id ORDER BY id LIMIT 1)
 ORDER BY r.pos");
    let result = db.run(&sql, &args)?;
    (result.len() == keys.len() * 3).then_some(result)
}

/// Return [placeholder thread, placeholder message, root, parent]. A zero row
/// means a new independent thread. SQL NULLs are represented by zero.
pub fn reconcile<'a>(
    db: &mut impl Transaction, folder: i64, id: Option<&[u16]>, refs: &'a [u16], reply: &'a [u16],
) -> Option<[i64; 4]> {
    let mut result = [0; 4];
    if let Some(id) = id {
        let row = db.run(EMPTY, &[Number(folder), Header(id)])?;
        if !row.is_empty() {
            result = row.try_into().ok()?;
            if result[0] <= 0 || result[1] <= 0 || result[2] <= 0 { return None; }
        }
    }
    let mut last = super::matches(reply).next().map(|(a,b)| &reply[a..b]);
    let mut references = super::matches(refs).map(|(a,b)| &refs[a..b]);
    let mut keys = Vec::new();
    let (mut root, mut parent) = (0, 0);
    loop {
        keys.clear();
        while keys.len() < WINDOW {
            if let Some(key) = references.next() {
                if last == Some(key) { last = None; }
                keys.push(key);
            } else {
                if let Some(key) = last.take() { keys.push(key); }
                break;
            }
        }
        if keys.is_empty() { break; }
        let snapshot = lookup(db, folder, &keys)?;
        // Only modifications in this window can be absent from the snapshot.
        let mut created = BTreeMap::<&[u16], i64>::new();
        let mut merged = BTreeSet::new();
        for (&key, facts) in keys.iter().zip(snapshot.chunks_exact(3)) {
            match facts {
                [0, 0, 0] => {
                    if let Some(&prior) = created.get(key) {
                        parent = prior;
                    } else {
                        let message = positive(db, PLACEHOLDER, &[Number(folder), Header(key)])?;
                        parent = insert(db, message, root, parent)?;
                        if root == 0 { root = parent; }
                        created.insert(key, parent);
                    }
                }
                &[message, thread, old] if message > 0 && thread > 0 && old > 0 => {
                    if root == 0 { root = old; }
                    if old != root && merged.insert(old) {
                        positive(db, ATTACH, &[Number(root), Number(old), Number(parent)])?;
                        if result[2] == old { result[2] = root; }
                    }
                    parent = thread;
                }
                _ => return None,
            }
        }
    }
    if root != 0 {
        if result[2] != 0 && result[2] != root {
            positive(db, ATTACH, &[Number(root), Number(result[2]), Number(parent)])?;
        }
        result[2] = root;
        result[3] = parent;
    }
    Some(result)
}

#[cfg(test)]
mod tests {
    use super::*;
    use alloc::vec;

    struct Fixture { merges: Vec<[i64;3]>, inserts: i64 }
    impl Transaction for Fixture {
        fn run(&mut self, sql: &str, args: &[Arg<'_>]) -> Option<Vec<i64>> {
            if sql == EMPTY { return Some(vec![11,81,10,0]); }
            if sql == PLACEHOLDER { self.inserts += 1; return Some(vec![100]); }
            if sql == INSERT { return Some(vec![19]); }
            if sql == ATTACH {
                let [Number(root),Number(old),Number(parent)] = args else { return None };
                self.merges.push([*root,*old,*parent]);
                return Some(vec![2]);
            }
            if !sql.starts_with("WITH ") || args.len() != 6 { return None; }
            Some(vec![0,0,0, 41,11,10, 42,12,10, 0,0,0, 43,31,30])
        }
    }

    #[test]
    fn repeated_missing_and_already_merged_roots_are_not_rewritten() {
        let mut db = Fixture { merges: Vec::new(), inserts: 0 };
        let refs: Vec<u16> = "<a@b> <c@d> <e@f> <a@b>".encode_utf16().collect();
        let reply: Vec<u16> = "<g@h> <z@z>".encode_utf16().collect();
        assert_eq!(reconcile(&mut db, 1, Some(&[]), &refs, &reply), Some([11,81,19,31]));
        assert_eq!(db.inserts, 1);
        assert_eq!(db.merges, [[19,10,19], [19,30,19]]);
    }

    #[test]
    fn no_references_preserve_a_placeholder_and_read_failures_do_not_become_absence() {
        let mut db = Fixture { merges: Vec::new(), inserts: 0 };
        assert_eq!(reconcile(&mut db, 1, Some(&[]), &[], &[]), Some([11,81,10,0]));
        assert_eq!(reconcile(&mut db, 1, None, &[], &[]), Some([0;4]));
        let one: Vec<u16> = "<a@b>".encode_utf16().collect();
        assert_eq!(reconcile(&mut db, 1, None, &one, &one), None);
        assert_eq!(db.inserts, 0);
    }
}
