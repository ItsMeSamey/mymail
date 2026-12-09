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
pub(crate) use store_manual_refresh::{AccountPickerOrigin, AccountSwitchSource, MaildirPickerOrigin, NOT_LOCAL_ACCOUNT, SOURCE_CHANGED};
#[cfg(target_os = "linux")]
#[path = "folder_collation_linux.rs"]
mod folder_collation;
#[cfg(target_os = "windows")]
#[path = "folder_collation_windows.rs"]
mod folder_collation;
#[path = "store_folder_keys.rs"]
mod folder_keys;
#[cfg(test)]
pub(crate) use folder_keys::subject_mapping_available;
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
pub(crate) use store_reply::QuoteHeaders;
#[path = "store_forward.rs"]
mod store_forward;
pub(crate) use store_forward::{ForwardSource, SelectedMetadata};
#[path = "row_meta.rs"]
mod row_meta;
pub(crate) use row_meta::{show_name, InboxAppearance, InboxPresentation, PreviewLines, RowStatus};
pub use row_meta::RowMeta;

// A feed page carries label prefixes. Only the open reader may resolve the rest.
pub(crate) const FEED_SUBJECT_CHARS: usize = 1024;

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
    fn sqlite3_bind_parameter_index(stmt: Handle, name: *const c_char) -> c_int;
    fn sqlite3_errcode(db: Handle) -> c_int;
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
    fn sqlite3_bind_text(stmt: Handle, index: c_int, data: *const c_char, len: c_int, destructor: *const c_void) -> c_int;
    fn sqlite3_bind_double(stmt: Handle, col: c_int, value: f64) -> c_int;
    fn sqlite3_bind_int64(stmt: Handle, col: c_int, value: i64) -> c_int;
    fn sqlite3_step(stmt: Handle) -> c_int;
    fn sqlite3_column_double(stmt: Handle, col: c_int) -> f64;
    fn sqlite3_column_int64(stmt: Handle, col: c_int) -> i64;
    fn sqlite3_column_count(stmt: Handle) -> c_int;
    fn sqlite3_column_type(stmt: Handle, col: c_int) -> c_int;
    fn sqlite3_column_blob(stmt: Handle, col: c_int) -> *const u8;
    fn sqlite3_column_text(stmt: Handle, col: c_int) -> *const u8;
    fn sqlite3_column_bytes(stmt: Handle, col: c_int) -> c_int;
}

// Ordinary Android folder/message tables can carry the original packed recipient list.
const PACKED_TO: u8 = 64;
const LOCAL_ONLY_COLUMN: u8 = 128;

