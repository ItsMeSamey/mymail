//! Commands from an admitted reader. The platform probes the *row* only
//! after admission by folder and account; the result never survives the tap.
use crate::message_capability::RefileAction;

// Subject command groups: no affordance, eligible Reply choices, Forward.
// Low four bits are the ordered command mask; bit 4 requires the native menu
// instead of invoking the sole eligible command directly.
const fn header_popup(group: usize, reply: u8) -> u8 {
    let choices = match group {
        1 => reply & 3,
        2 => 12,
        _ => 0,
    };
    choices | if choices.count_ones() > 1 { 16 } else { 0 }
}

const fn header_popups() -> [u8; 12] {
    let mut plan = [0; 12];
    let mut i = 0;
    while i < plan.len() {
        plan[i] = header_popup(i / 4, (i % 4) as u8);
        i += 1;
    }
    plan
}

pub static HEADER_POPUPS: [u8; 12] = header_popups();

#[repr(i32)]
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum Command {
    Ignore, Reply, DirectReply, ReplyAll, Forward, ForwardAttachment, Edit,
    Move, Copy, Archive, Spam, ToggleRead, ToggleStar,
    ReplySheet, CheckMove, CheckCopy, Unsynced, ConfirmSpam, Read, Unread, Star, Unstar,
}

// A picker reply and a confirmed Spam both come back after the original tap.
// The host must revalidate the exact reader and envelope before using this
// plan, then perform the required live capability probes before any effect.
const fn refile_reply(input: usize, bound: bool) -> u8 {
    const BOUND_MASK: u8 = 1;
    const RESTORED_ACCOUNT: u8 = 2;
    const CONFIGURED_SPAM: u8 = 3;
    const COPY: u8 = 4;
    const REMEMBER_DESTINATION: u8 = 8;
    let probe = if bound { BOUND_MASK } else { RESTORED_ACCOUNT };
    match input {
        x if x == Command::Move as usize =>
            probe | REMEMBER_DESTINATION | ((RefileAction::Move as u8) << 4),
        x if x == Command::Copy as usize =>
            probe | COPY | REMEMBER_DESTINATION | ((RefileAction::Copy as u8) << 4),
        x if x == Command::Spam as usize => CONFIGURED_SPAM,
        _ => 0,
    }
}

const fn refile_replies() -> [u8; 22] {
    let mut plan = [0; 22];
    let mut i = 0;
    while i < plan.len() {
        plan[i] = refile_reply(i / 2, i & 1 != 0);
        i += 1;
    }
    plan
}

pub static REFILE_REPLIES: [u8; 22] = refile_replies();

/// The contextual fact is reply-all availability, the current mark or the
/// spam confirmation preference. A negative row probe means not checked yet.
pub fn route(input: i32, mask: i32, outbox: bool, fact: bool, probe: i32) -> Command {
    use Command::*;
    const REQUESTS: [Command; 13] = [Ignore, Reply, DirectReply, ReplyAll, Forward,
        ForwardAttachment, Edit, Move, Copy, Archive, Spam, ToggleRead, ToggleStar];
    let Some(&command) = REQUESTS.get(input as usize) else { return Ignore };
    let required = match command {
        Reply if fact => return ReplySheet,
        Reply | DirectReply => return DirectReply,
        ReplyAll | Forward | ForwardAttachment | Edit => return command,
        _ if outbox => return Ignore,
        ToggleRead => return if fact { Unread } else { Read },
        ToggleStar => return if fact { Unstar } else { Star },
        Move => RefileAction::Move,
        Archive => RefileAction::Archive,
        Spam => RefileAction::Spam,
        Copy => RefileAction::Copy,
        _ => return Ignore,
    };
    if mask & !(0xf) != 0 || mask & required as i32 == 0 { return Ignore }
    match probe {
        -1 if command == Copy => CheckCopy,
        -1 => CheckMove,
        0 => Unsynced,
        1 if command == Spam && fact => ConfirmSpam,
        1 => command,
        _ => Ignore,
    }
}

#[cfg(test)]
mod tests {
    use super::{route, Command::*};
    #[test]
    fn deferred_refile_reprobes_current_context_and_never_promotes_other_commands() {
        let plan = |command, bound| super::refile_reply(command as usize, bound);
        assert_eq!([plan(Copy, false), plan(Copy, true)], [142, 141]);
        assert_eq!([plan(Move, false), plan(Move, true)], [26, 25]);
        assert_eq!([plan(Spam, false), plan(Spam, true)], [3, 3]);
        for command in [Ignore, Reply, Archive, ConfirmSpam, CheckCopy, ToggleRead] {
            assert_eq!([plan(command, false), plan(command, true)], [0, 0]);
        }
    }

    #[test]
    fn commands_are_not_effects_and_probes_are_lazy() {
        for (cmd, bit) in [(Move, 1), (Copy, 8), (Archive, 2), (Spam, 4)] {
            let input = cmd as i32;
            assert_eq!(route(input, 15 ^ bit, false, false, -1), Ignore);
            assert_eq!(route(input, 15, true, false, 1), Ignore);
            assert_eq!(route(input, bit, false, false, -1), if cmd == Copy { CheckCopy } else { CheckMove });
            assert_eq!(route(input, bit, false, true, 0), Unsynced);
            assert_eq!(route(input, bit, false, false, 1), cmd);
        }
        assert_eq!(route(10, 5, false, true, 1), ConfirmSpam);
        assert_eq!(route(1, 0, false, true, -1), ReplySheet);
        assert_eq!(route(2, 0, false, true, -1), DirectReply);
        assert_eq!(route(11, 0, false, true, -1), Unread);
        assert_eq!(route(12, 0, false, false, -1), Star);
        assert_eq!(route(11, 0, true, true, -1), Ignore);
        assert_eq!(route(ConfirmSpam as i32, 15, false, true, 1), Ignore);
    }
}
