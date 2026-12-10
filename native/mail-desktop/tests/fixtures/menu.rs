use crate::{fixture_exe, Result, TempDir};
use std::{env, ffi::{c_char, c_int, c_void, CStr, OsStr, OsString}, fs::{self, OpenOptions},
    io::Write, os::unix::{ffi::OsStrExt, fs::PermissionsExt}, path::{Path, PathBuf},
    process::{Command, Output}, ptr::null_mut, thread, time::{Duration, Instant}};

const APP: &str = "app.smallthings.email";
const ENTRY: &str = "app.smallthings.email.desktop";
const URI: &CStr = c"mailto:one+tag@example.invalid?subject=A%20%26%20B&cc=two@example.invalid";
const MARKER: &str = "MAIL_INSTALL_MARKER";
const STAMP: &[u8] = b"\0email-menu-fixture\0";

fn ensure(value: bool, message: &str) -> Result {
    if value { Ok(()) } else { Err(message.into()) }
}
fn ok(cmd: &mut Command) -> Result<Output> {
    let out = cmd.output()?;
    if !out.status.success() {
        return Err(format!("{cmd:?}: {}: {}", out.status, String::from_utf8_lossy(&out.stderr)).into());
    }
    Ok(out)
}
fn icon(data: &Path, size: usize) -> PathBuf {
    data.join(format!("icons/hicolor/{size}x{size}/apps/{APP}.png"))
}
fn validate(entry: &Path) -> Result {
    ok(Command::new("desktop-file-validate").arg(entry)).map(|_| ())
}
fn same(a: &Path, b: &Path) -> Result {
    ensure(fs::read(a)? == fs::read(b)?, &format!("{a:?} differs from {b:?}"))
}
fn assert_icons(data: &Path) -> Result {
    for size in [16, 20, 24, 32, 40, 48, 64, 128, 256] {
        let path = icon(data, size);
        let info = ok(Command::new("identify").args(["-format", "%m %w %h"]).arg(&path))?;
        ensure(info.stdout.as_slice() == format!("PNG {size} {size}").as_bytes(), &format!("wrong PNG size or format: {path:?}"))?;
        ok(Command::new("convert").arg(path).arg("null:"))?;
    }
    let ico = include_bytes!("../../windows-resources/email.ico");
    let count = u16::from_le_bytes([ico[4], ico[5]]) as usize;
    for layer in ico.get(6..6 + 16 * count).ok_or("truncated ICO directory")?.chunks_exact(16) {
        let size = if layer[0] == 0 { 256 } else { layer[0] as usize };
        let length = u32::from_le_bytes(layer[8..12].try_into()?) as usize;
        let start = u32::from_le_bytes(layer[12..16].try_into()?) as usize;
        let end = start.checked_add(length).ok_or("invalid ICO layer length")?;
        let path = icon(data, size);
        ensure(fs::read(&path)?.as_slice() == ico.get(start..end).ok_or("truncated ICO layer")?, &format!("wrong source bytes: {path:?}"))?;
    }
    Ok(())
}
fn absent(path: &Path) -> Result {
    match fs::symlink_metadata(path) {
        Err(e) if e.kind() == std::io::ErrorKind::NotFound => Ok(()),
        Err(e) => Err(e.into()),
        Ok(_) => Err(format!("unexpected path {path:?}").into()),
    }
}
fn with_prefix(installer: &Path, prefix: &Path, built: &Path) -> Command {
    let mut cmd = Command::new(installer);
    cmd.arg("--prefix").arg(prefix).arg("--binary").arg(built);
    cmd
}
fn marker_path(marker: &Path, suffix: &str) -> PathBuf {
    let mut name = marker.as_os_str().to_os_string();
    name.push(suffix);
    PathBuf::from(name)
}
fn marker_value(version: &str, name: &OsStr) -> Vec<u8> {
    let mut bytes = format!("{version}: ").into_bytes();
    bytes.extend_from_slice(name.as_bytes());
    bytes.push(b'\n');
    bytes
}
pub fn marker_mode(argv0: &OsStr, args: &[OsString]) -> Option<Result> {
    let marker = PathBuf::from(env::var_os(MARKER)?);
    if Path::new(argv0).file_name()? != "email" {
        return None;
    }
    Some((|| {
        let binary = fs::read(env::current_exe()?)?;
        let version = ["first", "updated"].into_iter().find(|version| {
            binary.strip_suffix(version.as_bytes()).is_some_and(|data| data.ends_with(STAMP))
        }).ok_or("installed marker fixture has no version stamp")?;
        fs::write(&marker, marker_value(version, argv0))?;
        let tmp = marker_path(&marker, ".args.tmp");
        let mut out = fs::File::create(&tmp)?;
        for arg in args {
            out.write_all(arg.as_bytes())?;
            out.write_all(b"\n")?;
        }
        drop(out);
        fs::rename(tmp, marker_path(&marker, ".args"))?;
        Ok(())
    })())
}
fn assert_marker(marker: &Path, prefix: &Path, version: &str) -> Result {
    ensure(fs::read(marker)? == marker_value(version, prefix.join("bin/email").as_os_str()), "wrong marker version or executable path")
}
fn check_install(fixture: &Path, home: &Path, prefix: &Path, data: &Path, marker: &Path, version: &str) -> Result {
    validate(&prefix.join("share/applications").join(ENTRY))?;
    let dirs = env::join_paths([prefix.join("share"), PathBuf::from("/usr/share")])?;
    ok(Command::new(fixture).arg("menu-check").env("HOME", home).env("XDG_CONFIG_HOME", home.join(".config")).env("XDG_DATA_HOME", data).env("XDG_DATA_DIRS", dirs).env(MARKER, marker))?;
    assert_marker(marker, prefix, version)
}

