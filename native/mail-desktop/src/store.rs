//! Read the existing Mail account database without creating a profile.
use mail_backend::folder_roles::Role;
use std::cell::Cell;
use std::ffi::{c_char, c_int, c_void, CStr, CString};
use std::path::{Path, PathBuf};
use std::ptr;

#[path = "reader_data.rs"]
mod reader_data;
pub(crate) use reader_data::{CidPlan, ReaderKind, ReaderPart};
#[path = "store_authors.rs"]
mod store_authors;
#[path = "store_preview.rs"]
mod store_preview;
#[path = "store_headers.rs"]
mod store_headers;
#[path = "store_manual_refresh.rs"]
mod store_manual_refresh;
pub(crate) use store_manual_refresh::{NOT_LOCAL_ACCOUNT, SOURCE_CHANGED};
#[cfg(target_os = "linux")]
#[path = "folder_collation_linux.rs"]
mod folder_collation;
#[cfg(target_os = "windows")]
#[path = "folder_collation_windows.rs"]
mod folder_collation;
#[path = "store_folder_keys.rs"]
mod folder_keys;
#[cfg(test)]
#[path = "store_folder_tests.rs"]
mod folder_tests;
#[cfg(test)]
#[path = "store_page_tests.rs"]
mod page_tests;
#[cfg(test)]
#[path = "store_status_tests.rs"]
mod status_tests;
#[path = "store_reply.rs"]
mod store_reply;
#[path = "row_meta.rs"]
mod row_meta;
pub(crate) use row_meta::{show_name, InboxAppearance, InboxPresentation, PreviewLines, RowStatus};
pub use row_meta::RowMeta;

type Handle = *mut c_void;
type Result<T> = std::result::Result<T, String>;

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
    fn sqlite3_file_control(db: Handle, schema: *const c_char, op: c_int, arg: *mut c_void) -> c_int;
    #[cfg(unix)]
    fn sqlite3_db_filename(db: Handle, schema: *const c_char) -> *const c_char;
    fn sqlite3_prepare_v2(
        db: Handle,
        sql: *const c_char,
        len: c_int,
        stmt: *mut Handle,
        tail: *mut *const c_char,
    ) -> c_int;
    fn sqlite3_finalize(stmt: Handle) -> c_int;
    fn sqlite3_bind_int64(stmt: Handle, col: c_int, value: i64) -> c_int;
    fn sqlite3_step(stmt: Handle) -> c_int;
    fn sqlite3_column_int64(stmt: Handle, col: c_int) -> i64;
    fn sqlite3_column_count(stmt: Handle) -> c_int;
    fn sqlite3_column_type(stmt: Handle, col: c_int) -> c_int;
    fn sqlite3_column_blob(stmt: Handle, col: c_int) -> *const u8;
    fn sqlite3_column_text(stmt: Handle, col: c_int) -> *const u8;
    fn sqlite3_column_bytes(stmt: Handle, col: c_int) -> c_int;
}

// Ordinary Android folder/message tables can carry the original packed recipient list.
const PACKED_TO: u8 = 64;

