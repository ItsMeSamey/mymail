//! Application-wide font preference schema; localized captions stay in the platform catalog.
pub const ZOOM_KEY: &str = "message_view_content_font_slider";
pub const ZOOM_STORAGE_KEY: &str = "fontSizeMessageViewContentPercent";
pub const ZOOM_DEFAULT: u8 = 100;
pub const ZOOM_RANGE: core::ops::RangeInclusive<u8> = 40..=250;
pub const SIZE_CHOICES: &[i16] = &[-1, 10, 12, 14, 16, 18, 20, 22];

// The Android editor applies these logical SP values to its existing native
// token widgets. Imported values outside this table retain their prior default.
pub(crate) const COMPOSER_CHIP_FIRST: i16 = 10;
pub(crate) const COMPOSER_CHIP_DEFAULT: i16 = -1;
pub(crate) const COMPOSER_CHIP_SIZES: &[i16] =
    &[10, -1, 12, -1, 14, -1, 15, -1, 16, -1, 18, -1, 20];

pub fn zoom_value(value: i32) -> Option<u8> {
    let value = u8::try_from(value).ok()?;
    ZOOM_RANGE.contains(&value).then_some(value)
}

pub fn size_value(wire: &str) -> Option<i16> {
    let value = wire.parse::<i16>().ok()?;
    SIZE_CHOICES.contains(&value).then_some(value)
}

macro_rules! fonts {
    ($($slot:ident => ($key:literal, $property:literal, $storage_key:literal)),+ $(,)?) => {
        #[derive(Clone, Copy, Debug, Eq, PartialEq)]
        #[repr(usize)]
        pub enum FontSlot { $($slot),+ }

        impl FontSlot {
            pub const ALL: &'static [Self] = &[$(Self::$slot),+];
            pub fn from_key(key: &str) -> Option<Self> {
                match key { $($key => Some(Self::$slot)),+, _ => None }
            }

            pub const fn key(self) -> &'static str {
                match self { $(Self::$slot => $key),+ }
            }
            pub const fn storage_key(self) -> &'static str {
                match self { $(Self::$slot => $storage_key),+ }
            }

            pub const fn android_property(self) -> &'static str {
                match self { $(Self::$slot => $property),+ }
            }
        }
    };
}

impl FontSlot {
    pub const fn default_size(self) -> i32 {
        match self {
            Self::MessageComposeInput => 18,
            _ => -1,
        }
    }

    pub const fn affects_message_list(self) -> bool {
        matches!(self, Self::MessageListSubject | Self::MessageListSender |
            Self::MessageListDate | Self::MessageListPreview)
    }
}

/// Font values are logical scaled-pixel sizes, never physical pixels. The host
/// applies accessibility scaling. A size of -1 retains the themed default.
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct FontSettings {
    sizes: [i32; 10],
    pub content_percent: i32,
}

impl Default for FontSettings {
    fn default() -> Self {
        Self::read(|_| None)
    }
}

impl FontSettings {
    /// Keep existing current-format integers readable, as FontSizes.load does.
    /// Restrict newly edited values without silently rewriting stored imports.
    pub fn read(mut get: impl FnMut(&str) -> Option<i32>) -> Self {
        let mut sizes = [0; 10];
        for &slot in FontSlot::ALL {
            sizes[slot as usize] = get(slot.storage_key()).unwrap_or(slot.default_size());
        }
        Self {
            sizes,
            content_percent: get(ZOOM_STORAGE_KEY).unwrap_or(i32::from(ZOOM_DEFAULT)),
        }
    }

    pub fn size(&self, slot: FontSlot) -> i32 { self.sizes[slot as usize] }

    /// Returns whether the message-list row metrics changed. The owning session
    /// commits the returned change's storage pair through its normal transaction.
    pub fn apply(&mut self, change: FontChange) -> bool {
        if !change.valid() { return false; }
        match change {
            FontChange::Size { slot, size } => {
                let changed = self.sizes[slot as usize] != i32::from(size);
                self.sizes[slot as usize] = i32::from(size);
                changed && slot.affects_message_list()
            }
            FontChange::ContentPercent(percent) => {
                self.content_percent = i32::from(percent);
                false
            }
        }
    }
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum FontChange {
    Size { slot: FontSlot, size: i16 },
    ContentPercent(u8),
}

impl FontChange {
    pub fn size(slot: FontSlot, wire: &str) -> Option<Self> {
        Some(Self::Size { slot, size: size_value(wire)? })
    }

    pub fn content_percent(value: i32) -> Option<Self> {
        Some(Self::ContentPercent(zoom_value(value)?))
    }

    pub fn valid(self) -> bool {
        match self {
            Self::Size { size, .. } => SIZE_CHOICES.contains(&size),
            Self::ContentPercent(value) => ZOOM_RANGE.contains(&value),
        }
    }

    pub const fn storage_pair(self) -> (&'static str, i32) {
        match self {
            Self::Size { slot, size } => (slot.storage_key(), size as i32),
            Self::ContentPercent(value) => (ZOOM_STORAGE_KEY, value as i32),
        }
    }
}

fonts! {
    MessageListSubject => ("message_list_subject_font", "messageListSubject", "fontSizeMessageListSubject"),
    MessageListSender => ("message_list_sender_font", "messageListSender", "fontSizeMessageListSender"),
    MessageListDate => ("message_list_date_font", "messageListDate", "fontSizeMessageListDate"),
    MessageListPreview => ("message_list_preview_font", "messageListPreview", "fontSizeMessageListPreview"),
    MessageViewAccountName => ("message_view_account_name_font", "messageViewAccountName", "fontSizeMessageViewAccountName"),
    MessageViewSender => ("message_view_sender_font", "messageViewSender", "fontSizeMessageViewSender"),
    MessageViewRecipients => ("message_view_recipients_font", "messageViewRecipients", "fontSizeMessageViewTo"),
    MessageViewSubject => ("message_view_subject_font", "messageViewSubject", "fontSizeMessageViewSubject"),
    MessageViewDate => ("message_view_date_font", "messageViewDate", "fontSizeMessageViewDate"),
    MessageComposeInput => ("message_compose_input_font", "messageComposeInput", "fontSizeMessageComposeInput"),
}
