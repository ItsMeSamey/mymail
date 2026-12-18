//! Inbox sort state shared by platform presentation and preference adapters.

pub mod widget;

/// The legacy desktop direction type. On non-time fields, LatestFirst
/// denotes the default ordering (A–Z or matching messages first).
#[derive(Clone, Copy, Debug, Default, Eq, PartialEq)]
pub enum DateOrder {
    #[default]
    LatestFirst,
    EarliestFirst,
}

#[derive(Clone, Copy, Debug, Default, Eq, PartialEq)]
pub enum SortField {
    #[default]
    Date,
    Arrival,
    Unread,
    Starred,
    Subject,
    Attachment,
    Sender,
}

#[derive(Clone, Copy, Debug, Default, Eq, PartialEq)]
pub struct InboxSort {
    field: SortField,
    date: DateOrder,
    arrival: DateOrder,
    unread: DateOrder,
    starred: DateOrder,
    subject: DateOrder,
    attachment: DateOrder,
    sender: DateOrder,
}

impl InboxSort {
    pub fn field(self) -> SortField { self.field }
    pub fn order(self) -> DateOrder { self.order_for(self.field) }

    pub fn date_order(self) -> DateOrder { self.date }

    pub fn order_for(self, field: SortField) -> DateOrder {
        match field {
            SortField::Date => self.date,
            SortField::Arrival => self.arrival,
            SortField::Unread => self.unread,
            SortField::Starred => self.starred,
            SortField::Subject => self.subject,
            SortField::Attachment => self.attachment,
            SortField::Sender => self.sender,
        }
    }

    pub fn choose(self, field: SortField) -> Self {
        if self.field != field { return Self { field, ..self }; }
        self.with_order(match self.order() {
            DateOrder::LatestFirst => DateOrder::EarliestFirst, DateOrder::EarliestFirst => DateOrder::LatestFirst,
        })
    }

    pub fn with_order(self, order: DateOrder) -> Self {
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

    pub fn encode(self) -> u16 {
        let field = match self.field {
            SortField::Sender => 1024,
            SortField::Subject => 128,
            SortField::Attachment => 256,
            SortField::Date => 0,
            SortField::Arrival => 4,
            SortField::Unread => 8,
            SortField::Starred => 12,
        };
        u16::from(self.date == DateOrder::EarliestFirst) | (u16::from(self.arrival == DateOrder::EarliestFirst) << 1)
            | field
            | (u16::from(self.unread == DateOrder::EarliestFirst) << 4)
            | (u16::from(self.starred == DateOrder::EarliestFirst) << 5)
            | (u16::from(self.subject == DateOrder::EarliestFirst) << 6)
            | (u16::from(self.sender == DateOrder::EarliestFirst) << 11)
            | (u16::from(self.attachment == DateOrder::EarliestFirst) << 9)
    }

    pub fn decode(value: u16) -> Option<Self> {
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

    pub fn for_source(self, available: bool) -> Self {
        if available { self } else { Self { field: SortField::Date, ..self } }
    }
}

/// Android's account storage persists directions by field; general settings
/// and legacy backups persist only the selected field and its direction.
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum AndroidSortScope {
    Account,
    General,
}

pub const ANDROID_SORT_TYPE_KEY: &str = "sortTypeEnum";
pub const ANDROID_SORT_ASCENDING_KEY: &str = "sortAscending";

impl SortField {
    pub const ANDROID_FIELDS: [Self; 7] = [
        Self::Date, Self::Arrival, Self::Subject, Self::Sender,
        Self::Unread, Self::Starred, Self::Attachment,
    ];

    pub const fn android_name(self) -> &'static str {
        match self {
            Self::Date => "SORT_DATE",
            Self::Arrival => "SORT_ARRIVAL",
            Self::Subject => "SORT_SUBJECT",
            Self::Sender => "SORT_SENDER",
            Self::Unread => "SORT_UNREAD",
            Self::Starred => "SORT_FLAGGED",
            Self::Attachment => "SORT_ATTACHMENT",
        }
    }

    pub fn from_android_name(name: &str) -> Option<Self> {
        Self::ANDROID_FIELDS.into_iter().find(|field| field.android_name() == name)
    }

    pub const fn android_direction_key(self) -> &'static str {
        match self {
            Self::Date => "sortAscending.SORT_DATE",
            Self::Arrival => "sortAscending.SORT_ARRIVAL",
            Self::Subject => "sortAscending.SORT_SUBJECT",
            Self::Sender => "sortAscending.SORT_SENDER",
            Self::Unread => "sortAscending.SORT_UNREAD",
            Self::Starred => "sortAscending.SORT_FLAGGED",
            Self::Attachment => "sortAscending.SORT_ATTACHMENT",
        }
    }

