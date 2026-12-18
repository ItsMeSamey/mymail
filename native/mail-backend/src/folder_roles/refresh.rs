//! Reconcile a decoded LIST with one local namespace. The current host
//! once stored both full and relative IDs. Either spelling can own offline
//! mail even when only one spelling addresses the current provider row.
use super::{matches, DiscoveryError, Role};
use alloc::vec::Vec;

pub struct Row<'a> {
    pub id: &'a [u16],
    pub label: &'a [u16],
    pub role: Role,
}

pub const KEEP: i32 = -1;
pub const CREATE_FULL: i32 = -2;
pub const CREATE_RELATIVE: i32 = -3;

fn addressable(id: &[u16], prefix: &[u16]) -> bool {
    id.starts_with(prefix) || matches(id, b"inbox", true)
}

/// Match the existing SQLite display-name transform without allocating
/// intermediate strings. Server IDs must never pass through this transform.
fn stored_label(old: &[u16], new: &[u16]) -> bool {
    old.iter().copied().eq(label_units(new))
}

pub fn label_units(mut new: &[u16]) -> impl Iterator<Item = u16> + '_ {
    core::iter::from_fn(move || loop {
        let (&ch, rest) = new.split_first()?;
        if ch == u16::from(b'[') {
            let skip = [b"[Gmail]/".as_slice(), b"[Google Mail]/"].into_iter()
                .find(|tag| new.iter().copied().take(tag.len()).eq(tag.iter().copied().map(u16::from)));
            if let Some(tag) = skip {
                new = &new[tag.len()..];
                continue;
            }
        }
        new = rest;
        return Some(ch);
    })
}

/// Old slots: 1 deletes that ID; 0 retains it. LIST slots: negative action
/// or the nonnegative index of a uniquely identified local row to update.
/// Return indices only; callers keep ownership of names, roles and IDs.
pub fn plan(prefix: &[u16], old: &[Row<'_>], listed: &[Row<'_>], complete: bool, out: &mut [i32])
    -> Result<(), DiscoveryError>
{
    if old.len().checked_add(listed.len()) != Some(out.len()) || out.len() > i32::MAX as usize {
        return Err(DiscoveryError::WrongSize);
    }
    let (claims, actions) = out.split_at_mut(old.len());
    let mut order = Vec::new();
    order.try_reserve_exact(old.len()).map_err(|_| DiscoveryError::Allocation)?;
    order.extend(0..old.len());
    order.sort_unstable_by(|&a, &b| old[a].id.cmp(old[b].id).then(a.cmp(&b)));
    order.dedup_by(|a, b| old[*a].id == old[*b].id);
    let find = |id: &[u16]| order.binary_search_by(|&i| old[i].id.cmp(id)).ok().map(|pos| order[pos]);

    claims.fill(0);
    for row in listed {
        let mut retain = |id: &[u16]| {
            if let Some(i) = find(id) { claims[i] = (claims[i] + 1).min(2); }
        };
        retain(row.id);
        if !prefix.is_empty() {
            if let Some(relative) = row.id.strip_prefix(prefix) { retain(relative); }
        }
    }

    actions.fill(KEEP);
    for (slot, row) in actions.iter_mut().zip(listed) {
        if !addressable(row.id, prefix) { continue; }
        let full = find(row.id);
        let relative = row.id.strip_prefix(prefix).filter(|id| !addressable(id, prefix));
        let short = relative.and_then(find);
        if full.is_some() && short.is_some() { continue; }
        if let Some(i) = full.or(short) {
            if claims[i] == 1 && (old[i].role != row.role || !stored_label(old[i].label, row.label)) {
                *slot = i as i32;
            }
        } else {
            *slot = if relative.is_some() { CREATE_RELATIVE } else { CREATE_FULL };
        }
    }
    // Only the first copy of a repeated old ID owns an action. No listing
    // at all is not evidence for deleting every offline folder.
    for &i in &order { claims[i] = i32::from(complete && !listed.is_empty() && claims[i] == 0); }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    use alloc::vec;

    fn refresh(prefix: &str, old: &[&str], listed: &[&str]) -> Vec<i32> {
        let names: Vec<Vec<u16>> = old.iter().chain(listed).map(|s| s.encode_utf16().collect()).collect();
        let rows: Vec<_> = names.iter().map(|id| Row { id, label: &[], role: Role::Regular }).collect();
        let mut out = vec![99; rows.len()];
        let (before, after) = rows.split_at(old.len());
        plan(&prefix.encode_utf16().collect::<Vec<_>>(), before, after, true, &mut out).unwrap();
        out
    }

    #[test]
    fn preserves_full_aliases_global_inbox_and_nested_mailboxes() {
        assert_eq!(refresh("旅/", &["旅/A", "A", "Gone"], &["旅/A"]), [0, 0, 1, KEEP]);
        assert_eq!(refresh("旅/", &["旅/A"], &["旅/A", "旅/旅/A", "旅/B"]),
            [0, KEEP, CREATE_FULL, CREATE_RELATIVE]);
        assert_eq!(refresh("旅/", &[], &["INBOX", "旅/INBOX", "旅/ıNBOX", "outside"]),
            [CREATE_FULL, CREATE_FULL, CREATE_FULL, KEEP]);
        assert_eq!(refresh("", &["a", "a", "b"], &["b"]), [1, 0, 0, KEEP]);
        assert_eq!(refresh("", &["a"], &[]), [0]);
    }

    #[test]
    fn skips_unchanged_normalized_names_but_not_role_or_label_changes() {
        let stored: Vec<u16> = "A/B".encode_utf16().collect();
        let name: Vec<u16> = "[Gmail]/A/[Google Mail]/B".encode_utf16().collect();
        let old = [Row { id: &[0xd800], label: &stored, role: Role::Sent }];
        let mut current = [Row { id: &[0xd800], label: &name, role: Role::Sent }];
        let mut out = [0; 2];
        plan(&[], &old, &current, true, &mut out).unwrap();
        assert_eq!(out, [0, KEEP]);
        let fallback = [Row { id: &[73, 78, 66, 79, 88], label: &[], role: Role::Inbox }];
        plan(&[], &old, &fallback, false, &mut out).unwrap();
        assert_eq!(out, [0, CREATE_FULL]);
        current[0].role = Role::Trash;
        plan(&[], &old, &current, true, &mut out).unwrap();
        assert_eq!(out, [0, 0]);
        current[0].role = Role::Sent;
        current[0].label = &[0xdc00];
        plan(&[], &old, &current, true, &mut out).unwrap();
        assert_eq!(out, [0, 0]);
    }
}