pub struct Store(Handle, PathBuf, u8, Cell<i64>, std::rc::Rc<()>);

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct FolderRow {
    pub id: i64,
    pub name: String,
    pub role: Option<Role>,
    name_label: FolderLabel,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
enum FolderLabel { Stored, Inbox, Outbox }

impl FolderRow {
    pub(crate) fn display_name(&self, names: &crate::catalog::FolderNames) -> &str {
        match self.name_label { FolderLabel::Stored => &self.name, FolderLabel::Inbox => names.inbox, FolderLabel::Outbox => names.outbox }
    }

    pub(crate) fn item(&self, selected_id: Option<i64>, names: &crate::catalog::FolderNames) -> smallthingz_native_ui::mail::folder_rail::FolderItem<'_> {
        use smallthingz_native_ui::mail::{folder_glyph::MailFolderGlyph as Glyph, folder_rail::FolderItem};
        let selected = Some(self.id) == selected_id;
        // An arbitrary stored title is not evidence of a special folder role.
        let glyph = match self.role.unwrap_or(Role::Regular) {
            Role::Regular => Glyph::Folder, Role::Inbox => Glyph::Inbox, Role::Outbox => Glyph::Outbox,
            Role::Drafts => Glyph::Drafts, Role::Sent => Glyph::Sent, Role::Trash => Glyph::Trash,
            Role::Archive => Glyph::Archive, Role::Spam => Glyph::Spam,
        };
        FolderItem { label: self.display_name(names), glyph, selected }
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
/// Message ID, bounded source subject, and row metadata. Localized and
/// single-line captions belong to the presentation, never to the source key.
pub struct MessageRow(pub i64, pub String, pub RowMeta);

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct MessageCursor { date: Option<i64>, id: i64 }
#[derive(Clone, Copy, Debug)]
pub enum PageRequest { Newest, Older(MessageCursor), Newer(MessageCursor) }
const VISIBLE_FOLDER_MESSAGES: &str = " WHERE m.folder_id=?1 AND m.deleted=0 AND m.empty=0
    AND EXISTS(SELECT 1 FROM folders WHERE id=?1 AND visible=1)";
impl PageRequest {
    fn ranges(self, maildir: bool) -> &'static [(&'static str, &'static str, usize)] {
        // Use the raw date so the Maildir expression index can stream these ranges.
        // SQLite sorts NULL dates last in descending order.
        const DESC: &str = "m.date DESC,m.id DESC";
        const ASC: &str = "m.date,m.id";
        match self {
            // The verified Maildir pin holds one snapshot across these disjoint ranges.
            // Equal dates seek by ID, then distinct dates stream from the expression index.
            // Damaged timestamps can yield NULL, which sorts last on the way back.
            PageRequest::Older(MessageCursor { date: Some(_), .. }) if maildir => &[
                (" AND m.date=?2 AND m.id<?3", "m.id DESC", 3),
                (" AND m.date<?2", DESC, 2),
                (" AND m.date IS NULL", "m.id DESC", 1),
            ],
            PageRequest::Newer(MessageCursor { date: Some(_), .. }) if maildir => &[
                (" AND m.date=?2 AND m.id>?3", "m.id", 3),
                (" AND m.date>?2", ASC, 2),
            ],
            PageRequest::Newest => &[("", DESC, 1)],
            PageRequest::Older(MessageCursor { date: Some(_), .. }) =>
                &[(" AND ((m.date,m.id)<(?2,?3) OR m.date IS NULL)", DESC, 3)],
            PageRequest::Newer(MessageCursor { date: Some(_), .. }) =>
                &[(" AND (m.date,m.id)>(?2,?3)", ASC, 3)],
            PageRequest::Older(_) => &[(" AND m.date IS NULL AND m.id<?2", DESC, 2)],
            PageRequest::Newer(_) => &[(" AND (m.date IS NOT NULL OR m.id>?2)", ASC, 2)],
        }
    }

    fn bindings(self, folder: i64) -> [i64; 3] {
        match self {
            PageRequest::Newest => [folder, 0, 0],
            PageRequest::Older(c) | PageRequest::Newer(c) => [folder, c.date.unwrap_or(c.id), c.id],
        }
    }
}
pub struct MessagePage {
    pub(crate) never_synced: bool,
    pub(crate) first_scan_source: Option<PathBuf>,
    pub rows: Vec<MessageRow>,
    pub older: Option<MessageCursor>,
    pub newer: Option<MessageCursor>,
}
struct Statement<'a> {
    raw: Handle,
    _store: &'a Store,
}

impl Drop for Store {
    fn drop(&mut self) {
        unsafe {
            sqlite3_close(self.0);
        }
    }
}

impl Drop for Statement<'_> {
    fn drop(&mut self) {
        unsafe {
            sqlite3_finalize(self.raw);
        }
    }
}

impl Statement<'_> {
    fn next(&mut self) -> Result<bool> {
        match unsafe { sqlite3_step(self.raw) } {
            100 => Ok(true),
            101 => Ok(false),
            _ => Err("Unable to read the mail database.".into()),
        }
    }
    fn bytes(&self, col: c_int) -> Result<&[u8]> {
        self.column_bytes(col, unsafe { sqlite3_column_type(self.raw, col) } == 3)
    }
    fn column_bytes(&self, col: c_int, text: bool) -> Result<&[u8]> {
        unsafe {
            // TEXT can be stored in UTF-16 SQLite profiles. Request UTF-8 for
            // labels/headers but preserve the exact octets in BLOB MIME bodies.
            let data = if text {
                sqlite3_column_text(self.raw,col)
            } else { sqlite3_column_blob(self.raw,col) };
            let count = sqlite3_column_bytes(self.raw, col);
            if count == 0 {
                return Ok(&[]);
            }
            if data.is_null() || !(0..=1_048_576).contains(&count) {
                return Err("The stored value exceeds the reader limit.".into());
            }
            Ok(std::slice::from_raw_parts(data, count as usize))
        }
    }
    fn message_cursor(&self, date_column: c_int) -> MessageCursor {
        unsafe {
            MessageCursor {
                id: sqlite3_column_int64(self.raw, 0),
                date: (sqlite3_column_type(self.raw, date_column) != 5).then(|| sqlite3_column_int64(self.raw, date_column)),
            }
        }
    }
    fn message_row(&self, mirror: Option<crate::sync::AuthorMirror>, projection: Option<store_preview::Projection>,
        attachment_col: Option<c_int>, status_col: c_int) -> Result<(MessageCursor, MessageRow)> {
        let key = self.message_cursor(2);
        let MessageCursor { id, date } = key;
        let subject = source_subject(self.bytes(1)?);
        let flag = |column| unsafe {
            (sqlite3_column_type(self.raw,column) == 1).then(|| sqlite3_column_int64(self.raw,column) != 0)
        };
        let author = if mirror.is_some() { self.author_at(7)? } else { None };
        let fallback = if author.is_some() { &[][..] } else { self.bytes(3)? };
        let (preview, encrypted) = match unsafe { sqlite3_column_type(self.raw, 4) } {
            3 => (self.column_bytes(4, true)?, false),
            1 => (&[][..], unsafe { sqlite3_column_int64(self.raw, 4) } == 1),
            _ => (&[][..], false),
        };
        let mut meta = RowMeta::from_source(self._store.is_mirror(), fallback, preview, date, flag(5), flag(6));
        meta.encrypted_preview = encrypted;
        if let Some(person) = author { meta.sender = person.name; meta.address = person.address; }
        if let Some(source) = projection {
            meta.preview = self.mirror_preview(id, source).unwrap_or_default();
        }
        if self._store.2 & PACKED_TO != 0 && unsafe { sqlite3_column_type(self.raw, 7) == 3 } {
            meta.recipients = store_headers::inbox_recipients(self.bytes(7)?);
        }
        if let Some(col) = attachment_col { meta.has_attachments = flag(col) == Some(true); }
        if unsafe { sqlite3_column_type(self.raw, status_col) } == 1 {
            if let Ok(bits) = u8::try_from(unsafe { sqlite3_column_int64(self.raw, status_col) }) {
                if bits & !crate::sync::MESSAGE_FLAG_MASK == 0 { meta.status = RowStatus::from_source(bits); }
            }
        }
        Ok((key, MessageRow(id, subject, meta)))
    }
    fn string(&self, col: c_int) -> Result<String> {
        String::from_utf8(self.bytes(col)?.to_vec()).map_err(|_| "Unsupported text encoding.".into())
    }
}