    pub const fn android_default_ascending(self) -> bool {
        !matches!(self, Self::Date | Self::Arrival)
    }

    pub fn android_ascending(self, order: DateOrder) -> bool {
        self.android_default_ascending() ^ (order == DateOrder::EarliestFirst)
    }

    pub fn order_from_android_ascending(self, ascending: bool) -> DateOrder {
        if ascending == self.android_default_ascending() {
            DateOrder::LatestFirst
        } else {
            DateOrder::EarliestFirst
        }
    }
}

impl InboxSort {
    /// Load Android's string-backed preferences. The adapter supplies the
    /// account ID prefix (if any); these keys are relative to that scope.
    pub fn from_android_preferences<'a>(
        scope: AndroidSortScope,
        mut read: impl FnMut(&'static str) -> Option<&'a str>,
    ) -> Self {
        let field = read(ANDROID_SORT_TYPE_KEY)
            .and_then(SortField::from_android_name)
            .unwrap_or_default();
        let parse_bool = |value: &str| value.eq_ignore_ascii_case("true");
        let mut sort = Self { field, ..Self::default() };
        if scope == AndroidSortScope::Account {
            for field in SortField::ANDROID_FIELDS {
                if let Some(value) = read(field.android_direction_key()) {
                    sort = Self { field, ..sort }
                        .with_order(field.order_from_android_ascending(parse_bool(value)));
                }
            }
        }
        // The selected direction has an independent legacy key and takes
        // precedence over the account's field-specific setting when present.
        let ascending = read(ANDROID_SORT_ASCENDING_KEY).map(parse_bool).unwrap_or_else(|| {
            scope == AndroidSortScope::Account && field.android_ascending(sort.order_for(field))
        });
        Self { field, ..sort }.with_order(field.order_from_android_ascending(ascending))
    }

    /// Emit the compatible settings keys. Account storage writes a direction
    /// for every field, including defaults; general/backup storage writes
    /// only the active field and direction.
    pub fn write_android_preferences(
        self,
        scope: AndroidSortScope,
        mut write: impl FnMut(&'static str, &'static str),
    ) {
        let value = |field: SortField| {
            if field.android_ascending(self.order_for(field)) { "true" } else { "false" }
        };
        write(ANDROID_SORT_TYPE_KEY, self.field.android_name());
        write(ANDROID_SORT_ASCENDING_KEY, value(self.field));
        if scope == AndroidSortScope::Account {
            for field in SortField::ANDROID_FIELDS {
                write(field.android_direction_key(), value(field));
            }
        }
    }
}

/// Adapt Android's field ordinals and saved directions to the same reducer the
/// desktop uses. Repeated taps toggle the visible order, even before a pending
/// account write lands. Switching fields restores the stored order for that field.
/// Result: ordinal in bits 0..2, ascending in bit 3, secondary date in bit 4.
pub fn android_sort_change(current: i32, ascending: bool, requested: i32, saved: i32) -> i32 {
    let fields = SortField::ANDROID_FIELDS;
    let Some(&active) = fields.get(current as usize) else { return -1 };
    let index = if requested == -1 { (current + 1) % fields.len() as i32 } else { requested };
    let Some(&next) = fields.get(index as usize) else { return -1 };
    let mut restored = InboxSort { field: active, ..InboxSort::default() };
    for (slot, field) in fields.into_iter().enumerate() {
        let direction = if field == next && active == next {
            ascending
        } else {
            saved & (1 << slot) != 0
        };
        restored = InboxSort { field, ..restored }
            .with_order(field.order_from_android_ascending(direction));
    }
    let sort = InboxSort { field: active, ..restored }.choose(next);
    index | (i32::from(next.android_ascending(sort.order())) << 3)
        | (i32::from(SortField::Date.android_ascending(sort.date_order())) << 4)
}

