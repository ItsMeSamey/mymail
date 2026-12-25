//! Resolve the displayed body in the selected folder's offline MIME tree.
use super::{sqlite3_column_int64, Result, Statement, Store};
use std::{fs, io::Read, path::Path};

#[path="reader_cid.rs"]
mod cid;
pub(crate) use cid::CidPlan;
#[path="reader_imap_cache.rs"]
mod imap_cache;

const MAX_WIRE: usize = 1 << 20;
const MAX_PARTS: usize = 1024;
const UNAVAILABLE: &str = "No supported offline message body is available.";

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub(crate) enum ReaderKind {
    Html,
    Plain,
    Flowed { del_sp: bool },
}

#[derive(Debug)]
pub(crate) struct ReaderPart {
    pub kind: ReaderKind,
    pub require_readable: bool,
    pub charset: String,
    pub encoding: String,
    pub bytes: Vec<u8>,
}

enum Body {
    Skip,
    First, // multipart/mixed and multipart/signed: don't substitute a later attachment
    Report,
    Related(String, bool),
    Alternative,
    LocalPng(String),
    Leaf(ReaderKind, String, String, i64),
}
struct Node {
    id: i64,
    parent: i64,
    seq: i64,
    cid: String,
    body: Body,
    cid_conflict: bool,
    stored_children: bool,
}

enum Selected<'a> {
    Stored(i64, &'a Node, &'a [Node]),
    ImapOriginal { related: bool },
}

fn number(s: &Statement<'_>, col: i32) -> i64 {
    unsafe { sqlite3_column_int64(s.raw, col) }
}
fn normalized_id(id: &str) -> &str {
    let id = id.trim();
    id.strip_prefix('<')
        .and_then(|v| v.strip_suffix('>'))
        .unwrap_or(id)
}

// The store writes serialized header bytes; charset is often only in Content-Type.
fn classify(
    mime: &str,
    header: &[u8],
    charset: String,
    encoding: String,
    location: i64,
    mut allowed: bool,
    cid: &mut String,
    cid_conflict: &mut bool,
) -> Option<Body> {
    let mut seen_id = false;
    let mut plain_format = None;
    let mut start = String::new();
    let mut unique_start = true;
    let mut declared_charset: Option<String> = None;
    let mut lines = header.split(|&b| b == b'\n').peekable();
    while let Some(line) = lines.next() {
        let line = line.strip_suffix(b"\r").unwrap_or(line);
        if line.is_empty() {
            break;
        }
        let Some(at) = line.iter().position(|&b| b == b':') else {
            continue;
        };
        let (name, raw) = line.split_at(at);
        if name.eq_ignore_ascii_case(b"Content-ID") {
            // Android can omit the cached column for a multipart start. Share
            // the existing header walk rather than scanning all headers twice.
            let mut val = raw[1..].trim_ascii();
            if val.is_empty() && lines.peek().is_some_and(|l| l.starts_with(b" ") || l.starts_with(b"\t")) {
                val = lines.next().unwrap().trim_ascii();
            }
            *cid_conflict |= seen_id || lines.peek().is_some_and(|l| l.starts_with(b" ") || l.starts_with(b"\t"));
            let val = std::str::from_utf8(val).ok().map(normalized_id).unwrap_or("");
            *cid_conflict |= val.is_empty() || val.len()>256 || (!cid.is_empty() && normalized_id(cid)!=val);
            if cid.is_empty() && !*cid_conflict { cid.push_str(val); }
            seen_id = true;
            continue;
        }
        if !allowed { continue; }
        let ct = name.eq_ignore_ascii_case(b"Content-Type");
        if !ct && !name.eq_ignore_ascii_case(b"Content-Disposition") {
            continue;
        }
        // A bad body header excludes this node, not a later Content-ID on it:
        // even an attachment can make a sibling's ID ambiguous.
        let header_ok = (|| -> Option<()> {
            let mut value = std::str::from_utf8(&raw[1..]).ok()?.trim().to_owned();
            while lines
                .peek()
                .is_some_and(|l| l.first().is_some_and(|b| matches!(b, b' ' | b'\t')))
            {
                value.push(' ');
                value.push_str(std::str::from_utf8(lines.next()?).ok()?.trim());
            }
            // Boundaries and filenames may contain quoted semicolons.
            let mut escaped = false;
            let mut quoted = false;
            let mut fields = value.split(|c| {
                if escaped {
                    escaped = false;
                    return false;
                }
                if c == '\\' && quoted {
                    escaped = true;
                } else if c == '"' {
                    quoted = !quoted;
                }
                c == ';' && !quoted
            });
            let kind = fields.next()?.trim();
            if !kind.eq_ignore_ascii_case(if ct { mime } else { "inline" }) {
                return None;
            }
            if ct && mime == "text/plain" && plain_format.is_none() {
                plain_format = Some(crate::flowed::del_sp(&value));
            }
            for field in fields {
                let field = field.trim();
                if field.is_empty() {
                    continue;
                }
                let (key, val) = field.split_once('=')?;
                let key = key.trim();
                let base = key.split('*').next()?;
                if mime != "image/png" && (base.eq_ignore_ascii_case("name") || base.eq_ignore_ascii_case("filename")) {
                    return None;
                }
                if !ct {
                    continue;
                }
                let val = mail_backend::mime_structure::framing::stored_parameter(val.trim())?;
                if base.eq_ignore_ascii_case("charset") {
                    if base != key || val.is_empty() || val.len() > 128 {
                        return None;
                    }
                    declared_charset = Some(if let Some(previous) = declared_charset.take() {
                        let previous = previous.to_lowercase();
                        if previous != val.to_lowercase() { return None; }
                        previous
                    } else {
                        val.into_owned()
                    });
                } else if base.eq_ignore_ascii_case("start") {
                    if base != key || val.is_empty() || val.len() > 1024 {
                        return None;
                    }
                    unique_start &= start.is_empty() && !normalized_id(&val).is_empty();
                    start = normalized_id(&val).to_owned();
                }
            }
            Some(())
        })().is_some();
        allowed &= header_ok;
    }
    if !allowed { return None; }
    Some(match mime {
        "multipart/mixed" | "multipart/signed" => Body::First,
        "multipart/report" if location == 3 => Body::Report,
        "multipart/alternative" => Body::Alternative,
        "multipart/related" => Body::Related(start, unique_start),
        "image/png" if location == 1 => Body::LocalPng(encoding),
        "text/html" | "text/plain" if matches!(location, 1 | 2) => Body::Leaf(
            if mime == "text/html" {
                ReaderKind::Html
            } else if let Some(del_sp) = plain_format.flatten() {
                ReaderKind::Flowed { del_sp }
            } else {
                ReaderKind::Plain
            },
            declared_charset.unwrap_or(charset),
            encoding,
            location,
        ),
        _ => Body::Skip,
    })
}