pub struct Store(Handle, PathBuf, u8, Cell<i64>, std::rc::Rc<()>, std::cell::RefCell<Vec<FlagOverride>>, pub(super) Cell<Option<SenderContext>>);

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct FolderRow {
    pub id: i64,
    pub name: String,
    pub role: Option<Role>,
    pub unread_count: Option<u64>,
    pub starred_count: Option<u64>,
    name_label: FolderLabel,
    startup_server: Option<Box<str>>,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
enum FolderLabel { Stored, Inbox, Outbox }

impl FolderRow {
    pub(crate) fn same_choice(&self, other: &Self) -> bool {
        self.id == other.id && self.name == other.name && self.role == other.role &&
            self.name_label == other.name_label && self.startup_server == other.startup_server
    }

    pub(crate) fn can_set_startup_folder(&self) -> bool { self.startup_server.is_some() }

    pub(crate) fn startup_server(&self) -> Option<&str> { self.startup_server.as_deref() }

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

#[derive(Clone, Copy, Debug, Default, Eq, PartialEq)]
pub(crate) enum DateOrder { #[default] LatestFirst, EarliestFirst }

#[derive(Clone, PartialEq)]
struct FlagOverride {
    folder: i64,
    id: i64,
    identity: FlagReaderIdentity,
    unread: Option<bool>,
    starred: Option<bool>,
    changed: u8,
}

pub(super) struct PriorFlagVisits(Vec<FlagOverride>);

impl PriorFlagVisits {
    pub(super) fn affects(&self, field: SortField) -> bool { self.0.iter().any(|v| v.affects(field)) }
}

#[derive(Clone, Debug, Eq, PartialEq)]
pub(super) struct FlagReaderIdentity { server: Option<String>, uid: String, epoch: FolderEpoch }

#[derive(Debug, Default, Eq, PartialEq)]
pub(super) enum PhysicalReaderIdentity {
    #[default]
    Legacy,
    Verified(FlagReaderIdentity),
    Unverified,
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
enum FolderEpoch { Legacy, Value(u32), Unverified }

impl FlagOverride {
    fn affects(&self, field: SortField) -> bool {
        match field { SortField::Unread => self.changed & 8 != 0, SortField::Starred => self.changed & 16 != 0, _ => false }
    }
    fn bit(&self, field: SortField) -> Option<bool> {
        match field { SortField::Unread => self.unread, SortField::Starred => self.starred, _ => None }
    }
}

#[derive(Clone, Copy, Debug, Default, Eq, PartialEq)]
pub(crate) enum SortField { #[default] Date, Arrival, Unread, Starred, Subject, Attachment, Sender }

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub(crate) struct SenderContext { pub show_names: bool, pub unknown_sender: &'static str }

macro_rules! sender_key {
    ($row:literal) => { concat!("mail_sender_key(CASE WHEN length(CAST(", $row, ".sender_list AS BLOB))>2048 THEN x'ff' ELSE ",
        $row, ".sender_list END,?4,?5,mail_cursor_long(", $row, ".date)) COLLATE MAIL_SUBJECT_CI") };
}
pub(crate) const INVALID_SENDER_ORDER: &str = "Sender order requires complete display names in the account Inbox.";

#[derive(Clone, Copy, Debug, Default, Eq, PartialEq)]
pub(crate) struct InboxSort {
    field: SortField,
    date: DateOrder,
    arrival: DateOrder,
    unread: DateOrder,
    starred: DateOrder,
    subject: DateOrder,
    attachment: DateOrder,
    sender: DateOrder,
}

// CursorWindow maps SQL NULL to zero for comparisons. Presentation keeps an
// absent or unsupported timestamp absent. INTEGER never calls the converter.
macro_rules! physical_time {
    ($column:literal, $missing:literal) => {
        concat!("CASE typeof(", $column, ") WHEN 'integer' THEN ", $column,
            " WHEN 'null' THEN ", $missing, " ELSE coalesce(mail_cursor_long(", $column, "),", $missing, ") END")
    };
}

#[derive(Clone, Copy, PartialEq, Eq)]
enum DateSource { Account, LegacyTables, Other }

#[derive(Clone, Copy, PartialEq, Eq)]
enum ThreadRelation { Absent, Physical, Incompatible }

impl ThreadRelation {
    fn filter(self) -> &'static str {
        if self == Self::Physical { " AND EXISTS(SELECT 1 FROM main.threads t WHERE t.message_id=m.id)" } else { "" }
    }
}

impl InboxSort {
    pub(crate) fn field(self) -> SortField { self.field }
    pub(crate) fn order(self) -> DateOrder {
        match self.field { SortField::Date => self.date, SortField::Arrival => self.arrival,
            SortField::Unread => self.unread, SortField::Starred => self.starred, SortField::Subject => self.subject,
            SortField::Attachment => self.attachment, SortField::Sender => self.sender }
    }

    pub(crate) fn choose(self, field: SortField) -> Self {
        if self.field != field { return Self { field, ..self }; }
        self.with_order(match self.order() {
            DateOrder::LatestFirst => DateOrder::EarliestFirst, DateOrder::EarliestFirst => DateOrder::LatestFirst,
        })
    }

    pub(crate) fn with_order(self, order: DateOrder) -> Self {
        match self.field {
            SortField::Date => Self { date: order, ..self },
            SortField::Arrival => Self { arrival: order, ..self },
            SortField::Unread => Self { unread: order, ..self },
            SortField::Starred => Self { starred: order, ..self },
            SortField::Subject => Self { subject: order, ..self },
            SortField::Attachment => Self { attachment: order, ..self },
            SortField::Sender => Self { sender: order, ..self },
        }
    }

    pub(crate) fn encode(self) -> u16 {
        let field = match self.field {
            SortField::Sender => 1024,
            SortField::Subject => 128,
            SortField::Attachment => 256,
            field => (field as u16) << 2,
        };
        u16::from(self.date == DateOrder::EarliestFirst) | (u16::from(self.arrival == DateOrder::EarliestFirst) << 1)
            | field
            | (u16::from(self.unread == DateOrder::EarliestFirst) << 4)
            | (u16::from(self.starred == DateOrder::EarliestFirst) << 5)
            | (u16::from(self.subject == DateOrder::EarliestFirst) << 6)
            | (u16::from(self.sender == DateOrder::EarliestFirst) << 11)
            | (u16::from(self.attachment == DateOrder::EarliestFirst) << 9)
    }

    pub(crate) fn decode(value: u16) -> Option<Self> {
        let direction = |bit: u16| if value & bit != 0 { DateOrder::EarliestFirst } else { DateOrder::LatestFirst };
        if value & !4095 != 0 { return None; }
        let field = if value & 1024 != 0 {
            if value & (256|128|12) != 0 { return None; }
            SortField::Sender
        } else if value & 256 != 0 {
            if value & (128|12) != 0 { return None; }
            SortField::Attachment
        } else if value & 128 != 0 {
            if value & 12 != 0 { return None; }
            SortField::Subject
        } else { [SortField::Date, SortField::Arrival, SortField::Unread, SortField::Starred][usize::from(value >> 2 & 3)] };
        Some(Self { field,
            date: direction(1), arrival: direction(2), unread: direction(16), starred: direction(32), subject: direction(64), attachment: direction(512), sender: direction(2048),
        })
    }

    pub(super) fn for_source(self, available: bool) -> Self {
        if available { self } else { Self { field: SortField::Date, ..self } }
    }

    fn column(self, source: DateSource) -> &'static str {
        match self.field {
            SortField::Attachment => "mail_cursor_long(m.date)",
            SortField::Arrival => physical_time!("m.internal_date", "0"),
            _ if source == DateSource::Account => physical_time!("m.date", "0"),
            _ if source == DateSource::LegacyTables => "coalesce(CAST(m.date AS INTEGER),0)",
            _ => "m.date",
        }
    }

}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct MessageCursor {
    date: Option<i64>,
    id: i64,
    // Maildir's indexed arithmetic expression can promote an integer to REAL.
    // Retain its exact comparison key independently of the displayed timestamp.
    real_bits: Option<u64>,
    flag_group: bool,
}
#[derive(Clone, Copy, Debug)]
pub enum PageRequest { Newest, Older(MessageCursor), Newer(MessageCursor) }
// Cursor.getInt narrows Android's stored INTEGER count to signed int32.
// CursorWindow.getInt narrows getLong to a signed Java int. A stored NULL
// reads as zero; an unsupported storage value stays unknown.
macro_rules! account_flag {
    ($column:literal) => { concat!("((mail_cursor_long(", $column, ") & 4294967295)=1)") };
}
const ACCOUNT_READ: &str = account_flag!("m.read");
const ACCOUNT_STARRED: &str = account_flag!("m.flagged");
pub(crate) const INVALID_FLAG_ORDER: &str = "This folder contains a message flag that cannot be sorted.";
const ACCOUNT_ATTACHMENT: &str = "((mail_cursor_long(m.attachment_count) & 4294967295) BETWEEN 1 AND 2147483647)";
pub(crate) const INVALID_ATTACHMENT_ORDER: &str = "This folder contains a count or date that cannot be used for attachment order.";
const VISIBLE_FOLDER_MESSAGES: &str = " WHERE m.folder_id=?1 AND m.deleted=0 AND m.empty=0
    AND EXISTS(SELECT 1 FROM folders WHERE id=?1 AND visible=1)";
impl PageRequest {
    fn subject_boundary(self, field: SortField) -> &'static str {
        if matches!(field, SortField::Subject | SortField::Sender) && !matches!(self, Self::Newest) {
            " JOIN main.messages b ON b.id=?2 AND b.folder_id=?1 AND b.deleted=0 AND b.empty=0"
        } else { "" }
    }

    fn ranges(self, maildir: bool, sort: InboxSort, source: DateSource) -> &'static [(&'static str, &'static str, usize)] {
        // Use the raw date so the Maildir expression index can stream these ranges.
        // SQLite sorts NULL dates last in descending order.
        const DESC: &str = "m.date DESC,m.id DESC";
        const ASC: &str = "m.date,m.id";
        if source != DateSource::Other {
            // Cursor.getLong supplies zero for SQL NULL in Android's final list comparator.
            macro_rules! account_ranges {
                ($key:expr) => {{
                    const LATEST: &str = concat!($key, " DESC,m.id DESC");
                    const LATEST_BACK: &str = concat!($key, ",m.id");
                    const EARLIEST: &str = concat!($key, ",m.id DESC");
                    const EARLIEST_BACK: &str = concat!($key, " DESC,m.id");
                    match (sort.order(), self) {
                        (DateOrder::LatestFirst, Self::Newest) => &[("", LATEST, 1)],
                        (DateOrder::LatestFirst, Self::Older(_)) =>
                            &[(concat!(" AND (", $key, ",m.id)<(?2,?3)"), LATEST, 3)],
                        (DateOrder::LatestFirst, Self::Newer(_)) =>
                            &[(concat!(" AND (", $key, ",m.id)>(?2,?3)"), LATEST_BACK, 3)],
                        (DateOrder::EarliestFirst, Self::Newest) => &[("", EARLIEST, 1)],
                        (DateOrder::EarliestFirst, Self::Older(_)) =>
                            &[(concat!(" AND (", $key, ">?2 OR (", $key, "=?2 AND m.id<?3))"), EARLIEST, 3)],
                        (DateOrder::EarliestFirst, Self::Newer(_)) =>
                            &[(concat!(" AND (", $key, "<?2 OR (", $key, "=?2 AND m.id>?3))"), EARLIEST_BACK, 3)],
                    }
                }};
            }
            return match sort.field() {
                SortField::Unread | SortField::Starred | SortField::Subject | SortField::Attachment | SortField::Sender => unreachable!("flag sort has a composite cursor"),
                SortField::Date if source==DateSource::LegacyTables => account_ranges!("coalesce(CAST(m.date AS INTEGER),0)"),
                SortField::Date => account_ranges!(physical_time!("m.date", "0")),
                SortField::Arrival => account_ranges!(physical_time!("m.internal_date", "0")),
            };
        }
        if !maildir {
            // Nullable numeric conversion matches sqlite3_column_int64 for REAL, TEXT and BLOB.
            // Cursor equality, row order and predecessor recovery must all use the same value.
            const FORWARD: &str = "CAST(m.date AS INTEGER),m.id DESC";
            const BACK: &str = "CAST(m.date AS INTEGER) DESC,m.id";
            const LATEST: &str = "CAST(m.date AS INTEGER) DESC,m.id DESC";
            const LATEST_BACK: &str = "CAST(m.date AS INTEGER),m.id";
            return match (sort.order(), self) {
                (DateOrder::EarliestFirst, Self::Newest) => &[("", FORWARD, 1)],
                (DateOrder::EarliestFirst, Self::Older(MessageCursor { date: Some(_), .. })) =>
                    &[(" AND (CAST(m.date AS INTEGER)>?2 OR (CAST(m.date AS INTEGER)=?2 AND m.id<?3))", FORWARD, 3)],
                (DateOrder::EarliestFirst, Self::Newer(MessageCursor { date: Some(_), .. })) =>
                    &[(" AND (CAST(m.date AS INTEGER)<?2 OR m.date IS NULL OR (CAST(m.date AS INTEGER)=?2 AND m.id>?3))", BACK, 3)],
                (DateOrder::EarliestFirst, Self::Older(_)) => &[(" AND (m.date IS NOT NULL OR m.id<?2)", FORWARD, 2)],
                (DateOrder::EarliestFirst, Self::Newer(_)) => &[(" AND m.date IS NULL AND m.id>?2", BACK, 2)],
                (DateOrder::LatestFirst, Self::Newest) => &[("", LATEST, 1)],
                (DateOrder::LatestFirst, Self::Older(MessageCursor { date: Some(_), .. })) =>
                    &[(" AND ((CAST(m.date AS INTEGER),m.id)<(?2,?3) OR m.date IS NULL)", LATEST, 3)],
                (DateOrder::LatestFirst, Self::Newer(MessageCursor { date: Some(_), .. })) =>
                    &[(" AND (CAST(m.date AS INTEGER),m.id)>(?2,?3)", LATEST_BACK, 3)],
                (DateOrder::LatestFirst, Self::Older(_)) => &[(" AND m.date IS NULL AND m.id<?2", LATEST, 2)],
                (DateOrder::LatestFirst, Self::Newer(_)) => &[(" AND (m.date IS NOT NULL OR m.id>?2)", LATEST_BACK, 2)],
            };
        }
        match self {
            // The verified Maildir pin holds one snapshot across these disjoint ranges.
            // Equal dates seek by ID, then distinct dates stream from the expression index.
            // Damaged timestamps can yield NULL, which sorts last on the way back.
            PageRequest::Older(MessageCursor { date: Some(_), .. }) => &[
                (" AND m.date=?2 AND m.id<?3", "m.id DESC", 3),
                (" AND m.date<?2", DESC, 2),
                (" AND m.date IS NULL", "m.id DESC", 1),
            ],
            PageRequest::Newer(MessageCursor { date: Some(_), .. }) => &[
                (" AND m.date=?2 AND m.id>?3", "m.id", 3),
                (" AND m.date>?2", ASC, 2),
            ],
            PageRequest::Newest => &[("", DESC, 1)],
            PageRequest::Older(_) => &[(" AND m.date IS NULL AND m.id<?2", "m.id DESC", 2)],
            PageRequest::Newer(_) => &[
                (" AND m.date IS NULL AND m.id>?2", "m.id", 2),
                // SQLite negative infinity includes every numeric date and seeks past NULL.
                (" AND m.date>=-1e999", ASC, 1),
            ],
        }
    }

    fn bindings(self, folder: i64, account_dates: bool) -> [i64; 3] {
        match self {
            PageRequest::Newest => [folder, 0, 0],
            PageRequest::Older(c) | PageRequest::Newer(c) => [folder, c.date.unwrap_or(if account_dates { 0 } else { c.id }), c.id],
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

// A local-account Subject that fit the original 4096-byte budget in *either*
// supported SQLite text representation must behave the same in another profile.
// The SQL prefilter therefore allows at most twice that size (ASCII in UTF-16).
const SUBJECT_BYTES: usize = 4096;
const SUBJECT_SQL_PREFILTER: i64 = (SUBJECT_BYTES * 2) as i64;

impl Statement<'_> {
    /// SQLite NULL is the empty subject on Android LocalMessage. Callers with
    /// optional MIME fields keep their own NULL semantics. Never clip an edit.
    fn compose_subject(&self) -> Result<Option<String>> {
        let bytes = self.bytes(0)?;
        let text = std::str::from_utf8(bytes).map_err(|_| "Unsupported text encoding.".to_owned())?;
        if (bytes.len() > SUBJECT_BYTES && text.encode_utf16().count() > SUBJECT_BYTES / 2)
            || text.chars().any(|c| c.is_control() || matches!(c, '\u{2028}' | '\u{2029}')) {
            return Ok(None);
        }
        Ok(Some(text.to_owned()))
    }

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
    fn message_cursor(&self, date_column: c_int, maildir: bool) -> MessageCursor {
        unsafe {
            let kind = sqlite3_column_type(self.raw, date_column);
            MessageCursor {
                flag_group: false,
                real_bits: (maildir && kind == 2).then(|| sqlite3_column_double(self.raw, date_column).to_bits()),
                id: sqlite3_column_int64(self.raw, 0),
                date: (kind != 5).then(|| sqlite3_column_int64(self.raw, date_column)),
            }
        }
    }
    fn message_row(&self, mirror: Option<crate::sync::AuthorMirror>, projection: Option<store_preview::Projection>,
        attachment_col: Option<c_int>, status_col: c_int, physical: bool) -> Result<(MessageCursor, MessageRow)> {
        let key = self.message_cursor(2, matches!(mirror, Some(crate::sync::AuthorMirror::Maildir { .. })));
        let MessageCursor { id, date, .. } = key;
        let subject = source_subject(self.bytes(1)?);
        let flag = |column| unsafe {
            (sqlite3_column_type(self.raw,column) == 1).then(|| sqlite3_column_int64(self.raw,column) != 0)
        };
        let author = if mirror.is_some() { self.author_at(7)? } else { None };
        let missing_sender = physical && unsafe { sqlite3_column_type(self.raw,3) } == 1 && unsafe { sqlite3_column_int64(self.raw,3) } == -1;
        let fallback = if author.is_some() || missing_sender { &[][..] } else { self.bytes(3)? };
        let (preview, encrypted) = match unsafe { sqlite3_column_type(self.raw, 4) } {
            3 => (self.column_bytes(4, true)?, false),
            1 => (&[][..], unsafe { sqlite3_column_int64(self.raw, 4) } == 1),
            _ => (&[][..], false),
        };
        let mut meta = RowMeta::from_source(self._store.is_mirror(), fallback, preview, date, flag(5), flag(6));
        meta.missing_sender = missing_sender;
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

/// Hold the original inode for identity checks. An ordinary independent
/// open/close on Linux would release this process's POSIX SQLite locks on
/// that inode, including locks held through a hard-link alias.
pub(crate) fn open_file_witness(path: &Path) -> std::io::Result<std::fs::File> {
    #[cfg(target_os = "linux")]
    {
        use std::os::unix::fs::OpenOptionsExt;
        std::fs::File::options().read(true).custom_flags(libc::O_PATH).open(path)
    }
    #[cfg(not(target_os = "linux"))]
    { std::fs::File::open(path) }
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
        let mut store = Self(db, PathBuf::from(attachments), 0, Cell::new(-1), std::rc::Rc::new(()), Default::default(), Cell::new(None));
        if result != 0 {
            return Err("Unable to open the mail database.".into());
        }
        // Prove the VFS file before inspecting a single schema row on local refresh.
        if let Some(file) = original {
            unsafe { check_connection_source(db, file, path, true)?; }
            store.begin_feed_snapshot()?;
            // Let the SQLite VFS read the format on its managed descriptor.
            // The retained Linux identity witness is intentionally unreadable.
            let format = store.prepare(c"PRAGMA schema_version", &[]).and_then(|mut q| q.next());
            if let Err(error) = format {
                return Err(if unsafe { sqlite3_errcode(db) } == 26 { NOT_LOCAL_ACCOUNT.into() } else { error });
            }
        }
        folder_keys::register(db)?;
        // Mirrored desktop profiles and Android account files share the basic
        // list schema but may have different optional metadata.
        store.2 = {
            let mut fields = 0;
            let mut q = store.prepare(c"SELECT name,(SELECT type='view' FROM sqlite_master
                WHERE name='messages' COLLATE NOCASE),
                EXISTS(SELECT 1 FROM main.sqlite_master WHERE type='table' AND name='folders' COLLATE NOCASE)
                AND (SELECT count(*) FROM pragma_table_info('folders') WHERE name COLLATE NOCASE IN ('type','server_id'))=2,
                EXISTS(SELECT 1 FROM pragma_table_info('folders') WHERE name='local_only' COLLATE NOCASE)
                FROM pragma_table_info('messages')", &[])?;
            while q.next()? {
                if unsafe { sqlite3_column_int64(q.raw, 1) } != 0 { fields |= 32; }
                if unsafe { sqlite3_column_int64(q.raw, 3) } != 0 { fields |= LOCAL_ONLY_COLUMN; }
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

    pub(crate) fn published_page_version(&self) -> i64 { self.3.get() }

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
                (SELECT count(*) FROM main.sqlite_master WHERE type='table' AND name COLLATE NOCASE IN ('folders','messages'))=2,
            max(name='local_only' COLLATE NOCASE) AND (SELECT application_id FROM pragma_application_id)=0
                AND (SELECT count(*) FROM main.sqlite_master WHERE type='table' AND name COLLATE NOCASE IN ('messages','folders'))=2
                AND sum(pk>0)=1 AND max(name COLLATE NOCASE='id' AND upper(type)='INTEGER' AND pk=1)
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
        // Preserve the complete remote identifier only for a physical account row.
        let startup = if unsafe { sqlite3_column_int64(schema.raw, 4) } == 1 {
            format!("CASE WHEN typeof(id)='integer' AND id>0 AND typeof(local_only)='integer' AND local_only=0
                AND {kind} COLLATE NOCASE IS NOT 'outbox' AND typeof(server_id)='text'
                AND length(CAST(server_id AS BLOB)) BETWEEN 1 AND 8192 THEN server_id END")
        } else { "NULL".to_owned() };
        let name = label("name");
        let server = label("server_id");
        let sql = CString::new(format!("WITH visible_folders AS (
            SELECT id,{name} AS title,{server} AS server_title,{startup} AS startup_server,
                CASE WHEN typeof({kind})='text' AND length(CAST({kind} AS BLOB))<=14 THEN lower({kind}) END AS stored_type,
                server_id COLLATE NOCASE IS 'INBOX' AS canonical,{top_group} AS top,{local_outbox} AS local_outbox
            FROM main.folders WHERE visible=1), classified AS (
            SELECT *, CASE WHEN stored_type IN ('inbox','outbox','drafts','sent','trash','spam','archive') THEN stored_type
                WHEN stored_type='regular' AND {imap}=0 THEN 'regular'
                WHEN canonical THEN 'inbox' END AS role FROM visible_folders) {select}"))
            .expect("static SQL fragments contain no NULs");
        Ok((schema, self.prepare(&sql, ids)?))
    }

    #[cfg(test)]
    pub fn folder_list(&self) -> Result<(Vec<FolderRow>, bool)> {
        let mut pin = self.prepare(c"SELECT 1 FROM main.sqlite_master LIMIT 1", &[])?;
        pin.next()?;
        let origin = self.foreground_source(crate::sync::SourceScope::All).ok().flatten();
        self.startup_folder_list(origin.as_ref()).map(|(rows, limited, _)| (rows, limited))
    }

    pub(crate) fn startup_folder_list(&self, origin: Option<&crate::sync::RefreshSource>) -> Result<(Vec<FolderRow>, bool, bool)> {
        let (schema, mut stmt) = self.prepare_folder_query(
            "SELECT id,title,server_title,role,canonical,local_outbox,startup_server FROM classified ORDER BY
                CASE WHEN role='inbox' AND stored_type='inbox' THEN 0 WHEN role='inbox' THEN 1
                     WHEN role='outbox' THEN 2 WHEN role IS NOT NULL AND role!='regular' THEN 3 ELSE 4 END,
                CASE WHEN role='inbox' THEN canonical END DESC,top DESC,
            mail_folder_key(title) COLLATE NOCASE,id LIMIT 2049", &[])?;
        // The pinned schema and row query describe one publication. Never open the original source.
        let supports_startup = unsafe { sqlite3_column_int64(schema.raw, 4) } == 1;
        let mirror_inbox = self.is_mirror() && unsafe { crate::sync::owns_folder_inbox(self.0) };
        let mut rows = Vec::new();
        while stmt.next()? {
            if rows.len() == 2048 { return Ok((rows, true, supports_startup)); }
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
            if id == 1 && name_label == FolderLabel::Stored {
                if let Some(crate::sync::RefreshSource::Imap { mailbox, .. }) = origin {
                    // Decode the complete verified registration, before clipping the label. The
                    // SQL title may end inside a shift sequence at its 512-character boundary.
                    if let Some(decoded) = crate::imap_name::display(&mailbox.mailbox) {
                        let end = decoded.char_indices().nth(512).map_or(decoded.len(), |(index, _)| index);
                        let label = list_title(&decoded.as_bytes()[..end]);
                        if !label.is_empty() { name = label; }
                    }
                }
            }
            let startup_server = std::str::from_utf8(stmt.bytes(6)?).ok()
                .filter(|s| !s.is_empty() && s.len() <= 4096 && !s.contains('\0')).map(Box::from);
            rows.push(FolderRow { id, name, role, name_label, startup_server, unread_count: None, starred_count: None });
        }
        Ok((rows, false, supports_startup))
    }

    pub(crate) fn read_folder_counts(&self, rows: &mut [FolderRow], expected_version: i64) -> Result<()> {
        if rows.len() > 2048 { return Err("Too many published folders.".into()); }
        let check_version = || {
            if self.data_version()? == expected_version { Ok(()) }
            else { Err("The mailbox changed. Refresh the folder list.".to_owned()) }
        };
        self.begin_feed_snapshot()?;
        let counts = check_version().and_then(|()| self.stage_folder_counts(rows));
        if let Err(error) = self.end_feed_snapshot(counts.is_ok()) {
            let _ = self.end_feed_snapshot(false);
            return Err(error);
        }
        let counts = counts?;
        check_version()?;
        for row in rows.iter_mut() { row.unread_count = None; row.starred_count = None; }
        for (i, unread, starred) in counts {
            rows[i].unread_count = unread;
            rows[i].starred_count = starred;
        }
        Ok(())
    }

    fn stage_folder_counts(&self, rows: &[FolderRow]) -> Result<Vec<(usize, Option<u64>, Option<u64>)>> {
        if rows.is_empty() { return Ok(Vec::new()); }
        let mut shape = self.prepare(c"SELECT
            EXISTS(SELECT 1 FROM pragma_table_info('messages','main') WHERE name='read' COLLATE NOCASE),
            EXISTS(SELECT 1 FROM pragma_table_info('messages','main') WHERE name='flagged' COLLATE NOCASE),
            EXISTS(SELECT 1 FROM pragma_table_info('folders','main') WHERE name='type' COLLATE NOCASE)
            WHERE (SELECT application_id FROM pragma_application_id)=0
            AND (SELECT count(*) FROM main.sqlite_master WHERE type='table' AND lower(sql) LIKE 'create table %'
                AND name COLLATE NOCASE IN ('messages','folders'))=2
            AND (SELECT count(*) FROM pragma_table_info('messages','main')
                WHERE name COLLATE NOCASE IN ('id','folder_id','empty','deleted'))=4
            AND (SELECT sum(pk>0)=1 AND max(name='id' COLLATE NOCASE AND upper(type)='INTEGER' AND pk=1)
                FROM pragma_table_info('folders','main'))", &[])?;
        if !shape.next()? { return Ok(Vec::new()); }
        let has_read = unsafe { sqlite3_column_int64(shape.raw,0) } != 0;
        let has_star = unsafe { sqlite3_column_int64(shape.raw,1) } != 0;
        let has_type = unsafe { sqlite3_column_int64(shape.raw,2) } != 0;
        if !has_read && !has_star && !rows.iter().any(|r| r.name_label == FolderLabel::Outbox) { return Ok(Vec::new()); }

        // The 2048 INTEGER PRIMARY KEYs can exceed older SQLite bind limits.
        let mut ids = String::new();
        for row in rows.iter() {
            use std::fmt::Write;
            if !ids.is_empty() { ids.push(','); }
            write!(ids, "{}", row.id).expect("writing to String is infallible");
        }
        let unread = if has_read { "COUNT(CASE WHEN m.read=0 THEN m.id END)" } else { "NULL" };
        let starred = if has_star { "COUNT(CASE WHEN m.flagged=1 THEN m.id END)" } else { "NULL" };
        let candidate = if has_type { "f.type='outbox'" } else { "1" };
        let sql = CString::new(format!("WITH chosen AS (SELECT id FROM main.folders WHERE id IN ({ids})),
            totals AS (SELECT owner.id AS folder,COUNT(m.id) AS total,{unread} AS unread,{starred} AS starred
                FROM main.messages m CROSS JOIN main.folders owner
                WHERE m.folder_id IN (SELECT id FROM chosen) AND owner.id=m.folder_id
                    AND m.empty=0 AND m.deleted=0 GROUP BY owner.id)
            SELECT f.id,coalesce(t.total,0),coalesce(t.unread,0),coalesce(t.starred,0),{candidate}
            FROM main.folders f LEFT JOIN totals t ON t.folder=f.id
            WHERE f.id IN (SELECT id FROM chosen) ORDER BY f.id")).expect("folder IDs and fixed SQL have no NUL");
        let mut query = self.prepare(&sql,&[])?;
        let mut positions: Vec<usize> = (0..rows.len()).collect();
        positions.sort_unstable_by_key(|&i| rows[i].id);
        let mut staged = Vec::with_capacity(rows.len());
        for i in positions {
            let row = &rows[i];
            if !query.next()? || unsafe { sqlite3_column_int64(query.raw,0) } != row.id {
                return Err("Folder counts no longer match the listed folders.".into());
            }
            let value = |column| unsafe { sqlite3_column_int64(query.raw,column) };
            let total = value(1) as u64;
            let unread = has_read.then(|| value(2) as u64);
            let unread = if row.name_label == FolderLabel::Outbox { Some(total) }
                else if value(4) != 0 && unread != Some(total) { None } else { unread };
            staged.push((i, unread, has_star.then(|| value(3) as u64)));
        }
        if query.next()? { return Err("Unexpected folder count result.".into()); }
        Ok(staged)
    }

    #[cfg(test)]
    pub fn folders(&self) -> Result<Vec<(i64, String)>> {
        self.folder_list().map(|(rows, _)| rows.into_iter().map(|r| (r.id, r.name)).collect())
    }

    #[cfg(test)]
    pub fn messages(&self, folder: i64) -> Result<Vec<(i64, String)>> {
        self.message_page(folder, PageRequest::Newest).map(|p| p.rows.into_iter().map(|r| (r.0, r.1)).collect())
    }

    #[cfg(test)]
    pub fn message_page(&self, folder: i64, page: PageRequest) -> Result<MessagePage> {
        self.ordered_page(folder, page, InboxSort::default())
    }

    pub(crate) fn ordered_page(&self, folder: i64, page: PageRequest, order: InboxSort) -> Result<MessagePage> {
        let (rows, version) = self.read_page(folder, page, order)?;
        if matches!(order.field(),SortField::Subject | SortField::Attachment | SortField::Sender) && !matches!(page, PageRequest::Newest) {
            self.check_page_version()?;
            if version != self.3.get() { return Err("The mailbox changed. Refresh the message list.".into()); }
        }
        self.3.set(version);
        Ok(rows)
    }

    /// Stage a neighboring page from the same revision as the currently drawn reader.
    /// An empty or superseded result must not retire the published page's revision.
    pub(crate) fn adjacent_page(&self, folder: i64, request: PageRequest, order: InboxSort) -> Result<Option<MessagePage>> {
        let (page, version) = self.read_page(folder, request, order)?;
        Ok((!page.rows.is_empty() && version == self.3.get()).then_some(page))
    }

    /// Recover a still-visible message outside the reloaded window. The ID lookup
    /// pins a snapshot across the neighbor seek and the ordinary page query.
    pub(crate) fn page_at_message(&self, folder: i64, id: i64, sort: InboxSort) -> Result<Option<(PageRequest, MessagePage)>> {
        // Hold the same schema and source identity across the key lookup,
        // predecessor seek and page read, including direct Store callers.
        let mut schema=self.prepare(c"SELECT 1 FROM main.sqlite_master LIMIT 1",&[])?;
        if !schema.next()? { return Ok(None); }
        let (_shape, source) = self.page_shape()?;
        if sort.field() == SortField::Sender && self.sender_folder()? != Some(folder) { return Err(INVALID_SENDER_ORDER.into()); }
        let (account_dates, thread) = self.account_date_sort(sort.field(), source)?;
        let group = self.sort_group(folder, sort.field());
        let flags = if group.is_empty() { String::new() } else { format!(",{group}") };
        let selected_sql = CString::new(format!("SELECT m.id,{}{flags} FROM messages m
             {VISIBLE_FOLDER_MESSAGES} AND m.id=?2{thread}", sort.column(account_dates))).expect("static sort column");
        let mut selected = self.prepare(&selected_sql, &[folder,id])?;
        self.bind_flag_visits(&selected, folder, sort.field())?;
        if !selected.next()? { return Ok(None); }
        self.check_page_version()?;
        let pin = self.author_page_pin(folder)?;
        let maildir = matches!(pin, Some((_, crate::sync::AuthorMirror::Maildir { .. })));
        let mut key = selected.message_cursor(1, maildir);
        key.flag_group = !flags.is_empty() && unsafe { sqlite3_column_int64(selected.raw, 2) != 0 };
        let newer = PageRequest::Newer(key);
        let mut request = PageRequest::Newest;
        // A real preceding row gives Older its exclusive cursor, including for
        // tied dates, NULL dates and the extreme signed SQLite IDs.
        self.visit_date_ranges(folder, newer, sort, maildir, account_dates, 0, |seek, order, ids, real| {
            let boundary = newer.subject_boundary(sort.field());
            let query = format!("SELECT m.id,{}{flags} FROM messages m{boundary}{VISIBLE_FOLDER_MESSAGES}{thread}{seek} ORDER BY {order} LIMIT 1\0", sort.column(account_dates));
            let sql = CStr::from_bytes_with_nul(query.as_bytes()).expect("static SQL fragments contain no NULs");
            let mut neighbor = self.prepare_seek(sql, ids, real)?;
            self.bind_flag_visits(&neighbor, folder, sort.field())?;
            if neighbor.next()? {
                let mut key = neighbor.message_cursor(1, maildir);
                key.flag_group = !flags.is_empty() && unsafe { sqlite3_column_int64(neighbor.raw, 2) != 0 };
                request = PageRequest::Older(key);
                return Ok(true);
            }
            Ok(false)
        })?;
        let (page, version) = self.read_pinned_page(folder, request, sort, pin)?;
        Ok((version == self.3.get() && page.rows.first().is_some_and(|row| row.0 == id))
            .then_some((request, page)))
    }

    fn prepare_seek(&self, sql: &CStr, ids: &[i64], real: [Option<u64>; 2]) -> Result<Statement<'_>> {
        let stmt = self.prepare(sql, ids)?;
        for (index, bits) in real.into_iter().enumerate().take(ids.len().saturating_sub(1)) {
            if let Some(bits) = bits {
                if unsafe { sqlite3_bind_double(stmt.raw, 2 + index as c_int, f64::from_bits(bits)) } != 0 {
                    return Err("Unable to select mail.".into());
                }
            }
        }
        Ok(stmt)
    }

    fn visit_date_ranges(&self, folder: i64, request: PageRequest, order: InboxSort,
        maildir: bool, account_dates: DateSource, lookahead: usize,
        mut visit: impl FnMut(&str, &str, &[i64], [Option<u64>; 2]) -> Result<bool>) -> Result<()> {
        let anchor = match request { PageRequest::Newest => None, PageRequest::Older(c) | PageRequest::Newer(c) => Some(c) };
        if matches!(order.field, SortField::Subject | SortField::Sender) {
            let back = matches!(request, PageRequest::Newer(_));
            let dir = |descending: bool| if descending ^ back { ("DESC","<") } else { ("ASC",">") };
            let (subjects,sc) = dir(order.order() == DateOrder::EarliestFirst);
            let (dates,dc) = dir(order.date == DateOrder::LatestFirst);
            let (ids,ic) = dir(true);
            let (subject,boundary) = if order.field == SortField::Sender {
                (sender_key!("m"),sender_key!("b"))
            } else { ("coalesce(CAST(m.subject AS TEXT),'') COLLATE MAIL_SUBJECT_CI",
                "coalesce(CAST(b.subject AS TEXT),'') COLLATE MAIL_SUBJECT_CI") };
            let date = order.column(account_dates);
            let mut seek = String::new();
            let invalid = if order.field==SortField::Sender && anchor.is_none() { format!("({subject} IS NULL) DESC,") } else { String::new() };
            let ordering = format!("{invalid}{subject} {subjects},{date} {dates},m.id {ids}");
            if let Some(c) = anchor {
                // A prior revision cannot resolve an ID-only boundary. The
                // page and joined boundary row share the pinned read snapshot.
                self.check_page_version()?;
                seek.push_str(&format!(" AND ({subject} {sc} {boundary} OR ({subject} = {boundary}
                    AND ({date} {dc} ?3 OR ({date} = ?3 AND m.id {ic} b.id))))"));
                visit(&seek,&ordering,&[folder,c.id,c.date.unwrap_or(0)],[None;2])?;
            } else { visit(&seek,&ordering,&[folder],[None;2])?; }
            return Ok(());
        }
        if matches!(order.field, SortField::Unread | SortField::Starred | SortField::Attachment) {
            let back = matches!(request, PageRequest::Newer(_));
            let direction = |descending| if descending ^ back { ("DESC", "<") } else { ("ASC", ">") };
            let (flags, fc) = direction(order.order() == DateOrder::LatestFirst);
            let (dates, dc) = direction(order.date == DateOrder::LatestFirst);
            let (ids, ic) = direction(true);
            let date = order.column(account_dates);
            let mut seek = String::new();
            let group = self.sort_group(folder, order.field());
            let mut bindings = vec![folder];
            if let Some(c) = anchor {
                seek.push_str(&format!(" AND (({group}){fc}?2 OR (({group})=?2 AND
                    ({date}{dc}?3 OR ({date}=?3 AND m.id{ic}?4))))"));
                bindings.extend([i64::from(c.flag_group), c.date.unwrap_or(0), c.id]);
            }
            // Place unsupported values first, so admission cannot publish a partial folder.
            let invalid = if order.field == SortField::Attachment && anchor.is_none() {
                format!("(({group}) IS NULL OR {date} IS NULL) DESC,")
            } else if anchor.is_none() {
                let actual = if order.field == SortField::Unread { ACCOUNT_READ } else { ACCOUNT_STARRED };
                format!("(({actual}) IS NULL) DESC,")
            } else { String::new() };
            visit(&seek, &format!("{invalid}({group}) {flags},{date} {dates},m.id {ids}"), &bindings, [None; 2])?;
            return Ok(());
        }
        if !maildir || order.order() == DateOrder::LatestFirst {
            let ids = request.bindings(folder, account_dates!=DateSource::Other);
            let real = if maildir { anchor.and_then(|c| c.real_bits) } else { None };
            for &(seek, sort, count) in request.ranges(maildir, order, account_dates) {
                if visit(seek, sort, &ids[..count], [real, None])? { break; }
            }
            return Ok(());
        }

        // The index orders date and ID in the same direction. For the mixed-direction
        // stock order, consume the near tie, a bounded interior, and the far tie.
        let back = matches!(request, PageRequest::Newer(_));
        let id_order = if back { "m.id" } else { "m.id DESC" };
        let near = anchor.and_then(|c| c.date);
        let real = [anchor.and_then(|c| c.real_bits), None];
        if let Some(c) = anchor {
            let ids = [folder, near.unwrap_or(c.id), c.id];
            let (seek, count) = match (near, back) {
                (None, true) => (" AND m.date IS NULL AND m.id>?2", 2),
                (None, false) => (" AND m.date IS NULL AND m.id<?2", 2),
                (Some(_), true) => (" AND m.date=?2 AND m.id>?3", 3),
                (Some(_), false) => (" AND m.date=?2 AND m.id<?3", 3),
            };
            if visit(seek, id_order, &ids[..count], real)? || (back && near.is_none()) { return Ok(()); }
        } else if visit(" AND m.date IS NULL", id_order, &[folder], [None; 2])? {
            return Ok(());
        }
        let (seek, index_order, display_order) = match (back, near) {
            (true, _) => (" AND m.date<?2", "m.date DESC,m.id DESC", "m.date DESC,m.id"),
            (false, Some(_)) => (" AND m.date>?2", "m.date,m.id", "m.date,m.id DESC"),
            (false, None) => (" AND m.date>=-1e999", "m.date,m.id", "m.date,m.id DESC"),
        };
        // A page needs its 501st row; a single predecessor needs just its first.
        // The strict interior contains at most lookahead rows, regardless of tie size.
        let query = CString::new(format!("SELECT m.id,m.date FROM messages m{VISIBLE_FOLDER_MESSAGES}{seek} ORDER BY {index_order} LIMIT 1 OFFSET {lookahead}"))
            .expect("static date seek");
        let ids = [folder, near.unwrap_or(0)];
        let count = if near.is_some() { 2 } else { 1 };
        let mut probe = self.prepare_seek(&query, &ids[..count], real)?;
        if probe.next()? {
            let far = probe.message_cursor(1, true);
            let end = if back { " AND m.date>?3" } else { " AND m.date<?3" };
            let ids = [folder, near.unwrap_or(0), far.date.expect("numeric date range")];
            if lookahead != 0 && visit(&format!("{seek}{end}"), display_order, &ids, [real[0], far.real_bits])? {
                return Ok(());
            }
            visit(" AND m.date=?2", id_order, &[folder, ids[2]], [far.real_bits, None])?;
        } else {
            if visit(seek, display_order, &ids[..count], real)? { return Ok(()); }
            if back { visit(" AND m.date IS NULL", id_order, &[folder], [None; 2])?; }
        }
        Ok(())
    }

    /// A physical account can offer the two flag sorts independently. Stable
    /// UID and folder identity are required for reader visit overrides.
    pub(crate) fn flag_sort_fields(&self) -> Result<u8> {
        self.flag_fields_for(self.thread_relation()?.1)
    }

    fn flag_fields_for(&self, relation: ThreadRelation) -> Result<u8> {
        if relation == ThreadRelation::Incompatible { return Ok(0); }
        let mut q = self.prepare(c"SELECT EXISTS(SELECT 1 FROM pragma_table_info('messages','main') WHERE name='uid' COLLATE NOCASE)
            AND EXISTS(SELECT 1 FROM pragma_table_info('folders','main') WHERE name='server_id' COLLATE NOCASE)", &[])?;
        Ok(if q.next()? && unsafe { sqlite3_column_int64(q.raw, 0) } == 1 { self.2 & 24 } else { 0 })
    }

    pub(super) fn take_flag_visits(&self) -> PriorFlagVisits {
        PriorFlagVisits(std::mem::take(&mut *self.5.borrow_mut()))
    }

    pub(crate) fn clear_flag_visits(&self, field: SortField) -> Option<PriorFlagVisits> {
        let old = self.take_flag_visits();
        old.affects(field).then_some(old)
    }

    pub(crate) fn restore_flag_visits(&self, previous: PriorFlagVisits) {
        *self.5.borrow_mut() = previous.0;
    }

    pub(crate) fn has_flag_visits(&self) -> bool {
        !self.5.borrow().is_empty()
    }

    pub(super) fn matches_flag_visit(&self, folder: i64, id: i64, key: &FlagReaderIdentity) -> bool {
        self.5.borrow().iter().any(|v| v.folder==folder && v.id==id && &v.identity==key)
    }

    #[cfg(test)]
    pub(crate) fn has_flag_visit(&self, folder: i64, id: i64) -> bool {
        self.5.borrow().iter().any(|v| v.folder == folder && v.id == id)
    }

    pub(crate) fn inherit_flag_visits(&self, previous: &Self) -> Result<()> {
        for v in previous.5.borrow().iter() {
            if let Some(mut now) = self.flag_visit(v.folder, v.id, false)?.filter(|now| now.identity==v.identity) {
                now.changed = u8::from(v.unread.zip(now.unread).is_some_and(|(a,b)| a!=b))*8
                    | u8::from(v.starred.zip(now.starred).is_some_and(|(a,b)| a!=b))*16;
                now.unread = now.unread.and(v.unread);
                now.starred = now.starred.and(v.starred);
                self.5.borrow_mut().push(now);
            }
        }
        Ok(())
    }

    /// Inspect only the selected row from the published revision. Retain both
    /// actual flags on first visit; a revisit only changes recency.
    pub(crate) fn remember_flag_visit(&self, folder: i64, id: i64, field: SortField) -> Result<Option<PriorFlagVisits>> {
        let Some(mut visit) = self.flag_visit(folder, id, true)? else {
            return Ok(self.clear_flag_visits(field));
        };
        let mut previous = None;
        let mut visits = self.5.borrow_mut();
        if let Some(i) = visits.iter().position(|v| v.folder==folder && v.id==id && v.identity==visit.identity) {
            visit = visits.remove(i);
        } else if visits.len() == 3 {
            if visits[0].affects(field) { previous = Some(PriorFlagVisits(visits.clone())); }
            visits.remove(0);
        }
        visits.push(visit);
        Ok(previous)
    }

    #[cfg(test)]
    pub(super) fn flag_reader_identity(&self, folder: i64, id: i64, current_page: bool) -> Result<Option<FlagReaderIdentity>> {
        Ok(self.flag_visit(folder,id,current_page)?.map(|v| v.identity))
    }

    /// Only the selected visible physical row needs a durable reader identity.
    /// Older exports without the optional epoch table keep their previous admission.
    pub(super) fn physical_reader_identity(&self, folder: i64, id: i64, current_page: bool, needs_legacy_key: bool) -> Result<PhysicalReaderIdentity> {
        let (_pin, source) = self.page_shape()?;
        if source != DateSource::Account { return Ok(PhysicalReaderIdentity::Unverified); }
        let epoch = self.folder_epoch(folder)?;
        if current_page { self.check_page_version()?; }
        match epoch {
            FolderEpoch::Legacy if !needs_legacy_key => Ok(PhysicalReaderIdentity::Legacy),
            FolderEpoch::Unverified => Ok(PhysicalReaderIdentity::Unverified),
            FolderEpoch::Value(_) | FolderEpoch::Legacy => Ok(self.visit_at_epoch(folder,id,false,epoch,false)?
                .map_or(PhysicalReaderIdentity::Unverified, |v| PhysicalReaderIdentity::Verified(v.identity))),
        }
    }

    // Called on a pinned read snapshot. Stock getLong maps a missing row or
    // SQL NULL to zero. A supplied UIDVALIDITY must fit the provider's nonzero u32.
    fn folder_epoch(&self, folder: i64) -> Result<FolderEpoch> {
        let mut schema = self.prepare(c"SELECT type='table' AND substr(sql,1,13)='CREATE TABLE ' COLLATE NOCASE
            FROM main.sqlite_master WHERE name='folder_extra_values' COLLATE NOCASE ORDER BY (type='table') DESC LIMIT 1", &[])?;
        if !schema.next()? { return Ok(FolderEpoch::Legacy); }
        if unsafe { sqlite3_column_int64(schema.raw,0) } != 1 { return Ok(FolderEpoch::Unverified); }
        let mut columns = self.prepare(c"SELECT count(*)=3 FROM pragma_table_info('folder_extra_values','main')
            WHERE name COLLATE NOCASE IN ('folder_id','name','value_integer')", &[])?;
        if !columns.next()? || unsafe { sqlite3_column_int64(columns.raw,0) } != 1 { return Ok(FolderEpoch::Unverified); }
        let mut q=self.prepare(c"SELECT value_integer
            FROM main.folder_extra_values WHERE folder_id=?1 AND name COLLATE BINARY='imapUidValidity' LIMIT 2", &[folder])?;
        if !q.next()? { return Ok(FolderEpoch::Value(0)); }
        let epoch = if unsafe { sqlite3_column_type(q.raw,0) } == 5 {
            FolderEpoch::Value(0)
        } else if unsafe { sqlite3_column_type(q.raw,0) } == 1 {
            u32::try_from(unsafe { sqlite3_column_int64(q.raw,0) }).ok().filter(|&n| n!=0)
                .map_or(FolderEpoch::Unverified,FolderEpoch::Value)
        } else { FolderEpoch::Unverified };
        Ok(if q.next()? { FolderEpoch::Unverified } else { epoch })
    }

    fn flag_visit(&self, folder: i64, id: i64, current_page: bool) -> Result<Option<FlagOverride>> {
        let (_pin, source) = self.page_shape()?;
        if source != DateSource::Account { return Ok(None); }
        let epoch = self.folder_epoch(folder)?;
        self.visit_at_epoch(folder,id,current_page,epoch,true)
    }

    fn visit_at_epoch(&self, folder: i64, id: i64, current_page: bool, epoch: FolderEpoch, capture_flags: bool) -> Result<Option<FlagOverride>> {
        if epoch == FolderEpoch::Unverified { return Ok(None); }
        let read = if capture_flags && self.2 & 8 != 0 { ACCOUNT_READ } else { "NULL" };
        let starred = if capture_flags && self.2 & 16 != 0 { ACCOUNT_STARRED } else { "NULL" };
        let local = if self.2 & LOCAL_ONLY_COLUMN != 0 {
            " OR (f.server_id IS NULL AND typeof(f.local_only)='integer' AND f.local_only=1)"
        } else { "" };
        let (_pin, relation) = self.thread_relation()?;
        if relation == ThreadRelation::Incompatible { return Ok(None); }
        let thread = relation.filter();
        let sql = CString::new(format!("SELECT m.uid,f.server_id,{read},{starred} FROM messages m
            JOIN folders f ON f.id=m.folder_id WHERE f.id=?1 AND m.id=?2 AND f.visible=1 AND m.empty=0 AND m.deleted=0
            AND typeof(m.uid)='text' AND length(CAST(m.uid AS BLOB)) BETWEEN 1 AND 8192
            AND ((typeof(f.server_id)='text' AND length(CAST(f.server_id AS BLOB)) BETWEEN 1 AND 8192){local}){thread}")).unwrap();
        let mut q = self.prepare(&sql, &[folder, id])?;
        if !q.next()? { return Ok(None); }
        if current_page { self.check_page_version()?; }
        let text = |col| -> Option<String> {
            let s = std::str::from_utf8(q.bytes(col).ok()?).ok()?;
            (!s.is_empty() && !s.contains('\0')).then(|| s.to_owned())
        };
        let Some(uid) = text(0) else { return Ok(None) };
        let server = if unsafe { sqlite3_column_type(q.raw,1) } == 5 { None }
            else if let Some(s) = text(1) { Some(s) } else { return Ok(None) };
        let bit = |col| unsafe { (sqlite3_column_type(q.raw, col) == 1).then(|| sqlite3_column_int64(q.raw, col) == 1) };
        let visit = FlagOverride { folder, id, identity: FlagReaderIdentity { server, uid, epoch },
            unread: bit(2).map(|read| !read), starred: bit(3), changed: 0 };
        Ok((!q.next()?).then_some(visit))
    }

    fn thread_relation(&self) -> Result<(Statement<'_>, ThreadRelation)> {
        // Keep this row pinned when a reader visit subsequently resolves main.threads.
        // CASE avoids reading the columns of a view or initializing a virtual table.
        let mut q = self.prepare(c"SELECT coalesce((SELECT CASE
            WHEN type='table' AND substr(sql,1,13)='CREATE TABLE ' COLLATE NOCASE THEN
                CASE WHEN EXISTS(SELECT 1 FROM pragma_table_info('threads','main') WHERE name='message_id' COLLATE NOCASE)
                    THEN 1 ELSE 2 END
            ELSE 2 END FROM main.sqlite_master WHERE name='threads' COLLATE NOCASE
            ORDER BY (type='table') DESC LIMIT 1),0)", &[])?;
        if !q.next()? { return Err("Unable to verify thread membership.".into()); }
        let relation = match unsafe { sqlite3_column_int64(q.raw,0) } {
            0 => ThreadRelation::Absent, 1 => ThreadRelation::Physical, _ => ThreadRelation::Incompatible,
        };
        Ok((q,relation))
    }

    fn sort_group(&self, folder: i64, field: SortField) -> String {
        use std::fmt::Write;
        let actual = match field {
            SortField::Attachment => return ACCOUNT_ATTACHMENT.to_owned(),
            SortField::Unread => format!("NOT {ACCOUNT_READ}"),
            SortField::Starred => ACCOUNT_STARRED.to_owned(),
            _ => return String::new(),
        };
        let mut cases = String::new();
        for (i, v) in self.5.borrow().iter().enumerate().filter(|(_,v)| v.folder==folder) {
            let Some(matched) = v.bit(field) else { continue };
            let base = 5+3*i;
            let server = if v.identity.server.is_some() { format!("server_id COLLATE BINARY=?{}", base+2) }
                else { "server_id IS NULL AND typeof(local_only)='integer' AND local_only=1".into() };
            write!(cases, " WHEN m.id=?{base} AND m.uid COLLATE BINARY=?{} AND
                EXISTS(SELECT 1 FROM folders WHERE id=?1 AND {server}) THEN {}", base+1, u8::from(matched)).unwrap();
        }
        if cases.is_empty() { actual } else { format!("CASE{cases} ELSE {actual} END") }
    }

    fn bind_flag_visits(&self, stmt: &Statement<'_>, folder: i64, field: SortField) -> Result<()> {
        if field == SortField::Sender && unsafe { sqlite3_bind_parameter_index(stmt.raw,c"?4".as_ptr()) } != 0 {
            let context = self.6.get().ok_or(INVALID_SENDER_ORDER)?;
            if unsafe { sqlite3_bind_int64(stmt.raw,4,i64::from(context.show_names)) } != 0 ||
                unsafe { sqlite3_bind_text(stmt.raw,5,context.unknown_sender.as_ptr().cast(),
                    context.unknown_sender.len() as c_int,usize::MAX as *const c_void) } != 0 {
                return Err("Unable to bind the sender display settings.".into());
            }
        }
        let visits = self.5.borrow();
        let eligible = visits.iter().enumerate().filter(|(_,v)| v.folder==folder && v.bit(field).is_some());
        if eligible.clone().next().is_none() { return Ok(()); }
        let current = self.folder_epoch(folder)?;
        for (i,v) in eligible {
            // A fresh statement leaves unbound ID parameters NULL, disabling
            // stale CASE arms without computing an epoch for every message row.
            if current != v.identity.epoch { continue; }
            let base = 5+3*i as c_int;
            let bind = |index, s: &str| unsafe {
                sqlite3_bind_text(stmt.raw,index,s.as_ptr().cast(),s.len() as c_int,usize::MAX as *const c_void)==0
            };
            if unsafe { sqlite3_bind_int64(stmt.raw, base, v.id) } != 0 || !bind(base+1,&v.identity.uid)
                || v.identity.server.as_ref().is_some_and(|s| !bind(base+2,s)) {
                return Err("Unable to select mail.".into());
            }
        }
        Ok(())
    }

    /// Seek by a unique signed ID instead of copying an unbounded subject.
    pub(crate) fn has_subject_key(&self) -> Result<bool> {
        self.subject_key_for(self.thread_relation()?.1)
    }

    fn subject_key_for(&self, relation: ThreadRelation) -> Result<bool> {
        // A removed callback can leave its name in pragma_collation_list.
        if self.prepare(c"SELECT '' COLLATE MAIL_SUBJECT_CI = 'x'", &[]).is_err() { return Ok(false); }
        self.has_flat_key(relation)
    }

    // The offline account owns no manual Sent/Drafts/Archive assignments.
    // Only the unique server Inbox with matching stored role is eligible.
    pub(super) fn sender_folder(&self) -> Result<Option<i64>> {
        if self.2 & 1 == 0 || self.is_mirror() { return Ok(None); }
        let mut column=self.prepare(c"SELECT 1 FROM pragma_table_info('folders','main') WHERE name='type' COLLATE NOCASE",&[])?;
        if !column.next()? { return Ok(None); }
        let local = if self.2 & LOCAL_ONLY_COLUMN != 0 { " AND typeof(local_only)='integer' AND local_only=0" } else { "" };
        let query = CString::new(format!("SELECT id FROM folders WHERE server_id='INBOX' COLLATE NOCASE AND type='inbox' COLLATE NOCASE
            AND visible=1{local} AND (SELECT count(*) FROM folders WHERE server_id='INBOX' COLLATE NOCASE OR type='inbox' COLLATE NOCASE)=1")).unwrap();
        let mut row=self.prepare(&query,&[])?;
        Ok(row.next()?.then(|| unsafe { sqlite3_column_int64(row.raw,0) }))
    }

    pub(crate) fn has_attachment_key(&self) -> Result<bool> {
        self.attachment_key_for(self.thread_relation()?.1)
    }

    fn attachment_key_for(&self, relation: ThreadRelation) -> Result<bool> {
        let mut column = self.prepare(c"SELECT 1 FROM pragma_table_info('messages','main')
            WHERE name COLLATE NOCASE='attachment_count' LIMIT 1", &[])?;
        if !column.next()? { return Ok(false); }
        self.has_flat_key(relation)
    }

    fn has_flat_key(&self, relation: ThreadRelation) -> Result<bool> {
        if relation == ThreadRelation::Incompatible { return Ok(false); }
        let mut q = self.prepare(c"SELECT NOT EXISTS(SELECT 1 FROM pragma_index_list('messages','main') WHERE origin='pk')
            AND (SELECT count(*) FROM pragma_table_info('messages','main') WHERE pk>0)=1
            AND EXISTS(SELECT 1 FROM pragma_table_info('messages','main')
                WHERE pk=1 AND name='id' COLLATE NOCASE AND type='INTEGER' COLLATE NOCASE)", &[])?;
        Ok(q.next()? && unsafe { sqlite3_column_int64(q.raw,0) } == 1)
    }

    pub(crate) fn has_arrival_column(&self) -> Result<bool> {
        let mut q = self.prepare(c"SELECT 1 FROM pragma_table_info('messages','main')
            WHERE name COLLATE NOCASE='internal_date' LIMIT 1", &[])?;
        q.next()
    }

    // The page already pins this schema row for its optional projections.
    // Classify the producer on that same row; never carry its authority into a later snapshot.
    fn page_shape(&self) -> Result<(Option<Statement<'_>>, DateSource)> {
        if self.is_mirror() { return Ok((None, DateSource::Other)); }
        let mut shape = self.prepare(c"WITH folder_shape AS (
                SELECT sum(name COLLATE NOCASE IN ('local_only','last_updated'))=2 AS checked,
                    sum(name COLLATE NOCASE IN ('id','name','server_id','visible'))=4 AS account
                FROM pragma_table_info('folders','main'))
            SELECT max(name='attachment_count' COLLATE NOCASE),max(name='answered' COLLATE NOCASE),
                max(name='forwarded' COLLATE NOCASE),count(*)>0 AND app_id=0 AND checked,
                sum(name COLLATE NOCASE IN ('preview','preview_type'))=2 AND app_id=0,
                CASE WHEN count(*)=0 OR app_id!=0 THEN 0
                    WHEN account AND sum(name COLLATE NOCASE IN ('id','folder_id','subject','date','empty','deleted'))=6 THEN 2
                    ELSE 1 END
            FROM pragma_table_info('messages','main'),folder_shape,(SELECT application_id AS app_id FROM pragma_application_id)
            WHERE (SELECT count(*) FROM main.sqlite_master WHERE type='table' AND name COLLATE NOCASE IN ('messages','folders'))=2", &[])?;
        if !shape.next()? { return Err("Unable to verify the message schema.".into()); }
        let source = match unsafe { sqlite3_column_int64(shape.raw, 5) } {
            2 => DateSource::Account, 1 => DateSource::LegacyTables, _ => DateSource::Other,
        };
        Ok((Some(shape), source))
    }

    fn account_date_sort(&self, field: SortField, source: DateSource) -> Result<(DateSource, &'static str)> {
        let account = source == DateSource::Account;
        let relation = if account { self.thread_relation()?.1 } else { ThreadRelation::Absent };
        let supported = match field {
            SortField::Unread => account && self.flag_fields_for(relation)? & 8 != 0,
            SortField::Starred => account && self.flag_fields_for(relation)? & 16 != 0,
            SortField::Arrival => account && self.has_arrival_column()?,
            SortField::Subject => account && self.subject_key_for(relation)?,
            SortField::Sender => account && self.subject_key_for(relation)? && self.6.get().is_some(),
            SortField::Attachment => account && self.attachment_key_for(relation)?,
            SortField::Date => true,
        };
        if !supported { return Err("This order is unavailable for this account.".into()); }
        Ok((source,relation.filter()))
    }

    /// Stage both the new window and any selected-row recovery on one read snapshot.
    pub(crate) fn reordered_page(&self, folder: i64, anchor: Option<i64>, order: InboxSort)
        -> Result<(PageRequest, MessagePage)> {
        self.begin_feed_snapshot()?;
        let staged: Result<_> = (|| {
            self.check_page_version()?;
            let (page, version) = self.read_page(folder, PageRequest::Newest, order)?;
            if version != self.3.get() { return Err("The mailbox changed. Refresh the message list.".into()); }
            if let Some(id) = anchor.filter(|&id| !page.rows.iter().any(|r| r.0 == id)) {
                return self.page_at_message(folder, id, order)?
                    .ok_or_else(|| "The message is no longer visible.".into());
            }
            Ok((PageRequest::Newest, page))
        })();
        self.end_feed_snapshot(staged.is_ok())?;
        let page = staged?;
        self.check_page_version()?;
        Ok(page)
    }

    fn read_page(&self, folder: i64, page: PageRequest, sort: InboxSort) -> Result<(MessagePage, i64)> {
        self.read_pinned_page(folder, page, sort, self.author_page_pin(folder)?)
    }
    fn read_pinned_page(&self, folder: i64, page: PageRequest, sort: InboxSort, author_pin: Option<(Statement<'_>, crate::sync::AuthorMirror)>)
        -> Result<(MessagePage, i64)>
    {
        let mirror = author_pin.as_ref().map(|(_, kind)| *kind);
        let maildir = matches!(mirror, Some(crate::sync::AuthorMirror::Maildir { .. }));
        let maildir_attachments = matches!(mirror, Some(crate::sync::AuthorMirror::Maildir { version: 9..=14 }));
        let (projection, imap_flags, imap_attachments) = mirror.map(|kind| store_preview::Projection::from_pin(self, kind)).unwrap_or_default();
        // A retained account table can carry the Android row state. A same-named view
        // (including one substituted after open) is not its producer. Keep the
        // schema read at ROW until the page SELECT finishes on that same snapshot.
        let (shape, source) = self.page_shape()?;
        let (attachment_column, answered, forwarded, folder_check_columns, account_preview) = if let Some(s) = &shape {
            let has = |i| unsafe { sqlite3_column_int64(s.raw, i) == 1 };
            (has(0), has(1), has(2), has(3), has(4))
        } else { (false, false, false, false, false) };
        let mut page_version = if shape.is_some() { self.data_version()? } else { -1 };
        if sort.field() == SortField::Sender && self.sender_folder()? != Some(folder) { return Err(INVALID_SENDER_ORDER.into()); }
        let (account_dates, thread) = self.account_date_sort(sort.field(), source)?;
        let mut sql = String::with_capacity(if author_pin.is_some() { 900 } else { 512 });
        // TEXT substr stops at a NUL. Take a bounded prefix in the database's
        // encoding, then decode it as text so a NUL cannot hide the rest.
        sql.push_str("SELECT m.id,CASE typeof(m.subject) WHEN 'text' THEN
            CAST(substr(CAST(m.subject AS BLOB),1,4096) AS TEXT)
            ELSE substr(m.subject,1,1024) END,");
        sql.push_str(if account_dates==DateSource::Account { physical_time!("m.date", "NULL") } else { "m.date" });
        sql.push_str(if self.2 & 1 != 0 && source==DateSource::Account {
            ",CASE WHEN m.sender_list IS NULL OR (typeof(m.sender_list)='text' AND length(CAST(m.sender_list AS BLOB))=0) THEN -1
                WHEN length(CAST(m.sender_list AS BLOB))<=2048 THEN CASE typeof(m.sender_list) WHEN 'integer' THEN CAST(m.sender_list AS TEXT) ELSE m.sender_list END END"
        } else if self.2 & 1 != 0 {
            ",CASE WHEN length(CAST(m.sender_list AS BLOB))<=2048 THEN m.sender_list END"
        } else { ",NULL" });
        if self.2 & 6 == 6 || account_preview {
            store_preview::stored(&mut sql, account_preview);
        } else { sql.push_str(",NULL"); }
        for (bit, physical, other) in [(8, ACCOUNT_READ, "m.read"), (16, ACCOUNT_STARRED, "m.flagged")] {
            sql.push(',');
            sql.push_str(if self.2 & bit == 0 { "NULL" } else if source == DateSource::Account { physical } else { other });
        }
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
                sql.push(',');
                sql.push_str(if account_dates==DateSource::Account {
                    ACCOUNT_ATTACHMENT
                } else { "typeof(m.attachment_count)='integer' AND m.attachment_count BETWEEN 1 AND 2147483647" });
            }
            use std::fmt::Write;
            sql.push_str(",0");
            for (present, col, flag, bit) in [(answered, "m.answered", account_flag!("m.answered"), crate::sync::REPLIED),
                (forwarded, "m.forwarded", account_flag!("m.forwarded"), crate::sync::PASSED)] {
                if !present { continue; }
                if source == DateSource::Account {
                    write!(sql, " | coalesce({flag},0)*{bit}").unwrap();
                } else {
                    write!(sql, " | (typeof({col})='integer' AND {col}=1)*{bit}").unwrap();
                }
            }
            if matches!(sort.field(), SortField::Arrival | SortField::Attachment) { sql.push(','); sql.push_str(sort.column(account_dates)); }
            if matches!(sort.field(), SortField::Unread | SortField::Starred) {
                sql.push(',');
                sql.push_str(&self.sort_group(folder, sort.field()));
            }
            if sort.field()==SortField::Sender {
                sql.push(',');
                sql.push_str(sender_key!("m"));
                sql.push_str(" IS NULL");
            }
            sql.push_str(" FROM messages m");
        }
        sql.push_str(page.subject_boundary(sort.field()));
        sql.push_str(VISIBLE_FOLDER_MESSAGES);
        sql.push_str(thread);
        let prefix = sql.len();
        let (mut first, mut last, mut more) = (None, None, false);
        let mut rows = Vec::new();
        self.visit_date_ranges(folder, page, sort, maildir, account_dates, 500, |seek, order, ids, real| {
            sql.truncate(prefix);
            sql.push_str(seek);
            sql.push_str(" ORDER BY ");
            sql.push_str(order);
            sql.push_str(" LIMIT 501\0");
            let query = CStr::from_bytes_with_nul(sql.as_bytes()).expect("static SQL fragments contain no NULs");
            let mut stmt = self.prepare_seek(query, ids, real)?;
            self.bind_flag_visits(&stmt, folder, sort.field())?;
            // Status follows all legacy fields, including optional repaired-body columns.
            let last_col = unsafe { sqlite3_column_count(stmt.raw) } - 1;
            let alternate_date = matches!(sort.field(), SortField::Arrival | SortField::Attachment);
            let flag_sort = matches!(sort.field(), SortField::Unread | SortField::Starred);
            let status_col = last_col - i32::from(alternate_date || flag_sort || sort.field()==SortField::Sender);
            let attachment_col = if maildir_attachments || imap_attachments { Some(status_col - 1) } else { attachment_column.then_some(8) };
            while stmt.next()? {
                // Capture the revision while this SELECT holds its snapshot.
                if page_version < 0 { page_version = self.data_version()?; }
                if rows.len() == 500 { more = true; return Ok(true); }
                if sort.field()==SortField::Sender && unsafe { sqlite3_column_int64(stmt.raw,last_col) } != 0 {
                    return Err(INVALID_SENDER_ORDER.into());
                }
                if flag_sort && unsafe { sqlite3_column_type(stmt.raw, if sort.field()==SortField::Unread {5} else {6}) } == 5 {
                    return Err(INVALID_FLAG_ORDER.into());
                }
                if sort.field()==SortField::Attachment && (unsafe { sqlite3_column_type(stmt.raw,last_col) } == 5
                    || attachment_col.is_none_or(|col| unsafe { sqlite3_column_type(stmt.raw,col) } == 5)) {
                    return Err(INVALID_ATTACHMENT_ORDER.into());
                }
                let (date_cursor, row) = stmt.message_row(mirror, projection, attachment_col, status_col, source == DateSource::Account)?;
                let mut cursor = if alternate_date { stmt.message_cursor(last_col, false) } else { date_cursor };
                if flag_sort { cursor.flag_group = unsafe { sqlite3_column_int64(stmt.raw, last_col) == 1 }; }
                if sort.field()==SortField::Attachment { cursor.flag_group = row.2.has_attachments; }
                first.get_or_insert(cursor);
                last = Some(cursor);
                rows.push(row);
            }
            Ok(false)
        })?;
        if page_version < 0 { page_version = self.data_version()?; }
        let (older,newer) = match page {
            PageRequest::Newest => (last.filter(|_| more), None),
            PageRequest::Older(c) => (last.filter(|_| more), first.or(Some(c))),
            PageRequest::Newer(c) => { rows.reverse(); (first.or(Some(c)), last.filter(|_| more)) }
        };
        let first_scan_source = if matches!(mirror, Some(crate::sync::AuthorMirror::Maildir { version: 10..=14 })) {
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
    if subject.len() > FEED_SUBJECT_CHARS {
        if let Some((end, _)) = subject.char_indices().nth(FEED_SUBJECT_CHARS) { return subject[..end].to_owned(); }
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
