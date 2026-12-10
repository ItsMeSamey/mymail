//! Exercise GIO mailto registration without launching either handler.

use std::{
    ffi::{c_char, c_int, c_void, CStr, OsStr, OsString},
    fs, io,
    os::unix::fs::symlink,
    path::Path,
    process::Command,
};

use crate::{checked, fixture_exe, Result, TempDir};

const APP: &str = "app.smallthings.email.desktop";
const OTHER: &str = "other.desktop";
const KIND: &[u8] = b"x-scheme-handler/mailto\0";
const DEFAULTS: &[u8] = b"[Default Applications]\nx-scheme-handler/mailto=other.desktop;\n";

#[repr(C)]
struct GList {
    data: *mut c_void,
    next: *mut GList,
    prev: *mut GList,
}

#[link(name = "gio-2.0")]
extern "C" {
    fn g_app_info_get_all_for_type(kind: *const c_char) -> *mut GList;
    fn g_app_info_get_default_for_type(kind: *const c_char, must_support_uris: c_int) -> *mut c_void;
    fn g_app_info_get_id(app: *mut c_void) -> *const c_char;
}

#[link(name = "gobject-2.0")]
extern "C" {
    fn g_object_unref(object: *mut c_void);
}

#[link(name = "glib-2.0")]
extern "C" {
    fn g_list_free(list: *mut GList);
}

unsafe fn app_id(app: *mut c_void) -> Option<String> {
    if app.is_null() {
        return None;
    }
    let id = g_app_info_get_id(app);
    (!id.is_null()).then(|| CStr::from_ptr(id).to_string_lossy().into_owned())
}

/// Called in a fresh process for each check: GIO caches discovery and XDG directories.
pub fn check(args: &[OsString]) -> Result {
    let [count] = args else {
        return Err(io::Error::other("expected one GIO registration count").into());
    };
    let count: usize = count.to_str().ok_or_else(|| io::Error::other("invalid count"))?.parse()?;
    let (ids, default) = unsafe {
        let list = g_app_info_get_all_for_type(KIND.as_ptr().cast());
        let mut cursor = list;
        let mut ids = Vec::new();
        while !cursor.is_null() {
            let app = (*cursor).data;
            if !app.is_null() {
                ids.extend(app_id(app));
                g_object_unref(app);
            }
            cursor = (*cursor).next;
        }
        g_list_free(list);
        let app = g_app_info_get_default_for_type(KIND.as_ptr().cast(), 1);
        let default = app_id(app);
        if !app.is_null() {
            g_object_unref(app);
        }
        (ids, default)
    };
    if ids.iter().filter(|id| id.as_str() == APP).count() != count
        || !ids.iter().any(|id| id == OTHER)
        || default.as_deref() != Some(OTHER)
    {
        return Err(io::Error::other(format!(
            "GIO registration: wanted {count} {APP} and {OTHER} as default; got {ids:?}, default {default:?}"
        )).into());
    }
    Ok(())
}

pub fn run(installer: &Path) -> Result {
    let temp = TempDir::new("menu-handlers")?;
    let root = temp.path();
    let home = root.join("home");
    let data = root.join("data");
    let config = root.join("config");
    let empty = root.join("empty");
    let bin = root.join("bin");
    let apps = data.join("applications");
    for dir in [&home, &config, &empty, &bin, &apps] {
        fs::create_dir_all(dir)?;
    }
    let host_path = std::env::var_os("PATH").unwrap_or_default();
    let path = std::env::join_paths(std::iter::once(bin.clone()).chain(std::env::split_paths(&host_path)))?;
    let configure = |command: &mut Command, path: &OsStr| {
        command.env("HOME", &home)
            .env("XDG_DATA_HOME", &data)
            .env("XDG_DATA_DIRS", &empty)
            .env("XDG_CONFIG_HOME", &config)
            .env("XDG_CONFIG_DIRS", &empty)
            .env("PATH", path);
    };
    symlink("/bin/true", bin.join("email"))?;
    fs::write(apps.join(OTHER), "[Desktop Entry]\nType=Application\nName=Other Mail\nExec=/bin/true %u\nMimeType=x-scheme-handler/mailto;\n")?;
    let defaults = config.join("mimeapps.list");
    fs::write(&defaults, DEFAULTS)?;
    let mut update = Command::new("update-desktop-database");
    configure(&mut update, &path);
    checked(update.arg(&apps))?;

    let executable = fixture_exe()?;
    let check = |count: usize| -> Result {
        let mut child = Command::new(&executable);
        configure(&mut child, &path);
        checked(child.arg("menu-handlers-check").arg(count.to_string()))?;
        if fs::read(&defaults)? != DEFAULTS {
            return Err(io::Error::other("installer changed the default mailto association").into());
        }
        Ok(())
    };
    check(0)?;

    let updater = bin.join("update-desktop-database");
    let entry = apps.join(APP);
    for updater_exists in [false, true] {
        if updater_exists {
            symlink("/bin/false", &updater)?;
        }
        let mut child = Command::new(installer);
        configure(&mut child, bin.as_os_str());
        let result = child.output()?;
        if result.status.code() != Some(1)
            || !String::from_utf8_lossy(&result.stderr)
                .contains("launcher copied but update-desktop-database failed")
        {
            return Err(io::Error::other(format!("unexpected cache failure result: {result:?}")).into());
        }
        if fs::metadata(&entry)?.len() == 0 {
            return Err(io::Error::other("installer copied an empty launcher").into());
        }
        check(0)?;
    }
    fs::remove_file(updater)?;
    for _ in 0..2 {
        let mut child = Command::new(installer);
        configure(&mut child, &path);
        checked(&mut child)?;
        check(1)?;
    }
    Ok(())
}