/// Stable cross-account merge for signed numeric keys from android_order.
/// Each row holds timestamp, database ID, then flag:32 | source_index:32.
/// Include the original index so equal rows retain publication order even
/// when different accounts reuse the same database ID. No scratch allocator.
pub fn arrange_numeric(primary: i32, secondary: i32, rows: &mut [[i64; 3]]) -> Option<bool> {
    use core::cmp::Ordering;
    let (flags, reverse) = match (primary.unsigned_abs(), secondary) {
        (1 | 2, -8) => (false, primary < 0),
        (5..=7, -1 | 1) => (true, secondary < 0),
        _ => return None,
    };
    let compare = |a: &[i64; 3], b: &[i64; 3]| {
        if flags {
            let by_flag = (a[2] >> 32).cmp(&(b[2] >> 32));
            if by_flag != Ordering::Equal {
                return if primary < 0 { by_flag.reverse() } else { by_flag };
            }
        }
        let by_time = a[0].cmp(&b[0]);
        (if reverse { by_time.reverse() } else { by_time })
            .then_with(|| b[1].cmp(&a[1]))
            .then_with(|| (a[2] as u32).cmp(&(b[2] as u32)))
    };
    if rows.windows(2).all(|pair| compare(&pair[0], &pair[1]) != Ordering::Greater) {
        return Some(false);
    }
    rows.sort_unstable_by(compare);
    Some(true)
}

#[cfg(test)]
#[test]
fn numeric_merge_matches_signed_primary_then_date_id_and_account_order() {
    let mut rows = [[2, 9, 0], [2, 9, 1], [i64::MIN, 20, (1 << 32) | 2],
        [i64::MAX, 1, 3], [2, 10, 4]];
    assert_eq!(arrange_numeric(5, -1, &mut rows), Some(true));
    assert_eq!(rows.map(|r| r[2] as u32), [3, 4, 0, 1, 2]);
    assert_eq!(arrange_numeric(-6, 1, &mut rows), Some(true));
    assert_eq!(rows.map(|r| r[2] as u32), [2, 4, 0, 1, 3]);
    assert_eq!(arrange_numeric(2, -8, &mut rows), Some(false));
    assert_eq!(arrange_numeric(-1, -8, &mut rows), Some(true));
    assert_eq!(rows.map(|r| r[2] as u32), [3, 4, 0, 1, 2]);
    assert_eq!(arrange_numeric(3, 1, &mut rows), None);
}

impl InboxSort {
    /// Both stores order on positive matches (unread, starred, attachment).
    /// Text defaults to A-Z, all other keys to newest/matching first.
    pub fn primary_descending(self) -> bool {
        matches!(self.field, SortField::Subject | SortField::Sender)
            ^ (self.order() == DateOrder::LatestFirst)
    }

    pub fn secondary_descending(self) -> bool {
        self.date == DateOrder::LatestFirst
    }

    /// Android queries raw columns, then merges mapped rows across accounts.
    /// SQL and JVM collation intentionally differ; only the latter uses contact
    /// display names and optimistic read/star overrides. Signed keys select
    /// ascending (+) or descending (-) accessors, zero terminates the list.
    pub fn android_order(
        ordinal: i32, ascending: bool, date_ascending: bool,
    ) -> Option<(alloc::string::String, [i32; 3])> {
        use SortField::*;
        let field = *SortField::ANDROID_FIELDS.get(ordinal as usize)?;
        let sort = Self {
            field,
            date: Date.order_from_android_ascending(date_ascending),
            ..Self::default()
        }.with_order(field.order_from_android_ascending(ascending));
        let descending = sort.primary_descending();
        let sign = |desc| if desc { -1 } else { 1 };
        // Keep the existing SQLite expressions, including their NULL behavior.
        // The SQL flag expressions are inverted; the JVM exposes isRead
        // (not isUnread), but isStarred and hasAttachments are positive.
        let (column, key) = match field {
            Date => ("date", 1),
            Arrival => ("internal_date", 2),
            Subject => ("subject COLLATE NOCASE", 3),
            Sender => ("sender_list", 4),
            Unread => ("read", -5),
            Starred => ("(flagged != 1)", 6),
            Attachment => ("(attachment_count < 1)", 7),
        };
        let reverse_sql = matches!(field, Unread | Starred | Attachment);
        let direction = if descending ^ reverse_sql { "DESC" } else { "ASC" };
        let primary = key * sign(descending);
        let (tie, keys) = if matches!(field, Date | Arrival) {
            ("", [primary, -8, 0])
        } else {
            let latest = sort.secondary_descending();
            (if latest { "date DESC, " } else { "date ASC, " }, [primary, sign(latest), -8])
        };
        Some((alloc::format!("{column} {direction}, {tie}id DESC"), keys))
    }
}
