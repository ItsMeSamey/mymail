//! Provider roles and account choices. All IDs and names belong to one caller-supplied snapshot.
mod wire;

use alloc::vec::Vec;

#[derive(Clone, Copy, Debug, PartialEq, Eq, PartialOrd, Ord)]
#[repr(u16)]
pub enum Role { Regular, Inbox, Archive, Drafts, Sent, Spam, Trash, Outbox }

pub const SELECTABLE: [Role; 5] = [Role::Archive, Role::Drafts, Role::Sent, Role::Spam, Role::Trash];

/// Accept the same case equivalents of ASCII tokens as Java String.equalsIgnoreCase.
/// The Outlook name fallback uses root-locale lowercase, which only folds the Kelvin sign to ASCII.
fn matches(text: &[u16], ascii: &[u8], ignore_case: bool) -> bool {
    text.len() == ascii.len() && text.iter().zip(ascii).all(|(&unit, &expected)| {
        let lower = match unit {
            0x41..=0x5a => unit + 0x20,
            0x212a => b'k' as u16,
            0x130 | 0x131 if ignore_case => b'i' as u16,
            0x17f if ignore_case => b's' as u16,
            other => other,
        };
        lower == u16::from(expected)
    })
}

#[derive(Clone, Copy, Default)]
pub struct Attributes {
    unselectable: bool,
    nonstructural: bool,
    special: Option<Role>,
}

impl Attributes {
    pub fn add(&mut self, flag: &[u16]) {
        const STRUCTURAL: [&[u8]; 6] = [br"\haschildren", br"\hasnochildren", br"\noinferiors",
            br"\marked", br"\unmarked", br"\subscribed"];
        if STRUCTURAL.iter().any(|name| matches(flag, name, false)) { return; }
        self.nonstructural = true;
        if matches(flag, br"\noselect", true) || matches(flag, br"\nonexistent", true) {
            self.unselectable = true;
        }
        let kind = [(br"\archive".as_slice(), Role::Archive), (br"\all", Role::Archive),
            (br"\drafts", Role::Drafts), (br"\sent", Role::Sent), (br"\junk", Role::Spam),
            (br"\trash", Role::Trash)].into_iter().find(|(name, _)| matches(flag, name, true));
        if let Some((_, role)) = kind {
            self.special = Some(self.special.map_or(role, |previous| previous.min(role)));
        }
    }
}

pub struct ListRow<'a> {
    pub name: &'a [u16],
    pub attrs: Attributes,
}

fn outlook_role(name: &[u16]) -> Option<Role> {
    [(b"deleted items".as_slice(), Role::Trash), (b"sent items", Role::Sent),
        (b"junk email", Role::Spam), (b"junk e-mail", Role::Spam), (b"drafts", Role::Drafts),
        (b"archive", Role::Archive)].into_iter().find(|(alias, _)| matches(name, alias, false))
        .map(|(_, role)| role)
}

#[derive(Clone, Copy)]
struct Candidate { row: usize, structural_only: bool }

/// Fill one role per LIST response. -1 omits the row. Emitting the first and winning rows
/// preserves insertion order, display name decoding and delimiter state at the protocol owner.
pub fn discover(host: &[u16], subscribed: bool, rows: &[ListRow<'_>], output: &mut [i32])
    -> Result<(), DiscoveryError>
{
    if output.len() != rows.len() { return Err(DiscoveryError::WrongSize); }
    let outlook = !subscribed && [b"outlook.office365.com".as_slice(), b"imap-mail.outlook.com"]
        .iter().any(|name| matches(host, name, true));
    let mut order = Vec::new();
    order.try_reserve_exact(rows.len()).map_err(|_| DiscoveryError::Allocation)?;
    order.extend(0..rows.len());
    order.sort_unstable_by(|&a, &b| rows[a].name.cmp(rows[b].name).then(a.cmp(&b)));
    let mut declared = [false; 8];
    let mut ambiguous = [false; 8];
    let mut candidates: [Option<Candidate>; 8] = [None; 8];
    output.fill(-1);
    for group in order.chunk_by(|a, b| rows[*a].name == rows[*b].name) {
        let name = rows[group[0]].name;
        if matches(name, b"inbox", true) { continue; }
        let mut selectable = group.iter().copied().filter(|&i| !rows[i].attrs.unselectable);
        let Some(first) = selectable.next() else { continue };
        let mut winner = first;
        for i in selectable {
            if rows[winner].attrs.special.is_some() { break; }
            winner = i;
        }
        let role = rows[winner].attrs.special.unwrap_or(Role::Regular);
        output[first] = Role::Regular as i32;
        output[winner] = role as i32;
        declared[role as usize] = true;
        if outlook && role == Role::Regular {
            if let Some(alias) = outlook_role(name) {
                let index = alias as usize;
                ambiguous[index] |= candidates[index].is_some();
                candidates[index] = Some(Candidate {
                    row: winner, structural_only: group.iter().all(|&i| !rows[i].attrs.nonstructural),
                });
            }
        }
    }
    for role in SELECTABLE {
        let i = role as usize;
        if let Some(candidate) = candidates[i] {
            if !declared[i] && !ambiguous[i] && candidate.structural_only {
                output[candidate.row] = role as i32;
            }
        }
    }
    Ok(())
}

#[derive(Debug)]
pub enum DiscoveryError { WrongSize, Allocation }

pub struct Folder<'a> {
    pub id: i64,
    pub server_id: &'a [u16],
    pub role: Role,
}

#[derive(Clone, Copy, Default)]
pub struct Choice<'a> {
    pub id: Option<i64>,
    pub manual: bool,
    pub imported: Option<&'a [u16]>,
}

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub struct Selected {
    pub row: Option<usize>,
    pub manual: bool,
}

fn first_automatic<T>(rows: &[T], accepts: impl Fn(&T) -> bool) -> Option<usize> {
    rows.iter().position(accepts)
}

pub fn preview(roles: &[u16], kind: Role) -> Option<usize> {
    first_automatic(roles, |role| *role == kind as u16)
}

/// Resolve in persisted field order. A resolved manual import releases the superseded
/// local ID for subsequent fields. An explicit manual None reserves nothing and survives.
pub fn reconcile(rows: &[Folder<'_>], mut choices: [Choice<'_>; 5]) -> [Selected; 5] {
    let mut results = [Selected::default(); 5];
    for (i, kind) in SELECTABLE.into_iter().enumerate() {
        let choice = choices[i];
        let available = |row: &Folder<'_>| !choices.iter().enumerate().any(|(j, other)| {
            i != j && other.manual && (other.id == Some(row.id) || other.imported == Some(row.server_id))
        });
        let imported = choice.imported.and_then(|name| rows.iter().position(|r| r.server_id == name))
            .filter(|&index| choice.manual || available(&rows[index]));
        let current = choice.id.and_then(|id| rows.iter().position(|r| r.id == id));
        let selection = if let Some(row) = imported {
            Selected { row: Some(row), manual: choice.manual }
        } else if choice.manual && (choice.id.is_none() || current.is_some()) {
            // The persisted updater retains an unresolved imported name through this pass.
            results[i] = Selected { row: current, manual: true };
            continue;
        } else {
            Selected { row: first_automatic(rows, |r| r.role == kind && available(r)), manual: false }
        };
        choices[i] = Choice { id: selection.row.map(|n| rows[n].id), manual: selection.manual, imported: None };
        results[i] = selection;
    }
    results
}
