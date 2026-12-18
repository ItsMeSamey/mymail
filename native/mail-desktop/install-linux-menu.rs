//! Standalone Linux distribution tool; never linked into the Email executable.
#[path = "src/data_home.rs"]
mod data_home;

use std::{
    env, ffi::{CString, OsStr, OsString}, fs::{self, File, OpenOptions}, io,
    os::unix::{ffi::OsStrExt, fs::{OpenOptionsExt, PermissionsExt}},
    path::{Component, Path, PathBuf}, process,
};

const APP: &str = "app.smallthings.email";
const ENTRY: &str = include_str!("app.smallthings.email.desktop");
const ICON: &[u8] = include_bytes!("windows-resources/email.ico");
const USAGE: &str = "Usage: install-linux-menu [--binary FILE --prefix DIR]";

fn invalid(msg: &'static str) -> io::Error { io::Error::new(io::ErrorKind::InvalidInput, msg) }

fn layers(bytes: &[u8]) -> io::Result<Vec<(u32, &[u8])>> {
    let bad = || invalid("invalid ICO directory or PNG layer");
    let head = bytes.get(..6).ok_or_else(bad)?;
    let count = u16::from_le_bytes([head[4], head[5]]) as usize;
    if head[..4] != [0, 0, 1, 0] || count == 0 { return Err(bad()); }
    let mut result = Vec::with_capacity(count);
    for item in bytes.get(6..6 + 16 * count).ok_or_else(bad)?.chunks_exact(16) {
        let word = |p| u32::from_le_bytes(item[p..p+4].try_into().unwrap()) as usize;
        let (len, start) = (word(8), word(12));
        let png = bytes.get(start..start.checked_add(len).ok_or_else(bad)?).ok_or_else(bad)?;
        let size = if item[0] == 0 { 256u32 } else { u32::from(item[0]) };
        if item[0] != item[1] || png.get(..16) != Some(b"\x89PNG\r\n\x1a\n\0\0\0\rIHDR")
            || png.get(16..20) != Some(&size.to_be_bytes()) || png.get(20..24) != Some(&size.to_be_bytes())
        { return Err(bad()); }
        result.push((size, png));
    }
    Ok(result)
}

// Like Path.resolve(strict=False): resolve existing symlinks (including dangling
// targets) before '..', and allow the prefix to contain not-yet-created directories.
fn resolve(base: &mut PathBuf, path: &Path, depth: u8) -> io::Result<()> {
    if depth > 40 { return Err(invalid("too many symbolic links in prefix")); }
    for part in path.components() {
        match part {
            Component::RootDir => *base = PathBuf::from("/"),
            Component::ParentDir => { base.pop(); }
            Component::Normal(name) => {
                base.push(name);
                match fs::read_link(&base) {
                    Ok(link) => { base.pop(); resolve(base, &link, depth + 1)?; }
                    Err(e) if matches!(e.kind(), io::ErrorKind::InvalidInput | io::ErrorKind::NotFound | io::ErrorKind::NotADirectory) => {}
                    Err(e) => return Err(e),
                }
            }
            _ => {}
        }
    }
    Ok(())
}

fn check_executable(path: &Path) -> io::Result<()> {
    extern "C" { fn access(path: *const std::ffi::c_char, mode: std::ffi::c_int) -> std::ffi::c_int; }
    let name = CString::new(path.as_os_str().as_bytes())?;
    // access(X_OK) checks the real user/group and ACLs, not just any mode bit.
    if path.is_file() && unsafe { access(name.as_ptr(), 1) } == 0 { Ok(()) }
    else { Err(invalid("--binary must name an executable file")) }
}

fn install_binary(source: &Path, dest: &Path) -> io::Result<()> {
    let mut input = File::open(source)?;
    let dir = dest.parent().unwrap();
    fs::create_dir_all(dir)?;
    for n in 0.. {
        let tmp = dir.join(format!(".email-install-{}-{n}", process::id()));
        let mut out = match OpenOptions::new().write(true).create_new(true).mode(0o600).open(&tmp) {
            Err(e) if e.kind() == io::ErrorKind::AlreadyExists => continue,
            other => other?,
        };
        let result = (|| {
            io::copy(&mut input, &mut out)?;
            out.set_permissions(fs::Permissions::from_mode(0o755))?;
            fs::rename(&tmp, dest)
        })();
        if result.is_err() { let _ = fs::remove_file(tmp); }
        return result;
    }
    unreachable!()
}

fn write(data: &Path, rel: String, contents: &[u8]) -> io::Result<()> {
    let path = data.join(rel);
    fs::create_dir_all(path.parent().unwrap())?;
    fs::write(path, contents)
}

fn refresh_icon_cache(theme: &Path) -> io::Result<()> {
    if !theme.join("icon-theme.cache").try_exists()? { return Ok(()); }
    // Existing size directories need not change the theme's mtime. Even when it
    // changes, GTK can compare timestamps at whole-second granularity.
    for tool in ["gtk-update-icon-cache", "gtk4-update-icon-cache"] {
        match process::Command::new(tool).args(["--force", "--ignore-theme-index", "--quiet"]).arg(theme).status() {
            Ok(status) if status.success() => return Ok(()),
            Err(e) if e.kind() == io::ErrorKind::NotFound => continue,
            result => {
                let reason = match result { Ok(status) => status.to_string(), Err(e) => e.to_string() };
                return Err(io::Error::other(format!(
                    "icons copied but {tool} failed ({reason}); fix the icon cache and rerun the installer"
                )));
            }
        }
    }
    Err(io::Error::other("icons copied but the existing icon cache needs updating; install gtk-update-icon-cache and rerun the installer"))
}

fn install(binary: Option<PathBuf>, prefix: Option<PathBuf>) -> io::Result<()> {
    let icons = layers(ICON)?;
    let mut launcher = std::borrow::Cow::Borrowed(ENTRY);
    let data = match (binary, prefix) {
        (Some(binary), Some(prefix)) => {
            check_executable(&binary)?;
            let mut abs = env::current_dir()?;
            resolve(&mut abs, &prefix, 0)?;
            let dest = abs.join("bin/email");
            let path = dest.to_str().ok_or_else(|| invalid("desktop executable path must be UTF-8"))?;
            if path.bytes().any(|b| b < 32 || b == b'=' || b == b'%') {
                return Err(invalid("desktop executable path cannot contain controls, '=' or '%'"));
            }
            // Desktop string escapes are decoded first, Exec token escapes second.
            let mut quoted = String::from("Exec=\"");
            for c in path.chars() {
                match c {
                    '\\' => quoted.push_str("\\\\\\\\"),
                    '"' | '$' | '`' => { quoted.push_str("\\\\"); quoted.push(c); }
                    _ => quoted.push(c),
                }
            }
            quoted.push('"');
            launcher = ENTRY.replace("Exec=email ", &(quoted + " ")).into();
            install_binary(&binary, &dest)?;
            abs.join("share")
        }
        (None, None) => data_home::locate().map_err(invalid)?,
        _ => return Err(invalid("--binary and --prefix must be used together")),
    };
    for (size, png) in icons {
        write(&data, format!("icons/hicolor/{size}x{size}/apps/{APP}.png"), png)?;
    }
    refresh_icon_cache(&data.join("icons/hicolor"))?;
    write(&data, format!("applications/{APP}.desktop"), launcher.as_bytes())?;
    // A desktop entry can be read by ID before it appears in the mailto handler list.
    // Update this installation's index, never the user's preferred applications.
    let status = process::Command::new("update-desktop-database").arg(data.join("applications")).status();
    match status {
        Ok(s) if s.success() => Ok(()),
        result => {
            let reason = match result { Ok(s) => s.to_string(), Err(e) => e.to_string() };
            Err(io::Error::other(format!("launcher copied but update-desktop-database failed ({reason}); ensure desktop-file-utils is installed and rerun the installer")))
        }
    }
}

fn main() {
    let (mut binary, mut prefix) = (None, None);
    let mut args = env::args_os().skip(1);
    while let Some(arg) = args.next() {
        let mut pieces = arg.as_bytes().splitn(2, |c| *c == b'=');
        let flag = pieces.next().unwrap();
        let inline = pieces.next();
        let dest = match flag {
            b"--help" | b"-h" if inline.is_none() => { println!("{USAGE}"); return; }
            b"--binary" => &mut binary,
            b"--prefix" => &mut prefix,
            _ => { eprintln!("{USAGE}"); process::exit(2); }
        };
        let value = inline.map(|v| OsString::from(OsStr::from_bytes(v)))
            .or_else(|| args.next().filter(|v| v == "-" || !v.as_bytes().starts_with(b"-")));
        *dest = Some(PathBuf::from(value.unwrap_or_else(|| { eprintln!("{USAGE}"); process::exit(2); })));
    }
    if let Err(e) = install(binary, prefix) {
        eprintln!("install-linux-menu: {e}");
        process::exit(if e.kind() == io::ErrorKind::InvalidInput { 2 } else { 1 });
    }
}