pub fn run(installer: &Path) -> Result {
    let installer = fs::canonicalize(installer)?;
    let fixture = fixture_exe()?;
    let temp = TempDir::new("menu")?;
    let tmp = temp.path();
    let home = tmp.join("test home");
    let data = tmp.join("menu data");
    let entry = data.join("applications").join(ENTRY);
    ok(Command::new(&installer).env("HOME", &home).env("XDG_DATA_HOME", &data))?;
    let bytes = fs::read(&entry)?;
    ensure(bytes.as_slice() == include_bytes!("../../app.smallthings.email.desktop"), "desktop entry differs from source")?;
    validate(&entry)?;
    ensure(bytes.split(|b| *b == b'\n').any(|line| line == b"Icon=app.smallthings.email"), "entry uses wrong icon")?;
    assert_icons(&data)?;

    ok(Command::new(&installer).current_dir(tmp).env("HOME", &home).env("XDG_DATA_HOME", "relative"))?;
    ok(Command::new("diff").arg("-r").arg(&data).arg(home.join(".local/share")))?;
    absent(&tmp.join("relative"))?;
    let failed = Command::new(&installer).current_dir(tmp).env("HOME", "relative-home")
        .env("XDG_DATA_HOME", "relative-data").output()?;
    ensure(failed.status.code() == Some(2), "relative-only roots did not exit with code 2")?;
    ensure(String::from_utf8_lossy(&failed.stderr).contains("Set XDG_DATA_HOME or HOME to an absolute directory."), "wrong relative-only error")?;
    absent(&tmp.join("relative-home"))?;
    absent(&tmp.join("relative-data"))?;

    let home = tmp.join("other home");
    ok(Command::new(&installer).env("HOME", &home).env_remove("XDG_DATA_HOME"))?;
    ok(Command::new("diff").arg("-r").arg(&data).arg(home.join(".local/share")))?;

    let prefix = tmp.join("Email $\"Suite\"\x60β\\");
    let built = tmp.join("built email");
    let empty_data = tmp.join("empty data");
    let marker = tmp.join("launched");
    let installed = prefix.join("bin/email");
    for version in ["first", "updated"] {
        fs::copy(&fixture, &built)?;
        let mut binary = OpenOptions::new().append(true).open(&built)?;
        binary.write_all(STAMP)?;
        binary.write_all(version.as_bytes())?;
        drop(binary);
        fs::set_permissions(&built, fs::Permissions::from_mode(0o755))?;
        ok(with_prefix(&installer, &prefix, &built).env("HOME", "relative-home").env("XDG_DATA_HOME", "relative-data"))?;
        same(&built, &installed)?;
        ok(Command::new(&installed).env(MARKER, &marker))?;
        assert_marker(&marker, &prefix, version)?;
        fs::remove_file(&marker)?;
        check_install(&fixture, &home, &prefix, &empty_data, &marker, version)?;
    }

    ok(&mut with_prefix(&installer, &built.join("child/../../canonical"), &built))?;
    same(&built, &tmp.join("canonical/bin/email"))?;
    for bad in ["percent%", "equal="] {
        let bad = tmp.join(bad);
        ensure(!with_prefix(&installer, &bad, &built).output()?.status.success(), "installer accepted unsupported prefix")?;
        absent(&bad)?;
    }
    fs::set_permissions(&built, fs::Permissions::from_mode(0o644))?;
    ensure(!with_prefix(&installer, &prefix, &built).output()?.status.success(), "installer accepted nonexecutable input")?;
    ensure(fs::metadata(&installed)?.permissions().mode() & 0o111 != 0, "installed file no longer executable")?;
    same(&built, &installed)?;

    let moved = tmp.join("moved suite");
    fs::rename(&prefix, &moved)?;
    fs::remove_file(&built)?;
    fs::remove_file(&marker)?;
    absent(&prefix)?;
    ok(&mut with_prefix(&installer, &moved, &moved.join("bin/email")))?;
    check_install(&fixture, &home, &moved, &empty_data, &marker, "updated")
}

