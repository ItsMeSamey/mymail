//! Resolve the displayed body in the selected folder's offline MIME tree.
use super::{sqlite3_column_int64, Result, Statement, Store};
use std::{fs, io::Read, path::Path};

const MAX_WIRE: usize = 1 << 20;
const MAX_PARTS: usize = 1024;
const UNAVAILABLE: &str = "No supported offline message body is available.";

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub(crate) enum ReaderKind {
    Html,
    Plain,
}

#[derive(Debug)]
pub(crate) struct ReaderPart {
    pub kind: ReaderKind,
    pub charset: String,
    pub encoding: String,
    pub bytes: Vec<u8>,
}

enum Body {
    Skip,
    First, // multipart/mixed and multipart/signed: don't substitute a later attachment
    Related(String),
    Alternative,
    Leaf(ReaderKind, String, String, i64),
}
struct Node {
    id: i64,
    parent: i64,
    seq: i64,
    cid: String,
    body: Body,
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
) -> Option<Body> {
    let mut start = String::new();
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
        let ct = name.eq_ignore_ascii_case(b"Content-Type");
        if !ct && !name.eq_ignore_ascii_case(b"Content-Disposition") {
            continue;
        }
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
        for field in fields {
            let field = field.trim();
            if field.is_empty() {
                continue;
            }
            let (key, val) = field.split_once('=')?;
            let key = key.trim();
            let base = key.split('*').next()?;
            if base.eq_ignore_ascii_case("name") || base.eq_ignore_ascii_case("filename") {
                return None;
            }
            if !ct {
                continue;
            }
            let val = val.trim();
            let val = if val.starts_with('"') {
                val.strip_prefix('"')?.strip_suffix('"')?
            } else {
                val
            };
            if base.eq_ignore_ascii_case("charset") {
                if base != key || val.is_empty() || val.len() > 128 {
                    return None;
                }
                declared_charset = Some(if let Some(previous) = declared_charset.take() {
                    let previous = previous.to_lowercase();
                    if previous != val.to_lowercase() { return None; }
                    previous
                } else {
                    val.to_owned()
                });
            } else if base.eq_ignore_ascii_case("start") {
                if base != key || val.is_empty() || val.len() > 1024 {
                    return None;
                }
                start = normalized_id(val).to_owned();
            }
        }
    }
    Some(match mime {
        "multipart/mixed" | "multipart/signed" => Body::First,
        "multipart/alternative" => Body::Alternative,
        "multipart/related" => Body::Related(start),
        "text/html" | "text/plain" if matches!(location, 1 | 2) => Body::Leaf(
            if mime == "text/html" {
                ReaderKind::Html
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

fn candidates<'a>(
    tree: &'a [Node],
    node: &'a Node,
    depth: usize,
    result: &mut [Option<&'a Node>; 2],
) {
    if depth > 32 {
        return;
    }
    let range = || {
        let begin = tree.partition_point(|n| n.parent < node.id);
        let end = tree.partition_point(|n| n.parent <= node.id);
        &tree[begin..end]
    };
    match &node.body {
        Body::Leaf(kind, ..) => {
            result[usize::from(*kind == ReaderKind::Plain)].get_or_insert(node);
        }
        Body::Alternative => {
            // RFC 2046 alternatives are ordered from least to most preferred.
            for child in range().iter().rev() {
                candidates(tree, child, depth + 1, result);
                if result.iter().all(Option::is_some) {
                    break;
                }
            }
        }
        Body::First | Body::Related(_) => {
            let children = range();
            let chosen = match &node.body {
                Body::Related(start) if !start.is_empty() => {
                    children.iter().find(|n| normalized_id(&n.cid) == start)
                }
                _ => children.first(),
            };
            if let Some(child) = chosen {
                candidates(tree, child, depth + 1, result);
            }
        }
        Body::Skip => {}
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
        mut render: impl FnMut(ReaderPart) -> Result<T>,
    ) -> Result<T> {
        // Keep this row live to pin the snapshot across part lookup and BLOB access.
        let mut root = self.prepare(c"SELECT p.id FROM messages m JOIN message_parts p ON p.id=m.message_part_id
            JOIN folders f ON f.id=m.folder_id AND f.visible=1
            WHERE m.id=? AND m.folder_id=? AND m.deleted=0 AND m.empty=0 AND m.encryption_type IS NULL
            AND p.parent=-1 AND p.root=p.id", &[id,folder])?;
        if !root.next()? {
            return Err(UNAVAILABLE.into());
        }
        let root_id = number(&root, 0);
        let mut q = self.prepare(c"SELECT id,parent,seq,
            CASE WHEN length(mime_type)<=127 THEN lower(mime_type) END,
            CASE WHEN length(content_id)<=1024 THEN content_id END,
            CASE WHEN coalesce(length(header),0)<=65536 AND coalesce(display_name,'')=''
              AND coalesce(length(charset),0)<=128 AND coalesce(length(encoding),0)<=128 THEN 1 ELSE 0 END,
            CASE WHEN length(header)<=65536 THEN header END,
            CASE WHEN length(charset)<=128 THEN charset END, CASE WHEN length(encoding)<=128 THEN encoding END,data_location
            FROM message_parts WHERE root=? LIMIT 1025", &[root_id])?;
        let mut tree = Vec::new();
        while q.next()? {
            if tree.len() == MAX_PARTS {
                return Err("The message contains too many MIME parts.".into());
            }
            let body = if number(&q, 5) == 1 {
                classify(
                    &q.string(3)?,
                    q.bytes(6)?,
                    q.string(7)?,
                    q.string(8)?,
                    number(&q, 9),
                )
                .unwrap_or(Body::Skip)
            } else {
                Body::Skip
            };
            tree.push(Node {
                id: number(&q, 0),
                parent: number(&q, 1),
                seq: number(&q, 2),
                cid: q.string(4)?,
                body,
            });
        }
        tree.sort_unstable_by_key(|n| (n.parent, n.seq, n.id));
        let mut choices = [None, None];
        if let Some(n) = tree.iter().find(|n| n.id == root_id) {
            candidates(&tree, n, 0, &mut choices);
        }
        let mut error = None;
        for node in choices.into_iter().flatten() {
            let Body::Leaf(kind, charset, encoding, location) = &node.body else {
                continue;
            };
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
            let Some(bytes) = bytes else { continue };
            match render(ReaderPart {
                kind: *kind,
                charset: charset.clone(),
                encoding: encoding.clone(),
                bytes,
            }) {
                Ok(value) => return Ok(value),
                Err(e) => error = Some(e),
            }
        }
        Err(error.unwrap_or_else(|| UNAVAILABLE.into()))
    }
}

#[cfg(test)]
#[path = "reader_data_tests.rs"]
mod tests;
