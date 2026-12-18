//! Pins for existing, downloaded message_parts rows. The managed writer is
//! the only author of numeric names in its account directory. Atomic link
//! never clobbers an existing file, directory or dangling symlink.
use std::cell::RefCell;
use std::fs::{self, File, Metadata, OpenOptions};
use std::io::{self, ErrorKind};
use std::os::unix::fs::{MetadataExt, OpenOptionsExt};
use std::path::{Path, PathBuf};

struct Pin {
    path: PathBuf,
    // Do not allow inode reuse while this transaction can still roll back.
    file: File,
}

impl Pin {
    fn owns(&self, path: &Path) -> bool {
        let (Ok(open), Ok(entry)) = (self.file.metadata(), fs::symlink_metadata(path))
        else { return false; };
        same_file(&open, &entry)
    }

    fn undo(&self) -> bool {
        let current = match fs::symlink_metadata(&self.path) {
            Ok(entry) => entry,
            Err(error) => return error.kind() == ErrorKind::NotFound,
        };
        let Ok(open) = self.file.metadata() else { return false; };
        !same_file(&open, &current) || fs::remove_file(&self.path).is_ok()
    }
}

fn same_file(a: &Metadata, b: &Metadata) -> bool {
    a.is_file() && b.is_file() && a.dev() == b.dev() && a.ino() == b.ino()
}

struct Entry<T> {
    pin: T,
    previous: i64,
}

type Slots<T> = Vec<Option<Entry<T>>>;

thread_local! {
    // A same-thread nested SQL writer can belong to a different account.
    // Its tickets coexist here, but only its own chain is settled.
    static PINS: RefCell<Slots<Pin>> = const { RefCell::new(Vec::new()) };
}

fn slot(ticket: i64) -> Option<usize> {
    usize::try_from(ticket).ok()?.checked_sub(1)
}

fn drain<T>(slots: &mut Slots<T>, mut head: i64, chain: bool, mut finish: impl FnMut(T) -> bool) -> i32 {
    let mut failures = 0i32;
    loop {
        let Some(entry) = slot(head).and_then(|i| slots.get_mut(i)).and_then(Option::take)
        else { return failures.saturating_add(1); };
        while matches!(slots.last(), Some(None)) { slots.pop(); }
        if slots.is_empty() { *slots = Vec::new(); }
        if !finish(entry.pin) { failures = failures.saturating_add(1); }
        if !chain || entry.previous == 0 { return failures; }
        head = entry.previous;
    }
}

pub(super) fn install(source: &Path, directory: &Path, id: i64, previous: i64) -> io::Result<i64> {
    if id <= 0 || !directory.is_absolute() || !source.is_absolute()
        || !fs::symlink_metadata(directory)?.is_dir()
    {
        return Err(ErrorKind::InvalidInput.into());
    }
    let meta = fs::symlink_metadata(source)?;
    if !meta.is_file() || meta.nlink() != 1 {
        return Err(ErrorKind::InvalidInput.into());
    }
    let mut input = File::open(source)?;
    if !same_file(&meta, &input.metadata()?) {
        return Err(ErrorKind::InvalidData.into());
    }
    PINS.with(|pins| {
        let mut pins = pins.borrow_mut();
        if previous != 0 && !slot(previous).and_then(|i| pins.get(i)).and_then(Option::as_ref)
            .is_some_and(|entry| entry.pin.path.parent() == Some(directory))
        {
            return Err(ErrorKind::InvalidInput.into());
        }
        pins.try_reserve(1).map_err(|_| ErrorKind::OutOfMemory)?;
        let path = directory.join(id.to_string());
        let file = match fs::hard_link(source, &path) {
            Ok(()) => input,
            Err(error) if error.kind() == ErrorKind::CrossesDevices => {
                // Cache may be on another volume. Link only the complete
                // copy in the destination directory, never a partial file.
                let temp = directory.join(format!(".download-{}-{}", std::process::id(), id));
                let mut stage = Pin {
                    file: OpenOptions::new().write(true).create_new(true).mode(0o600).open(&temp)?,
                    path: temp,
                };
                let copied = (|| -> io::Result<()> {
                    if io::copy(&mut input, &mut stage.file)? != meta.len() || !stage.owns(&stage.path) {
                        return Err(ErrorKind::InvalidData.into());
                    }
                    fs::hard_link(&stage.path, &path)
                })();
                stage.undo();
                copied?;
                stage.file
            }
            Err(error) => return Err(error),
        };
        let pin = Pin { path, file };
        // No fallible step after publication: the private tempfile stays
        // caller-owned until the managed writer has registered this ticket.
        pins.push(Some(Entry { pin, previous }));
        Ok(pins.len() as i64)
    })
}

// Run on the original SQLite thread. A successful callback (including an
// ambiguous commit) only drops its pins. Before the owner publishes a new
// head, a failed UPDATE unwinds only that provisional pin, not the chain.
pub(super) fn settle(ticket: i64, rollback: bool, chain: bool) -> i32 {
    PINS.with(|pins| drain(&mut pins.borrow_mut(), ticket, chain, |pin| {
        !rollback || pin.undo()
    }))
}

#[cfg(test)]
mod tests {
    use super::*;

    fn add(slots: &mut Slots<&'static str>, pin: &'static str, previous: i64) -> i64 {
        slots.push(Some(Entry { pin, previous }));
        slots.len() as i64
    }

    #[test]
    fn one_sql_failure_does_not_unwind_an_earlier_pin() {
        let mut slots = Vec::new();
        let first = add(&mut slots, "first", 0);
        let failed_update = add(&mut slots, "uncommitted", first);
        let mut released = Vec::new();
        assert_eq!(drain(&mut slots, failed_update, false, |id| { released.push(id); true }), 0);
        assert_eq!(released, ["uncommitted"]);
        let last = add(&mut slots, "last", first);
        assert_eq!(drain(&mut slots, last, true, |id| { released.push(id); id != "last" }), 1);
        assert_eq!(released, ["uncommitted", "last", "first"]);
        assert!(slots.is_empty());
    }

    #[test]
    fn nested_writers_drain_only_their_transaction_in_reverse_order() {
        let mut slots = Vec::new();
        let a = add(&mut slots, "a1", 0);
        let b = add(&mut slots, "b1", 0);
        let b = add(&mut slots, "b2", b);
        let mut released = Vec::new();
        assert_eq!(drain(&mut slots, b, true, |id| { released.push(id); true }), 0);
        assert_eq!(released, ["b2", "b1"]);
        let a = add(&mut slots, "a2", a);
        assert_eq!(drain(&mut slots, a, true, |id| { released.push(id); true }), 0);
        assert_eq!(released, ["b2", "b1", "a2", "a1"]);
        assert!(slots.is_empty());
    }
}
