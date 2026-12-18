//! Exercise the packaged GTK controls on an isolated display, bus, and profile.
use std::env;
use std::ffi::{c_char, c_int, c_uint, c_void, CStr, OsString};
use std::fs;
use std::os::unix::fs::PermissionsExt;
use std::path::{Path, PathBuf};
use std::process::Command;
use std::ptr::{null_mut, NonNull};
use std::thread;
use std::time::{Duration, Instant};

use crate::{fixture_exe, KillOnDrop, Result};

const TOGGLE: &str = "Run Email in the background";
const CHECKED: c_int = 4;
const SENSITIVE: c_int = 24;
const SHOWING: c_int = 25;

#[link(name = "libatspi.so.0", kind = "dylib", modifiers = "+verbatim")]
unsafe extern "C" {
    fn atspi_init() -> c_int;
    fn atspi_exit() -> c_int;
    fn atspi_get_desktop(index: c_int) -> *mut c_void;
    fn atspi_accessible_get_process_id(node: *mut c_void, error: *mut *mut c_void) -> c_uint;
    fn atspi_accessible_get_name(node: *mut c_void, error: *mut *mut c_void) -> *mut c_char;
    fn atspi_accessible_get_child_count(node: *mut c_void, error: *mut *mut c_void) -> c_int;
    fn atspi_accessible_get_child_at_index(
        node: *mut c_void,
        index: c_int,
        error: *mut *mut c_void,
    ) -> *mut c_void;
    fn atspi_accessible_get_state_set(node: *mut c_void) -> *mut c_void;
    fn atspi_state_set_contains(states: *mut c_void, state: c_int) -> c_int;
    fn atspi_accessible_get_action_iface(node: *mut c_void) -> *mut c_void;
    fn atspi_action_do_action(action: *mut c_void, index: c_int, error: *mut *mut c_void) -> c_int;
}

#[link(name = "libglib-2.0.so.0", kind = "dylib", modifiers = "+verbatim")]
unsafe extern "C" {
    fn g_free(value: *mut c_void);
    fn g_main_context_iteration(context: *mut c_void, may_block: c_int) -> c_int;
}

#[link(name = "libgobject-2.0.so.0", kind = "dylib", modifiers = "+verbatim")]
unsafe extern "C" {
    fn g_object_unref(object: *mut c_void);
}

/// A transfer-full GObject returned by libatspi.
struct Object(NonNull<c_void>);

impl Object {
    fn from_owned(raw: *mut c_void) -> Option<Self> {
        NonNull::new(raw).map(Self)
    }

    fn ptr(&self) -> *mut c_void {
        self.0.as_ptr()
    }

    fn children(&self) -> impl Iterator<Item = Self> + '_ {
        let count = unsafe { atspi_accessible_get_child_count(self.ptr(), null_mut()) };
        (0..count).filter_map(move |index| {
            Self::from_owned(unsafe {
                atspi_accessible_get_child_at_index(self.ptr(), index, null_mut())
            })
        })
    }

    fn has_name(&self, expected: &str) -> bool {
        let name = unsafe { atspi_accessible_get_name(self.ptr(), null_mut()) };
        if name.is_null() {
            return false;
        }
        let matched = unsafe { CStr::from_ptr(name).to_bytes() == expected.as_bytes() };
        unsafe { g_free(name.cast()) };
        matched
    }

    fn states(&self) -> Option<Self> {
        Self::from_owned(unsafe { atspi_accessible_get_state_set(self.ptr()) })
    }

    fn contains_state(&self, state: c_int) -> bool {
        unsafe { atspi_state_set_contains(self.ptr(), state) != 0 }
    }
}

impl Drop for Object {
    fn drop(&mut self) {
        unsafe { g_object_unref(self.ptr()) };
    }
}

struct Atspi;

impl Atspi {
    fn init() -> Result<Self> {
        let code = unsafe { atspi_init() };
        require(code == 0, format!("AT-SPI initialization failed ({code})"))?;
        Ok(Self)
    }
}

impl Drop for Atspi {
    fn drop(&mut self) {
        unsafe { atspi_exit() };
    }
}

fn walk(node: Object, name: &str) -> Option<Object> {
    if node.has_name(name) && node.states().is_some_and(|set| set.contains_state(SHOWING)) {
        return Some(node);
    }
    node.children().find_map(|child| walk(child, name))
}

fn application(pid: u32) -> Option<Object> {
    let desktop = Object::from_owned(unsafe { atspi_get_desktop(0) })?;
    let app = desktop.children().find(|app| unsafe {
        atspi_accessible_get_process_id(app.ptr(), null_mut()) == pid
    });
    app
}

