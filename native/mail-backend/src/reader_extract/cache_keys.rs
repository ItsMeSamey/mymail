//! Reader storage identity. Field lengths count raw UTF-16 units, not scalar
//! values. A memory-cache body has no prefix; a stored signature always does.
use alloc::string::String;

#[derive(Clone, Copy)]
pub enum Part<S> {
    Number(i64),
    Label(&'static str),
    Field(S),
    Raw(S),
    Class(i32),
}
use Part::*;

pub fn number(value: i64) -> [u16; 4] {
    [48, 32, 16, 0].map(|shift| ((value >> shift) as u16).to_be())
}

pub fn hex(out: &mut String, digest: &[u8; 32]) {
    const DIGITS: &[u8] = b"0123456789abcdef";
    for &byte in digest {
        out.push(DIGITS[(byte >> 4) as usize] as char);
        out.push(DIGITS[(byte & 15) as usize] as char);
    }
}

/// Each path segment has a separate SHA-256 domain. Prefixes include the
/// separator, even for an empty account, and identify whole purge groups.
pub fn path<S>(account: S, folder: Option<i64>, row: Option<(i64, S)>,
               mut digest: impl FnMut(&[Part<S>]) -> Option<[u8; 32]>) -> Option<String> {
    let mut result = String::with_capacity(if row.is_some() { 194 } else if folder.is_some() { 130 } else { 65 });
    hex(&mut result, &digest(&[Field(account)])?);
    result.push('-');
    if let Some(folder) = folder {
        hex(&mut result, &digest(&[Number(folder)])?);
        result.push('-');
        if let Some((id, uid)) = row {
            hex(&mut result, &digest(&[Number(id), Field(uid)])?);
        }
    } else if row.is_some() { return None; }
    Some(result)
}

pub struct Palette<S> {
    pub zoom: i32, pub fit: bool, pub dark: bool, pub original: bool,
    pub background: i32, pub ink: i32, pub muted: i32, pub link: i32,
    pub quote: S, pub canvas: S,
}

pub fn projected<S>(name: S, format: i32, revision: i64, root: i64, style: Palette<S>, source: S) -> [Part<S>; 16] {
    [Label("reader-projection-rust-v1"), Number(format.into()), Number(revision), Field(name), Number(root),
     Number(style.zoom.into()), Number(style.fit as i64), Number(style.dark as i64), Number(style.original as i64),
     Number(style.background.into()), Number(style.ink.into()), Number(style.muted.into()), Number(style.link.into()),
     Field(style.quote), Field(style.canvas), Field(source)]
}

/// Never collapse a missing prefix into an empty prefix or sort the supplied
/// classes. The caller can release each class handle before obtaining the next.
pub fn canonical<S>(name: S, revision: i64, root: i64, head: S, prefix: Option<S>, count: i32, source_digest: S,
                    mut emit: impl FnMut(Part<S>) -> Option<()>) -> Option<()> {
    for part in [Label("sanitized-reader-sha256-v3"), Number(revision), Field(name), Number(root), Field(head),
                 Number(prefix.is_some() as i64)] {
        emit(part)?;
    }
    if let Some(prefix) = prefix { emit(Field(prefix))?; }
    emit(Number(count.into()))?;
    for i in 0..count { emit(Class(i))?; }
    emit(Field(source_digest))
}