// Android assigns global depth-first sequence numbers, starting with the root
// at 0. The first direct child is exactly the next number, not simply the
// lowest surviving sibling. Missing/ambiguous human rows cannot promote a
// machine report or a returned message. Unrecognized report-types are fine.
fn report_head<'a>(report: &Node, children: &'a [Node]) -> Option<&'a Node> {
    let [first, second, ..] = children else { return None };
    (report.seq >= 0 && report.seq.checked_add(1) == Some(first.seq) && second.seq > first.seq).then_some(first)
}

fn children(tree: &[Node], parent: i64) -> &[Node] {
    &tree[tree.partition_point(|n| n.parent < parent)..tree.partition_point(|n| n.parent <= parent)]
}

/// Body and CID projection must agree about which direct child owns the letter.
fn related_root<'a>(siblings: &'a [Node], start: &str, unique_start: bool) -> Option<&'a Node> {
    if !unique_start { return None; }
    if start.is_empty() { return siblings.first(); }
    let mut named = siblings.iter().filter(|n| normalized_id(&n.cid) == start);
    let root = named.next()?;
    (!root.cid_conflict && named.next().is_none()).then_some(root)
}

#[derive(Clone, Copy, PartialEq)]
enum Branch { Ordinary, Alternative, HumanReport }

/// Traverse metadata only until a candidate paints. Two ordered passes keep
/// the preference for HTML without retaining or reading speculative bodies.
fn try_representation<T>(
    tree: &[Node], node: &Node, depth: usize, branch: Branch, html: bool, remaining: &mut usize,
    visit: &mut impl FnMut(&Node, bool) -> Result<Option<T>>,
) -> Result<Option<T>> {
    if depth > 32 { return Ok(None); }
    *remaining = remaining.checked_sub(1).ok_or(UNAVAILABLE)?;
    if branch == Branch::HumanReport && !node.stored_children &&
        matches!(node.body, Body::First | Body::Related(..) | Body::Alternative) {
        return Ok(None);
    }
    match &node.body {
        Body::Leaf(kind, ..) if (*kind == ReaderKind::Html) == html =>
            visit(node, branch != Branch::Ordinary),
        Body::Alternative => {
            let branch = if branch == Branch::HumanReport { branch } else { Branch::Alternative };
            for child in children(tree, node.id).iter().rev() {
                if let Some(done) = try_representation(tree, child, depth + 1, branch, html, remaining, visit)? {
                    return Ok(Some(done));
                }
            }
            Ok(None)
        }
        Body::First | Body::Report | Body::Related(..) => {
            let children = children(tree, node.id);
            let chosen = match &node.body {
                Body::Related(start, unique) => related_root(children, start, *unique),
                Body::Report => report_head(node, children),
                _ => children.first(),
            };
            let Some(child) = chosen else { return Ok(None); };
            let branch = if matches!(node.body, Body::Report) { Branch::HumanReport } else { branch };
            try_representation(tree, child, depth + 1, branch, html, remaining, visit)
        }
        _ => Ok(None),
    }
}