fn find(pid: u32, name: &str) -> Option<Object> {
    walk(application(pid)?, name)
}

fn wait_for<T>(description: &str, mut observe: impl FnMut() -> Option<T>) -> Result<T> {
    let deadline = Instant::now() + Duration::from_secs(5);
    while Instant::now() < deadline {
        while unsafe { g_main_context_iteration(null_mut(), 0) } != 0 {}
        if let Some(result) = observe() {
            return Ok(result);
        }
        thread::sleep(Duration::from_millis(25));
    }
    Err(description.to_owned().into())
}

fn shown(pid: u32, name: &str) -> Result<Object> {
    wait_for(&format!("Control not shown: {name:?}"), || find(pid, name))
}

fn require(condition: bool, error: impl Into<String>) -> Result<()> {
    if condition {
        Ok(())
    } else {
        Err(error.into().into())
    }
}

fn press(pid: u32, name: &str) -> Result<()> {
    let control = shown(pid, name)?;
    require(
        control.states().is_some_and(|set| set.contains_state(SENSITIVE)),
        format!("Control not sensitive: {name:?}"),
    )?;
    let action = Object::from_owned(unsafe { atspi_accessible_get_action_iface(control.ptr()) })
        .ok_or_else(|| format!("Control has no action interface: {name:?}"))?;
    require(
        unsafe { atspi_action_do_action(action.ptr(), 0, null_mut()) } != 0,
        format!("Control rejected activation: {name:?}"),
    )
}

fn status(pid: u32, label: &str, checked: bool) -> Result<()> {
    shown(pid, label)?;
    let states = shown(pid, TOGGLE)?
        .states()
        .ok_or_else(|| format!("No toggle state for status {label:?}"))?;
    require(
        states.contains_state(CHECKED) == checked,
        format!("Wrong toggle checked state for {label:?}; expected {checked}"),
    )?;
    require(
        states.contains_state(SENSITIVE),
        format!("Toggle is insensitive for status {label:?}"),
    )
}

struct Email(KillOnDrop);

impl Email {
    fn id(&self) -> u32 {
        self.0.id()
    }
}

struct Fixture {
    email: PathBuf,
    manager: PathBuf,
    profile: PathBuf,
    unit: PathBuf,
}

impl Fixture {
    fn private(email: &Path) -> Result<Self> {
        let home = env::var_os("HOME").map(PathBuf::from);
        let expected_home = env::var_os("MAIL_SERVICE_TEST_HOME").map(PathBuf::from);
        require(
            home.as_ref().is_some_and(|path| path.is_absolute()) && home == expected_home,
            "Run through the Linux service settings fixture with a private home",
        )?;
        let home = home.ok_or("Missing fixture home")?;
        let config = home.join("config");
        require(
            home.canonicalize()? == home && is_mode_0700_dir(&home)?,
            "The fixture home must be a canonical mode-0700 directory",
        )?;
        for (variable, directory) in [
            ("XDG_CONFIG_HOME", "config"),
            ("XDG_DATA_HOME", "data"),
            ("XDG_CACHE_HOME", "cache"),
            ("XDG_STATE_HOME", "state"),
            ("XDG_RUNTIME_DIR", "run"),
        ] {
            let expected = home.join(directory);
            require(
                env::var_os(variable).as_deref() == Some(expected.as_os_str())
                    && !expected.is_symlink(),
                format!("{variable} is not within the private fixture home"),
            )?;
        }
        require(
            is_mode_0700_dir(&home.join("run"))?,
            "The fixture XDG runtime directory must have mode 0700",
        )?;
        for variable in ["DBUS_SESSION_BUS_ADDRESS", "DISPLAY"] {
            require(
                env::var_os(variable).is_some_and(|value| !value.is_empty()),
                format!("{variable} must be set by the private fixture launcher"),
            )?;
        }
        let manager = home.join("bin");
        require(
            manager.canonicalize()? == manager && manager.is_dir(),
            "Private manager must be the fixture home's bin directory",
        )?;
        require(
            manager.join("systemctl").canonicalize()? == fixture_exe()?,
            "Private systemctl must resolve to this fixture executable",
        )?;
        Ok(Self {
            email: email.canonicalize()?,
            manager,
            profile: home.join("fixture 100%.db"),
            unit: config.join("systemd/user/app.smallthings.email.service"),
        })
    }

