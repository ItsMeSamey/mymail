//! Input arbitration for the mailbox, compact reader, split reader and drawer.
//! Native key maps and active fragments stay with the platform.
use super::Pane;

#[derive(Copy, Clone, Debug)]
pub enum Key { Delete, Left, Right, Text(char) }

#[derive(Copy, Clone, Debug, PartialEq, Eq)]
#[repr(i32)]
pub enum Action {
    Pass = 0, Consume = 1, PreviousArrow = 2, NextArrow = 3,
    Compose = 4, CycleSort = 5, ReverseSort = 6, Select = 7,
    ListDelete = 8, ListFlag = 9, ListMove = 10, ListArchive = 11, ListCopy = 12, ListRead = 13,
    ReaderDelete = 14, ReaderFlag = 15, ReaderMove = 16, ReaderArchive = 17, ReaderCopy = 18, ReaderRead = 19,
    Forward = 20, ReplyAll = 21, Reply = 22, Previous = 23, Next = 24,
}

/// The platform admits only unmodified key-down with no drawer or search open.
/// Arrows fall through at the edges; letter navigation consumes even at a boundary.
/// A split placeholder never redirects a reader command to the underlying list.
pub fn shortcut(pane: Pane, reader: bool, key: Key) -> Action {
    use Action::*;
    use Key::*;
    let read = |action| if reader { action } else { Consume };
    let row = |list, view| if pane == Pane::List { list } else { read(view) };
    match key {
        Left if pane == Pane::Reader && reader => PreviousArrow,
        Right if pane == Pane::Reader && reader => NextArrow,
        Delete | Text('d') => row(ListDelete, ReaderDelete),
        Text('c') => Compose,
        Text('o') => CycleSort,
        Text('i') => ReverseSort,
        Text('s') => Select,
        Text('g') => row(ListFlag, ReaderFlag),
        Text('m') => row(ListMove, ReaderMove),
        Text('v') => row(ListArchive, ReaderArchive),
        Text('y') => row(ListCopy, ReaderCopy),
        Text('z') => row(ListRead, ReaderRead),
        Text('f') => read(Forward),
        Text('a') => read(ReplyAll),
        Text('r') => read(Reply),
        Text('j' | 'p') => read(Previous),
        Text('n' | 'k') => read(Next),
        _ => Pass,
    }
}

#[derive(Copy, Clone, Debug, PartialEq, Eq)]
#[repr(i32)]
pub enum Route {
    System = 0, CloseDrawer = 1, Finish = 2, List = 3, Collapse = 4,
    Placeholder = 5, UnifiedInbox = 6, OpenDrawer = 7, Back = 8,
}

pub struct Navigation {
    pub pane: Pane,
    pub reader: bool,
    pub reader_only: bool,
    pub drawer: bool,
    pub open: bool,
    pub search: bool,
    pub nested: bool,
    pub account: bool,
    pub inbox: bool,
}

impl Navigation {
    pub fn route(&self, toolbar: bool) -> Route {
        use Route::*;
        if toolbar && (self.pane == Pane::Reader || self.nested) { return Back; }
        if toolbar && !self.drawer { return Finish; }
        if self.drawer && self.open { return CloseDrawer; }
        if toolbar { return OpenDrawer; }
        if self.pane == Pane::Reader { return if self.reader_only { Finish } else { List }; }
        if self.search { return Collapse; }
        if self.pane == Pane::Split && self.reader {
            return if self.reader_only { Finish } else { Placeholder };
        }
        if self.drawer && self.account && !self.nested && !self.inbox { UnifiedInbox } else { System }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn physical_and_text_keys_do_not_retarget() {
        use Action::*;
        use Key::*;
        for (key, list, reader) in [
            (Delete, ListDelete, ReaderDelete), (Text('d'), ListDelete, ReaderDelete),
            (Text('g'), ListFlag, ReaderFlag), (Text('m'), ListMove, ReaderMove),
            (Text('v'), ListArchive, ReaderArchive), (Text('y'), ListCopy, ReaderCopy),
            (Text('z'), ListRead, ReaderRead),
        ] {
            assert_eq!(shortcut(Pane::List, true, key), list);
            assert_eq!(shortcut(Pane::Split, false, key), Consume);
            assert_eq!(shortcut(Pane::Split, true, key), reader);
            assert_eq!(shortcut(Pane::Reader, true, key), reader);
        }
        assert_eq!(shortcut(Pane::Split, true, Right), Pass);
        assert_eq!(shortcut(Pane::Reader, true, Right), NextArrow);
        assert_eq!(shortcut(Pane::Reader, false, Left), Pass);
        assert_eq!(shortcut(Pane::Reader, true, Text('j')), Previous);
        assert_eq!(shortcut(Pane::List, false, Text('a')), Consume);
        for ch in ['D', ' ', '\u{10064}', '\0'] {
            assert_eq!(shortcut(Pane::List, true, Text(ch)), Pass);
        }
    }

    #[test]
    fn back_and_toolbar_have_distinct_priority() {
        use Route::*;
        let mut view = Navigation { pane: Pane::Reader, reader: true, reader_only: false,
            drawer: true, open: true, search: true, nested: false, account: true, inbox: false };
        assert_eq!(view.route(false), CloseDrawer);
        assert_eq!(view.route(true), Back);
        view.open = false;
        assert_eq!(view.route(false), List);
        view.pane = Pane::Split;
        assert_eq!(view.route(false), Collapse);
        assert_eq!(view.route(true), OpenDrawer);
        view.search = false;
        assert_eq!(view.route(false), Placeholder);
        view.reader_only = true;
        assert_eq!(view.route(false), Finish);
        view.reader = false;
        assert_eq!(view.route(false), UnifiedInbox);
        view.nested = true;
        assert_eq!(view.route(false), System);
        assert_eq!(view.route(true), Back);
        view.nested = false;
        view.drawer = false;
        assert_eq!(view.route(false), System);
        assert_eq!(view.route(true), Finish);
    }
}
