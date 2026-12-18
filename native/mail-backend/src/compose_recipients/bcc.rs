//! Exact mailbox classes only. The host supplies dense equality IDs, never
//! hashes or display names. A complemented offer is unsupported by that host.
//! The prefix contains current tokens, then either removed defaults (automatic)
//! or currently account-owned tokens (explicit). Return the stable admission
//! mask in the offer slots; for explicit input also flag owners to relinquish.
pub fn project(rows: &mut [i32], current: usize, tracked: usize, automatic: bool) -> Option<usize> {
    let start = current.checked_add(tracked)?;
    if start > rows.len() { return None; }
    let mut state = alloc::vec![0u8; rows.len()];
    let (prefix, offered) = rows.split_at_mut(start);
    let (existing, prior) = prefix.split_at_mut(current);
    for &key in existing.iter() { *state.get_mut(key as usize)? = 1; }
    if automatic {
        for &key in prior.iter() { *state.get_mut(key as usize)? = 1; }
    }
    let mut count = 0;
    for slot in offered {
        let valid = *slot >= 0;
        let key = if valid { *slot } else { !*slot };
        let seen = state.get_mut(key as usize)?;
        let add = valid && *seen & 1 == 0;
        if add { *seen |= 1; count += 1; }
        *seen |= 2; // Explicit origin overrides ownership even for a duplicate.
        *slot = add as i32;
    }
    if !automatic {
        for slot in prior { *slot = ((*state.get(*slot as usize)? & 2) != 0) as i32; }
    }
    Some(count)
}

#[cfg(any(feature = "compose-launch", test))]
pub(crate) enum Input<'a> {
    Defaults(&'a [super::RecipientEntry]),
    Explicit(alloc::vec::Vec<super::RecipientEntry>),
}

#[cfg(any(feature = "compose-launch", test))]
impl super::RecipientEdit {
    pub(crate) fn admit_bcc(&mut self, owners: &mut alloc::vec::Vec<alloc::string::String>,
        removed: &[alloc::string::String], source: Input<'_>) -> bool
    {
        use alloc::{collections::BTreeMap, vec::Vec};
        let (automatic, tracked, entries) = match &source {
            Input::Defaults(entries) => (true, removed, *entries),
            Input::Explicit(entries) => (false, owners.as_slice(), entries.as_slice()),
        };
        let start = self.tokens.len() + tracked.len();
        let Some(total) = start.checked_add(entries.len()).filter(|&n| n <= i32::MAX as usize) else { return false; };
        let mut rows = Vec::with_capacity(total);
        {
            let mut classes = BTreeMap::new();
            for value in self.tokens.iter().map(|entry| &entry.address)
                .chain(tracked).chain(entries.iter().map(|entry| &entry.address))
            {
                let next = classes.len() as i32;
                let key = *classes.entry(value.as_str()).or_insert(next);
                rows.push(if rows.len() >= start && !value.is_ascii() { !key } else { key });
            }
        }
        let Some(added) = project(&mut rows, self.tokens.len(), tracked.len(), automatic) else { return false; };
        let selected = &rows[start..];
        match source {
            Input::Defaults(defaults) => {
                for (entry, &add) in defaults.iter().zip(selected) {
                    if add != 0 {
                        owners.push(entry.address.clone());
                        self.tokens.push(entry.clone());
                    }
                }
            }
            Input::Explicit(explicit) => {
                let mut retire = rows[self.tokens.len()..start].iter();
                owners.retain(|_| retire.next() != Some(&1));
                self.tokens.extend(explicit.into_iter().zip(selected).filter_map(|(entry, &add)| (add != 0).then_some(entry)));
            }
        }
        added != 0
    }

    pub(crate) fn retire_defaults(&mut self, owners: alloc::vec::Vec<alloc::string::String>) {
        if owners.is_empty() { return; }
        let retired: alloc::collections::BTreeSet<_> = owners.into_iter().collect();
        self.tokens.retain(|item| !retired.contains(&item.address));
    }
}

#[test]
fn membership_and_ownership_are_independent() {
    let mut defaults = [0, 1, 0, 1, 2, 2, !3, 4];
    assert_eq!(project(&mut defaults, 1, 1, true), Some(2));
    assert_eq!(&defaults[2..], &[0, 0, 1, 0, 0, 1]);
    let mut explicit = [0, 1, 0, 0, 1, 2, 0, !2, 3, 3];
    assert_eq!(project(&mut explicit, 2, 4, false), Some(1));
    assert_eq!(&explicit[2..], &[1, 1, 0, 1, 0, 0, 1, 0]);
    assert_eq!(project(&mut [3], 0, 0, true), None);
    assert_eq!(project(&mut [], 0, 0, true), Some(0));
}

#[test]
fn defaults_do_not_reclaim_explicit_mailboxes_or_removed_names() {
    use super::{RecipientEdit, RecipientEntry};
    use alloc::{string::String, vec, vec::Vec};
    let address = |raw: &str| RecipientEntry { address: String::from(raw), name: None };
    let mut edit = RecipientEdit::default();
    let mut owners = Vec::new();
    let defaults = [address("a"), address("A"), address("a"), address(""), address("é"), address("b")];
    assert!(edit.admit_bcc(&mut owners, &[String::from("b")], Input::Defaults(&defaults)));
    assert_eq!(owners, vec![String::from("a"), String::from("A"), String::new()]);
    let mut explicit = address("a");
    explicit.name = Some(String::from("Other"));
    assert!(!edit.admit_bcc(&mut owners, &[], Input::Explicit(vec![explicit])));
    edit.retire_defaults(owners);
    assert!(edit.tokens() == &[address("a")]);
}
