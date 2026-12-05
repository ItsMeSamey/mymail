//! The queue carries only an integer. Ownership of the result stays with its window.
use std::sync::{atomic::{AtomicUsize, Ordering}, Arc, Mutex, Weak};

static NEXT: AtomicUsize = AtomicUsize::new(1);

struct State<T> { window: isize, token: usize, result: Option<T> }
pub(super) struct Job<T>(Arc<Mutex<State<T>>>);
pub(super) struct Ticket<T> { owner: Weak<Mutex<State<T>>>, pub(super) token: usize }

impl<T> Job<T> {
    pub(super) fn new(window: isize) -> Self {
        Self(Arc::new(Mutex::new(State { window, token: 0, result: None })))
    }
    pub(super) fn busy(&self) -> bool { self.0.lock().unwrap().token != 0 }
    pub(super) fn begin(&self) -> Result<Option<Ticket<T>>, String> {
        let mut state = self.0.lock().unwrap();
        if state.window == 0 || state.token != 0 { return Ok(None); }
        let mut token = NEXT.load(Ordering::Relaxed);
        loop {
            let next = token.checked_add(1).ok_or("Cannot start another refresh in this session.")?;
            match NEXT.compare_exchange_weak(token, next, Ordering::Relaxed, Ordering::Relaxed) {
                Ok(_) => break,
                Err(current) => token = current,
            }
        }
        state.token = token;
        Ok(Some(Ticket { owner: Arc::downgrade(&self.0), token }))
    }
    pub(super) fn cancel(&self, token: usize) {
        let mut state = self.0.lock().unwrap();
        if token == state.token { state.token = 0; state.result = None; }
    }
    pub(super) fn ready(&self) -> Option<usize> {
        let state = self.0.lock().unwrap();
        state.result.as_ref().map(|_| state.token)
    }
    pub(super) fn take(&self, token: usize) -> Option<T> {
        let mut state = self.0.lock().unwrap();
        if token == 0 || token != state.token { return None; }
        let result = state.result.take()?;
        state.token = 0;
        Some(result)
    }
    pub(super) fn retire(&self) {
        let mut state = self.0.lock().unwrap();
        state.window = 0;
        state.token = 0;
        state.result = None;
    }
}
impl<T> Drop for Job<T> { fn drop(&mut self) { self.retire(); } }
impl<T> Ticket<T> {
    /// This exact window generation can stop long reads before their next I/O.
    pub(super) fn cancelled(&self) -> bool {
        let Some(owner) = self.owner.upgrade() else { return true };
        let state = owner.lock().unwrap();
        state.window == 0 || state.token != self.token
    }

    pub(super) fn complete(self, value: T, post: impl FnOnce(isize, usize)) {
        if let Some(owner) = self.owner.upgrade() {
            let mut state = owner.lock().unwrap();
            if state.token == self.token && state.window != 0 {
                state.result = Some(value);
                // Non-blocking PostMessage only. A retired view can no longer publish.
                post(state.window, self.token);
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn one_job_and_one_consumption() {
        let job = Job::new(31);
        let task = job.begin().unwrap().unwrap();
        let id = task.token;
        assert!(job.begin().unwrap().is_none());
        assert_eq!(job.take(id), None);
        task.complete(45, |h,i| assert_eq!((h,i),(31,id)));
        assert_eq!(job.ready(), Some(id));
        assert!(job.begin().unwrap().is_none());
        assert_eq!(job.take(id.wrapping_add(1)),None);
        assert_eq!(job.take(id),Some(45));
        assert_eq!(job.take(id),None);
        assert!(!job.busy());
    }
    #[test]
    fn retired_and_reused_window_reject_previous_job() {
        let job = Job::new(17);
        let old = job.begin().unwrap().unwrap();
        let token = old.token;
        job.retire();
        assert!(job.begin().unwrap().is_none());
        let replacement = Job::new(17);
        let current = replacement.begin().unwrap().unwrap();
        assert_ne!(token, current.token);
        old.complete(1, |_,_| panic!("Retired window was notified"));
        let id = current.token;
        current.complete(2, |_,_| {});
        assert_eq!(replacement.take(token),None);
        assert_eq!(replacement.take(id),Some(2));
        let after = replacement.begin().unwrap().unwrap();
        drop(replacement);
        after.complete(3, |_,_| panic!("Destroyed window was notified"));
    }
    #[test]
    fn failed_start_and_lost_queue_notification_can_recover() {
        let job = Job::new(45);
        let abandoned = job.begin().unwrap().unwrap();
        job.cancel(abandoned.token);
        let retry = job.begin().unwrap().unwrap();
        abandoned.complete(1, |_,_| panic!("Stale job replaced retry"));
        retry.complete(2, |_,_| {});
        assert_eq!(job.take(job.ready().unwrap()), Some(2));
    }
}
