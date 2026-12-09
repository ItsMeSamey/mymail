//! Per-user presentation settings. Viewport clamps never alter remembered sizes.
use crate::reply::QuoteStyle;
use crate::calendar::InboxDateFormat;
use crate::store::{InboxSort, InboxAppearance, PreviewLines, SenderContext};
use smallthingz_native_ui::mail::adaptive_layout::PaneState;
use std::cell::Cell;
use std::fs::{self, File, OpenOptions};
use std::io::{self, Read, Write};
use std::os::unix::fs::OpenOptionsExt;
use std::path::{Path, PathBuf};

const KEY: &str = "pane-widths=";
const NAMES: &str = "show-correspondent-names=";
const ORDER: &str = "sender-above-subject=";
const LINES: &str = "preview-lines=";
const DATE: &str = "inbox-date-format=";
const LIMIT: u64 = 16 * 1024;

pub(super) struct PanePrefs {
    path: Option<PathBuf>,
    initial: (f32, f32),
    appearance: Cell<InboxAppearance>,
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
            appearance: Cell::new(InboxAppearance {
                sender_first: setting(&data, ORDER).unwrap_or(false),
                show_correspondent_names: setting(&data, NAMES).unwrap_or(InboxAppearance::default().show_correspondent_names),
                preview_lines: setting(&data, LINES).and_then(PreviewLines::new).unwrap_or_default(),
                date_format: setting(&data, DATE).and_then(InboxDateFormat::from_index).unwrap_or_default(),
            }),
        }
    }

    pub(super) fn appearance(&self) -> InboxAppearance { self.appearance.get() }

    pub(super) fn set_sender_first(&self, value: bool) -> io::Result<()> {
        self.set_key(ORDER, if value { "true" } else { "false" })?;
        self.appearance.set(InboxAppearance { sender_first: value, ..self.appearance() });
        Ok(())
    }

    pub(super) fn sender_context(show_names: bool) -> SenderContext {
        SenderContext { show_names, unknown_sender: crate::catalog::StockLabel::UnknownSender.label(super::captions::catalogs()) }
    }

    pub(super) fn set_correspondent_names(&self, value: bool) -> io::Result<()> {
        self.set_key(NAMES, if value { "true" } else { "false" })?;
        self.appearance.set(InboxAppearance { show_correspondent_names: value, ..self.appearance() });
        Ok(())
    }

    pub(super) fn set_preview_lines(&self, value: PreviewLines) -> io::Result<()> {
        self.set_key(LINES, &value.get().to_string())?;
        self.appearance.set(InboxAppearance { preview_lines: value, ..self.appearance() });
        Ok(())
    }

    pub(super) fn set_date_format(&self, value: InboxDateFormat) -> io::Result<()> {
        self.set_key(DATE, &value.index().to_string())?;
        self.appearance.set(InboxAppearance { date_format: value, ..self.appearance() });
        Ok(())
    }

    pub(super) fn order_key(app: &crate::App) -> Result<String, String> {
        let mut key = app.inbox_order_pref_key()?;
        key.push('=');
        Ok(key)
    }

    pub(super) fn quote_key(app: &crate::App) -> Result<String, String> {
        let mut key = app.admitted_preference_name("reply-quote-style-")?;
        key.push('=');
        Ok(key)
    }

    pub(super) fn parse_quote(value: Option<&str>) -> Option<QuoteStyle> {
        match value { None | Some("prefix") => Some(QuoteStyle::Prefix), Some("header") => Some(QuoteStyle::Header), _ => None }
    }

    // Keep the exact observed value, not just the parsed style: two different
    // damaged values are different offers too. read() bounds the complete file.
    pub(super) fn read_quote(&self, key: &str) -> Result<Option<Box<str>>, String> {
        let Some(path) = &self.path else { return Ok(None); };
        let data = read(path).map_err(|e| format!("Could not read presentation setting: {e}"))?;
        Ok(data.lines().rev().find_map(|l| l.strip_prefix(key)).map(Box::from))
    }

    pub(super) fn effective_quote(&self, key: &str) -> (QuoteStyle, Option<String>) {
        match self.read_quote(key).map(|raw| Self::parse_quote(raw.as_deref())) {
            Ok(Some(style)) => (style, None),
            Ok(None) => (QuoteStyle::Prefix, Some("Could not read presentation setting: Invalid reply quote style".into())),
            Err(error) => (QuoteStyle::Prefix, Some(error)),
        }
    }

    pub(super) fn save_quote(&self, key: &str, seen: Option<&str>, style: QuoteStyle) -> Result<(), String> {
        let value = match style { QuoteStyle::Prefix => "prefix", QuoteStyle::Header => "header" };
        self.update_key(key, Some(value), |old| old == seen)
            .map_err(|e| format!("Could not save presentation setting: {e}"))
    }

    fn read_sort(&self, key: &str) -> io::Result<InboxSort> {
        let Some(path) = &self.path else { return Ok(InboxSort::default()); };
        let data = read(path)?;
        match data.lines().rev().find_map(|line| line.strip_prefix(key)) {
            None => Ok(InboxSort::default()),
            Some(v) => v.parse::<u16>().ok()
                .filter(|_| v == "0" || v.as_bytes().first().is_some_and(|&b| matches!(b, b'1'..=b'9')))
                .and_then(InboxSort::decode)
                .ok_or_else(|| io::Error::new(io::ErrorKind::InvalidData, "Invalid date order")),
        }
    }

    pub(super) fn save_sort(&self, key: &str, sort: InboxSort) -> Result<(), String> {
        self.set_key(key, &sort.encode().to_string())
            .map_err(|e| format!("Could not save presentation setting: {e}"))
    }

    // The domain retains legacy date directions and normalizes any unsupported
    // stored criterion without rewriting the saved choice.
    fn restore_sort(&self, app: &mut crate::App) -> Result<(), String> {
        if app.store.is_none() { return Ok(()); }
        Self::order_key(app)
            .and_then(|key| self.read_sort(&key).map_err(|e| format!("Could not read presentation setting: {e}")))
            .and_then(|sort| app.set_inbox_sort(sort))
    }

    pub(super) fn restore_account(&self, app: &mut crate::App) {
        // Only run on a new account, before its date order seeks the page.
        let context = Self::sender_context(self.appearance().show_correspondent_names);
        // Set the actual row display policy before opening a preferred folder
        // or restoring this account's sort. Startup never writes preferences.
        if let Err(error) = app.set_sender_context_with(context, None, || Ok(())) {
            app.set_notice(error);
            return;
        }
        let startup = (|| {
            if !app.startup_folder_available() { return Ok(()); }
            let key = format!("{}=", app.startup_folder_pref_key()?);
            let data = match self.path.as_deref() {
                Some(path) => read(path).map_err(|error| format!("Could not read presentation setting: {error}"))?,
                None => String::new(),
            };
            match app.restore_startup_folder(data.lines().rev().find_map(|s| s.strip_prefix(key.as_str())))? {
                crate::startup_folder::RestoreOutcome::Ready => Ok(()),
                crate::startup_folder::RestoreOutcome::FolderNotFound =>
                    Err(crate::catalog::StockLabel::FolderNotFound.label(super::captions::catalogs()).to_owned()),
            }
        })();
        match (startup, self.restore_sort(app)) {
            (Err(first), Err(second)) if first != second => app.set_notice(format!("{first}\n{second}")),
            (Err(error), _) | (_, Err(error)) => app.set_notice(error),
            (Ok(()), Ok(())) => {}
        }
    }

    pub(super) fn save_startup_folder(&self, key: &str, value: Option<&str>) -> Result<(), String> {
        self.replace_key(&format!("{key}="), value)
            .map_err(|e| format!("Could not save presentation setting: {e}"))
    }

    fn set_key(&self, key: &str, value: &str) -> io::Result<()> {
        self.replace_key(key, Some(value))
    }
    fn replace_key(&self, key: &str, value: Option<&str>) -> io::Result<()> {
        self.update_key(key, value, |_| true)
    }
    fn update_key(&self, key: &str, value: Option<&str>, current: impl FnOnce(Option<&str>) -> bool) -> io::Result<()> {
        let path = self.path.as_deref().ok_or_else(|| io::Error::other("no presentation settings directory"))?;
        let _guard = lock_parent(path)?;
        let original = read(path)?;
        let old = original.lines().rev().find_map(|line| line.strip_prefix(key));
        if !current(old) { return Err(io::Error::other("The setting changed. Choose again.")); }
        if old == value { return Ok(()); }
        write_key(path, &original, key, value)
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
        let saved = widths(&original);
        let (folders, feed) = saved.unwrap_or(self.initial);
        // Another window may have resized the other divider since this one opened.
        let folders = if current.0 == self.initial.0 { folders } else { current.0 };
        let feed = if current.1 == self.initial.1 { feed } else { current.1 };
        if saved == Some((folders, feed)) { return Ok(()); }
        write_key(path, &original, KEY, Some(&format!("{folders} {feed}")))
    }
}

