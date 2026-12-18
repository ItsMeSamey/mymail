//! Unread-widget configuration. The draft is a value, not a native handle.
//! The OS retains identifiers and localized text in two opaque slots. The
//! low nibble projects unified summary, toggle enabled, toggle checked /
//! folder action enabled, and folder selected, respectively.
#[derive(Clone, Copy, PartialEq, Eq)]
#[repr(i32)]
enum Draft {
    Empty = 0,
    Unified = 1,
    Account = 2,
    AwaitFolder = 6,
    Folder = 14,
}

#[repr(i32)]
enum Effect {
    Ignore, Bind, AcceptAccount, AcceptFolder, LaunchAccount, LaunchFolder,
    NeedAccount, NeedFolder, Save, Finish, SaveError,
}

enum Input {
    AccountTap,
    AccountResult { unified: bool, exists: bool, same: bool },
    Toggle(bool),
    FolderTap,
    FolderResult,
    Restore { enabled: bool, id: bool, label: bool },
    Done { exists: bool },
    Saved(bool),
}

/// V1 event ordinals correspond to the Fragment's Input enum. Account facts
/// are (unified, exists, same identity); restore facts are (enabled, ID, label).
/// Old bundles without a switch inherit the presence of a folder ID.
pub fn transition(state: i32, event: i32, a: bool, b: bool, c: bool) -> i32 {
    use Draft::*;
    use Effect::*;
    let draft = match state {
        0 => Empty, 1 => Unified, 2 => Account, 6 => AwaitFolder, 14 => Folder,
        _ => return -1,
    };
    use Input::*;
    let input = match event {
        0 => AccountTap,
        1 => AccountResult { unified: a, exists: b, same: c },
        2 => Toggle(a),
        3 => FolderTap,
        4 => FolderResult,
        5 => Restore { enabled: a, id: b, label: c },
        6 => Done { exists: a },
        7 => Saved(a),
        8 => Restore { enabled: b, id: b, label: c },
        _ => return -1,
    };
    let counting = matches!(draft, AwaitFolder | Folder);
    let regular = counting || draft == Account;
    let (next, effect) = match input {
        AccountTap => (draft, LaunchAccount),
        // Resolve existence before comparing identity. A removed account can
        // be selected again in a stale picker, even if its ID hasn't changed.
        AccountResult { unified: false, exists: false, .. } => (Empty, Bind),
        AccountResult { same: true, .. } => (draft, Ignore),
        AccountResult { unified: true, .. } => (Unified, AcceptAccount),
        AccountResult { .. } => (if counting { AwaitFolder } else { Account }, AcceptAccount),
        Toggle(enabled) if regular => (if enabled { AwaitFolder } else { Account }, Bind),
        FolderTap if counting => (draft, LaunchFolder),
        FolderResult if counting => (Folder, AcceptFolder),
        Restore { enabled: true, id: true, label: true } if regular => (Folder, AcceptFolder),
        Restore { enabled, .. } if regular => (if enabled { AwaitFolder } else { Account }, Bind),
        // A real account must still exist at Done. Unified needs no lookup.
        Done { exists } if draft == Empty || (regular && !exists) => (Empty, NeedAccount),
        Done { .. } if draft == AwaitFolder => (draft, NeedFolder),
        Done { .. } => (draft, Save),
        Saved(true) => (draft, Finish),
        Saved(false) => (draft, SaveError),
        Toggle(_) | FolderTap | FolderResult | Restore { .. } => (draft, Ignore),
    };
    (effect as i32) << 4 | next as i32
}

#[cfg(test)]
mod tests {
    use super::transition;

    #[test]
    fn selection_restore_and_commit() {
        let mut state = 0;
        let mut step = |event, a, b, c| {
            let plan = transition(state, event, a, b, c);
            state = plan & 15;
            (state, plan >> 4)
        };
        assert_eq!(step(6, false, false, false), (0, 6));
        assert_eq!(step(1, false, true, false), (2, 2));
        assert_eq!(step(8, false, true, false), (6, 1));
        assert_eq!(step(6, true, false, false), (6, 7));
        assert_eq!(step(5, true, true, true), (14, 3));
        assert_eq!(step(1, false, true, true), (14, 0));
        assert_eq!(step(1, false, true, false), (6, 2));
        assert_eq!(step(3, false, false, false), (6, 5));
        assert_eq!(step(4, false, false, false), (14, 3));
        assert_eq!(step(2, false, false, false), (2, 1));
        assert_eq!(step(4, false, false, false), (2, 0));
        assert_eq!(step(2, true, false, false), (6, 1));
        assert_eq!(step(6, false, false, false), (0, 6));
        assert_eq!(step(1, true, false, false), (1, 2));
        assert_eq!(step(4, false, false, false), (1, 0));
        assert_eq!(step(6, false, false, false), (1, 8));
        assert_eq!(step(7, false, false, false), (1, 10));
        assert_eq!(step(6, false, false, false), (1, 8));
        assert_eq!(step(7, true, false, false), (1, 9));
    }
}
