//! Shared SQLite plans. The bridge sends structure and trusted schema metadata
//! only: no mailbox search values, message data, or user text in generated SQL.
use alloc::{borrow::Cow, format, string::String, vec::Vec};

mod body_restore;
pub use body_restore::BODY_RESTORE_PLAN;
pub mod legacy_row_id;
mod local_load;
pub use local_load::LOCAL_LOAD_PLAN;
mod mcp_search;
pub use mcp_search::mcp_search_plan;
mod folders;
mod journal;
mod managed;
pub use managed::strip_download;
mod uid;
mod transfer;
mod unified;
mod stored;
pub use stored::{change_flags, stored_flags};
pub use transfer::plan_copy_parts;

pub struct Plan {
    pub sql: String,
    /// One byte per positional argument, in depth-first wire order.
    pub contains: Vec<u8>,
}

/// Prefix expression tape: A/O/N = operators; T = absent child (true).
/// A leading P adds exactly two bound reader-pin arguments before the tree.
/// A leaf is a field type and predicate digit followed by NUL-terminated
/// metadata. Never recurse over a user-constructed expression.
fn predicate(mut tape: &str, qualify: bool) -> Option<Plan> {
    const PIN: &str = "(uid = ? AND folder_id = ?) OR (";
    let pinned = tape.starts_with('P');
    if pinned {
        if qualify { return None; } // Badge counts do not consider a reader pin.
        tape = tape.get(1..)?;
    }
    let mut sql = String::with_capacity(tape.len() + if pinned { PIN.len() + 1 } else { 0 });
    let mut contains = Vec::new();
    if pinned {
        sql.push_str(PIN);
        contains.extend([0, 0]); // Neither UID nor folder is a LIKE pattern.
    }
    let mut stack = Vec::new();
    loop {
        let (&token, _) = tape.as_bytes().split_first()?;
        tape = tape.get(1..)?;
        match token {
            b'A' | b'O' | b'N' => {
                stack.push(token);
                sql.push_str(if token == b'N' { "NOT (" } else { "(" });
                continue;
            }
            b'T' => sql.push('1'),
            b'0'..=b'2' => {
                let attr = *tape.as_bytes().first()?;
                let (field, rest) = tape.get(1..)?.split_once('\0')?;
                if field.is_empty() { return None; }
                tape = rest;
                if qualify && field == "id" { sql.push_str("messages."); }
                sql.push_str(field);
                sql.push_str(match (token, attr) {
                    (b'2', b'0') => "", // full-text MATCH template; bind verbatim
                    (b'2', _) => return None,
                    (_, b'0') | (b'0', b'1') => " LIKE ?",
                    (b'0', b'2') => " NOT LIKE ?",
                    (b'1', b'1') => " = ?",
                    (b'1', b'2') => " != ?",
                    _ => return None,
                });
                contains.push(u8::from(token != b'2' && attr == b'0'));
            }
            _ => return None,
        }
        loop {
            match stack.pop() {
                None => {
                    if !tape.is_empty() { return None; }
                    if pinned { sql.push(')'); }
                    return Some(Plan { sql, contains });
                }
                Some(op @ (b'A' | b'O')) => {
                    sql.push_str(if op == b'A' { ") AND (" } else { ") OR (" });
                    stack.push(b')');
                    break;
                }
                Some(_) => sql.push(')'),
            }
        }
    }
}

const LIVE: &str = "messages.empty=0 AND messages.deleted=0";
// One SQLite cell: only exact TEXT metadata can publish TEXT bytes. Stale
// payloads (including blobs) stay out of the Android cursor and desktop row.
// Valid tags match Android's old String.equals. Deliberately reject corrupt
// TEXT spellings (e.g. overlong UTF-8) still present at BINARY comparison,
// even if a CursorWindow decoder might have turned them into a known tag.
macro_rules! stored_preview {
    ($prefix:literal, $states:literal, $text:literal) => {
        concat!("CASE (CASE WHEN typeof(", $prefix, "preview_type)='text' THEN ", $prefix,
            "preview_type END) COLLATE BINARY", $states, " WHEN 'text' THEN CASE WHEN typeof(",
            $prefix, "preview)='text' THEN ", $text, " END END")
    };
    () => { stored_preview!("messages.", " WHEN 'none' THEN 0 WHEN 'encrypted' THEN 1", "messages.preview") };
}