type Obj = *mut c_void;
#[repr(C)]
struct List { data: Obj, next: *mut List, prev: *mut List }
#[link(name = "gio-2.0")]
extern "C" {
    fn g_desktop_app_info_new(id: *const c_char) -> Obj;
    fn g_desktop_app_info_get_filename(info: Obj) -> *const c_char;
    fn g_desktop_app_info_list_actions(info: Obj) -> *const *const c_char;
    fn g_desktop_app_info_launch_action(info: Obj, action: *const c_char, context: Obj);
    fn g_app_info_get_icon(info: Obj) -> Obj;
    fn g_app_info_supports_uris(info: Obj) -> c_int;
    fn g_app_info_get_supported_types(info: Obj) -> *const *const c_char;
    fn g_app_info_get_all_for_type(kind: *const c_char) -> *mut List;
    fn g_app_info_get_id(info: Obj) -> *const c_char;
    fn g_app_info_launch(info: Obj, files: *mut List, context: Obj, error: *mut Obj) -> c_int;
    fn g_app_info_launch_uris(info: Obj, uris: *mut List, context: Obj, error: *mut Obj) -> c_int;
}
#[link(name = "gtk-3")]
extern "C" {
    fn gtk_init_check(argc: *mut c_int, argv: *mut *mut *mut c_char) -> c_int;
    fn gtk_icon_theme_new() -> Obj;
    fn gtk_icon_theme_set_custom_theme(theme: Obj, name: *const c_char);
    fn gtk_icon_theme_lookup_by_gicon(theme: Obj, icon: Obj, size: c_int, flags: c_int) -> Obj;
    fn gtk_icon_info_get_filename(info: Obj) -> *const c_char;
    fn gtk_icon_info_load_icon(info: Obj, error: *mut Obj) -> Obj;
}
#[link(name = "gdk_pixbuf-2.0")]
extern "C" {
    fn gdk_pixbuf_get_width(pixbuf: Obj) -> c_int;
}
#[link(name = "glib-2.0")]
extern "C" {
    fn g_list_free(list: *mut List);
}
#[link(name = "gobject-2.0")]
extern "C" {
    fn g_object_unref(object: Obj);
}

struct Owned(Obj);
impl Owned {
    fn new(object: Obj, message: &'static str) -> Result<Self> {
        ensure(!object.is_null(), message)?;
        Ok(Self(object))
    }
}
impl Drop for Owned {
    fn drop(&mut self) { unsafe { g_object_unref(self.0) } }
}

unsafe fn matches_c(ptr: *const c_char, expected: &[u8]) -> bool {
    !ptr.is_null() && unsafe { CStr::from_ptr(ptr) }.to_bytes() == expected
}
unsafe fn contains_c(mut ptr: *const *const c_char, expected: &[u8]) -> bool {
    if ptr.is_null() { return false; }
    unsafe {
        while !(*ptr).is_null() {
            if matches_c(*ptr, expected) { return true; }
            ptr = ptr.add(1);
        }
    }
    false
}

