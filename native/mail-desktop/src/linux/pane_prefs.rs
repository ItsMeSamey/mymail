//! Per-user presentation settings. Viewport clamps never alter remembered sizes.
use smallthingz_native_ui::mail::adaptive_layout::PaneState;
use std::cell::Cell;
use std::fs::{self, File, OpenOptions};
use std::io::{self, Read, Write};
use std::os::unix::fs::OpenOptionsExt;
use std::path::{Path, PathBuf};

const KEY: &str = "pane-widths=";
const ORDER: &str = "sender-above-subject=";
const LIMIT: u64 = 16 * 1024;

pub(super) struct PanePrefs {
    path: Option<PathBuf>,
    initial: (f32, f32),
    sender_first: Cell<bool>,
}

impl PanePrefs {
    pub(super) fn prime(state: &mut PaneState) -> Self {
        let absolute = |key| {
            std::env::var_os(key)
                .map(PathBuf::from)
                .filter(|p| p.is_absolute())
        };
        let path = absolute("XDG_CONFIG_HOME")
            .or_else(|| absolute("HOME").map(|p| p.join(".config")))
            .map(|p| p.join("app.smallthings.email/presentation.conf"));
        Self::load(state, path)
    }

    fn load(state: &mut PaneState, path: Option<PathBuf>) -> Self {
        let data = path.as_deref().and_then(|p| read(p).ok()).unwrap_or_default();
        if let Some((folders, feed)) = widths(&data) {
            state.restore_widths(folders, feed);
        }
        Self {
            path,
            initial: state.remembered_widths(),
            sender_first: Cell::new(order(&data).unwrap_or(false)),
        }
    }

    pub(super) fn sender_first(&self) -> bool { self.sender_first.get() }

    pub(super) fn set_sender_first(&self, value: bool) -> io::Result<()> {
        let path = self.path.as_deref().ok_or_else(|| io::Error::other("no presentation settings directory"))?;
        let _guard = lock_parent(path)?;
        let original = read(path)?;
        if order(&original) != Some(value) {
            write_key(path, &original, ORDER, if value { "true" } else { "false" })?;
        }
        self.sender_first.set(value);
        Ok(())
    }

    pub(super) fn close(&self, state: &PaneState) -> io::Result<()> {
        let current = state.remembered_widths();
        if current == self.initial {
            return Ok(());
        }
        let Some(path) = self.path.as_deref() else {
            return Ok(());
        };
        // Reread to retain unrelated settings changed since this window opened.
        let _guard = lock_parent(path)?;
        let original = read(path)?;
        if widths(&original) == Some(current) {
            return Ok(());
        }
        write_key(path, &original, KEY, &format!("{} {}", current.0, current.1))
    }
}

fn order(data: &str) -> Option<bool> {
    data.lines().rev().find_map(|line| line.strip_prefix(ORDER)?.parse().ok())
}

// The conf inode changes at rename. Lock the stable per-user settings directory
// across read/modify/replace instead; readers need no lock and GTK never waits.
fn lock_parent(path: &Path) -> io::Result<File> {
    let parent = path.parent().ok_or_else(|| io::Error::other("invalid presentation settings path"))?;
    fs::create_dir_all(parent)?;
    let dir = File::open(parent)?;
    crate::linux_platform::try_exclusive(&dir)?;
    Ok(dir)
}

fn write_key(path: &Path, original: &str, key: &str, value: &str) -> io::Result<()> {
    let mut data = String::with_capacity(original.len() + 48);
    for line in original
        .split_inclusive('\n')
        .filter(|l| !l.starts_with(key))
    {
        data.push_str(line);
    }
    if !data.is_empty() && !data.ends_with('\n') {
        data.push('\n');
    }
    use std::fmt::Write as _;
    writeln!(data, "{key}{value}").unwrap();
    if data.len() as u64 > LIMIT {
        return Err(io::Error::other("presentation settings too large"));
    }
    let parent = path.parent().unwrap();
    for n in 0..16 {
        let temp = parent.join(format!(".presentation.{}.{n}", std::process::id()));
        let mut file = match OpenOptions::new()
            .write(true)
            .create_new(true)
            .mode(0o600)
            .open(&temp)
        {
            Err(e) if e.kind() == io::ErrorKind::AlreadyExists => continue,
            result => result?,
        };
        let result = file
            .write_all(data.as_bytes())
            .and_then(|()| fs::rename(&temp, path));
        if result.is_err() {
            let _ = fs::remove_file(temp);
        }
        return result;
    }
    Err(io::Error::other(
        "cannot reserve presentation settings temporary file",
    ))
}