fn file_body(dir: &Path, id: i64) -> Option<Vec<u8>> {
    if id <= 0 || !fs::symlink_metadata(dir).ok()?.is_dir() {
        return None;
    }
    let path = dir.join(id.to_string());
    let meta = fs::symlink_metadata(&path).ok()?;
    if !meta.is_file() || meta.len() > MAX_WIRE as u64 {
        return None;
    }
    let mut bytes = Vec::with_capacity(meta.len() as usize);
    fs::File::open(path)
        .ok()?
        .take((MAX_WIRE + 1) as u64)
        .read_to_end(&mut bytes)
        .ok()?;
    (bytes.len() <= MAX_WIRE).then_some(bytes)
}

impl Store {
    pub(crate) fn read_body<T>(
        &self,
        folder: i64,
        id: i64,
        render: impl FnMut(ReaderPart) -> Result<T>,
    ) -> Result<T> {
        self.read_body_while(folder, id, || Ok(()), render)
    }

    pub(crate) fn read_body_while<T>(
        &self, folder: i64, id: i64, check: impl Fn() -> Result<()>,
        mut render: impl FnMut(ReaderPart) -> Result<T>,
    ) -> Result<T> {
        self.read_selected(folder, id, check, None, |part, _| render(part))
    }

    pub(crate) fn read_body_with_metadata<T>(&self, folder: i64, id: i64, check: impl Fn() -> Result<()>,
        mut render: impl FnMut(ReaderPart) -> Result<T>,
    ) -> Result<(T, super::SelectedMetadata)> {
        let mut metadata = super::SelectedMetadata::default();
        let doc = self.read_selected(folder, id, check, Some(&mut metadata), |part, _| render(part))?;
        Ok((doc, metadata))
    }