pub(crate) const ACCOUNT_FILE_CHANGED: &str = "The account database changed. Reopen the intended profile.";
pub(crate) const ACCOUNT_FILE_UNVERIFIED: &str = "Unable to verify the account database. Reopen the intended profile.";

#[derive(Clone, Copy, PartialEq)]
enum FileCheck { Read, Worker, Strict }

/// Verify the main connection against the file originally held by the reader.
/// Read-only consumers retain the path fallback for older VFSes. Selected writes
/// require an affirmative VFS result and never fall back to a Windows final name.
/// # Safety
/// The caller exclusively borrows a live SQLite connection for this check.
pub(crate) unsafe fn check_connection_source(raw: *mut c_void, file: &std::fs::File, path: &Path,
    strict: bool) -> Result<()> {
    unsafe { check_vfs_source(raw, file, path, if strict { FileCheck::Strict } else { FileCheck::Read }) }
}

unsafe fn check_vfs_source(raw: *mut c_void, file: &std::fs::File, path: &Path, mode: FileCheck) -> Result<()> {
    use self::{ACCOUNT_FILE_CHANGED as CHANGED, ACCOUNT_FILE_UNVERIFIED as UNVERIFIED};
    const SQLITE_NOTFOUND: c_int = 12;
    #[cfg(unix)]
    {
        use std::os::unix::ffi::OsStrExt;
        const SQLITE_FCNTL_HAS_MOVED: c_int = 20;
        let mut moved: c_int = 0;
        if mode != FileCheck::Read && !crate::draft::still_at(file, path).map_err(|_| UNVERIFIED)? { return Err(CHANGED.into()); }
        // The main connection is live and the VFS writes one int synchronously.
        let rc = unsafe { sqlite3_file_control(raw, c"main".as_ptr(), SQLITE_FCNTL_HAS_MOVED,
            (&mut moved as *mut c_int).cast()) };
        match rc {
            0 if moved != 0 => return Err(CHANGED.into()),
            0 => {}
            SQLITE_NOTFOUND if mode == FileCheck::Read => {}
            _ => return Err(UNVERIFIED.into()),
        }
        // The Unix VFS may resolve a symlink. Verify the name it actually opened, too.
        let name = unsafe { sqlite3_db_filename(raw, c"main".as_ptr()) };
        if name.is_null() { return Err(UNVERIFIED.into()); }
        let bytes = unsafe { CStr::from_ptr(name) }.to_bytes();
        let opened_path = Path::new(std::ffi::OsStr::from_bytes(bytes));
        if opened_path != path && !crate::draft::still_at(file, opened_path).map_err(|_| UNVERIFIED)? {
            return Err(CHANGED.into());
        }
    }
    #[cfg(windows)]
    {
        use std::os::windows::io::{BorrowedHandle, RawHandle};
        // The Win32 VFS supplies the main file HANDLE in place of HAS_MOVED.
        const SQLITE_FCNTL_WIN32_GET_HANDLE: c_int = 29;
        let mut handle: RawHandle = ptr::null_mut();
        let rc = unsafe { sqlite3_file_control(raw, c"main".as_ptr(), SQLITE_FCNTL_WIN32_GET_HANDLE,
            (&mut handle as *mut RawHandle).cast()) };
        if rc == 0 {
            if handle.is_null() || handle as isize == -1 { return Err(UNVERIFIED.into()); }
            // SQLite owns this handle for the lifetime of the open connection.
            let handle = unsafe { BorrowedHandle::borrow_raw(handle) };
            let same = match mode {
                FileCheck::Strict => crate::draft::same_open_file(file, &handle),
                FileCheck::Worker => crate::draft::same_reader_source(file, &handle),
                FileCheck::Read => crate::draft::same_reader_file(file, &handle),
            };
            if !same.map_err(|_| UNVERIFIED)? {
                return Err(CHANGED.into());
            }
        } else if mode != FileCheck::Read || rc != SQLITE_NOTFOUND {
            return Err(UNVERIFIED.into());
        }
    }
    let same = match mode {
        FileCheck::Strict => crate::draft::still_at(file, path),
        FileCheck::Worker => crate::draft::reader_source_still_at(file, path),
        FileCheck::Read => crate::draft::reader_still_at(file, path),
    };
    if !same.map_err(|_| UNVERIFIED)? { return Err(CHANGED.into()); }
    Ok(())
}