fn read(path: &Path) -> io::Result<String> {
    match fs::symlink_metadata(path) {
        Err(e) if e.kind() == io::ErrorKind::NotFound => return Ok(String::new()),
        Ok(m) if !m.is_file() || m.len() > LIMIT => {
            return Err(io::Error::other("invalid presentation settings file"))
        }
        result => {
            result?;
        }
    }
    let mut data = String::new();
    File::open(path)?
        .take(LIMIT + 1)
        .read_to_string(&mut data)?;
    if data.len() as u64 > LIMIT {
        return Err(io::Error::other("presentation settings too large"));
    }
    Ok(data)
}

fn widths(data: &str) -> Option<(f32, f32)> {
    let valid = |s: &str| s.parse::<f32>().ok().filter(|v| v.is_finite() && *v > 0.0);
    data.lines().rev().find_map(|line| {
        let mut parts = line.strip_prefix(KEY)?.split_ascii_whitespace();
        let pair = (valid(parts.next()?)?, valid(parts.next()?)?);
        parts.next().is_none().then_some(pair)
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn validates_pairs() {
        for pair in ["0 24", "-1 25", "NaN 21", "120 inf", "35", "35 47 59"] {
            assert_eq!(widths(&format!("{KEY}{pair}")), None);
        }
        assert_eq!(
            widths("other=3\npane-widths=150.5 321\n"),
            Some((150.5, 321.0))
        );
    }

    #[test]
    fn close_only_writes_changed_widths_and_retains_other_settings() {
        let dir = std::env::temp_dir().join(format!(
            "mail-pane-test-{}-{}",
            std::process::id(),
            std::time::SystemTime::now()
                .duration_since(std::time::UNIX_EPOCH)
                .unwrap()
                .as_nanos()
        ));
        let path = dir.join("presentation.conf");
        let mut state = PaneState::default();
        let prefs = PanePrefs::load(&mut state, Some(path.clone()));
        prefs.close(&state).unwrap();
        assert!(!dir.exists());
        assert!(!prefs.sender_first());
        prefs.set_sender_first(true).unwrap();
        state.restore_widths(125.5, 350.);
        prefs.close(&state).unwrap();
        let mut reopened = PaneState::default();
        let prefs = PanePrefs::load(&mut reopened, Some(path.clone()));
        assert_eq!(reopened.remembered_widths(), (125.5, 350.));
        assert!(prefs.sender_first());
        fs::write(&path, "pane-widths=125.5 350\n# retained\nother=true\nsender-above-subject=true").unwrap();
        reopened.restore_widths(143., 351.);
        prefs.close(&reopened).unwrap();
        assert_eq!(
            read(&path).unwrap(),
            "# retained\nother=true\nsender-above-subject=true\npane-widths=143 351\n"
        );
        let other = lock_parent(&path).unwrap(); // another writer holds the stable directory, not the replaced INI
        let before = read(&path).unwrap();
        reopened.restore_widths(160., 400.);
        assert_eq!(prefs.close(&reopened).unwrap_err().kind(), io::ErrorKind::WouldBlock);
        assert_eq!(prefs.set_sender_first(false).unwrap_err().kind(), io::ErrorKind::WouldBlock);
        assert_eq!(read(&path).unwrap(), before);
        assert!(prefs.sender_first());
        drop(other);
        prefs.set_sender_first(false).unwrap();
        assert_eq!(read(&path).unwrap(), "# retained\nother=true\npane-widths=143 351\nsender-above-subject=false\n");
        prefs.close(&reopened).unwrap();
        assert_eq!(read(&path).unwrap(), "# retained\nother=true\nsender-above-subject=false\npane-widths=160 400\n");
        fs::write(&path, vec![0; LIMIT as usize + 1]).unwrap();
        assert!(prefs.set_sender_first(true).is_err());
        assert!(!prefs.sender_first());
        assert_eq!(fs::metadata(&path).unwrap().len(), LIMIT + 1);
        fs::remove_dir_all(dir).unwrap();
    }
}
