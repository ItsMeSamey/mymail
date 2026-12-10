//! Icon cache installer coverage with an isolated profile and updater PATH.
//! Fresh GTK readers resolve icons without launching the installed app.

use std::env;
use std::ffi::{c_char, c_int, c_void, CStr, CString, OsStr, OsString};
use std::fs;
use std::io;
use std::os::unix::{ffi::OsStrExt, fs::symlink};
use std::path::{Path, PathBuf};
use std::process::Command;
use std::ptr::null_mut;

use crate::{checked, fixture_exe, Result, TempDir};

const APP: &str = "app.smallthings.email";
const OTHER: &str = "unrelated-cache-fixture";
const SYSTEM_PATH: &str = "/usr/bin:/bin";

extern "C" {
    fn access(path: *const c_char, mode: c_int) -> c_int;
}

#[link(name = "gtk-3")]
extern "C" {
    fn gtk_icon_theme_new() -> *mut c_void;
    fn gtk_icon_theme_set_search_path(theme: *mut c_void, path: *const *const c_char, count: c_int);
    fn gtk_icon_theme_set_custom_theme(theme: *mut c_void, name: *const c_char);
    fn gtk_icon_theme_lookup_icon(
        theme: *mut c_void, name: *const c_char, size: c_int, flags: c_int,
    ) -> *mut c_void;
    fn gtk_icon_info_get_filename(info: *mut c_void) -> *const c_char;
    fn gtk_icon_info_load_icon(info: *mut c_void, error: *mut *mut c_void) -> *mut c_void;
}

#[link(name = "gdk_pixbuf-2.0")]
extern "C" {
    fn gdk_pixbuf_new(
        colorspace: c_int, has_alpha: c_int, bits: c_int, width: c_int, height: c_int,
    ) -> *mut c_void;
    fn gdk_pixbuf_fill(pixbuf: *mut c_void, pixel: u32);
    fn gdk_pixbuf_savev(
        pixbuf: *mut c_void, filename: *const c_char, format: *const c_char,
        keys: *mut *mut c_char, values: *mut *mut c_char, error: *mut *mut c_void,
    ) -> c_int;
    fn gdk_pixbuf_get_width(pixbuf: *mut c_void) -> c_int;
}

#[link(name = "gobject-2.0")]
extern "C" {
    fn g_object_unref(object: *mut c_void);
}

struct GObject(*mut c_void);

impl GObject {
    fn new(value: *mut c_void, context: &str) -> io::Result<Self> {
        demand(!value.is_null(), context)?;
        Ok(Self(value))
    }
}

impl Drop for GObject {
    fn drop(&mut self) {
        // All wrapped objects are owned GTK3/GdkPixbuf references.
        unsafe { g_object_unref(self.0) };
    }
}

fn demand(ok: bool, message: &str) -> io::Result<()> {
    if ok { Ok(()) } else { Err(io::Error::other(message)) }
}

fn path_string(path: &Path) -> io::Result<CString> {
    Ok(CString::new(path.as_os_str().as_bytes())?)
}

fn find_tool(path: &OsStr, name: &str) -> io::Result<PathBuf> {
    const X_OK: c_int = 1;
    let cwd = env::current_dir()?;
    for directory in env::split_paths(path) {
        let file = cwd.join(directory).join(name);
        if file.is_file() && unsafe { access(path_string(&file)?.as_ptr(), X_OK) } == 0 {
            return Ok(file);
        }
    }
    Err(io::Error::new(io::ErrorKind::NotFound, format!("{name} not found in PATH")))
}

fn icon_path(theme: &Path, name: &str) -> PathBuf {
    theme.join("48x48/apps").join(format!("{name}.png"))
}

fn make_blue_icon(path: &Path) -> Result {
    let path = path_string(path)?;
    unsafe {
        let pixbuf = GObject::new(gdk_pixbuf_new(0, 0, 8, 48, 48), "create 48px icon")?;
        gdk_pixbuf_fill(pixbuf.0, 0x0000ffff);
        let saved = gdk_pixbuf_savev(
            pixbuf.0, path.as_ptr(), c"png".as_ptr(), null_mut(), null_mut(), null_mut(),
        );
        demand(saved != 0, "save unrelated 48px icon")?;
    }
    Ok(())
}

pub(crate) fn check(args: &[OsString]) -> Result {
    let (root, names) = args.split_first().ok_or_else(|| io::Error::other("missing icon theme"))?;
    demand(!names.is_empty(), "missing icon names")?;
    let root = Path::new(root);
    let parent = path_string(root.parent().ok_or_else(|| io::Error::other("missing icon theme parent"))?)?;
    unsafe {
        let theme = GObject::new(gtk_icon_theme_new(), "create a fresh GTK icon theme")?;
        gtk_icon_theme_set_search_path(theme.0, [parent.as_ptr()].as_ptr(), 1);
        gtk_icon_theme_set_custom_theme(theme.0, c"hicolor".as_ptr());
        for name in names {
            let name = name.to_str().ok_or_else(|| io::Error::other("invalid icon name"))?;
            let cname = CString::new(name)?;
            let unresolved = format!("GTK did not resolve {name} from the fixture");
            let info = GObject::new(gtk_icon_theme_lookup_icon(theme.0, cname.as_ptr(), 48, 0), &unresolved)?;
            let filename = gtk_icon_info_get_filename(info.0);
            demand(
                !filename.is_null() && CStr::from_ptr(filename).to_bytes()
                    == icon_path(root, name).as_os_str().as_bytes(),
                &unresolved,
            )?;
            let pixbuf = GObject::new(gtk_icon_info_load_icon(info.0, null_mut()), "load fixture icon")?;
            demand(gdk_pixbuf_get_width(pixbuf.0) == 48, &format!("wrong 48px icon width for {name}"))?;
        }
    }
    Ok(())
}