impl Store {
    pub(crate) fn check_worker_source(&self, file: &std::fs::File, path: &Path) -> Result<()> {
        unsafe { check_vfs_source(self.0, file, path, FileCheck::Worker) }
    }
    pub(crate) fn check_source(&self, file: &std::fs::File, path: &Path) -> Result<()> {
        unsafe { check_connection_source(self.0, file, path, false) }
    }

    pub fn open(path: &Path) -> Result<Self> { Self::open_connection(path, None) }

    /// A read-only connection matching the originally published file. Its schema
    /// discovery and subsequent staged publication share this same transaction.
    pub(crate) fn open_local_snapshot(path: &Path, file: &std::fs::File) -> Result<Self> {
        Self::open_connection(path, Some(file))
    }

    fn open_connection(path: &Path, original: Option<&std::fs::File>) -> Result<Self> {
        #[cfg(unix)]
        let bytes = std::os::unix::ffi::OsStrExt::as_bytes(path.as_os_str());
        #[cfg(not(unix))]
        let bytes = path
            .to_str()
            .ok_or("Unsupported database path.")?
            .as_bytes();
        let mut attachments = path.as_os_str().to_owned();
        attachments.push("_att");
        let filename = CString::new(bytes).map_err(|_| "Invalid database path.")?;
        let mut db = ptr::null_mut();
        let result = unsafe { sqlite3_open_v2(filename.as_ptr(), &mut db, 1, ptr::null()) };
        let mut store = Self(db, PathBuf::from(attachments), 0, Cell::new(-1), std::rc::Rc::new(()));
        if result != 0 {
            return Err("Unable to open the mail database.".into());
        }
        // Prove the VFS file before inspecting a single schema row on local refresh.
        if let Some(file) = original {
            unsafe { check_connection_source(db, file, path, true)?; }
            store.begin_feed_snapshot()?;
        }
        folder_keys::register(db)?;
        // Mirrored desktop profiles and Android account files share the basic
        // list schema but may have different optional metadata.
        store.2 = {
            let mut fields = 0;
            let mut q = store.prepare(c"SELECT name,(SELECT type='view' FROM sqlite_master
                WHERE name='messages' COLLATE NOCASE),
                EXISTS(SELECT 1 FROM main.sqlite_master WHERE type='table' AND name='folders' COLLATE NOCASE)
                AND (SELECT count(*) FROM pragma_table_info('folders') WHERE name COLLATE NOCASE IN ('type','server_id'))=2
                FROM pragma_table_info('messages')", &[])?;
            while q.next()? {
                if unsafe { sqlite3_column_int64(q.raw, 1) } != 0 { fields |= 32; }
                fields |= match q.bytes(0)? {
                    b"sender_list" => 1, b"preview" => 2, b"preview_type" => 4,
                    b"read" => 8, b"flagged" => 16,
                    b"to_list" if unsafe { sqlite3_column_int64(q.raw, 1) == 0 && sqlite3_column_int64(q.raw, 2) != 0 } => PACKED_TO,
                    _ => 0,
                };
            }
            fields
        };
        Ok(store)
    }

    // A desktop mirror historically exposed already-decoded From display text via a view;
    // punctuation in it cannot establish a mailbox boundary.
    fn is_mirror(&self) -> bool { self.2 & 32 != 0 }

    pub(crate) fn data_version(&self) -> Result<i64> {
        let mut q = self.prepare(c"PRAGMA data_version", &[])?;
        if !q.next()? { return Err("Unable to verify the mail database revision.".into()); }
        Ok(unsafe { sqlite3_column_int64(q.raw, 0) })
    }

    pub(crate) fn check_page_version(&self) -> Result<()> {
        if self.3.get() != self.data_version()? { return Err("The mailbox changed. Refresh the message list.".into()); }
        Ok(())
    }

