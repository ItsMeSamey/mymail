//! Version 1 consists of UTF-16 units, with little-word-first u32 lengths and i64 IDs.
//! Text is length-delimited, never decoded, terminated, normalized or used as an account key.
use super::{discover, preview, reconcile, Attributes, Choice, DiscoveryError, Folder, ListRow, Role, SELECTABLE};
use alloc::vec::Vec;
use core::{mem, slice};

#[derive(Clone, Copy)]
enum Error { Input = 1, Memory = 2 }

// Indexed by the wire role, not the host's declaration order.
const ROLES: [Role; 8] = [
    Role::Regular, Role::Inbox, Role::Archive, Role::Drafts,
    Role::Sent, Role::Spam, Role::Trash, Role::Outbox,
];

struct Reader<'a>(&'a [u16]);

impl<'a> Reader<'a> {
    fn take(&mut self, count: usize) -> Result<&'a [u16], Error> {
        let (head, tail) = self.0.split_at_checked(count).ok_or(Error::Input)?;
        self.0 = tail;
        Ok(head)
    }
    fn word(&mut self) -> Result<u16, Error> { Ok(self.take(1)?[0]) }
    fn boolean(&mut self) -> Result<bool, Error> {
        match self.word()? { 0 => Ok(false), 1 => Ok(true), _ => Err(Error::Input) }
    }
    fn count(&mut self) -> Result<usize, Error> {
        let w = self.take(2)?;
        Ok((u32::from(w[0]) | (u32::from(w[1]) << 16)) as usize)
    }
    fn id(&mut self) -> Result<i64, Error> {
        let words = self.take(4)?;
        Ok(words.iter().rev().fold(0, |value, &w| (value << 16) | i64::from(w)))
    }
    fn text(&mut self) -> Result<&'a [u16], Error> {
        let len = self.count()?;
        self.take(len)
    }
    fn role(&mut self) -> Result<Role, Error> {
        ROLES.get(usize::from(self.word()?)).copied().ok_or(Error::Input)
    }
}

fn row_index(index: Option<usize>) -> i32 { index.map_or(-1, |i| i as i32) }

