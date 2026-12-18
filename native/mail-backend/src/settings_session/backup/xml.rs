//! Historical k9settings grammar. The host owns XML cursor mechanics and
//! values, including credentials. This module publishes only static names
//! and decisions, and accepts anonymous identity-row metadata.
use alloc::{string::String, vec::Vec};
use core::fmt::Write;
use super::{catalog, Rule};

pub mod reader;

const FRAMING: &[(&str, &str)] = &[
    ("ROOT", "k9settings"), ("VERSION", "version"), ("FORMAT", "format"),
    ("GLOBAL", "global"), ("SETTINGS", "settings"), ("ACCOUNTS", "accounts"),
    ("ACCOUNT", "account"), ("UUID", "uuid"), ("INCOMING", "incoming-server"),
    ("OUTGOING", "outgoing-server"), ("TYPE", "type"), ("HOST", "host"),
    ("PORT", "port"), ("SECURITY", "connection-security"), ("AUTH", "authentication-type"),
    ("USERNAME", "username"), ("ALIAS", "client-cert-alias"), ("PASSWORD", "password"),
    ("EXTRA", "extra"), ("IDENTITIES", "identities"), ("IDENTITY", "identity"),
    ("FOLDERS", "folders"), ("FOLDER", "folder"), ("VALUE", "value"),
    ("KEY", "key"), ("NAME", "name"), ("EMAIL", "email"), ("DESCRIPTION", "description"),
    ("AVATAR", "avatar-image"),
];

const FILE: &[(&str, &str)] = &[
    ("format", "1"), ("minContent", "1"), ("extension", "k9s"),
    ("middle", "settings_export"), ("date", "yyyy-MM-dd"),
];

// First means first *non-null result*, not first occurrence. A global
// container with no values is null; an empty accounts collection is not.
// Account duplicates are decided only after the complete child was read.
// A single XML event supplies text; do not deep-read nested elements.
const VALUES: &str = "ENTRY:VALUE";
const SERVER: &str = "TEXT:HOST TEXT:PORT TEXT:SECURITY TEXT:AUTH TEXT:USERNAME TEXT:ALIAS TEXT:PASSWORD LAST:EXTRA";
const GRAMMAR: &[(&str, &str)] = &[
    ("ROOT", "FIRST:GLOBAL FIRST:ACCOUNTS"),
    ("GLOBAL", VALUES), ("SETTINGS", VALUES), ("EXTRA", VALUES), ("FOLDER", VALUES),
    ("ACCOUNTS", "UNIQUE:ACCOUNT"),
    ("ACCOUNT", "TEXT:NAME LAST:INCOMING LAST:OUTGOING LAST:SETTINGS TEXT:AVATAR LAST:IDENTITIES LAST:FOLDERS"),
    ("INCOMING", SERVER), ("OUTGOING", SERVER),
    ("IDENTITIES", "APPEND:IDENTITY"),
    ("IDENTITY", "TEXT:NAME TEXT:EMAIL TEXT:DESCRIPTION LAST:SETTINGS"),
    ("FOLDERS", "APPEND:FOLDER"),
];

pub fn table(which: i32) -> Option<String> {
    let mut data = String::new();
    data.try_reserve(1024).ok()?;
    match which {
        40..=42 => {
            let entries = match which { 40 => FRAMING, 41 => FILE, _ => GRAMMAR };
            for &(role, value) in entries { writeln!(data, "{role}\t{value}").ok()?; }
        }
        43 => {
            // Index zero is the discovery key, not an identity preference.
            data.push_str("email\t0\n");
            for (i, &(key, versions)) in catalog(3)?.iter().enumerate() {
                if versions.last()?.1 != Rule::Removed { writeln!(data, "{key}\t{}", i + 1).ok()?; }
            }
        }
        _ => return None,
    }
    Some(data)
}