/// Only the pinned account schema may publish an encrypted marker on desktop.
/// Its 512-scalar cap admits every complete stock 512-UTF-16-unit excerpt.
#[cfg(any(feature = "inbox-preview", test))]
pub fn desktop_preview(account: bool) -> &'static str {
    if account {
        stored_preview!("m.", " WHEN 'encrypted' THEN 1", "substr(m.preview,1,512)")
    } else {
        stored_preview!("m.", "", "substr(m.preview,1,512)")
    }
}

macro_rules! generation {
    () => { "(SELECT value_integer FROM folder_extra_values WHERE folder_id=messages.folder_id AND name='imapUidValidity')" };
}
const GENERATION: &str = generation!();
const PREVIEW: &str = stored_preview!();
// queryV2: preview 14, header 24, generation 25, optional notification/revision suffixes.
// Android retains native Cursor coercion at the five dedicated numeric flag cells.
const ENVELOPE: &str = concat!(
    "coalesce(subject,'') AS subject, sender_list, date, uid, flags, messages.id, to_list, cc_list, ",
    "bcc_list, reply_to_list, attachment_count, internal_date, messages.message_id, folder_id, ",
    stored_preview!(), " AS stored_preview, coalesce(threads.id,-1) AS id, coalesce(threads.root,-1) AS root, ",
    "deleted, read, flagged, answered, forwarded, message_part_id, messages.mime_type, header, ", generation!()
);
const BADGES: &str = "SELECT COUNT(CASE WHEN messages.read=0 THEN 1 END), COUNT(CASE WHEN messages.flagged=1 THEN 1 END) FROM messages JOIN folders ON folders.id=messages.folder_id";
const ACCOUNT_FILTER: &str = "folders.visible=1 AND (folders.id=? OR folders.id NOT IN (?,?,?,?,?))";
const DISPLAY: &str = "
 COUNT(CASE WHEN m.read=0 OR f.id=? THEN m.id END), COUNT(CASE WHEN m.flagged=1 THEN m.id END)
 FROM folders f LEFT JOIN messages m ON m.folder_id=f.id AND m.empty=0 AND m.deleted=0";

/// Qualify only unqualified identifiers; no regex compilation or repeated
/// full-string replacements. Keep already-qualified columns and quoted text.
fn qualify<'a>(sql: &'a str, columns: &[&str], prefix: &str) -> Cow<'a, str> {
    let mut out = String::new();
    let (mut copied, mut pos) = (0, 0);
    let bytes = sql.as_bytes();
    while pos < bytes.len() {
        let start = pos;
        let ch = bytes[pos];
        pos += 1;
        if matches!(ch, b'\'' | b'"' | b'`' | b'[') {
            let end = if ch == b'[' { b']' } else { ch };
            while let Some(&next) = bytes.get(pos) {
                pos += 1;
                if next == end { break; }
            }
        } else if ch.is_ascii_alphanumeric() || ch == b'_' || ch >= 128 {
            while bytes.get(pos).is_some_and(|b| b.is_ascii_alphanumeric() || *b == b'_' || *b >= 128) {
                pos += 1;
            }
            if (start == 0 || bytes[start - 1] != b'.') && columns.contains(&&sql[start..pos]) {
                out.push_str(&sql[copied..start]);
                out.push_str(prefix);
                copied = start;
            }
        }
    }
    if out.is_empty() { return Cow::Borrowed(sql); }
    out.push_str(&sql[copied..]);
    Cow::Owned(out)
}