fn process(input: &[u16], output: &mut [i32]) -> Result<(), Error> {
    let mut r = Reader(input);
    let opcode = r.word()?;
    match opcode {
        4 | 12 => {
            let host = r.text()?;
            let subscribed = r.boolean()?;
            let count = r.count()?;
            if count > r.0.len() / 2 { return Err(Error::Input); }
            let mut dictionary = Vec::new();
            dictionary.try_reserve_exact(count).map_err(|_| Error::Memory)?;
            for _ in 0..count {
                let flags = r.count()?;
                let mut attrs = Attributes::default();
                for _ in 0..flags { attrs.add(r.text()?); }
                dictionary.push(attrs);
            }
            // Version 12 projects a full LIST or intersects an LSUB with its
            // preceding LIST. The original role-only packet remains valid.
            let n = if opcode == 12 { r.count()? } else { output.len() };
            if n > r.0.len() / 4 || n > output.len() { return Err(Error::Input); }
            let mut rows = Vec::new();
            rows.try_reserve_exact(n).map_err(|_| Error::Memory)?;
            let mut delimiter = None;
            for i in 0..n {
                let name = r.text()?;
                let attrs = *dictionary.get(r.count()?).ok_or(Error::Input)?;
                if opcode == 12 && r.boolean()? && delimiter.is_none() { delimiter = Some(i); }
                rows.push(ListRow { name, attrs });
            }
            let failure = |error| match error {
                DiscoveryError::WrongSize => Error::Input,
                DiscoveryError::Allocation => Error::Memory,
            };
            if opcode == 4 {
                discover(host, subscribed, &rows, output).map_err(failure)?;
            } else {
                let listed = r.count()?;
                let fallback = r.boolean()?;
                if subscribed != (listed != 0) || (fallback && listed != 1) ||
                    listed > r.0.len() / 2 || output.len().checked_sub(n + 2) !=
                        Some(if subscribed { listed } else { n }) {
                    return Err(Error::Input);
                }
                let (roles, tail) = output.split_at_mut(n);
                let (index, meta) = tail.split_at_mut(tail.len() - 2);
                if subscribed {
                    let mut keys = super::discover_inner(host, true, &rows, roles, None).map_err(failure)?;
                    // No normalization: exact UTF-16 server IDs in LIST order.
                    // INBOX is synthesized by both snapshots, including when
                    // the LSUB server omits INBOX or returns no selectable rows.
                    // Filter the sort permutation already paid for by discovery.
                    keys.retain(|&row| roles[row] >= 0);
                    for (i, keep) in index.iter_mut().enumerate() {
                        let name = r.text()?;
                        *keep = i32::from(i == 0 ||
                            keys.binary_search_by(|&row| rows[row].name.cmp(name)).is_ok());
                    }
                } else {
                    super::discover_inner(host, false, &rows, roles, Some(index)).map_err(failure)?;
                }
                meta[0] = row_index(delimiter);
                meta[1] = i32::from(fallback || rows.is_empty());
            }
        }
        1 | 10 | 13 if output.len() == (match opcode { 1 => 11, 10 => 12, _ => 18 }) => {
            let mut edited = 0u8;
            let mut inbox = None;
            let publish = opcode != 1;
            let pop3 = publish && r.boolean()?;
            if publish {
                edited = u8::from(r.boolean()?);
                if r.boolean()? { inbox = Some(r.id()?); }
            }
            let mut choices = [Choice::default(); 5];
            for (i, choice) in choices.iter_mut().enumerate() {
                if publish && r.boolean()? { edited |= 2 << i; }
                choice.manual = r.boolean()?;
                if r.boolean()? { choice.id = Some(r.id()?); }
                if r.boolean()? { choice.imported = Some(r.text()?); }
            }
            let count = r.count()?;
            if count > r.0.len() / 7 { return Err(Error::Input); }
            let mut rows = Vec::new();
            rows.try_reserve_exact(count).map_err(|_| Error::Memory)?;
            for _ in 0..count {
                rows.push(Folder { id: r.id()?, role: r.role()?, server_id: r.text()? });
            }
            if !r.0.is_empty() { return Err(Error::Input); }
            if publish {
                let plan = super::publication(&rows, choices, edited, pop3, inbox);
                output[..12].copy_from_slice(&plan);
                if opcode == 13 {
                    super::visibility(plan[11], &mut output[12..]);
                }
            } else {
                output[0] = row_index(rows.iter().position(|f| f.role == Role::Inbox));
                for (result, pair) in reconcile(&rows, choices).iter().zip(output[1..].chunks_exact_mut(2)) {
                    pair[0] = row_index(result.row);
                    pair[1] = i32::from(result.manual);
                }
            }
        }
        2 if output.len() == SELECTABLE.len() => {
            let roles = r.take(r.0.len())?;
            if roles.iter().any(|&v| v > Role::Outbox as u16) { return Err(Error::Input); }
            for (slot, kind) in output.iter_mut().zip(SELECTABLE) {
                *slot = row_index(preview(roles, kind));
            }
        }
        5 if r.0.is_empty() && output.len() == 2 * ROLES.len() => {
            for (role, pair) in ROLES.into_iter().zip(output.chunks_exact_mut(2)) {
                pair[0] = role.display_rank(false);
                pair[1] = role.display_rank(true);
            }
        }
        6 if r.0.is_empty() && !output.is_empty() && output.len() % 3 == 0 => {
            let mut badge = crate::account_state::catalog::DrawerBadge::default();
            for row in output.chunks_exact(3) {
                let error = match row[2] {
                    0 => false,
                    1 => true,
                    _ => return Err(Error::Input),
                };
                badge.include(row[0], row[1], error);
            }
            output[..3].copy_from_slice(&[badge.unread, badge.starred, i32::from(badge.has_error)]);
        }
        7 if r.0.is_empty() && output.len() == 128 => {
            use super::{assigned_role, AssignmentView};
            // Seven non-Regular role bits. The host never sends any IDs.
            for (mask, slot) in output.iter_mut().enumerate() {
                let matches = |role: Role| mask & (1 << (role as usize - 1)) != 0;
                let folder = assigned_role(AssignmentView::Folder, matches);
                let title = assigned_role(AssignmentView::MessageTitle, matches);
                *slot = folder as i32 | ((title as i32) << 8);
            }
        }
        8 if r.0.is_empty() => {
            crate::account_state::folder_toggles::apply_frame(output).ok_or(Error::Input)?;
        }
        11 if r.0.is_empty() => {
            super::archive::apply(output).ok_or(Error::Input)?;
        }
        14 if r.0.is_empty() && output.len() == 20 => super::selection_actions(output),
        15 if r.0.is_empty() && output.len() == super::catalog_picker::PLAN_LEN => {
            super::catalog_picker::policy(output);
        }
        9 => {
            let prefix = r.text()?;
            let stored = r.count()?;
            let complete = r.boolean()?;
            if stored > output.len() || output.len() > r.0.len() / 5 { return Err(Error::Input); }
            let mut rows = Vec::new();
            rows.try_reserve_exact(output.len()).map_err(|_| Error::Memory)?;
            for _ in 0..output.len() {
                rows.push(super::refresh::Row { id: r.text()?, label: r.text()?, role: r.role()? });
            }
            if !r.0.is_empty() { return Err(Error::Input); }
            let (old, listed) = rows.split_at(stored);
            super::refresh::plan(prefix, old, listed, complete, output).map_err(|error| match error {
                DiscoveryError::WrongSize => Error::Input,
                DiscoveryError::Allocation => Error::Memory,
            })?;
        }
        _ => return Err(Error::Input),
    }
    if r.0.is_empty() { Ok(()) } else { Err(Error::Input) }
}

