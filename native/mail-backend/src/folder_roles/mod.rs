//! Provider roles and account choices. All IDs and names belong to one caller-supplied snapshot.
mod archive;
mod catalog_picker;
pub mod refresh;
mod wire;

use alloc::vec::Vec;

#[derive(Clone, Copy, Debug, PartialEq, Eq, PartialOrd, Ord)]
#[repr(u16)]
pub enum Role { Regular, Inbox, Archive, Drafts, Sent, Spam, Trash, Outbox }

impl Role {
    /// Primary key for the folder drawer. The host compares names within a
    /// rank using its locale, retaining store order for collation ties.
    pub const fn display_rank(self, top_group: bool) -> i32 {
        let base = match self {
            Self::Inbox => 0,
            Self::Outbox => 2,
            Self::Archive | Self::Drafts | Self::Sent | Self::Spam | Self::Trash => 4,
            Self::Regular => 6,
        };
        base + (!top_group) as i32
    }
}

/// Conflicting assignments are legal. The drawer gives a physical Outbox
/// its stored type before this step; the message-list title checks Inbox first.
pub enum AssignmentView { Folder, MessageTitle }

pub fn assigned_role(view: AssignmentView, matches: impl Fn(Role) -> bool) -> Role {
    use Role::*;
    let priority: &[Role] = match view {
        AssignmentView::Folder => &[Inbox, Sent, Trash, Drafts, Archive, Spam],
        AssignmentView::MessageTitle => &[Inbox, Outbox, Archive, Drafts, Sent, Spam, Trash],
    };
    priority.iter().copied().find(|role| matches(*role)).unwrap_or(Regular)
}

pub const SELECTABLE: [Role; 5] = [Role::Archive, Role::Drafts, Role::Sent, Role::Spam, Role::Trash];

// Ordered prerequisites to publication. -1 enables inbox sync and notifications;
// positive slots only make the selected folder visible. Zero ends the sequence.
fn visibility(mask: i32, out: &mut [i32]) {
    out.fill(0);
    let mut next = 0;
    for slot in 0..=SELECTABLE.len() {
        if mask & (1 << slot) != 0 {
            out[next] = if slot == 0 { -1 } else { slot as i32 };
            next += 1;
        }
    }
}

// Immutable action tables, independent of account lifetime and server identifiers.
fn selection_actions(out: &mut [i32]) {
    let (direct, expand) = out.split_at_mut(8);
    for (facts, action) in direct.iter_mut().enumerate() {
        let selected = facts & 1 != 0;
        let same_pair = facts & 2 != 0;
        let imported = facts & 4 != 0;
        *action = match (selected, same_pair, imported) {
            (_, true, false) => 0, // unchanged
            (true, false, _) => 2, // reveal before publishing
            _ => 1, // clears or consumes an import, no visibility write
        };
    }
    for (facts, action) in expand.iter_mut().enumerate() {
        let selected = facts & 1 != 0;
        let first_sync = facts & 2 != 0;
        *action = match facts >> 2 {
            1 => 0, // explicit empty import, never fall back to inbox
            2 => 2, // resolve even if the local selection is still present
            _ => i32::from(selected) * 3 + i32::from(first_sync),
            // 0/1: clear/inbox; 3/4: keep if present, else clear/inbox.
        };
    }
}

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
    discover_inner(host, subscribed, rows, output, None).map(drop)
}

/// A LIST winner retains the insertion position of the first selectable
/// occurrence. Its own delimiter and role come from the winning row.
fn discover_inner(host: &[u16], subscribed: bool, rows: &[ListRow<'_>], output: &mut [i32],
    mut winners: Option<&mut [i32]>) -> Result<Vec<usize>, DiscoveryError>
{
    if output.len() != rows.len() { return Err(DiscoveryError::WrongSize); }
    if let Some(indices) = &mut winners {
        if indices.len() != rows.len() { return Err(DiscoveryError::WrongSize); }
        indices.fill(-1);
    }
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
        if let Some(indices) = &mut winners { indices[first] = winner as i32; }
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
    Ok(order)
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
pub fn reconcile(rows: &[Folder<'_>], choices: [Choice<'_>; 5]) -> [Selected; 5] {
    resolve(rows, choices, 0)
}

fn resolve(rows: &[Folder<'_>], mut choices: [Choice<'_>; 5], edited: u8) -> [Selected; 5] {
    // A concurrent manual import is not consumed by this pass. Reserve both
    // identities even after a speculative resolution releases its old ID.
    let pending = choices;
    let reserved = |row: &Folder<'_>| edited != 0 && pending.iter().enumerate().any(|(i, choice)| {
        edited & (1 << i) != 0 && choice.manual && choice.id.is_some() && choice.imported.is_some()
            && (choice.id == Some(row.id) || choice.imported == Some(row.server_id))
    });
    let mut results = [Selected::default(); 5];
    for (i, kind) in SELECTABLE.into_iter().enumerate() {
        let choice = choices[i];
        let available = |row: &Folder<'_>| !reserved(row) && !choices.iter().enumerate().any(|(j, other)| {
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

/// Return a single optimistic catalog update. Bits 0..5 of edited mark
/// choices that changed after discovery began (Inbox then SELECTABLE).
/// Slots 0..5 are row indices, -1 clear, -2 leave untouched, -3 drop only
/// the imported name. Slots 6..10 are manual bits; slot 11 requests visibility.
pub fn publication(
    rows: &[Folder<'_>], choices: [Choice<'_>; 5], edited: u8, pop3: bool, inbox: Option<i64>,
) -> [i32; 12] {
    let mut out = [0; 12];
    out[..6].fill(-2);
    if edited & 1 == 0 {
        let next = rows.iter().position(|row| row.role == Role::Inbox);
        if next.map(|n| rows[n].id) != inbox {
            out[0] = next.map_or(-1, |n| n as i32);
            if next.is_some() { out[11] |= 1; }
        }
    }
    let resolved = if pop3 { [Selected::default(); 5] } else {
        resolve(rows, choices, edited >> 1)
    };
    for (i, selected) in resolved.into_iter().enumerate() {
        let slot = i + 1;
        if edited & (1 << slot) != 0 { continue; }
        let old = choices[i];
        if pop3 {
            if old.imported.is_some() { out[slot] = -3; }
            continue;
        }
        let changed = old.id != selected.row.map(|n| rows[n].id) || old.manual != selected.manual;
        if changed || old.imported.is_some() {
            out[slot] = selected.row.map_or(-1, |n| n as i32);
            out[6+i] = i32::from(selected.manual);
            if changed && selected.row.is_some() { out[11] |= 1 << slot; }
        }
    }
    out
}
