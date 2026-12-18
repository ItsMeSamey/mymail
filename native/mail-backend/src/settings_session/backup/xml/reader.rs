//! Android's legacy pull grammar. XML event production and all values (even
//! UUIDs, duplicate keys, credentials and DTOs) remain opaque to this owner.
use super::{FRAMING, GRAMMAR};

const ROOT: i32 = 0;
const END_DOCUMENT: i32 = -1;
const END_SCOPE: i32 = -2;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
#[repr(i32)]
pub enum Effect { Open, Skip, Text, Entry, Put, Append, Unique, Finish, DuplicateFirst, MissingRoot }

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Admission { Read, Skip, Leave }

pub trait Port {
    type Ref: Copy;
    fn next(&mut self, scope: Option<Self::Ref>) -> Option<i32>;
    fn effect(&mut self, effect: Effect, frame: Option<Self::Ref>, field: i32, value: Option<Self::Ref>)
        -> Option<Option<Self::Ref>>;
    fn admit(&mut self, frame: Self::Ref) -> Option<Admission>;
    fn occupied(&mut self, frame: Self::Ref, field: i32) -> Option<bool>;
    fn push(&mut self) -> Option<()>;
    fn pop(&mut self, result: Option<Self::Ref>) -> Option<Self::Ref>;
    fn discard(&mut self, value: Self::Ref);
}

#[derive(Clone, Copy)]
enum Action { Text, Entry, First, Last, Append, Unique }

const ROLE_COUNT: usize = FRAMING.len();
type Grammar = [[Option<Action>; ROLE_COUNT]; ROLE_COUNT];

fn grammar() -> Option<Grammar> {
    let index = |name| FRAMING.iter().position(|(role, _)| *role == name);
    let mut map = [[None; ROLE_COUNT]; ROLE_COUNT];
    for &(parent, rules) in GRAMMAR {
        let parent = index(parent)?;
        for slot in rules.split_ascii_whitespace() {
            let (op, child) = slot.split_once(':')?;
            map[parent][index(child)?] = Some(match op {
                "TEXT" => Action::Text,
                "ENTRY" => Action::Entry,
                "FIRST" => Action::First,
                "LAST" => Action::Last,
                "APPEND" => Action::Append,
                "UNIQUE" => Action::Unique,
                _ => return None,
            });
        }
    }
    Some(map)
}

fn skip<P: Port>(port: &mut P) -> Option<()> {
    port.effect(Effect::Skip, None, 0, None)?;
    Some(())
}

fn container<P: Port>(port: &mut P, grammar: &Grammar, tag: i32) -> Option<Option<P::Ref>> {
    // Only registered child containers recurse; this call graph is acyclic.
    // Unknown nesting is skipped on the same platform cursor, without Rust
    // recursion or retention of arbitrary XML names.
    port.push()?;
    let read = contents(port, grammar, tag);
    let moved = port.pop(read.flatten());
    if read.is_some_and(|value| value.is_none() || moved.is_some()) { Some(moved) } else { None }
}

fn contents<P: Port>(port: &mut P, grammar: &Grammar, tag: i32) -> Option<Option<P::Ref>> {
    let frame = port.effect(Effect::Open, None, tag, None)??;
    match port.admit(frame)? {
        Admission::Read => (),
        Admission::Skip => { skip(port)?; return Some(None); }
        // A folder without a name historically leaves the cursor on START_TAG.
        Admission::Leave => return Some(None),
    }
    loop {
        let child = port.next(Some(frame))?;
        if child == END_SCOPE { return port.effect(Effect::Finish, Some(frame), tag, None); }
        if child == END_DOCUMENT { return None; } // the platform retains the exact scope exception
        let route = grammar.get(tag as usize)?.get(child as usize).copied().flatten();
        match route {
            Some(Action::Text) => {
                let text = port.effect(Effect::Text, None, child, None)??;
                let result = port.effect(Effect::Put, Some(frame), child, Some(text));
                port.discard(text);
                result?;
            }
            Some(Action::Entry) => { port.effect(Effect::Entry, Some(frame), child, None)?; }
            Some(Action::First) if port.occupied(frame, child)? => {
                port.effect(Effect::DuplicateFirst, None, child, None)?;
                skip(port)?;
            }
            Some(Action::First | Action::Last) => {
                let value = container(port, grammar, child)?;
                let result = port.effect(Effect::Put, Some(frame), child, value);
                if let Some(value) = value { port.discard(value); }
                result?;
            }
            Some(Action::Append | Action::Unique) => {
                if let Some(value) = container(port, grammar, child)? {
                    let op = if matches!(route, Some(Action::Unique)) { Effect::Unique } else { Effect::Append };
                    let result = port.effect(op, Some(frame), child, Some(value));
                    port.discard(value);
                    result?;
                }
            }
            None => skip(port)?,
        }
    }
}

pub fn parse<P: Port>(port: &mut P) -> Option<P::Ref> {
    let grammar = grammar()?;
    let mut result = None;
    loop {
        match port.next(None)? {
            END_DOCUMENT => {
                if result.is_some() { return result; }
                port.effect(Effect::MissingRoot, None, ROOT, None)?;
                return None;
            }
            ROOT => {
                let new = container(port, &grammar, ROOT)?;
                if let Some(previous) = result { port.discard(previous); }
                result = new;
            }
            END_SCOPE => return None,
            _ => skip(port)?,
        }
    }
}

#[test]
fn legacy_container_order_keeps_skipped_unknowns_and_null_first_entries_distinct() {
    use alloc::{collections::VecDeque, vec::Vec};
    use Effect::*;
    struct Host {
        events: VecDeque<i32>, next_ref: usize, first: bool, clear_once: bool,
        trace: Vec<(Effect, i32)>, frames: usize,
    }
    impl Port for Host {
        type Ref = usize;
        fn next(&mut self, _: Option<usize>) -> Option<i32> { self.events.pop_front() }
        fn effect(&mut self, op: Effect, _: Option<usize>, field: i32, value: Option<usize>) -> Option<Option<usize>> {
            self.trace.push((op, field));
            Some(match op {
                Open => { self.next_ref += 1; Some(self.next_ref) }
                Finish if field == 3 && self.clear_once => { self.clear_once = false; None }
                Finish | Text => { self.next_ref += 1; Some(self.next_ref) }
                Put if field == 3 => { self.first = value.is_some(); None }
                _ => None,
            })
        }
        fn admit(&mut self, _: usize) -> Option<Admission> { Some(Admission::Read) }
        fn occupied(&mut self, _: usize, _: i32) -> Option<bool> { Some(self.first) }
        fn push(&mut self) -> Option<()> { self.frames += 1; Some(()) }
        fn pop(&mut self, result: Option<usize>) -> Option<usize> { self.frames -= 1; result }
        fn discard(&mut self, _: usize) {}
    }
    let mut host = Host {
        events: [-3, 0, 3, -2, 3, 23, -2, 3, 5, 6, 25, -2, -2, -2, -1].into(),
        trace: Vec::new(), next_ref: 0, frames: 0, first: false, clear_once: true,
    };
    assert!(parse(&mut host).is_some());
    assert_eq!(host.frames, 0);
    assert_eq!(host.trace, [
        (Skip, 0), (Open, 0), (Open, 3), (Finish, 3), (Put, 3),
        (Open, 3), (Entry, 23), (Finish, 3), (Put, 3), (DuplicateFirst, 3), (Skip, 0),
        (Open, 5), (Open, 6), (Text, 25), (Put, 25), (Finish, 6), (Unique, 6),
        (Finish, 5), (Put, 5), (Finish, 0),
    ]);
}
