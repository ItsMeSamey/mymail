//! SQLite statements borrow their connection. Bound text and blobs are copied.
use std::ffi::{c_char, c_int, c_void, CStr, CString};
use std::ptr;
use std::{
    fs::{self, OpenOptions},
    io,
    path::{Path, PathBuf},
    sync::atomic::{AtomicU64, Ordering},
};

type Handle = *mut c_void;
type Result<T> = std::result::Result<T, String>;
type Callback =
    Option<unsafe extern "C" fn(Handle, c_int, *mut *mut c_char, *mut *mut c_char) -> c_int>;

#[cfg_attr(
    target_os = "linux",
    link(name = "libsqlite3.so.0", kind = "dylib", modifiers = "+verbatim")
)]
#[cfg_attr(target_os = "windows", link(name = "winsqlite3", kind = "raw-dylib"))]
unsafe extern "C" {
    fn sqlite3_open_v2(
        path: *const c_char,
        db: *mut Handle,
        flags: c_int,
        vfs: *const c_char,
    ) -> c_int;
    fn sqlite3_close(db: Handle) -> c_int;
    fn sqlite3_busy_timeout(db: Handle, ms: c_int) -> c_int;
    fn sqlite3_errcode(db: Handle) -> c_int;
    fn sqlite3_exec(
        db: Handle,
        sql: *const c_char,
        callback: Callback,
        arg: Handle,
        error: *mut *mut c_char,
    ) -> c_int;
    fn sqlite3_prepare_v2(
        db: Handle,
        sql: *const c_char,
        len: c_int,
        stmt: *mut Handle,
        tail: *mut *const c_char,
    ) -> c_int;
    fn sqlite3_finalize(stmt: Handle) -> c_int;
    fn sqlite3_reset(stmt: Handle) -> c_int;
    fn sqlite3_clear_bindings(stmt: Handle) -> c_int;
    fn sqlite3_bind_int64(stmt: Handle, index: c_int, value: i64) -> c_int;
    fn sqlite3_bind_null(stmt: Handle, index: c_int) -> c_int;
    fn sqlite3_bind_blob(
        stmt: Handle,
        index: c_int,
        data: *const c_void,
        len: c_int,
        destructor: *const c_void,
    ) -> c_int;
    fn sqlite3_bind_text(
        stmt: Handle,
        index: c_int,
        data: *const c_char,
        len: c_int,
        destructor: *const c_void,
    ) -> c_int;
    fn sqlite3_step(stmt: Handle) -> c_int;
    fn sqlite3_column_int64(stmt: Handle, column: c_int) -> i64;
    fn sqlite3_column_blob(stmt: Handle, column: c_int) -> *const u8;
    fn sqlite3_column_bytes(stmt: Handle, column: c_int) -> c_int;
}

// SQLITE_TRANSIENT is SQLite's distinguished (sqlite3_destructor_type)-1 value.
const TRANSIENT: *const c_void = usize::MAX as *const c_void;

fn checked(code: c_int) -> Result<()> {
    match code {
        0 => Ok(()),
        5 | 6 => Err("The mail mirror is busy.".into()),
        _ => Err(format!(
            "Mail mirror database operation failed (SQLite {code})."
        )),
    }
}

pub(super) struct Db(Handle);

struct Staging(PathBuf);
impl Drop for Staging {
    fn drop(&mut self) {
        let _ = fs::remove_file(&self.0);
    }
}
fn staging(dir: &Path) -> Result<Staging> {
    static NEXT: AtomicU64 = AtomicU64::new(0);
    let mut opts = OpenOptions::new();
    opts.create_new(true).write(true);
    #[cfg(unix)]
    {
        use std::os::unix::fs::OpenOptionsExt;
        opts.mode(0o600);
    }
    loop {
        let n = NEXT.fetch_add(1, Ordering::Relaxed);
        let path = dir.join(format!(".mail-register-{}-{n}", std::process::id()));
        match opts.open(&path) {
            Ok(_) => return Ok(Staging(path)),
            Err(e) if e.kind() == io::ErrorKind::AlreadyExists => continue,
            Err(_) => return Err("Could not create a private mail profile.".into()),
        }
    }
}
impl Db {
    pub(super) fn open(path: &Path) -> Result<Self> {
        Self::connect(path, 2)
    }
    pub(super) fn open_readonly(path: &Path) -> Result<Self> {
        Self::connect(path, 1)
    }

    /// Initialize separately, then publish only if the profile is still absent.
    /// Readers either see the original file, no file, or the fully committed database.
    pub(super) fn publish_new(
        profile: &Path,
        initialize: impl FnOnce(&Db) -> Result<()>,
    ) -> Result<bool> {
        match fs::symlink_metadata(profile) {
            Ok(_) => return Ok(false),
            Err(e) if e.kind() == io::ErrorKind::NotFound => {}
            Err(_) => return Err("Could not inspect the mail profile.".into()),
        }
        let stage = staging(profile.parent().unwrap_or(Path::new(".")))?;
        {
            let db = Db::open(&stage.0)?;
            initialize(&db)?;
        }
        match fs::hard_link(&stage.0,profile) {
            Ok(())=>Ok(true),
            Err(e) if e.kind()==io::ErrorKind::AlreadyExists=>Ok(false),
            Err(_)=>Err("Could not publish the mail profile; a filesystem supporting hard links is required.".into()),
        }
    }

