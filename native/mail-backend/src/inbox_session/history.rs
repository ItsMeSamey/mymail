//! Navigation between list scopes. The application owns the concrete scope
//! and starts and cancels I/O; results may publish only to their original visit.

use alloc::vec::Vec;
use core::sync::atomic::{AtomicU64, Ordering};

static NEXT_VISIT: AtomicU64 = AtomicU64::new(1);

/// Identifies one activation, not the scope's identity. Leaving and returning
/// to the same scope must not make an old request current again.
#[derive(Clone, Copy, Debug, Eq, Hash, PartialEq)]
pub struct Visit(u64);

impl Visit {
    fn allocate() -> Self {
        Self(
            NEXT_VISIT
                .fetch_update(Ordering::Relaxed, Ordering::Relaxed, |next| {
                    next.checked_add(1)
                })
                .expect("inbox visit sequence exhausted"),
        )
    }

    pub fn get(self) -> u64 {
        self.0
    }
}

#[derive(Debug)]
pub struct History<S> {
    scope: S,
    back_stack: Vec<S>,
    visit: Visit,
}

impl<S> History<S> {
    pub fn new(scope: S) -> Self {
        Self {
            scope,
            back_stack: Vec::new(),
            visit: Visit::allocate(),
        }
    }

    pub fn scope(&self) -> &S {
        &self.scope
    }

    pub fn visit(&self) -> Visit {
        self.visit
    }

    /// Check at commit time, not merely when the result reaches the adapter.
    pub fn accepts(&self, visit: Visit) -> bool {
        self.visit == visit
    }

    pub fn can_go_back(&self) -> bool {
        !self.back_stack.is_empty()
    }

    /// Enter a nested list (for example, a thread or an in-place search).
    pub fn push(&mut self, scope: S) -> Visit {
        self.back_stack.push(core::mem::replace(&mut self.scope, scope));
        self.renew()
    }

    /// Replace just the active list, retaining its predecessors.
    pub fn replace(&mut self, scope: S) -> Visit {
        self.scope = scope;
        self.renew()
    }

    /// Switch the root destination (for example, from the folder drawer).
    pub fn reset(&mut self, scope: S) -> Visit {
        self.back_stack.clear();
        self.replace(scope)
    }

    /// Restore the previous list with a fresh visit. At the root, Back is
    /// unhandled and leaves the active visit valid.
    pub fn back(&mut self) -> Option<Visit> {
        let scope = self.back_stack.pop()?;
        Some(self.replace(scope))
    }

    /// Invalidate outstanding results without changing the destination,
    /// such as when rebinding the active list to a new view.
    pub fn renew(&mut self) -> Visit {
        self.visit = Visit::allocate();
        self.visit
    }
}