fn expect_dispatch(marker: &Path, expected: &[u8], dispatch: impl FnOnce() -> Result) -> Result {
    match fs::remove_file(marker) {
        Ok(()) => {}
        Err(e) if e.kind() == std::io::ErrorKind::NotFound => {}
        Err(e) => return Err(e.into()),
    }
    dispatch()?;
    let deadline = Instant::now() + Duration::from_secs(3);
    while !marker.exists() && Instant::now() < deadline {
        thread::sleep(Duration::from_millis(20));
    }
    let bytes = fs::read(marker)?;
    ensure(bytes.as_slice() == expected, &format!("wrong launch arguments: {bytes:?}, expected {expected:?}"))
}

pub fn check_menu(args: &[OsString]) -> Result {
    ensure(args.is_empty(), "menu-check takes no arguments")?;
    let dirs = env::var_os("XDG_DATA_DIRS").ok_or("missing fixture data directories")?;
    let share = env::split_paths(&dirs).next().ok_or("missing fixture share directory")?;
    let marker = PathBuf::from(env::var_os(MARKER).ok_or("missing install marker")?);
    let args_marker = marker_path(&marker, ".args");
    // Run in a fresh process so GLib sees this installation's XDG roots.
    unsafe {
        gtk_init_check(null_mut(), null_mut());
        let app = Owned::new(g_desktop_app_info_new(c"app.smallthings.email.desktop".as_ptr()), "missing desktop application")?;
        let expected_entry = share.join("applications").join(ENTRY);
        ensure(matches_c(g_desktop_app_info_get_filename(app.0), expected_entry.as_os_str().as_bytes()), "GIO resolved wrong desktop entry")?;
        let theme = Owned::new(gtk_icon_theme_new(), "could not initialize icon theme")?;
        gtk_icon_theme_set_custom_theme(theme.0, c"hicolor".as_ptr());
        let app_icon = g_app_info_get_icon(app.0);
        ensure(!app_icon.is_null(), "desktop entry has no GIcon")?;
        let info = Owned::new(gtk_icon_theme_lookup_by_gicon(theme.0, app_icon, 48, 0), "GTK did not find desktop icon")?;
        ensure(matches_c(gtk_icon_info_get_filename(info.0), icon(&share, 48).as_os_str().as_bytes()), "GTK resolved wrong icon path")?;
        let pixbuf = Owned::new(gtk_icon_info_load_icon(info.0, null_mut()), "GTK could not decode desktop icon")?;
        ensure(gdk_pixbuf_get_width(pixbuf.0) == 48, "GTK loaded wrong icon width")?;
        ensure(g_app_info_supports_uris(app.0) != 0, "GIO app does not support URIs")?;
        let mime = c"x-scheme-handler/mailto";
        ensure(contains_c(g_app_info_get_supported_types(app.0), mime.to_bytes()), "missing supported mailto type")?;
        let handlers = g_app_info_get_all_for_type(mime.as_ptr());
        let mut cursor = handlers;
        let mut found = false;
        while !cursor.is_null() {
            let entry = (*cursor).data;
            found |= matches_c(g_app_info_get_id(entry), ENTRY.as_bytes());
            g_object_unref(entry);
            cursor = (*cursor).next;
        }
        g_list_free(handlers);
        ensure(found, "GIO did not register mailto handler")?;
        ensure(contains_c(g_desktop_app_info_list_actions(app.0), b"Compose"), "missing Compose action")?;
        expect_dispatch(&args_marker, b"", || {
            ensure(g_app_info_launch(app.0, null_mut(), null_mut(), null_mut()) != 0, "GIO launch failed")
        })?;
        let expected = [URI.to_bytes(), b"\n"].concat();
        expect_dispatch(&args_marker, &expected, || {
            let mut node = List { data: URI.as_ptr().cast_mut().cast(), next: null_mut(), prev: null_mut() };
            ensure(g_app_info_launch_uris(app.0, &mut node, null_mut(), null_mut()) != 0, "GIO URI launch failed")
        })?;
        expect_dispatch(&args_marker, b"--compose\n", || {
            g_desktop_app_info_launch_action(app.0, c"Compose".as_ptr(), null_mut());
            Ok(())
        })
    }
}