    fn read_selected<T>(
        &self, folder: i64, id: i64, check: impl Fn() -> Result<()>,
        mut metadata: Option<&mut super::SelectedMetadata>,
        mut render: impl FnMut(ReaderPart, Selected<'_>) -> Result<T>
    ) -> Result<T> {
        check()?;
        // Keep this row live to pin the snapshot across part lookup and BLOB access.
        let mut root = self.prepare(c"SELECT m.message_part_id,p.id FROM messages m JOIN folders f ON f.id=m.folder_id AND f.visible=1
            LEFT JOIN message_parts p ON p.id=m.message_part_id AND p.parent=-1 AND p.root=p.id
            WHERE m.id=? AND m.folder_id=? AND m.deleted=0 AND m.empty=0 AND m.encryption_type IS NULL", &[id,folder])?;
        if !root.next()? {
            return Err(UNAVAILABLE.into());
        }
        if unsafe { super::sqlite3_column_type(root.raw, 1) } == 5 {
            // Only a visible, selected IMAP local ID can request its own
            // original, under this same active snapshot. No synthetic part tree.
            if number(&root, 0) != id { return Err(UNAVAILABLE.into()); }
            return self.read_unprojected_imap(folder, id, check, metadata,
                |part, related| render(part, Selected::ImapOriginal { related }));
        }
        let root_id = number(&root, 1);
        let mut q = self.prepare(c"SELECT id,parent,CASE typeof(seq) WHEN 'integer' THEN seq ELSE -1 END,
            CASE WHEN length(mime_type)<=127 THEN lower(mime_type) END,
            CASE WHEN length(content_id)<=1024 THEN content_id END,
            CASE WHEN coalesce(length(header),0)<=65536 AND (coalesce(display_name,'')='' OR lower(mime_type)='image/png')
              AND coalesce(length(charset),0)<=128 AND coalesce(length(encoding),0)<=128 THEN 1 ELSE 0 END,
            CASE WHEN length(header)<=65536 THEN header END,
            CASE WHEN length(charset)<=128 THEN charset END, CASE WHEN length(encoding)<=128 THEN encoding END,
            CASE typeof(data_location) WHEN 'integer' THEN data_location ELSE 0 END,
            ((coalesce(length(header),0)>65536) << 1) | (coalesce(length(content_id),0)>1024)
            FROM message_parts WHERE root=? LIMIT 1025", &[root_id])?;
        let mut tree = Vec::new();
        let mut read_root_header = false;
        while q.next()? {
            if tree.len() == MAX_PARTS {
                return Err("The message contains too many MIME parts.".into());
            }
            let mime = q.string(3)?;
            let header_type = unsafe { super::sqlite3_column_type(q.raw, 6) };
            let header = q.bytes(6)?;
            let oversized = number(&q,10); // bit 1: header, bit 0: Content-ID
            if !self.is_mirror() && number(&q, 0) == root_id {
                if let Some(slot) = metadata.as_deref_mut() {
                    // Prefer the original header already in the selected body tree.
                    if header_type != 5 || oversized & 2 != 0 {
                        read_root_header = true;
                        if header_type == 4 && self.has_physical_reader_headers().unwrap_or(false) {
                            slot.recipients = crate::reader_envelope::CompactRecipients::from_header(
                                crate::sync::HeaderBlock::StoredFields(header));
                        }
                    }
                }
            }
            let mut cid = q.string(4)?;
            let mut cid_conflict = oversized != 0;
            let location = number(&q,9);
            let body = classify(&mime, header, q.string(7)?, q.string(8)?, location,
                number(&q,5)==1, &mut cid, &mut cid_conflict).unwrap_or(Body::Skip);
            tree.push(Node {
                id: number(&q, 0),
                parent: number(&q, 1),
                seq: number(&q, 2),
                cid, cid_conflict, stored_children: location == 3,
                body,
            });
        }
        tree.sort_unstable_by_key(|n| (n.parent, n.seq, n.id));
        let selected = tree.iter().find(|n| n.id == root_id).ok_or(UNAVAILABLE)?;
        let mut error = None;
        let mut visit = |node: &Node, require_readable: bool| {
            let Body::Leaf(kind, charset, encoding, location) = &node.body else { return Ok(None); };
            check()?; // Before materializing each still-eligible leaf.
            let bytes = if *location == 2 {
                file_body(&self.1, node.id)
            } else {
                let mut q = self.prepare(
                    c"SELECT data FROM message_parts WHERE id=? AND root=? AND data_location=1
                    AND typeof(data)='blob' AND length(data)<=1048576",
                    &[node.id, root_id],
                )?;
                if q.next()? {
                    Some(q.bytes(0)?.to_vec())
                } else {
                    None
                }
            };
            let Some(bytes) = bytes else { return Ok(None); };
            let mut part = ReaderPart { kind: *kind, require_readable, charset: charset.clone(),
                encoding: encoding.clone(), bytes };
            if tree.len() == 1 && node.id == root_id && node.parent == -1 &&
                *kind != ReaderKind::Html && *location == 1 && !node.cid_conflict {
                if let Some(slot) = metadata.as_deref_mut() {
                    if !self.is_mirror() {
                        slot.forward = self.selected_forward(folder, id, root_id, &mut part);
                    } else if *kind == ReaderKind::Plain {
                        if let Some(known) = self.projected_imap_metadata(folder,id,&part.bytes) {
                            *slot = known;
                            read_root_header = true;
                        } else {
                            slot.forward = self.maildir_forward(folder, id, &part.bytes);
                        }
                    }
                }
            }
            match render(part, Selected::Stored(root_id, node, &tree)) {
                Ok(value) => {
                    if !read_root_header {
                        if let Some(slot) = metadata.as_deref_mut() {
                            slot.recipients = self.selected_recipients(folder, id);
                        }
                    }
                    Ok(Some(value))
                }
                Err(e) => { error = Some(e); Ok(None) }
            }
        };
        for html in [true, false] {
            // Even a malformed stored parent graph cannot visit more parts
            // than this snapshot contains in one pass.
            let mut remaining = tree.len();
            if let Some(done) = try_representation(&tree, selected, 0, Branch::Ordinary, html, &mut remaining, &mut visit)? {
                return Ok(done);
            }
        }
        Err(error.unwrap_or_else(|| UNAVAILABLE.into()))
    }
}

#[cfg(test)]
#[path = "reader_data_tests.rs"]
mod tests;

#[cfg(test)]
#[path="reader_cid_tests.rs"]
mod cid_tests;
