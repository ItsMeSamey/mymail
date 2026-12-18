//! Serialize metadata I/O across dialog lifetimes, including slow network-backed files.
use super::super::job::Ticket;
use crate::storage::{measure_view_while, Snapshot};
use std::{
    path::{Path, PathBuf},
    sync::Mutex,
};

struct Request {
    profile: PathBuf,
    ticket: Ticket<Snapshot>,
}

impl Request {
    fn measure(&self, default_profile: impl FnOnce() -> Option<PathBuf>) -> Option<Snapshot> {
        if self.ticket.cancelled() { return None; }
        let home = default_profile();
        measure_view_while(
            Some(&self.profile),
            home.as_deref().and_then(Path::parent),
            || self.ticket.cancelled(),
        )
    }
}

// A busy file share must not cause each reopened dialog to create another thread.
// Never evict an accepted request: its dialog may still be waiting for completion.
enum Queue<T> {
    Idle,
    Active(Option<T>),
}

impl<T> Queue<T> {
    fn submit(
        &mut self,
        request: T,
        launch: impl FnOnce(T) -> Result<(), String>,
    ) -> Result<(), String> {
        match self {
            Self::Idle => {
                // Caller holds the queue lock until launch succeeds: a competing
                // submission cannot be accepted behind a thread that failed to start.
                launch(request)?;
                *self = Self::Active(None);
                Ok(())
            }
            Self::Active(slot @ None) => {
                *slot = Some(request);
                Ok(())
            }
            Self::Active(Some(_)) => {
                Err("A storage measurement is already waiting. Retry shortly.".into())
            }
        }
    }

    fn next(&mut self) -> Option<T> {
        if let Self::Active(slot) = self {
            if let Some(request) = slot.take() {
                return Some(request);
            }
        }
        *self = Self::Idle;
        None
    }
}

static WORK: Mutex<Queue<Request>> = Mutex::new(Queue::Idle);

pub(super) fn start(profile: PathBuf, ticket: Ticket<Snapshot>) -> Result<(), String> {
    WORK.lock()
        .unwrap()
        .submit(Request { profile, ticket }, |mut request| {
            std::thread::Builder::new()
                .name("mail-storage".into())
                .spawn(move || loop {
                    // Take the result or publish a failure to the owning generation.
                    // Neither the queue mutex nor a window borrow covers the I/O.
                    let result = std::panic::catch_unwind(|| {
                        request.measure(|| crate::default_profile().ok())
                    }).unwrap_or_else(|_| Some(Snapshot::failed()));
                    if let Some(result) = result {
                        request.ticket.complete(result, |target, id| unsafe {
                            super::PostMessageW(target, super::DONE, id, 0);
                        });
                    }
                    let Some(next) = WORK.lock().unwrap().next() else {
                        break;
                    };
                    request = next;
                })
                .map(|_| ())
                .map_err(|e| e.to_string())
        })
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn cancelled_waiter_skips_profile_io_and_releases_the_queue() {
        use super::super::super::job::Job;
        let mut q: Queue<Request> = Queue::Active(None);
        let job = Job::<Snapshot>::new(42);
        let old = job.begin().unwrap().unwrap();
        let token = old.token;
        q.submit(Request { profile: PathBuf::new(), ticket: old }, |_| panic!("extra worker")).unwrap();
        job.cancel(token);
        let current = job.begin().unwrap().unwrap();
        // The HWND still exists and has a new live request, but the old
        // generation must not touch any profile, much less publish a result.
        let retired = q.next().unwrap();
        assert!(retired.measure(|| panic!("retired request resolved the profile")).is_none());
        q.submit(Request { profile: PathBuf::new(), ticket: current }, |_| panic!("extra worker")).unwrap();
        let successor = q.next().unwrap();
        assert!(!successor.ticket.cancelled());
        drop(job);
        assert!(successor.ticket.cancelled());
        assert!(q.next().is_none());
    }

    #[test]
    fn active_and_one_waiter_only() {
        let mut q = Queue::Idle;
        let mut starts = 0;
        q.submit(41, |i| {
            assert_eq!(i, 41);
            starts += 1;
            Ok(())
        })
        .unwrap();
        q.submit(42, |_| panic!("duplicate worker")).unwrap();
        assert!(q.submit(43, |_| panic!("third worker")).is_err());
        assert_eq!(q.next(), Some(42));
        q.submit(44, |_| panic!("worker restarted mid-drain"))
            .unwrap();
        assert_eq!(q.next(), Some(44));
        assert_eq!(q.next(), None);
        q.submit(45, |i| {
            assert_eq!(i, 45);
            starts += 1;
            Ok(())
        })
        .unwrap();
        assert_eq!(starts, 2);
    }
    #[test]
    fn failed_launch_leaves_queue_idle_for_retry() {
        let mut q = Queue::Idle;
        assert!(q.submit(1, |_| Err("thread unavailable".into())).is_err());
        let mut launched = false;
        q.submit(2, |i| {
            assert_eq!(i, 2);
            launched = true;
            Ok(())
        })
        .unwrap();
        assert!(launched);
        assert_eq!(q.next(), None);
    }
}