    fn connect(path: &Path, flags: c_int) -> Result<Self> {
        #[cfg(unix)]
        let bytes = std::os::unix::ffi::OsStrExt::as_bytes(path.as_os_str());
        #[cfg(windows)]
        let bytes = path
            .to_str()
            .ok_or("Unsupported database path.")?
            .as_bytes();
        let path = CString::new(bytes).map_err(|_| "Invalid database path.")?;
        let mut raw = ptr::null_mut();
        let code = unsafe { sqlite3_open_v2(path.as_ptr(), &mut raw, flags, ptr::null()) };
        let db = Db(raw);
        checked(code)?;
        checked(unsafe { sqlite3_busy_timeout(db.0, 1000) })?;
        Ok(db)
    }

    pub(super) fn exec(&self, sql: &CStr) -> Result<()> {
        checked(unsafe {
            sqlite3_exec(self.0, sql.as_ptr(), None, ptr::null_mut(), ptr::null_mut())
        })
    }

    pub(super) fn prepare(&self, sql: &CStr) -> Result<Stmt<'_>> {
        let mut raw = ptr::null_mut();
        checked(unsafe {
            sqlite3_prepare_v2(self.0, sql.as_ptr(), -1, &mut raw, ptr::null_mut())
        })?;
        if raw.is_null() {
            return Err("Missing mail mirror statement.".into());
        }
        Ok(Stmt { raw, db: self })
    }
}

impl Drop for Db {
    fn drop(&mut self) {
        if !self.0.is_null() {
            unsafe {
                sqlite3_close(self.0);
            }
        }
    }
}

pub(super) struct Stmt<'a> {
    raw: Handle,
    db: &'a Db,
}

impl Stmt<'_> {
    pub(super) fn reset(&self) -> Result<()> {
        // reset still rewinds when it reports the preceding sqlite3_step error.
        // Release copied bindings in that case too, preserving the first error.
        let reset = unsafe { sqlite3_reset(self.raw) };
        let clear = unsafe { sqlite3_clear_bindings(self.raw) };
        checked(reset).and_then(|()| checked(clear))
    }
    pub(super) fn bind_int(&self, index: i32, value: i64) -> Result<()> {
        checked(unsafe { sqlite3_bind_int64(self.raw, index, value) })
    }
    pub(super) fn bind_null(&self, index: i32) -> Result<()> {
        checked(unsafe { sqlite3_bind_null(self.raw, index) })
    }
    pub(super) fn bind_blob(&self, index: i32, value: &[u8]) -> Result<()> {
        let len = i32::try_from(value.len()).map_err(|_| "Mail mirror value is too large.")?;
        checked(unsafe {
            sqlite3_bind_blob(self.raw, index, value.as_ptr().cast(), len, TRANSIENT)
        })
    }
    pub(super) fn bind_text(&self, index: i32, value: &str) -> Result<()> {
        let len = i32::try_from(value.len()).map_err(|_| "Mail mirror value is too large.")?;
        checked(unsafe {
            sqlite3_bind_text(self.raw, index, value.as_ptr().cast(), len, TRANSIENT)
        })
    }
    pub(super) fn row(&self) -> Result<bool> {
        match unsafe { sqlite3_step(self.raw) } {
            100 => Ok(true),
            101 => Ok(false),
            code => Err(format!("Mail mirror statement failed (SQLite {code}).")),
        }
    }
    pub(super) fn integer(&self, col: i32) -> i64 {
        unsafe { sqlite3_column_int64(self.raw, col) }
    }
    pub(super) fn bytes(&self, col: i32) -> Result<Vec<u8>> {
        Ok(unsafe { self.column_blob(col)? }.to_vec())
    }
    pub(super) fn key_order(&self, col: i32, other: &[u8]) -> Result<std::cmp::Ordering> {
        Ok(unsafe { self.column_blob(col)? }.cmp(other))
    }
    // Caller must consume the bytes before another conversion or any statement operation.
    unsafe fn column_blob(&self, col: i32) -> Result<&[u8]> {
        let data = unsafe { sqlite3_column_blob(self.raw, col) };
        if data.is_null() {
            if unsafe { sqlite3_errcode(self.db.0) } == 7 {
                return Err("Insufficient memory reading mail mirror.".into());
            }
            return Ok(&[]);
        }
        let count = unsafe { sqlite3_column_bytes(self.raw, col) };
        Ok(unsafe { std::slice::from_raw_parts(data, count as usize) })
    }
}

impl Drop for Stmt<'_> {
    fn drop(&mut self) {
        unsafe {
            sqlite3_finalize(self.raw);
        }
    }
}
