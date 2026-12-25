//! Guarded local actions. Plans describe effects, never permission to skip the
//! transaction's identity, capability or final deletion-policy checks.
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
#[repr(i32)]
pub enum TrashRoute { Local, Move, MoveRead, Probe }

/// The capability is intentionally lazy. Spam must never fall through to the
/// immediate-delete rule, even for an unsynced UID or a local-only folder.
pub fn trash_route(already_trash: bool, spam: bool, local: bool, on_delete: bool,
    remote_uid: bool, mark_read: bool, provider_trash: Option<bool>) -> TrashRoute
{
    use TrashRoute::*;
    if already_trash { return Local; }
    if spam { return Move; }
    if local || !on_delete || !remote_uid { return Local; }
    match provider_trash {
        None => Probe,
        Some(true) => Local,
        Some(false) if mark_read => MoveRead,
        Some(false) => Move,
    }
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum Action { Move, Copy, Spam, Archive, Trash, Permanent }

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
#[repr(i32)]
pub enum Plan {
    Reject, Keep, Move, Copy, MoveRead, Archive, Trash, Remove, VerifyMove,
    BadRemote, BadSpam, BadArchive, BadTrash, CannotMove, CannotCopy, CannotArchive, Recoverable,
}

#[derive(Clone, Copy, Default)]
pub struct Selection {
    pub same: bool,
    pub remote_uid: bool,
    pub remote_folders: bool,
    pub outbox: bool,
    pub drafts: bool,
    pub trash: bool,
    pub immediate: bool,
}

impl Selection {
    pub fn plan(self, action: Action, route: TrashRoute) -> Plan {
        use Plan::*;
        let unsuitable = self.drafts || self.outbox;
        match action {
            Action::Permanent => if self.immediate { Remove } else { Recoverable },
            Action::Archive if unsuitable || self.trash => BadArchive,
            Action::Archive if !self.remote_uid => CannotArchive,
            Action::Archive => if self.same { Keep } else { Archive },
            Action::Trash if unsuitable => BadTrash,
            Action::Trash if self.same => Keep,
            Action::Trash if route == TrashRoute::Probe => Reject,
            Action::Trash if route == TrashRoute::Local => Trash,
            Action::Move | Action::Trash if !self.remote_uid => CannotMove,
            _ if self.outbox || !self.remote_folders => BadRemote,
            Action::Spam if self.trash || self.drafts => BadSpam,
            // MOVE validates both capabilities even for a no-op; COPY and
            // SPAM require only valid remote folders in this case.
            Action::Move if self.same => VerifyMove,
            _ if self.same => Keep,
            Action::Copy if !self.remote_uid => CannotCopy,
            Action::Copy => Copy,
            Action::Spam if !self.remote_uid => CannotMove,
            Action::Trash if route == TrashRoute::MoveRead => MoveRead,
            Action::Move | Action::Spam | Action::Trash => Move,
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn spam_never_uses_immediate_delete_or_move_and_read() {
        for local in [true, false] {
            for on_delete in [true, false] {
                for uid in [true, false] {
                    for supported in [None, Some(false), Some(true)] {
                        let route = trash_route(false, true, local, on_delete, uid, true, supported);
                        assert_eq!(route, TrashRoute::Move);
                        let item = Selection { immediate: true, remote_uid: uid, remote_folders: !local, ..Selection::default() };
                        assert!(matches!(item.plan(Action::Trash, route), Plan::Move | Plan::CannotMove | Plan::BadRemote));
                    }
                }
            }
        }
    }

    #[test]
    fn trash_lookup_only_when_a_server_move_may_be_required() {
        use TrashRoute::*;
        assert_eq!(trash_route(true, true, false, true, true, true, None), Local);
        assert_eq!(trash_route(false, false, false, true, true, true, None), Probe);
        assert_eq!(trash_route(false, false, false, true, true, true, Some(true)), Local);
        assert_eq!(trash_route(false, false, false, true, true, true, Some(false)), MoveRead);
        assert_eq!(trash_route(false, false, false, true, true, false, Some(false)), Move);
        assert_eq!(trash_route(false, false, true, true, true, true, None), Local);
        assert_eq!(trash_route(false, false, false, true, false, true, None), Local);
        assert_eq!(trash_route(false, false, false, false, true, true, None), Local);
    }

    #[test]
    fn eligibility_and_noop_order() {
        use Plan::*;
        let mut row = Selection { remote_folders: true, same: true, ..Selection::default() };
        let local = TrashRoute::Local;
        assert_eq!(row.plan(Action::Copy, local), Keep);
        assert_eq!(row.plan(Action::Move, local), CannotMove);
        assert_eq!(row.plan(Action::Archive, local), CannotArchive);
        assert_eq!(row.plan(Action::Permanent, local), Recoverable);
        row.remote_uid = true;
        assert_eq!(row.plan(Action::Move, local), VerifyMove);
        row.drafts = true;
        assert_eq!(row.plan(Action::Spam, local), BadSpam);
        assert_eq!(row.plan(Action::Archive, local), BadArchive);
        assert_eq!(row.plan(Action::Trash, local), BadTrash);
        row.drafts = false;
        row.same = false;
        assert_eq!(row.plan(Action::Trash, TrashRoute::Probe), Reject);
        assert_eq!(row.plan(Action::Trash, TrashRoute::MoveRead), MoveRead);
        row.immediate = true;
        assert_eq!(row.plan(Action::Permanent, local), Remove);
        assert_eq!(row.plan(Action::Trash, local), Trash);
    }
}