fn setting<T: std::str::FromStr>(data: &str, key: &str) -> Option<T> {
    data.lines().rev().find_map(|line| line.strip_prefix(key)?.parse().ok())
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

fn write_key(path: &Path, original: &str, key: &str, value: Option<&str>) -> io::Result<()> {
    let mut data = String::with_capacity(original.len() + 48);
    for line in original
        .split_inclusive('\n')
        .filter(|l| !l.starts_with(key))
    {
        data.push_str(line);
    }
    if let Some(value) = value {
        if !data.is_empty() && !data.ends_with('\n') { data.push('\n'); }
        use std::fmt::Write as _;
        writeln!(data, "{key}{value}").unwrap();
    }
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
    use crate::store::DateOrder;

    #[test]
    fn quote_style_is_bound_to_the_admitted_file_and_the_value_shown() {
        use QuoteStyle::{Header, Prefix};
        let a = crate::tests::Fixture::new();
        let b = crate::tests::Fixture::new();
        a.populate(); b.populate();
        let first = crate::App::open(&a.path());
        let second = crate::App::open(&b.path());
        let ka = PanePrefs::quote_key(&first).unwrap();
        let kb = PanePrefs::quote_key(&second).unwrap();
        assert_ne!(ka, kb);
        let path = a.path().with_file_name("presentation.conf");
        let prefs = PanePrefs::load(&mut PaneState::default(), Some(path.clone()));
        prefs.save_quote(&ka, None, Header).unwrap();
        assert_eq!(prefs.effective_quote(&kb), (Prefix, None));
        assert!(prefs.save_quote(&ka, None, Prefix).is_err());
        assert_eq!(prefs.effective_quote(&ka), (Header, None));
        let corrupt = format!("{ka}header\n{kb}invalid\n");
        std::fs::write(&path, &corrupt).unwrap();
        let (fallback, notice) = prefs.effective_quote(&kb);
        assert_eq!(fallback, Prefix);
        assert!(notice.is_some());
        let offered = prefs.read_quote(&kb).unwrap();
        assert_eq!(offered.as_deref(), Some("invalid"));
        assert_eq!(std::fs::read_to_string(&path).unwrap(), corrupt);
        let newer = format!("{ka}header\n{kb}still-invalid\n");
        std::fs::write(&path, &newer).unwrap(); // another writer while the menu is open
        assert!(prefs.save_quote(&kb, offered.as_deref(), Header).is_err());
        assert_eq!(std::fs::read_to_string(&path).unwrap(), newer);
        let offered = prefs.read_quote(&kb).unwrap();
        prefs.save_quote(&kb, offered.as_deref(), Prefix).unwrap(); // explicit repair of this value
        assert_eq!(prefs.effective_quote(&kb), (Prefix, None));
        assert_eq!(prefs.effective_quote(&ka), (Header, None));
        std::fs::rename(b.path(), a.path()).unwrap();
        assert!(PanePrefs::quote_key(&first).is_err());
    }

    #[test]
    fn date_order_is_scoped_to_the_selected_profile_and_corruption_never_changes_that_file() {
        let a = crate::tests::Fixture::new();
        let b = crate::tests::Fixture::new();
        a.populate(); b.populate();
        let path = a.path().with_file_name("presentation.conf");
        let load = || PanePrefs::load(&mut PaneState::default(), Some(path.clone()));
        let prefs = load();
        let alias = a.path().with_file_name("selected.db");
        std::os::unix::fs::symlink(a.path(), &alias).unwrap();
        let selected = crate::App::open(&alias);
        let a_key = PanePrefs::order_key(&selected).unwrap();
        let mut other = crate::App::open(&b.path());
        let b_key = PanePrefs::order_key(&other).unwrap();
        // Changing the alias even after admission cannot publish A's preference
        // under B's name, nor can a new action capture B for the old window.
        fs::remove_file(&alias).unwrap();
        std::os::unix::fs::symlink(b.path(), &alias).unwrap();
        assert!(PanePrefs::order_key(&selected).is_err());
        prefs.save_sort(&a_key, InboxSort::default().with_order(DateOrder::EarliestFirst)).unwrap();
        assert_eq!(load().read_sort(&a_key).unwrap().order(), DateOrder::EarliestFirst);
        assert_eq!(load().read_sort(&b_key).unwrap().order(), DateOrder::LatestFirst);
        // Subject and its reverse bit must round-trip through the same
        // per-account record without changing the other account's order.
        let subject = InboxSort::default().choose(crate::store::SortField::Subject).with_order(DateOrder::EarliestFirst);
        prefs.save_sort(&a_key, subject).unwrap();
        let mut reopened = crate::App::open(&a.path());
        load().restore_account(&mut reopened);
        if reopened.sort_field_available(crate::store::SortField::Subject) {
            assert_eq!(reopened.inbox_sort(), subject);
        } else {
            assert_eq!(reopened.inbox_sort().field(), crate::store::SortField::Date);
            assert_eq!(reopened.date_order(), DateOrder::LatestFirst);
        }
        assert_eq!(load().read_sort(&a_key).unwrap(), subject); // no fallback write
        assert_eq!(load().read_sort(&b_key).unwrap(), InboxSort::default());
        let mut contents = read(&path).unwrap();
        contents.push_str(&format!("{b_key}invalid\n"));
        fs::write(&path, &contents).unwrap();
        load().restore_account(&mut other);
        assert!(other.store.is_some());
        assert_eq!(other.date_order(), DateOrder::LatestFirst);
        assert!(matches!(other.status, crate::AppStatus::Notice(ref s) if s.starts_with("Could not read presentation setting:")));
        assert_eq!(read(&path).unwrap(), contents);
    }

    #[test]
    fn sort_preferences_accept_old_and_widened_decimal_values_but_not_malformed_fields() {
        use crate::store::SortField::{Attachment, Sender};
        let f = crate::tests::Fixture::new();
        let path = f.path().with_file_name("presentation.conf");
        let prefs = PanePrefs::load(&mut PaneState::default(), Some(path.clone()));
        let key = "inbox-date-order-0123=";
        for old in [0,1,4,37,63,128,192,243] {
            fs::write(&path, format!("{key}{old}\n")).unwrap();
            assert_eq!(prefs.read_sort(key).unwrap(), InboxSort::decode(old).unwrap());
        }
        let sort = InboxSort::default().choose(Attachment).with_order(DateOrder::EarliestFirst);
        assert!(sort.encode() > u16::from(u8::MAX));
        prefs.save_sort(key, sort).unwrap();
        assert_eq!(prefs.read_sort(key).unwrap(), sort);
        let sender = sort.choose(Sender).with_order(DateOrder::EarliestFirst);
        prefs.save_sort(key, sender).unwrap();
        assert_eq!(prefs.read_sort(key).unwrap(), sender);
        for bad in ["+256", "0256", " 256", "256x", "-1", "4096", "65536"] {
            let contents = format!("{key}{bad}\n");
            fs::write(&path, &contents).unwrap();
            assert!(prefs.read_sort(key).is_err());
            assert_eq!(fs::read_to_string(&path).unwrap(), contents);
        }
    }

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
    fn date_uses_the_same_serialized_file_and_invalid_values_leave_the_default() {
        let f = crate::tests::Fixture::new();
        let path = f.path().with_file_name("presentation.conf");
        fs::write(&path, format!("{DATE}3\n{ORDER}true\n{LINES}6\n{KEY}160 350\n")).unwrap();
        let load = || PanePrefs::load(&mut PaneState::default(), Some(path.clone()));
        let prefs = load();
        assert_eq!(prefs.appearance().date_format, InboxDateFormat::Contextual);
        prefs.set_date_format(InboxDateFormat::Iso).unwrap();
        let owner = lock_parent(&path).unwrap();
        assert!(prefs.set_date_format(InboxDateFormat::Full).is_err());
        assert_eq!(prefs.appearance().date_format, InboxDateFormat::Iso);
        assert_eq!(load().appearance(), prefs.appearance());
        assert_eq!(widths(&read(&path).unwrap()), Some((160., 350.)));
        assert!(prefs.appearance().sender_first);
        assert_eq!(prefs.appearance().preview_lines.get(), 6);
        drop(owner);
    }

    #[test]
    fn names_use_the_stock_default_and_do_not_overwrite_an_independent_writer() {
        let f = crate::tests::Fixture::new();
        let path = f.path().with_file_name("presentation.conf");
        fs::write(&path, format!("{NAMES}invalid\n{ORDER}true\n{KEY}160 350\n")).unwrap();
        let load = || PanePrefs::load(&mut PaneState::default(), Some(path.clone()));
        let first = load();
        assert!(first.appearance().show_correspondent_names);
        let second = load();
        second.set_preview_lines(PreviewLines::new(4).unwrap()).unwrap();
        first.set_correspondent_names(false).unwrap();
        let restored = load().appearance();
        assert!(!restored.show_correspondent_names && restored.sender_first);
        assert_eq!(restored.preview_lines.get(), 4);
        let before = read(&path).unwrap();
        let _lock = lock_parent(&path).unwrap();
        assert_eq!(first.set_correspondent_names(true).unwrap_err().kind(), io::ErrorKind::WouldBlock);
        assert!(!first.appearance().show_correspondent_names);
        assert_eq!(read(&path).unwrap(), before);
        assert_eq!(widths(&before), Some((160., 350.)));
    }

    #[test]
    fn preview_limits_persist_independently_of_widths_and_order() {
        use crate::tests::Fixture;
        let fixture = Fixture::new();
        let path = fixture.path().with_file_name("presentation.conf");
        let mut state = PaneState::default();
        for raw in ["7", "-1", "999", "bad"] {
            fs::write(&path, format!("{ORDER}true\n{LINES}{raw}\n{KEY}160 350\nother=keep\n")).unwrap();
            let prefs = PanePrefs::load(&mut state, Some(path.clone()));
            assert_eq!(prefs.appearance().preview_lines.get(), 2);
            assert!(prefs.appearance().sender_first);
        }
        let prefs = PanePrefs::load(&mut state, Some(path.clone()));
        for n in 0..=6 {
            prefs.set_preview_lines(PreviewLines::new(n).unwrap()).unwrap();
            let fresh = PanePrefs::load(&mut state, Some(path.clone()));
            assert_eq!(fresh.appearance(), prefs.appearance());
            assert_eq!(state.remembered_widths(), (160., 350.));
        }
        let other = lock_parent(&path).unwrap();
        let bytes = fs::read(&path).unwrap();
        assert_eq!(prefs.set_preview_lines(PreviewLines::new(1).unwrap()).unwrap_err().kind(), io::ErrorKind::WouldBlock);
        assert_eq!(fs::read(&path).unwrap(), bytes);
        assert_eq!(prefs.appearance().preview_lines.get(), 6);
        drop(other);
        prefs.set_sender_first(false).unwrap();
        state.restore_widths(165., 348.);
        prefs.close(&state).unwrap();
        assert_eq!(read(&path).unwrap(), "other=keep\npreview-lines=6\nsender-above-subject=false\npane-widths=165 348\n");
    }

    #[test]
    fn windows_resizing_different_dividers_preserve_both_choices() {
        let fixture = crate::tests::Fixture::new();
        let path = fixture.path().with_file_name("presentation.conf");
        for feed_first in [false, true] {
            fs::write(&path, "other=keep\npane-widths=160 350\n").unwrap();
            let mut folders = PaneState::default();
            let mut feed = PaneState::default();
            let a = PanePrefs::load(&mut folders, Some(path.clone()));
            let b = PanePrefs::load(&mut feed, Some(path.clone()));
            folders.restore_widths(147.5, 350.);
            feed.restore_widths(160., 395.);
            let ((first, first_state), (second, second_state)) = if feed_first { ((&b, &feed), (&a, &folders)) }
                else { ((&a, &folders), (&b, &feed)) };
            first.close(first_state).unwrap();
            let before = read(&path).unwrap();
            let guard = lock_parent(&path).unwrap();
            assert_eq!(second.close(second_state).unwrap_err().kind(), io::ErrorKind::WouldBlock);
            assert_eq!(read(&path).unwrap(), before);
            drop(guard);
            second.close(second_state).unwrap();
            assert_eq!(read(&path).unwrap(), "other=keep\npane-widths=147.5 395\n");
            let mut restored = PaneState::default();
            PanePrefs::load(&mut restored, Some(path.clone()));
            assert_eq!(restored.remembered_widths(), (147.5, 395.));
        }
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
        assert!(!prefs.appearance().sender_first);
        prefs.set_sender_first(true).unwrap();
        state.restore_widths(125.5, 350.);
        prefs.close(&state).unwrap();
        let mut reopened = PaneState::default();
        let prefs = PanePrefs::load(&mut reopened, Some(path.clone()));
        assert_eq!(reopened.remembered_widths(), (125.5, 350.));
        assert!(prefs.appearance().sender_first);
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
        assert!(prefs.appearance().sender_first);
        drop(other);
        prefs.set_sender_first(false).unwrap();
        assert_eq!(read(&path).unwrap(), "# retained\nother=true\npane-widths=143 351\nsender-above-subject=false\n");
        prefs.close(&reopened).unwrap();
        assert_eq!(read(&path).unwrap(), "# retained\nother=true\nsender-above-subject=false\npane-widths=160 400\n");
        fs::write(&path, vec![0; LIMIT as usize + 1]).unwrap();
        assert!(prefs.set_sender_first(true).is_err());
        assert!(!prefs.appearance().sender_first);
        assert_eq!(fs::metadata(&path).unwrap().len(), LIMIT + 1);
        fs::remove_dir_all(dir).unwrap();
    }
}