fn fixture_command(program: &Path, root: &Path, data: &Path, path: &Path) -> Command {
    let mut command = Command::new(program);
    command.env_clear()
        .env("PATH", path)
        .env("HOME", root.join("home"))
        .env("XDG_DATA_HOME", data)
        .env("XDG_DATA_DIRS", "/usr/share");
    command
}

fn cache_failure(command: &mut Command, diagnostic: &str) -> Result {
    let output = command.output()?;
    let stderr = String::from_utf8_lossy(&output.stderr);
    demand(
        output.status.code() == Some(1) && stderr.contains(diagnostic),
        &format!("expected installer exit 1 with {diagnostic:?}, got {}: {stderr}", output.status),
    )?;
    Ok(())
}

pub(crate) fn run(installer: &Path) -> Result {
    demand(installer.is_absolute(), "expected an absolute installer executable")?;
    let inherited_path = env::var_os("PATH").ok_or_else(|| io::Error::other("PATH is unset"))?;
    let gtk_cache = find_tool(&inherited_path, "gtk-update-icon-cache")?;
    let desktop_database = find_tool(&inherited_path, "update-desktop-database")?;
    let fixture = TempDir::new("menu-cache")?;
    let root = fixture.path();
    fs::create_dir(root.join("home"))?;
    let system_path = Path::new(SYSTEM_PATH);
    let normal_tools = root.join("normal-updaters");
    fs::create_dir(&normal_tools)?;
    symlink(&gtk_cache, normal_tools.join("gtk-update-icon-cache"))?;
    symlink(&desktop_database, normal_tools.join("update-desktop-database"))?;
    let normal_path = env::join_paths(
        std::iter::once(normal_tools).chain(env::split_paths(OsStr::new(SYSTEM_PATH))),
    )?;
    let data = root.join("data");
    let theme = data.join("icons/hicolor");
    let cache = theme.join("icon-theme.cache");
    for size in [16, 20, 24, 32, 40, 48, 64, 128, 256] {
        fs::create_dir_all(theme.join(format!("{size}x{size}/apps")))?;
    }
    fs::copy("/usr/share/icons/hicolor/index.theme", theme.join("index.theme"))?;
    make_blue_icon(&icon_path(&theme, OTHER))?;
    let refresh = |data: &Path| fixture_command(&gtk_cache, root, data, system_path);
    checked(refresh(&data).arg("--quiet").arg(&theme))?;
    demand(fs::metadata(&cache)?.len() != 0, "initial theme cache is empty")?;

    let executable = fixture_exe()?;
    let lookup = |names: &[&str]| {
        checked(fixture_command(&executable, root, &data, system_path)
            .arg("menu-cache-check").arg(&theme).args(names))
    };
    lookup(&[OTHER])?;
    checked(&mut fixture_command(installer, root, &data, Path::new(&normal_path)))?;
    lookup(&[OTHER, APP])?;
    demand(fs::metadata(cache)?.len() != 0, "updated theme cache is empty")?;

    let tools = root.join("updaters");
    fs::create_dir(&tools)?;
    symlink(&desktop_database, tools.join("update-desktop-database"))?;
    let uncached = root.join("uncached");
    let theme = uncached.join("icons/hicolor");
    let entry = uncached.join("applications").join(format!("{APP}.desktop"));
    let with_private_updaters = || fixture_command(installer, root, &uncached, &tools);
    checked(&mut with_private_updaters())?;
    demand(!theme.join("icon-theme.cache").try_exists()?, "installer created an unexpected cache")?;

    // Identical icons cannot prove that an existing cache indexed them.
    // Do not publish a new launcher on error, or overwrite an existing one.
    let installed_entry = root.join("installed-entry");
    fs::rename(&entry, &installed_entry)?;
    checked(refresh(&uncached).args(["--force", "--ignore-theme-index", "--quiet"]).arg(&theme))?;
    cache_failure(&mut with_private_updaters(), "existing icon cache needs updating")?;
    demand(!entry.try_exists()?, "cache failure published a new launcher")?;

    let previous = b"previous launcher\n";
    fs::write(&entry, previous)?;
    let gtk3_double = tools.join("gtk-update-icon-cache");
    symlink("/bin/false", &gtk3_double)?;
    symlink(&gtk_cache, tools.join("gtk4-update-icon-cache"))?;
    cache_failure(&mut with_private_updaters(), "gtk-update-icon-cache failed")?;
    demand(fs::read(&entry)?.as_slice() == previous, "cache failure overwrote the previous launcher")?;

    // GTK4-name fallback is reserved for an absent GTK3-name command.
    fs::remove_file(&gtk3_double)?;
    checked(&mut with_private_updaters())?;
    demand(fs::read(entry)? == fs::read(installed_entry)?, "fallback published a different launcher")?;
    Ok(())
}