/// # Safety
/// Input and output must be non-overlapping, aligned, valid for their declared counts,
/// and exclusively borrowed (output) or readable (input) for this synchronous call.
/// For opcode 6, output contains initialized unread, starred, error triples on entry.
/// For opcode 8, output contains a fully initialized nine-word toggle frame.
/// For opcode 11, output contains [dialog kind, facts/progress, event].
#[no_mangle]
pub unsafe extern "C" fn mail_folder_roles_v1(
    input: *const u16, n: usize, output: *mut i32, m: usize,
) -> i32 {
    if input.is_null() || n > isize::MAX as usize / mem::size_of::<u16>() ||
        m > isize::MAX as usize / mem::size_of::<i32>() || m > i32::MAX as usize ||
        (m != 0 && output.is_null()) { return Error::Input as i32; }
    let input = unsafe { slice::from_raw_parts(input, n) };
    let output = if m == 0 { &mut [] } else { unsafe { slice::from_raw_parts_mut(output, m) } };
    process(input, output).map_or_else(|error| error as i32, |()| 0)
}

#[cfg(test)]
mod tests {
    use super::process;
    use alloc::vec;

    #[test]
    fn archive_setup_rejects_invalid_frames_without_mutating_the_request() {
        for bad in [[4, 0, 0], [2, 16, 0], [3, -1, 1], [3, 0, 8]] {
            let mut frame = bad;
            assert!(process(&[11], &mut frame).is_err());
            assert_eq!(frame, bad);
        }
        let mut frame = [3, 1, 5];
        assert!(process(&[11, 0], &mut frame).is_err());
        assert!(process(&[11], &mut frame[..2]).is_err());
        assert!(process(&[11], &mut frame).is_ok());
        assert_eq!(frame[0], 5);
    }

    #[test]
    fn incomplete_namespace_snapshot_does_not_authorize_removal() {
        // Empty prefix, one stored and one incoming row with different roles.
        let mut packet = vec![9, 0, 0, 1, 0, 1, 1, 0, 65, 0, 0, 0, 1, 0, 65, 0, 0, 2];
        let mut result = [-8, -8];
        for end in 0..packet.len() {
            assert!(process(&packet[..end], &mut result).is_err());
            assert_eq!(result, [-8, -8]);
        }
        assert!(process(&packet, &mut result).is_ok());
        assert_eq!(result, [0, 0]);
        packet[3] = 3;
        assert!(process(&packet, &mut result).is_err());
    }