    fn settings(&self) -> Result<Email> {
        // Never fall through to the real systemctl.
        let email = Email(KillOnDrop::spawn(Command::new(&self.email)
            .arg("--profile")
            .arg(&self.profile)
            .env("PATH", &self.manager)
            .env("MAIL_TEST_MANAGER", &self.manager))?);
        press(email.id(), "Settings")?;
        Ok(email)
    }

    fn commands(&self) -> Result<Vec<String>> {
        let contents = fs::read_to_string(self.manager.join("commands"))?;
        contents.lines().map(|line| {
            line.split_whitespace()
                .next()
                .map(str::to_owned)
                .ok_or_else(|| "Empty entry in private manager command log".into())
        }).collect()
    }

    fn expect_reads(&self, mut before: Vec<String>, count: usize, reason: &str) -> Result<()> {
        before.extend((0..count).map(|_| "show".to_owned()));
        let observed = self.commands()?;
        require(observed == before, format!("{reason}: expected {before:?}, saw {observed:?}"))
    }

    fn disabled(&self) -> Result<()> {
        for path in [self.unit.clone(), self.manager.join("enabled"), self.manager.join("running")] {
            require(!path.try_exists()?, format!("Service is not disabled: {} still exists", path.display()))?;
        }
        Ok(())
    }

    fn reopen_while_reading(&self) -> Result<()> {
        let before = self.commands()?;
        let hold = Marker::new(self.manager.join("hold-show"))?;
        let sampled = Marker(self.manager.join("sampled-show"));
        let running = Marker::new(self.manager.join("running"))?;
        let email = self.settings()?;
        let pid = email.id();
        wait_for("Manager did not sample the first visit", || sampled.0.exists().then_some(()))?;
        press(pid, "Settings")?;
        wait_for("Settings did not close", || {
            walk(application(pid)?, TOGGLE).is_none().then_some(())
        })?;
        running.remove()?;
        press(pid, "Settings")?;
        shown(pid, TOGGLE)?;
        hold.remove()?;
        status(pid, "Off", false)?;
        self.expect_reads(before, 2, "Reopening requires one fresh read")
    }

    fn exercise(&self) -> Result<()> {
        {
            let email = self.settings()?;
            let pid = email.id();
            status(pid, "Off", false)?;
            self.expect_reads(Vec::new(), 1, "Opening must read the service state")?;
            self.disabled()?;

            let fail_start = Marker::new(self.manager.join("fail-start"))?;
            press(pid, TOGGLE)?;
            status(pid, "Off\nCould not change the service.", false)?;
            self.disabled()?;
            require(
                self.commands()?.iter().any(|command| command == "start") && !fail_start.0.exists(),
                "The manager did not consume the injected start failure",
            )?;

            let before = self.commands()?;
            press(pid, "Retry")?;
            status(pid, "Off", false)?;
            self.expect_reads(before, 1, "Retry must not replay the failed write")?;
            press(pid, TOGGLE)?;
            status(pid, "Running", true)?;
            let contents = fs::read_to_string(&self.unit)?;
            require(
                contents.contains(r#" --background --profile ""#)
                    && contents.contains(r#"fixture\x20100%%.db""#),
                "Service unit did not preserve the escaped private profile path",
            )?;
        }

        let before = self.commands()?;
        {
            let email = self.settings()?;
            let pid = email.id();
            status(pid, "Running", true)?;
            self.expect_reads(before, 1, "Relaunch must not change registration")?;
            press(pid, TOGGLE)?;
            status(pid, "Off", false)?;
            self.disabled()?;
        }

        self.reopen_while_reading()
    }
}

fn is_mode_0700_dir(path: &Path) -> Result<bool> {
    let metadata = fs::symlink_metadata(path)?;
    Ok(metadata.is_dir() && metadata.permissions().mode() & 0o7777 == 0o700)
}

struct Marker(PathBuf);

impl Marker {
    fn new(path: PathBuf) -> Result<Self> {
        fs::write(&path, [])?;
        Ok(Self(path))
    }

    fn remove(&self) -> Result<()> {
        fs::remove_file(&self.0)?;
        Ok(())
    }
}

impl Drop for Marker {
    fn drop(&mut self) {
        let _ = fs::remove_file(&self.0);
    }
}

pub fn run(args: &[OsString]) -> Result<()> {
    let [email] = args else {
        return Err("usage: desktop fixture service-settings-inner /path/to/email".into());
    };
    let fixture = Fixture::private(Path::new(email))?;
    let _atspi = Atspi::init()?;
    fixture.exercise()
}