fn list(selection: &str, order: &str, threaded: bool) -> String {
    let selection = qualify(selection, &["id"], "messages.");
    if !threaded {
        return format!("SELECT messages.id AS id, uid, folder_id, sender_list, to_list, cc_list, date, internal_date,
 subject,{PREVIEW} AS stored_preview,read,flagged,answered,forwarded,attachment_count,root,folders.type,{GENERATION}
 FROM messages JOIN threads ON threads.message_id=messages.id LEFT JOIN folders ON folders.id=messages.folder_id
 WHERE ({selection}) AND {LIVE} ORDER BY {order}");
    }
    let order = qualify(order, &["date", "internal_date", "attachment_count", "read", "flagged", "answered", "forwarded"], "aggregated.");
    format!("WITH eligible AS (
 SELECT messages.id AS message_id,threads.root AS thread_root,messages.date,messages.internal_date,
 messages.read,messages.flagged,messages.answered,messages.forwarded,messages.attachment_count
 FROM messages JOIN threads ON threads.message_id=messages.id JOIN folders ON folders.id=messages.folder_id
 WHERE ({selection}) AND {LIVE}
), aggregated AS (
 SELECT thread_root,MAX(date) AS date,MAX(internal_date) AS internal_date,MIN(read) AS read,
 MAX(flagged) AS flagged,MIN(answered) AS answered,MIN(forwarded) AS forwarded,
 SUM(attachment_count) AS attachment_count,COUNT(thread_root) AS thread_count
 FROM eligible GROUP BY thread_root
)
 SELECT messages.id AS id, uid, folder_id, sender_list, to_list, cc_list,
 aggregated.date AS date, aggregated.internal_date AS internal_date, subject,{PREVIEW} AS stored_preview,
 aggregated.read AS read, aggregated.flagged AS flagged, aggregated.answered AS answered,
 aggregated.forwarded AS forwarded, aggregated.attachment_count AS attachment_count,
 aggregated.thread_root AS root, folders.type, {GENERATION}, aggregated.thread_count AS thread_count
 FROM aggregated JOIN messages ON messages.id=(
 SELECT MAX(message_id) FROM eligible WHERE thread_root=aggregated.thread_root AND date=aggregated.date)
 JOIN folders ON folders.id=messages.folder_id ORDER BY {order}")
}

/// Cross-folder thread reads, live deletion slots, exact provider UIDs, and
/// missing UID probes. Only positions are interpolated. Values are bound in
/// request order followed by the local folder ID when applicable.
fn envelopes(kind: i32, count: usize) -> Option<String> {
    use core::fmt::Write;
    const PARTS: &str = " LEFT JOIN message_parts ON message_parts.id=messages.message_part_id";
    const THREAD: &str = " LEFT JOIN threads ON threads.id=(SELECT id FROM threads WHERE message_id=messages.id ORDER BY id LIMIT 1)";
    if kind == 17 {
        return Some(format!("SELECT {ENVELOPE},notifications.notification_id,notifications.timestamp
 FROM notifications JOIN messages ON messages.id=notifications.message_id{PARTS}{THREAD}
 WHERE (messages.account_id IS NULL OR messages.account_id=?1) AND EXISTS (
 SELECT 1 FROM folders f WHERE f.id=messages.folder_id AND (f.account_id IS NULL OR f.account_id=?1))
 ORDER BY notifications.timestamp DESC"));
    }
    if matches!(kind, 15 | 16) {
        let live = if kind == 16 { " AND messages.empty=0 AND messages.deleted=0" } else { "" };
        return Some(format!("SELECT {ENVELOPE} FROM messages{PARTS}{THREAD} WHERE messages.id=? AND messages.folder_id=?{live}"));
    }
    if matches!(kind, 13 | 14) {
        let live = if kind == 14 { " AND messages.deleted=0" } else { "" };
        return Some(format!("SELECT {ENVELOPE} FROM messages{PARTS}{THREAD} WHERE messages.empty=0 AND messages.folder_id=?{live} ORDER BY messages.date DESC"));
    }
    let limit = match kind { 12 | 28 => 500, 29 => 128, _ => 64 };
    if count == 0 || count > limit { return None; }
    let fields = if matches!(kind, 2 | 10 | 11) { ENVELOPE.len() } else { 0 };
    let mut sql = String::with_capacity(512 + fields + 9 * count);
    sql.push_str("WITH requested(pos,request_key) AS (VALUES ");
    for pos in 0..count {
        if pos != 0 { sql.push(','); }
        write!(sql, "({pos},?)").ok()?;
    }
    sql.push_str(") SELECT ");
    if kind == 12 {
        sql.push_str("pos FROM requested WHERE NOT EXISTS(SELECT 1 FROM messages WHERE uid=requested.request_key AND folder_id=?) ORDER BY requested.pos");
        return Some(sql);
    }
    if kind == 28 {
        sql.push_str("r.pos,m.deleted,m.flags FROM requested r JOIN messages m ON m.id=(
 SELECT id FROM messages WHERE uid=r.request_key AND folder_id=? ORDER BY id LIMIT 1)");
        return Some(sql);
    }
    if kind == 29 {
        // Leave the low five bits clear for the provider snapshot. A missing
        // mailbox never aliases a valid epoch, including on a missing UID.
        sql.push_str("r.pos,m.id,CASE WHEN typeof(e.value_integer)='integer'
 AND e.value_integer BETWEEN 1 AND 4294967295 THEN (e.value_integer<<11) |
 CASE WHEN m.id IS NULL THEN 1024 ELSE
 ((m.read IS 1)<<5) | ((m.flagged IS 1)<<6) | ((m.answered IS 1)<<7) | ((m.forwarded IS 1)<<8) |
 ((m.deleted IS 1 OR instr(','||coalesce(m.flags,'')||',',',DELETED,')>0)<<9) END ELSE -1 END FROM requested r
 LEFT JOIN folders f ON f.id=? AND f.server_id=?
 LEFT JOIN folder_extra_values e ON e.folder_id=f.id AND e.name='imapUidValidity'
 LEFT JOIN messages m ON m.id=(SELECT id FROM messages WHERE uid=r.request_key AND folder_id=f.id ORDER BY id LIMIT 1)");
        return Some(sql);
    }
    sql.push_str(ENVELOPE);
    sql.push_str(" FROM requested ");
    match kind {
        2 => {
            sql.push_str("JOIN threads ON threads.root=CAST(request_key AS INTEGER) JOIN messages ON messages.id=threads.message_id");
            sql.push_str(PARTS);
            write!(sql, " WHERE {LIVE} ORDER BY requested.pos,messages.date DESC").ok()?;
            return Some(sql);
        }
        10 => sql.push_str("JOIN messages ON messages.id=(SELECT id FROM messages WHERE uid=requested.request_key AND folder_id=? ORDER BY id LIMIT 1)"),
        11 => sql.push_str("LEFT JOIN messages ON messages.id=CAST(request_key AS INTEGER) AND messages.folder_id=? AND messages.empty=0 AND messages.deleted=0"),
        _ => return None,
    }
    sql.push_str(PARTS);
    sql.push_str(THREAD);
    sql.push_str(" ORDER BY requested.pos");
    Some(sql)
}

pub fn plan(kind: i32, source: &str, extra: &str) -> Option<Plan> {
    if matches!(kind, 0 | 1 | 47 | 48) {
        let scoped = if let Some(tape) = source.strip_prefix("PU") {
            Some(unified::lower(tape, true)?)
        } else if let Some(tape) = source.strip_prefix('U') {
            Some(unified::lower(tape, false)?)
        } else {
            None
        };
        let mut query = predicate(scoped.as_deref().unwrap_or(source), kind == 1)?;
        if kind == 1 {
            let threads = if query.sql.contains("threads.") {
                " LEFT JOIN threads ON threads.message_id=messages.id"
            } else { "" };
            query.sql = format!("{BADGES}{threads} WHERE {LIVE} AND ({})", query.sql);
        } else if matches!(kind, 47 | 48) {
            // The full row statement owns the same bindings as its predicate.
            query.sql = list(&query.sql, extra, kind == 48);
        }
        return Some(query);
    }
    let sql = match kind {
        2 | 10..=17 | 28 | 29 if extra.is_empty() => envelopes(kind, source.parse().ok()?)?,
        30..=42 => stored::statement(kind, source, extra)?,
        43 | 44 => folders::statement(source, kind == 44)?,
        45 if extra.is_empty() => uid::statement(source)?,
        46 if extra.is_empty() => managed::statement(source)?,
        49 if extra.is_empty() => journal::statement(source)?,
        18..=27 => transfer::statement(kind)?,
        50 if source.is_empty() && extra.is_empty() => transfer::statement(kind)?,
        3 | 4 => list(source, extra, kind == 4),
        5 | 6 => {
            let visible = if kind == 5 { " WHERE f.visible=1" } else { "" };
            format!("SELECT {},{DISPLAY}{visible} GROUP BY f.id ORDER BY f.id", folders::FIELDS)
        }
        7 => format!("{BADGES} WHERE {LIVE} AND {ACCOUNT_FILTER}"),
        8 | 9 => {
            let unread = if kind == 9 { " AND read=0" } else { "" };
            format!("SELECT COUNT(id) FROM messages WHERE {LIVE} AND folder_id=?{unread}")
        }
        _ => return None,
    };
    Some(Plan { sql, contains: Vec::new() })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn unified_predicate_keeps_pin_and_scope_bindings_in_wire_order() {
        let q = plan(0, "PUAOI00subject\0O11read\0NI", "").unwrap();
        assert_eq!(q.sql, "(uid = ? AND folder_id = ?) OR (((subject LIKE ?) AND (read = ?)) AND (folder_id = ?))");
        assert_eq!(q.contains, [0, 0, 1, 0, 0]);
        assert_eq!(plan(0, "UI", "").unwrap().sql, "folder_id = ?");
        assert!(plan(1, "PUI", "").is_none());
        assert!(plan(0, "I", "").is_none());
    }

    #[test]
    fn ordered_windows_bind_each_key_and_scope_before_any_publication() {
        let threads = plan(2, "64", "").unwrap().sql;
        assert_eq!(threads.matches('?').count(), 64);
        assert!(threads.ends_with("ORDER BY requested.pos,messages.date DESC"));
        let live = plan(11, "2", "").unwrap().sql;
        assert!(live.contains("LEFT JOIN messages"));
        assert!(live.contains("messages.deleted=0"));
        assert_eq!(live.matches('?').count(), 3);
        let missing = plan(12, "500", "").unwrap().sql;
        assert!(missing.contains("NOT EXISTS"));
        assert_eq!(missing.matches('?').count(), 501);
        assert_eq!(plan(16, "1", "").unwrap().sql.matches('?').count(), 2);
        assert_eq!(plan(28, "500", "").unwrap().sql.matches('?').count(), 501);
        assert_eq!(plan(29, "128", "").unwrap().sql.matches('?').count(), 130);
        assert!(plan(29, "129", "").is_none());
        assert!(plan(17, "0", "").unwrap().sql.contains("notifications.timestamp DESC"));
        assert!(plan(2, "65", "").is_none());
        assert!(plan(10, "0", "").is_none());
        assert!(plan(12, "501", "").is_none());
    }

    #[test]
    fn typed_previews_use_a_fixed_projection_not_caller_metadata() {
        for kind in [2, 10, 11, 13, 14, 15, 16, 17] {
            assert!(plan(kind, "1", "").unwrap().sql.contains(ENVELOPE));
            assert!(plan(kind, "1", "messages.id").is_none());
        }
        for key in ["ENVELOPE", "SAMPLE", "NEIGHBOR"] {
            assert!(plan(45, key, "").unwrap().sql.contains(ENVELOPE));
            assert!(plan(45, key, "messages.id").is_none());
        }
        for (kind, source) in [(3, "1"), (4, "1"), (47, "T"), (48, "T")] {
            let row = plan(kind, source, "date DESC").unwrap().sql;
            assert!(row.contains(PREVIEW));
            assert!(!row.contains("substr("));
        }
        assert!(ENVELOPE.contains(PREVIEW));
        assert!(!desktop_preview(false).contains("encrypted"));
        assert!(desktop_preview(true).contains(" WHEN 'encrypted' THEN 1"));
        assert!(desktop_preview(true).contains("substr(m.preview,1,512)"));
    }

    #[test]
    fn prefix_tree_keeps_grouping_and_binding_order() {
        let tape = "NA00subject\x00O11folder_id\x0020messages.id IN (SELECT docid FROM messages_fulltext WHERE fulltext MATCH ?)\x00";
        let query = plan(0, tape, "").unwrap();
        assert_eq!(query.sql, "NOT ((subject LIKE ?) AND ((folder_id = ?) OR (messages.id IN (SELECT docid FROM messages_fulltext WHERE fulltext MATCH ?))))");
        assert_eq!(query.contains, [1, 0, 0]);
        assert_eq!(plan(0, "A02sender_list\x0012date\x00", "").unwrap().sql,
            "(sender_list NOT LIKE ?) AND (date != ?)");
        assert_eq!(plan(0, "T", "").unwrap().sql, "1");
    }

    #[test]
    fn reader_pin_keeps_equality_and_precedes_pattern_arguments() {
        let pinned = plan(0, "PNA00subject\x0011id\x00", "").unwrap();
        assert_eq!(pinned.sql, "(uid = ? AND folder_id = ?) OR (NOT ((subject LIKE ?) AND (id = ?)))");
        assert_eq!(pinned.contains, [0, 0, 1, 0]);
        assert_eq!(plan(0, "PT", "").unwrap().contains, [0, 0]);
        assert!(plan(1, "PT", "").is_none());
        for tape in ["P", "PPT", "PTT", "APTT"] {
            assert!(plan(0, tape, "").is_none());
        }
    }

    #[test]
    fn fused_rows_match_split_queries_and_reuse_exact_binding_order() {
        for tree in [
            "T",
            "PT",
            "11threads.root\x00",
            "PNA00subject\x0011id\x00",
            "A11folder_id\x00O12read\x0020messages.id IN (SELECT docid FROM messages_fulltext WHERE fulltext MATCH ?)\x00",
            "00标题\x00",
        ] {
            let predicate = plan(0, tree, "").unwrap();
            for order in ["date DESC, id DESC", "COALESCE(date, 0) DESC, id DESC", "internal_date DESC, date, id"] {
                for (old, fused) in [(3, 47), (4, 48)] {
                    let split = plan(old, &predicate.sql, order).unwrap();
                    let complete = plan(fused, tree, order).unwrap();
                    assert_eq!(complete.sql, split.sql);
                    assert_eq!(complete.contains, predicate.contains);
                }
            }
        }
        for malformed in ["", "P", "PPT", "T1", "PA00subject\x00", "11folder_id"] {
            assert!(plan(47, malformed, "date DESC").is_none());
            assert!(plan(48, malformed, "date DESC").is_none());
        }
    }

    #[test]
    fn malformed_predicates_never_degrade_to_match_all() {
        for tape in ["", "TT", "AT", "21bad\x00", "20\x00", "00name", "N", "OT"] {
            assert!(plan(0, tape, "").is_none());
        }
        let tape = format!("{}T", "N".repeat(4096));
        assert_eq!(plan(0, &tape, "").unwrap().sql.len(), 5 * 4096 + 1);
    }

    #[test]
    fn qualifier_ignores_literals_and_existing_prefixes() {
        assert_eq!(qualify("date, x.date, update_date, 'date', 你好date, read DESC", &["date", "read"], "a."),
            "a.date, x.date, update_date, 'date', 你好date, a.read DESC");
        let thread = plan(4, "id = ?", "internal_date DESC, date, id").unwrap();
        assert!(thread.sql.contains("WHERE (messages.id = ?)"));
        assert!(thread.sql.ends_with("ORDER BY aggregated.internal_date DESC, aggregated.date, id"));
    }

    #[test]
    fn count_and_display_use_a_single_live_message_scan() {
        let both = plan(1, "11threads.root\x00", "").unwrap();
        assert!(both.sql.contains("LEFT JOIN threads"));
        assert_eq!(both.sql.matches("COUNT(").count(), 2);
        assert_eq!(plan(7, "", "").unwrap().sql.matches('?').count(), 6);
        assert!(plan(5, "", "").unwrap().sql.contains(" WHERE f.visible=1"));
        assert!(!plan(6, "", "").unwrap().sql.contains(" WHERE f.visible=1"));
    }
}