    fn prepare(&self, sql: &CStr, ids: &[i64]) -> Result<Statement<'_>> {
        let mut stmt = ptr::null_mut();
        let result =
            unsafe { sqlite3_prepare_v2(self.0, sql.as_ptr(), -1, &mut stmt, ptr::null_mut()) };
        let stmt = Statement {
            raw: stmt,
            _store: self,
        };
        if result != 0 {
            return Err("Unable to read the Mail database schema.".into());
        }
        for (index, &id) in ids.iter().enumerate() {
            if unsafe { sqlite3_bind_int64(stmt.raw, (index + 1) as c_int, id) } != 0 {
                return Err("Unable to select mail.".into());
            }
        }
        Ok(stmt)
    }

    // Keep the schema statement at SQLITE_ROW until the caller finishes reading the
    // classified folders. A schema change must not mix two different role policies.
    fn prepare_folder_query(&self, select: &str, ids: &[i64]) -> Result<(Statement<'_>, Statement<'_>)> {
        let imap_view = crate::sync::imap_folder_view_ddl();
        let mut schema = self.prepare(c"SELECT max(name='top_group' COLLATE NOCASE),max(name='type' COLLATE NOCASE),
            (SELECT sql FROM main.sqlite_master WHERE type='view' AND name='folders' COLLATE NOCASE
                AND (SELECT application_id FROM pragma_application_id)=?1 AND length(CAST(sql AS BLOB))<=?2),
            max(name='local_only' COLLATE NOCASE) AND
                (SELECT count(*) FROM main.sqlite_master WHERE type='table' AND name COLLATE NOCASE IN ('folders','messages'))=2
            FROM pragma_table_info('folders')", &[crate::sync::IMAP_APPLICATION_ID, (imap_view.len() * 2) as i64])?;
        if !schema.next()? { return Err("Unable to read the folder schema.".into()); }
        let top_group = if unsafe { sqlite3_column_int64(schema.raw, 0) } != 0 { "top_group IS 1" } else { "0" };
        let kind = if unsafe { sqlite3_column_int64(schema.raw, 1) } != 0 { "type" } else { "NULL" };
        let imap = i32::from(schema.bytes(2)? == imap_view);
        // Android's OutboxFolderStorage selects an unfiltered physical type='outbox'.
        // Ambiguous matches, including a hidden second row, cannot attest which ID was chosen.
        let local_outbox = if kind == "type" && unsafe { sqlite3_column_int64(schema.raw, 3) } != 0 {
            "CASE WHEN typeof(id)='integer' AND id!=-1 AND typeof(local_only)='integer' AND local_only=1
                AND type COLLATE BINARY='outbox' THEN id=(
                    SELECT min(candidate) FROM (SELECT id AS candidate FROM main.folders WHERE type='outbox' LIMIT 2)
                    HAVING count(*)=1) END"
        } else { "0" };
        // A malformed UTF-8 sequence can count as one SQLite character regardless
        // of its byte length. Bound TEXT in its database encoding before substr.
        // A valid 512-character prefix fits 2048 bytes in either UTF-8 or UTF-16.
        let label = |field: &str| format!("CASE typeof({field}) WHEN 'text' THEN
            substr(CAST(coalesce(substr(CAST({field} AS BLOB),1,2048),X'') AS TEXT),1,512)
            ELSE substr({field},1,512) END");
        let name = label("name");
        let server = label("server_id");
        let sql = CString::new(format!("WITH visible_folders AS (
            SELECT id,{name} AS title,{server} AS server_title,
                CASE WHEN typeof({kind})='text' AND length(CAST({kind} AS BLOB))<=14 THEN lower({kind}) END AS stored_type,
                server_id COLLATE NOCASE IS 'INBOX' AS canonical,{top_group} AS top,{local_outbox} AS local_outbox
            FROM main.folders WHERE visible=1), classified AS (
            SELECT *, CASE WHEN stored_type IN ('inbox','outbox','drafts','sent','trash','spam','archive') THEN stored_type
                WHEN stored_type='regular' AND {imap}=0 THEN 'regular'
                WHEN canonical THEN 'inbox' END AS role FROM visible_folders) {select}"))
            .expect("static SQL fragments contain no NULs");
        Ok((schema, self.prepare(&sql, ids)?))
    }

    pub fn folder_list(&self) -> Result<(Vec<FolderRow>, bool)> {
        let (_schema, mut stmt) = self.prepare_folder_query(
            "SELECT id,title,server_title,role,canonical,local_outbox FROM classified ORDER BY
                CASE WHEN role='inbox' AND stored_type='inbox' THEN 0 WHEN role='inbox' THEN 1
                     WHEN role='outbox' THEN 2 WHEN role IS NOT NULL AND role!='regular' THEN 3 ELSE 4 END,
                CASE WHEN role='inbox' THEN canonical END DESC,top DESC,
            mail_folder_key(title) COLLATE NOCASE,id LIMIT 2049", &[])?;
        // The pinned schema and row query describe one publication. Never open the original source.
        let mirror_inbox = self.is_mirror() && unsafe { crate::sync::owns_folder_inbox(self.0) };
        let mut rows = Vec::new();
        while stmt.next()? {
            if rows.len() == 2048 { return Ok((rows, true)); }
            let mut name = list_title(stmt.bytes(1)?);
            if name.is_empty() { name = list_title(stmt.bytes(2)?); }
            if name.is_empty() { name.push_str("Unnamed folder"); }
            let role = match stmt.bytes(3)? {
                b"regular" => Some(Role::Regular),
                b"inbox" => Some(Role::Inbox), b"outbox" => Some(Role::Outbox),
                b"sent" => Some(Role::Sent), b"drafts" => Some(Role::Drafts),
                b"trash" => Some(Role::Trash), b"archive" => Some(Role::Archive), b"spam" => Some(Role::Spam),
                _ => None,
            };
            let id = unsafe { sqlite3_column_int64(stmt.raw, 0) };
            let name_label = if mirror_inbox && id == 1 && role == Some(Role::Inbox) && unsafe { sqlite3_column_int64(stmt.raw, 4) } == 1 {
                FolderLabel::Inbox
            } else if unsafe { sqlite3_column_int64(stmt.raw, 5) } == 1 { FolderLabel::Outbox }
            else { FolderLabel::Stored };
            rows.push(FolderRow { id, name, role, name_label });
        }
        Ok((rows, false))
    }

    #[cfg(test)]
    pub fn folders(&self) -> Result<Vec<(i64, String)>> {
        self.folder_list().map(|(rows, _)| rows.into_iter().map(|r| (r.id, r.name)).collect())
    }

    #[cfg(test)]
    pub fn messages(&self, folder: i64) -> Result<Vec<(i64, String)>> {
        self.message_page(folder, PageRequest::Newest).map(|p| p.rows.into_iter().map(|r| (r.0, r.1)).collect())
    }

    pub fn message_page(&self, folder: i64, page: PageRequest) -> Result<MessagePage> {
        let (rows, version) = self.read_page(folder, page)?;
        self.3.set(version);
        Ok(rows)
    }

    /// Stage a neighboring page from the same revision as the currently drawn reader.
    /// An empty or superseded result must not retire the published page's revision.
    pub(crate) fn adjacent_page(&self, folder: i64, request: PageRequest) -> Result<Option<MessagePage>> {
        let (page, version) = self.read_page(folder, request)?;
        Ok((!page.rows.is_empty() && version == self.3.get()).then_some(page))
    }

    /// Recover a still-visible message outside the reloaded window. The ID lookup
    /// pins a snapshot across the neighbor seek and the ordinary page query.
    pub(crate) fn page_at_message(&self, folder: i64, id: i64) -> Result<Option<(PageRequest, MessagePage)>> {
        let mut selected = self.prepare(c"SELECT id,date FROM messages
            WHERE id=?2 AND folder_id=?1 AND deleted=0 AND empty=0", &[folder, id])?;
        if !selected.next()? { return Ok(None); }
        self.check_page_version()?;
        let newer = PageRequest::Newer(selected.message_cursor(1));
        let bindings = newer.bindings(folder);
        let pin = self.author_page_pin(folder)?;
        let maildir = matches!(pin, Some((_, crate::sync::AuthorMirror::Maildir { .. })));
        let mut request = PageRequest::Newest;
        // A real preceding row gives Older its exclusive cursor, including for
        // tied dates, NULL dates and the extreme signed SQLite IDs.
        for &(seek, order, count) in newer.ranges(maildir) {
            let query = format!("SELECT m.id,m.date FROM messages m{VISIBLE_FOLDER_MESSAGES}{seek} ORDER BY {order} LIMIT 1\0");
            let sql = CStr::from_bytes_with_nul(query.as_bytes()).expect("static SQL fragments contain no NULs");
            let mut neighbor = self.prepare(sql, &bindings[..count])?;
            if neighbor.next()? {
                request = PageRequest::Older(neighbor.message_cursor(1));
                break;
            }
        }
        let (page, version) = self.read_pinned_page(folder, request, pin)?;
        Ok((version == self.3.get() && page.rows.first().is_some_and(|row| row.0 == id))
            .then_some((request, page)))
    }

    fn read_page(&self, folder: i64, page: PageRequest) -> Result<(MessagePage, i64)> {
        self.read_pinned_page(folder, page, self.author_page_pin(folder)?)
    }
    fn read_pinned_page(&self, folder: i64, page: PageRequest, author_pin: Option<(Statement<'_>, crate::sync::AuthorMirror)>)
        -> Result<(MessagePage, i64)>
    {
        let mirror = author_pin.as_ref().map(|(_, kind)| *kind);
        let maildir = matches!(mirror, Some(crate::sync::AuthorMirror::Maildir { .. }));
        let maildir_attachments = matches!(mirror, Some(crate::sync::AuthorMirror::Maildir { version: 9..=11 }));
        let (projection, imap_flags, imap_attachments) = mirror.map(|kind| store_preview::Projection::from_pin(self, kind)).unwrap_or_default();
        // A retained account table can carry the Android row state. A same-named view
        // (including one substituted after open) is not its producer. Keep the
        // schema read at ROW until the page SELECT finishes on that same snapshot.
        let mut shape = if !self.is_mirror() {
            Some(self.prepare(c"SELECT max(name='attachment_count' COLLATE NOCASE),
                max(name='answered' COLLATE NOCASE),max(name='forwarded' COLLATE NOCASE),
                count(*)>0 AND (SELECT application_id FROM pragma_application_id)=0 AND
                (SELECT count(*) FROM pragma_table_info('folders','main') WHERE name COLLATE NOCASE IN ('local_only','last_updated'))=2,
                sum(name COLLATE NOCASE IN ('preview','preview_type'))=2 AND (SELECT application_id FROM pragma_application_id)=0
                FROM pragma_table_info('messages','main')
                WHERE (SELECT count(*) FROM main.sqlite_master WHERE type='table' AND name COLLATE NOCASE IN ('messages','folders'))=2", &[])?)
        } else { None };
        let (attachment_column, answered, forwarded, folder_check_columns, account_preview) = if let Some(s) = &mut shape {
            if !s.next()? { return Err("Unable to verify the message schema.".into()); }
            let has = |i| unsafe { sqlite3_column_int64(s.raw, i) == 1 };
            (has(0), has(1), has(2), has(3), has(4))
        } else { (false, false, false, false, false) };
        let ranges = page.ranges(maildir);
        let bindings = page.bindings(folder);
        let mut sql = String::with_capacity(if author_pin.is_some() { 900 } else { 512 });
        // TEXT substr stops at a NUL. Take a bounded prefix in the database's
        // encoding, then decode it as text so a NUL cannot hide the rest.
        sql.push_str("SELECT m.id,CASE typeof(m.subject) WHEN 'text' THEN
            CAST(substr(CAST(m.subject AS BLOB),1,4096) AS TEXT)
            ELSE substr(m.subject,1,1024) END,m.date");
        sql.push_str(if self.2 & 1 != 0 {
            ",CASE WHEN length(CAST(m.sender_list AS BLOB))<=2048 THEN m.sender_list END"
        } else { ",NULL" });
        if self.2 & 6 == 6 || account_preview {
            store_preview::stored(&mut sql, account_preview);
        } else { sql.push_str(",NULL"); }
        sql.push_str(if self.2 & 8 != 0 { ",m.read" } else { ",NULL" });
        sql.push_str(if self.2 & 16 != 0 { ",m.flagged" } else { ",NULL" });
        if self.2 & PACKED_TO != 0 {
            // The uncorrelated folder lookup is constant for the selected page. Folder names and
            // remote mirror display strings are not evidence that these are outgoing messages.
            use std::fmt::Write;
            write!(sql, ",CASE WHEN EXISTS(SELECT 1 FROM folders f WHERE f.id=?1 AND f.visible=1
                AND (SELECT count(*) FROM main.sqlite_master WHERE type='table' AND name COLLATE NOCASE IN ('messages','folders'))=2
                AND upper(f.server_id) IS NOT 'INBOX' AND typeof(f.type)='text' AND length(CAST(f.type AS BLOB))<=12
                AND lower(f.type) IN ('sent','drafts','outbox')) THEN CASE WHEN m.to_list IS NULL THEN ''
                WHEN typeof(m.to_list)='text' AND length(CAST(m.to_list AS BLOB))<={} THEN m.to_list END END", store_headers::MAX_FIELD).unwrap();
        }
        if author_pin.is_some() {
            sql.push(',');
            sql.push_str(store_authors::FIELDS);
            if let Some(source) = projection { source.fields(&mut sql); }
            if maildir_attachments { sql.push_str(",typeof(s.has_attachments)='integer' AND s.has_attachments=1"); }
            if imap_attachments {
                sql.push_str(",typeof(i.has_attachments)='integer' AND i.has_attachments=1 AND typeof(i.complete)='integer'
                    AND i.complete=1 AND typeof(i.raw)='blob' AND length(i.raw) BETWEEN 1 AND 1048576");
            }
            sql.push_str(if maildir { ",s.flags" } else if imap_flags { ",coalesce(o.flags,i.flags)" } else { ",NULL" });
            sql.push_str(" FROM messages m LEFT JOIN main.mail_authors a ON a.message_id=m.id AND a.position=0");
            if let Some(source) = projection { source.join(&mut sql); }
            else if imap_flags || imap_attachments { sql.push_str(store_preview::IMAP_JOIN); }
            if maildir { sql.push_str(" LEFT JOIN main.maildir_messages s ON s.id=m.id"); }
            if imap_flags { sql.push_str(" LEFT JOIN main.imap_flag_overrides o ON o.id=i.id"); }
        } else {
            if attachment_column {
                // Slot 7 belongs to packed To; mirror author/preview slots are unchanged.
                if self.2 & PACKED_TO == 0 { sql.push_str(",NULL"); }
                sql.push_str(",typeof(m.attachment_count)='integer' AND m.attachment_count BETWEEN 1 AND 2147483647");
            }
            use std::fmt::Write;
            sql.push_str(",0");
            // Android writes exactly zero or one for these two independent columns.
            for (present, col, bit) in [(answered, "answered", crate::sync::REPLIED), (forwarded, "forwarded", crate::sync::PASSED)] {
                if present { write!(sql, " | (typeof(m.{col})='integer' AND m.{col}=1)*{bit}").unwrap(); }
            }
            sql.push_str(" FROM messages m");
        }
        sql.push_str(VISIBLE_FOLDER_MESSAGES);
        let prefix = sql.len();
        let (mut first, mut last, mut more) = (None, None, false);
        let mut rows = Vec::new();
        let mut page_version = -1;
        'ranges: for &(seek, order, parameters) in ranges {
            sql.truncate(prefix);
            sql.push_str(seek);
            sql.push_str(" ORDER BY ");
            sql.push_str(order);
            sql.push_str(" LIMIT 501\0");
            let query = CStr::from_bytes_with_nul(sql.as_bytes()).expect("static SQL fragments contain no NULs");
            let mut stmt = self.prepare(query, &bindings[..parameters])?;
            // Status follows all legacy fields, including optional repaired-body columns.
            let status_col = unsafe { sqlite3_column_count(stmt.raw) } - 1;
            let attachment_col = if maildir_attachments || imap_attachments { Some(status_col - 1) } else { attachment_column.then_some(8) };
            while stmt.next()? {
                // Capture the revision while this SELECT holds its snapshot.
                if rows.is_empty() { page_version = self.data_version()?; }
                if rows.len() == 500 { more = true; break 'ranges; }
                let (cursor, row) = stmt.message_row(mirror, projection, attachment_col, status_col)?;
                first.get_or_insert(cursor);
                last = Some(cursor);
                rows.push(row);
            }
        }
        let (older,newer) = match page {
            PageRequest::Newest => (last.filter(|_| more), None),
            PageRequest::Older(c) => (last.filter(|_| more), first.or(Some(c))),
            PageRequest::Newer(c) => { rows.reverse(); (first.or(Some(c)), last.filter(|_| more)) }
        };
        let first_scan_source = if matches!(mirror, Some(crate::sync::AuthorMirror::Maildir { version: 10..=11 })) {
            // author_pin still holds the visible folder and its registration schema at SQLITE_ROW.
            unsafe { crate::sync::first_scan_source(self.0)? }
        } else { None };
        // Only an empty newest page needs this selected-folder lookup. The shape
        // statement still pins both physical tables. Older schemas lacking either
        // column have no such status; never turn a SQL coercion into positive evidence.
        let never_synced = if folder_check_columns && rows.is_empty() && matches!(page, PageRequest::Newest) {
            let mut q = self.prepare(c"SELECT (local_only IS NULL OR (typeof(local_only)='integer' AND local_only=0))
                AND (last_updated IS NULL OR (typeof(last_updated)='integer' AND last_updated=0))
                FROM main.folders WHERE id=?1 AND visible=1 LIMIT 2", &[folder])?;
            q.next()? && unsafe { sqlite3_column_int64(q.raw,0) == 1 } && !q.next()?
        } else { false };
        Ok((MessagePage { rows, older, newer, first_scan_source, never_synced }, page_version))
    }

    pub fn read_scene(&self, folder: i64, id: i64) -> Result<mail_reader_document::ReaderDocument> {
        crate::reader::read_scene(self, folder, id)
    }

    #[cfg(test)]
    pub(crate) fn reader_text(&self, folder: i64, id: i64) -> Result<String> {
        self.read_scene(folder,id).map(|s| s.text)
    }
}

fn source_subject(bytes: &[u8]) -> String {
    // 4096 bytes hold the first 1024 scalar values in UTF-8 or UTF-16.
    let subject = String::from_utf8_lossy(bytes);
    if subject.len() > 1024 {
        if let Some((end, _)) = subject.char_indices().nth(1024) { return subject[..end].to_owned(); }
    }
    subject.into_owned()
}

// Folder names, participant labels and preview text remain single-line.
fn list_title(bytes: &[u8]) -> String {
    let value = String::from_utf8_lossy(bytes);
    if value.trim().is_empty() { return String::new(); }
    if !value.contains(|ch: char| ch.is_control() || matches!(ch, '\u{2028}' | '\u{2029}')) { return value.into_owned(); }
    let mut title = String::with_capacity(value.len());
    for word in value.split(|c: char| c.is_whitespace() || c.is_control()).filter(|w| !w.is_empty()) {
        if !title.is_empty() { title.push(' '); }
        title.push_str(word);
    }
    title
}
