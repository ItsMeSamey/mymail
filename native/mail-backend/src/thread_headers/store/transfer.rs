//! Ordered local envelope transfer over the host's one SQLite writer.
//! MIME cloning, UUID/account binds, and file retirement are not part of
//! this state machine. Those remain owned by the existing platform adapters.
use super::{insert, reconcile, Transaction};

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
#[repr(i64)]
pub enum Effect {
    MoveInsert = 18,
    MoveReplace = 19,
    CopyInsert = 20,
    CopyReplace = 21,
    FinishMove = 24,
    FinishCopy = 25,
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum Failure { Graph, Envelope, Thread, Finalize }

pub struct Headers<'a> {
    pub id: Option<&'a [u16]>,
    pub references: &'a [u16],
    pub reply: &'a [u16],
}

pub fn transfer(
    db: &mut impl Transaction,
    folder: i64,
    copy: bool,
    headers: Headers<'_>,
    host: impl FnMut(Effect, i64) -> Option<i64>,
) -> Result<i64, Failure> {
    let graph = reconcile(db, folder, headers.id, headers.references, headers.reply).ok_or(Failure::Graph)?;
    apply(db, copy, graph, host)
}

fn apply(
    db: &mut impl Transaction,
    copy: bool,
    [thread, placeholder, root, parent]: [i64; 4],
    mut host: impl FnMut(Effect, i64) -> Option<i64>,
) -> Result<i64, Failure> {
    use Effect::*;
    // The old ThreadInfo adapter treated a zero root as no information at all,
    // and made nonpositive thread/placeholder/parent values absent.
    let replace = root != 0 && placeholder > 0;
    let variant = match (copy, replace) {
        (false, false) => MoveInsert,
        (false, true) => MoveReplace,
        (true, false) => CopyInsert,
        (true, true) => CopyReplace,
    };
    let selected = if replace { placeholder } else { 0 };
    let row = host(variant, selected).ok_or(Failure::Envelope)?;
    if row <= 0 || replace && row != selected { return Err(Failure::Envelope); }

    if root == 0 || thread <= 0 {
        let parent = if root != 0 && parent > 0 { parent } else { 0 };
        insert(db, row, root, parent).ok_or(Failure::Thread)?;
    }
    // FinishMove first writes the tombstone and then rekeys the index.
    // FinishCopy copies the index and never touches the source envelope.
    let finish = if copy { FinishCopy } else { FinishMove };
    if host(finish, row) != Some(1) { return Err(Failure::Finalize); }
    Ok(row)
}

#[cfg(test)]
mod tests {
    use super::*;
    use super::super::Arg;
    use alloc::{rc::Rc, vec, vec::Vec};
    use core::cell::RefCell;

    struct Trace(Rc<RefCell<Vec<(i64, i64)>>>, bool);

    impl Transaction for Trace {
        fn run(&mut self, sql: &str, args: &[Arg<'_>]) -> Option<Vec<i64>> {
            let [Arg::Number(row), Arg::Number(_root), Arg::Number(_parent)] = args else { panic!("unexpected binds") };
            assert!(sql.starts_with("INSERT INTO threads"));
            self.0.borrow_mut().push((-1, *row));
            self.1.then(|| vec![17])
        }
    }

    #[test]
    fn move_and_copy_span_all_four_routes_and_write_thread_before_final_effects() {
        use Effect::*;
        for (copy, graph, expected) in [
            (false, [0, 0, 0, 0], vec![(MoveInsert as i64, 0), (-1, 41), (FinishMove as i64, 41)]),
            (false, [7, 12, 1, 0], vec![(MoveReplace as i64, 12), (FinishMove as i64, 12)]),
            (true, [0, 0, 3, 1], vec![(CopyInsert as i64, 0), (-1, 41), (FinishCopy as i64, 41)]),
            (true, [7, 12, 1, 0], vec![(CopyReplace as i64, 12), (FinishCopy as i64, 12)]),
        ] {
            let trace = Rc::new(RefCell::new(Vec::new()));
            let mut db = Trace(trace.clone(), true);
            let row = if graph[1] == 0 { 41 } else { 12 };
            let result = apply(&mut db, copy, graph, |effect, value| {
                trace.borrow_mut().push((effect as i64, value));
                Some(match effect { FinishMove | FinishCopy => 1, _ => row })
            });
            assert_eq!(result, Ok(row));
            assert_eq!(*trace.borrow(), expected);
        }
    }

    #[test]
    fn failed_envelope_or_thread_cannot_dispatch_final_effects() {
        let trace = Rc::new(RefCell::new(Vec::new()));
        let mut db = Trace(trace.clone(), false);
        assert_eq!(apply(&mut db, true, [2, 9, 2, 0], |_, _| Some(10)), Err(Failure::Envelope));
        assert!(trace.borrow().is_empty());
        assert_eq!(apply(&mut db, false, [0; 4], |effect, _| {
            assert_eq!(effect, Effect::MoveInsert);
            Some(41)
        }), Err(Failure::Thread));
        assert_eq!(trace.borrow().as_slice(), &[(-1, 41)]);
    }
}
