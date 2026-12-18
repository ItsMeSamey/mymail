//! Effect order for the managed offline cache. The host opens and settles
//! the two existing writers separately. No filesystem authority, cursors,
//! mailbox/account identifiers, paths or durable tokens enter this program.

#[derive(Clone, Copy)]
#[repr(u8)]
enum Node {
    Denied,
    DetachedInline,
    DetachedDisk,
    Retired,
    Before,
    CheckOwner,
    After,
    Medium,
    Start,
    Record,
    Detach,
    Offline,
    ReadFlags,
    Unindex,
    UpdateFlags,
    Complete,
    ReadReceipt,
    ObserveFile,
    Unlink,
    ForgetRetired,
    ForgetNotRetired,
}

#[derive(Clone, Copy)]
#[repr(u8)]
enum Effect {
    Allow = 0,
    CheckOwner = 1,
    OnDisk = 2,
    Start = 3,
    Record = 4,
    Detach = 5,
    Offline = 6,
    ReadFlags = 7,
    Unindex = 8,
    UpdateFlags = 9,
    ReadReceipt = 10,
    ObserveFile = 11,
    Unlink = 12,
    ForgetReceipt = 13,
}

const FIRST: usize = Node::Before as usize;
const ROWS: usize = Node::ForgetNotRetired as usize - FIRST + 1;
const STRIDE: usize = 9;
type Step = [u8; STRIDE];

const fn choices(effect: Effect, next: [Node; 8]) -> Step {
    let mut row = [effect as u8; STRIDE];
    let mut i = 0;
    while i < next.len() {
        row[i + 1] = next[i] as u8;
        i += 1;
    }
    row
}

const fn pair(effect: Effect, no: Node, yes: Node) -> Step {
    use Node::Denied;
    choices(effect, [no, yes, Denied, Denied, Denied, Denied, Denied, Denied])
}

const fn required(effect: Effect, next: Node) -> Step {
    pair(effect, Node::Denied, next)
}

const fn steps() -> [Step; ROWS] {
    use Node::*;
    [
        required(Effect::Allow, CheckOwner),
        required(Effect::CheckOwner, After),
        required(Effect::Allow, Medium),
        pair(Effect::OnDisk, Detach, Start),
        required(Effect::Start, Record),
        required(Effect::Record, Detach),
        required(Effect::Detach, Offline),
        pair(Effect::Offline, Complete, ReadFlags),
        required(Effect::ReadFlags, Unindex),
        required(Effect::Unindex, UpdateFlags),
        required(Effect::UpdateFlags, Complete),
        pair(Effect::OnDisk, DetachedInline, DetachedDisk),
        required(Effect::ReadReceipt, ObserveFile),
        // Bit 0: path still exists. Bit 1: a live row still owns it.
        // Bit 2: the currently observed identity matches the receipt.
        // Only an existing, matching, *unowned* path may be unlinked.
        choices(Effect::ObserveFile, [
            ForgetRetired, ForgetNotRetired, ForgetNotRetired, ForgetNotRetired,
            Denied, Unlink, Denied, ForgetNotRetired,
        ]),
        required(Effect::Unlink, ForgetRetired),
        required(Effect::ForgetReceipt, Retired),
        required(Effect::ForgetReceipt, Denied),
    ]
}

const fn program() -> [u8; 2 + ROWS * STRIDE] {
    let rows = steps();
    let mut out = [0; 2 + ROWS * STRIDE];
    out[0] = Node::Before as u8;
    out[1] = Node::ReadReceipt as u8;
    let mut i = 0;
    while i < ROWS {
        let mut j = 0;
        while j < STRIDE {
            out[2 + i * STRIDE + j] = rows[i][j];
            j += 1;
        }
        i += 1;
    }
    out
}

/// Slots 0/1 are separate logical/physical entry points. For each following
/// row, one effect byte is followed by its eight fact-indexed successors.
/// V1 canonical bytes SHA-256: 224502fa9719c4abf75b3c5b868fa080d4a10aec1dd93322d9f59feb910c6142
pub const PROGRAM: [u8; 2 + ROWS * STRIDE] = program();

#[cfg(test)]
mod tests {
    use super::*;

    fn trace(entry: usize, witnesses: &[u8], effects: &[Effect], end: Node) {
        let mut node = usize::from(PROGRAM[entry]);
        assert_eq!(witnesses.len(), effects.len());
        for (&facts, &effect) in witnesses.iter().zip(effects) {
            assert!(node >= FIRST);
            let op = 2 + (node - FIRST) * STRIDE;
            assert_eq!(PROGRAM[op], effect as u8);
            node = usize::from(PROGRAM[op + 1 + usize::from(facts)]);
        }
        assert_eq!(node, end as usize);
    }

    #[test]
    fn v1_has_only_forward_edges_and_known_effects() {
        assert_eq!(PROGRAM.len(), 155);
        for (i, row) in PROGRAM[2..].chunks_exact(STRIDE).enumerate() {
            assert!(row[0] <= Effect::ForgetReceipt as u8);
            for &target in &row[1..] {
                let target = usize::from(target);
                assert!(target < FIRST || (FIRST + i < target && target < FIRST + ROWS));
            }
        }
    }

    #[test]
    fn logical_disk_journals_before_detach_and_leaves_cleanup_to_another_writer() {
        use Effect::*;
        trace(0, &[1, 1, 1, 1, 1, 1, 1, 0, 1],
            &[Allow, CheckOwner, Allow, OnDisk, Start, Record, Detach, Offline, OnDisk],
            Node::DetachedDisk);
    }

    #[test]
    fn inline_body_removes_index_before_publishing_flags_without_a_disk_receipt() {
        use Effect::*;
        trace(0, &[1, 1, 1, 0, 1, 1, 1, 1, 1, 0],
            &[Allow, CheckOwner, Allow, OnDisk, Detach, Offline,
                ReadFlags, Unindex, UpdateFlags, OnDisk], Node::DetachedInline);
        trace(0, &[1, 1, 0], &[Allow, CheckOwner, Allow], Node::Denied);
        trace(0, &[1, 0], &[Allow, CheckOwner], Node::Denied);
    }

    #[test]
    fn physical_retirement_requires_an_exact_unowned_file_and_never_forgets_a_failed_unlink() {
        use Effect::*;
        trace(1, &[0], &[ReadReceipt], Node::Denied);
        trace(1, &[1, 0, 1], &[ReadReceipt, ObserveFile, ForgetReceipt], Node::Retired);
        for facts in [1, 2, 3, 7] {
            trace(1, &[1, facts, 1], &[ReadReceipt, ObserveFile, ForgetReceipt], Node::Denied);
        }
        for facts in [4, 6] {
            trace(1, &[1, facts], &[ReadReceipt, ObserveFile], Node::Denied);
        }
        trace(1, &[1, 5, 0], &[ReadReceipt, ObserveFile, Unlink], Node::Denied);
        trace(1, &[1, 5, 1, 1], &[ReadReceipt, ObserveFile, Unlink, ForgetReceipt], Node::Retired);
    }
}