    #[test]
    fn selection_tables_and_ordered_publication_are_exact_frames() {
        let mut output = [-1; 20];
        assert!(process(&[14], &mut output[..19]).is_err());
        assert!(process(&[14, 0], &mut output).is_err());
        assert_eq!(output, [-1; 20]);
        assert!(process(&[14], &mut output).is_ok());
        // Pair differs / matches, with or without an unresolved import.
        assert_eq!(output[..8], [1, 2, 0, 0, 1, 2, 1, 1]);
        // No import / explicitly empty / imported name. Explicit always wins.
        assert_eq!(output[8..], [0, 3, 1, 4, 0, 0, 0, 0, 2, 2, 2, 2]);

        // Fresh account, five unset choices, inbox and archive.
        let mut packet = vec![13];
        packet.resize(24, 0);
        packet.extend([2, 0, 1, 0, 0, 0, 1, 0, 0, 2, 0, 0, 0, 2, 0, 0]);
        assert!(process(&packet, &mut output[..17]).is_err());
        assert!(process(&packet, &mut output[..18]).is_ok());
        assert_eq!(output[12..18], [-1, 1, 0, 0, 0, 0]);
        packet[0] = 10;
        let mut previous = [0; 12];
        assert!(process(&packet, &mut previous).is_ok());
        assert_eq!(previous[..], output[..12]);
    }

    #[test]
    fn every_visibility_mask_emits_only_the_required_prerequisites_in_order() {
        for mask in 0..64 {
            let mut actions = [99; 6];
            super::super::visibility(mask, &mut actions);
            let mut requested = [-1, 1, 2, 3, 4, 5].into_iter().enumerate()
                .filter_map(|(i, code)| (mask & (1 << i) != 0).then_some(code));
            for actual in actions {
                assert_eq!(actual, requested.next().unwrap_or(0));
            }
        }
    }

    #[test]
    fn listing_slots_keep_first_position_and_winner_metadata() {
        // Host "", LIST, dictionary [[], [\Sent]], three rows A,B,A.
        let mut packet = vec![12, 0, 0, 0, 2, 0, 0, 0, 1, 0, 5, 0];
        packet.extend(r"\Sent".encode_utf16());
        packet.extend([3, 0, 1, 0, 65, 0, 0, 0, 1, 0, 66, 0, 0, 1, 1, 0, 65, 1, 0, 1, 0, 0, 0]);
        let mut output = [0; 8];
        assert!(process(&packet, &mut output).is_ok());
        assert_eq!(output, [0, 0, 4, 2, 1, -1, 1, 0]);
        for end in 0..packet.len() {
            assert!(process(&packet[..end], &mut output).is_err());
        }
        assert!(process(&packet, &mut output[..7]).is_err());
    }

    #[test]
    fn subscriptions_never_admit_a_missing_or_case_folded_folder() {
        // LSUB A, prior slots [INBOX, A, a], all exact UTF-16.
        let mut packet = vec![12, 0, 0, 1, 1, 0, 0, 0, 1, 0, 1, 0, 65, 0, 0, 0,
            3, 0, 0, 5, 0];
        packet.extend("INBOX".encode_utf16());
        packet.extend([1, 0, 65, 1, 0, 97]);
        let mut output = [0; 6];
        assert!(process(&packet, &mut output).is_ok());
        assert_eq!(output, [0, 1, 1, 0, -1, 0]);
        packet[18] = 1;
        assert!(process(&packet, &mut output).is_err());
        let mut fallback = [0; 3];
        let empty = [12, 0, 0, 1, 0, 0, 0, 0, 1, 0, 0, 1, 0, 73];
        assert!(process(&empty, &mut fallback).is_ok());
        assert_eq!(fallback, [1, -1, 1]);
    }

    #[test]
    fn dictionary_batch_checks_indices_and_preserves_length_above_one_word() {
        // Empty host, LIST, one empty attribute set, then a 65536-unit server ID and a set index.
        let mut packet = vec![4, 0, 0, 0, 1, 0, 0, 0, 0, 1];
        packet.resize(packet.len() + 65_536, 0xd800);
        packet.extend([0, 0]);
        let mut result = [-1];
        assert!(process(&packet, &mut result).is_ok());
        assert_eq!(result, [0]);
        let length = packet.len();
        packet[length - 2] = 1;
        assert!(process(&packet, &mut result).is_err());
        assert!(process(&packet[..length - 2], &mut result).is_err());
    }
}
