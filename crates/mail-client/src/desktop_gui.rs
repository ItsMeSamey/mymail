use std::ffi::{c_char, c_int, OsString};
use std::path::{Path, PathBuf};

type Entry = unsafe extern "C" fn(c_int, *mut *mut c_char) -> c_int;

fn library_path() -> Result<PathBuf, String> {
    let executable = std::env::current_exe().map_err(|e| format!("Locate executable: {e}"))?;
    let prefix = executable.parent().and_then(Path::parent).ok_or_else(|| {
        format!(
            "Executable has no installation directory: {}",
            executable.display()
        )
    })?;
    #[cfg(target_os = "macos")]
    let name = "libmymail-gui.dylib";
    #[cfg(all(unix, not(target_os = "macos")))]
    let name = "libmymail-gui.so";
    #[cfg(windows)]
    let name = "mymail-gui.dll";
    // No PATH, cwd, or configurable fallback for executable code.
    Ok(prefix.join("lib").join("mymail").join(name))
}

#[cfg(unix)]
fn load(path: &Path) -> Result<Entry, String> {
    use std::ffi::{CStr, CString};
    use std::os::unix::ffi::OsStrExt;
    let absolute = CString::new(path.as_os_str().as_bytes())
        .map_err(|_| "GUI library path contains a null byte".to_owned())?;
    unsafe {
        let handle = libc::dlopen(absolute.as_ptr(), libc::RTLD_NOW | libc::RTLD_LOCAL);
        if handle.is_null() {
            let error = libc::dlerror();
            return Err(format!(
                "Load {}: {}",
                path.display(),
                if error.is_null() {
                    "dynamic loader returned no detail".into()
                } else {
                    CStr::from_ptr(error).to_string_lossy()
                }
            ));
        }
        libc::dlerror();
        let symbol = libc::dlsym(handle, b"mymail_gui_main\0".as_ptr().cast());
        let error = libc::dlerror();
        if !error.is_null() || symbol.is_null() {
            return Err(format!(
                "Resolve GUI entry in {}: {}",
                path.display(),
                if error.is_null() {
                    "entry address is null".into()
                } else {
                    CStr::from_ptr(error).to_string_lossy()
                }
            ));
        }
        // Keep Qt loaded until process termination; unloading after GUI
        // return may retire library code before Qt's process-wide teardown.
        Ok(std::mem::transmute::<*mut libc::c_void, Entry>(symbol))
    }
}

#[cfg(windows)]
fn load(path: &Path) -> Result<Entry, String> {
    use std::ffi::c_void;
    use std::os::windows::ffi::OsStrExt;
    #[link(name = "kernel32")]
    extern "system" {
        fn LoadLibraryExW(name: *const u16, file: *mut c_void, flags: u32) -> *mut c_void;
        fn GetProcAddress(module: *mut c_void, name: *const u8) -> *mut c_void;
    }
    let absolute: Vec<_> = path.as_os_str().encode_wide().chain([0]).collect();
    unsafe {
        // Only the selected library's directory and normal safe loader dirs
        // may satisfy its dependent Qt libraries.
        let module = LoadLibraryExW(absolute.as_ptr(), std::ptr::null_mut(), 0x100 | 0x1000);
        if module.is_null() {
            return Err(format!(
                "Load {}: {}",
                path.display(),
                std::io::Error::last_os_error()
            ));
        }
        let symbol = GetProcAddress(module, b"mymail_gui_main\0".as_ptr());
        if symbol.is_null() {
            return Err(format!(
                "Resolve GUI entry in {}: {}",
                path.display(),
                std::io::Error::last_os_error()
            ));
        }
        Ok(std::mem::transmute::<*mut c_void, Entry>(symbol))
    }
}

pub fn run(args: Vec<OsString>) -> Result<c_int, String> {
    let path = library_path()?;
    let entry = load(&path)?;
    // QApplication may edit argv in place; keep mutable, NUL-terminated
    // buffers and the pointer array alive for the entire actual GUI call.
    let mut strings: Vec<Vec<u8>> = args
        .into_iter()
        .map(|arg| {
            #[cfg(unix)]
            let mut bytes = {
                use std::os::unix::ffi::OsStringExt;
                arg.into_vec()
            };
            #[cfg(windows)]
            let mut bytes = arg.to_string_lossy().as_bytes().to_vec();
            bytes.push(0);
            bytes
        })
        .collect();
    let argc =
        c_int::try_from(strings.len()).map_err(|_| "Too many launch arguments".to_owned())?;
    let mut argv: Vec<*mut c_char> = strings
        .iter_mut()
        .map(|arg| arg.as_mut_ptr().cast())
        .collect();
    argv.push(std::ptr::null_mut());
    Ok(unsafe { entry(argc, argv.as_mut_ptr()) })
}