/// Triples: parsed signed identity number, schema role, flags (bit 0:
/// canonical decimal spelling, bit 1: no trailing components). Output pairs
/// are (-1, identity) followed by (source row, role) for the selected fields.
/// Stable source order within one identity is part of the wire contract.
pub fn identity_order(rows: &[i32]) -> Option<Vec<i32>> {
    if !rows.len().is_multiple_of(3) { return None; }
    let schema = catalog(3)?;
    let mut indexes = Vec::new();
    indexes.try_reserve_exact(rows.len() / 3).ok()?;
    for (i, row) in rows.chunks_exact(3).enumerate() {
        let id = row[0];
        let role = row[1];
        let flags = row[2];
        if !(0..=3).contains(&flags) { return None; }
        if role == 0 {
            // email.+01 discovers 1, but email.1.more does not.
            if flags & 2 != 0 { indexes.push((id, -1, 0)); }
        } else {
            let index = usize::try_from(role).ok()?.checked_sub(1)?;
            if schema.get(index)?.1.last()?.1 == Rule::Removed { return None; }
            // Old split consulted exactly components 0, 1 and 2. A trailing
            // component is allowed, but signature.01 is not signature.1.
            if flags & 1 != 0 { indexes.push((id, i32::try_from(i).ok()?, role)); }
        }
    }
    indexes.sort_unstable();
    let mut out = Vec::new();
    out.try_reserve_exact(indexes.len().checked_mul(2)?).ok()?;
    let mut selected = None;
    for (id, index, role) in indexes {
        if index < 0 {
            if selected != Some(id) { out.extend_from_slice(&[-1, id]); }
            selected = Some(id);
        } else if selected == Some(id) {
            out.extend_from_slice(&[index, role]);
        }
    }
    Some(out)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn grammar_only_accepts_registered_tags_and_scoped_operations() {
        for &(parent, edges) in GRAMMAR {
            assert!(FRAMING.iter().any(|entry| entry.0 == parent));
            for edge in edges.split_ascii_whitespace() {
                let (op, child) = edge.split_once(':').unwrap();
                assert!(FRAMING.iter().any(|entry| entry.0 == child));
                assert!(matches!(op, "APPEND" | "TEXT" | "FIRST" | "LAST" | "ENTRY" | "UNIQUE"));
                if !matches!(op, "ENTRY" | "TEXT") {
                    assert!(GRAMMAR.iter().any(|entry| entry.0 == child));
                }
            }
        }
        assert!(table(42).unwrap().contains("ROOT\tFIRST:GLOBAL FIRST:ACCOUNTS\n"));
        assert_eq!(table(43).unwrap(), "email\t0\nsignature\t1\nsignatureUse\t2\nsignatureIsHtml\t3\nreplyTo\t4\n");
    }

    #[test]
    fn canonical_roles_are_stable_without_collapsing_duplicate_source_fields() {
        let rows = [
            2, 1, 3, // signature.2
            2, 1, 1, // signature.2.extra
            2, 2, 2, // signatureUse.02 (ignored)
            2, 0, 2, // email.+02
            2, 0, 3, // email.2
            -1, 0, 3,
            -1, 4, 3,
            3, 1, 3, // no matching discovery key
            3, 0, 1, // email.3.extra is not a discovery key
        ];
        let result = identity_order(&rows).unwrap();
        assert_eq!(&result[..], &[-1, -1, 6, 4, -1, 2, 0, 1, 1, 1]);
        assert!(identity_order(&[1, 1, 3]).unwrap().is_empty());
        for malformed in [&[1, 2][..], &[0, 0, 4], &[0, 5, 3], &[0, -1, 1]] {
            assert!(identity_order(malformed).is_none());
        }
        let extremes = [i32::MAX, 0, 2, i32::MIN, 0, 3, 0, 0, 2];
        assert_eq!(&identity_order(&extremes).unwrap()[..], &[-1, i32::MIN, -1, 0, -1, i32::MAX]);
    }
}
