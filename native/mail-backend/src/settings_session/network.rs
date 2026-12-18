//! Network/storage preference projection. This module never performs cache or filesystem work.
//! Keys/defaults follow StorageLimits and DefaultNetworkSettingsPreferenceManager.
use super::{Store, Value};

pub const STORAGE_CHOICES_MIB: &[i32] = &[0, 64, 128, 256, 512, 1024, 2048, 4096];
pub const REMOTE_IMAGE_CHOICES_MIB: &[i32] = &[16, 32, 64, 128, 256];
pub const REMOTE_IMAGE_KEY: &str = "remoteImageCacheSizeMiB";
pub const BYTES_PER_MIB: u64 = 1024 * 1024;

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
#[repr(usize)]
pub enum StorageLimitKey {
    AppCode,
    MailDatabases,
    Attachments,
    OfflineMessages,
    OtherCache,
    OtherData,
    ExpiredPreviews,
    RenderedMessages,
}

impl StorageLimitKey {
    pub const ALL: [Self; 8] = [Self::AppCode, Self::MailDatabases, Self::Attachments,
        Self::OfflineMessages, Self::OtherCache, Self::OtherData, Self::ExpiredPreviews,
        Self::RenderedMessages];

    pub const fn key(self) -> &'static str {
        match self {
            Self::AppCode => "appCodeWarningMiB",
            Self::MailDatabases => "mailDatabasesWarningMiB",
            Self::Attachments => "attachmentCacheTargetMiB",
            Self::OfflineMessages => "offlineMessageCacheTargetMiB",
            Self::OtherCache => "otherCacheWarningMiB",
            Self::OtherData => "otherDataWarningMiB",
            Self::ExpiredPreviews => "expiredPreviewCacheTargetMiB",
            Self::RenderedMessages => "renderedMessageCacheSizeMiB",
        }
    }

    pub fn from_key(key: &str) -> Option<Self> {
        Self::ALL.into_iter().find(|candidate| candidate.key() == key)
    }

    pub const fn default_mib(self) -> i32 {
        match self { Self::RenderedMessages => 512, _ => 0 }
    }

    pub const fn is_mail_cache_target(self) -> bool {
        matches!(self, Self::Attachments | Self::OfflineMessages)
    }
}

#[derive(Clone, Debug, Eq, PartialEq)]
pub struct NetworkSettings {
    limits_mib: [i32; 8],
    pub remote_image_cache_size_mib: i32,
}

impl Default for NetworkSettings {
    fn default() -> Self {
        Self { limits_mib: StorageLimitKey::ALL.map(StorageLimitKey::default_mib),
            remote_image_cache_size_mib: 64 }
    }
}

impl NetworkSettings {
    pub fn read(store: &Store) -> Self {
        let mut settings = Self::default();
        for key in StorageLimitKey::ALL {
            if let Some(Value::Int(value)) = store.get(key.key()) {
                if STORAGE_CHOICES_MIB.contains(value) {
                    settings.limits_mib[key as usize] = *value;
                }
            }
        }
        if let Some(Value::Int(value)) = store.get(REMOTE_IMAGE_KEY) {
            if REMOTE_IMAGE_CHOICES_MIB.contains(value) {
                settings.remote_image_cache_size_mib = *value;
            }
        }
        settings
    }

    pub fn limit_mib(&self, key: StorageLimitKey) -> i32 { self.limits_mib[key as usize] }

    /// A fixed global choice; account polling and OS constraints remain separate owners.
    pub const fn background_operations(&self) -> &'static str { "ALWAYS" }
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum Change {
    StorageLimit { key: StorageLimitKey, mib: i32 },
    RemoteImageCacheSize { mib: i32 },
}

impl Change {
    pub fn from_choice(key: &str, value: &str) -> Option<Self> {
        let mib = value.parse().ok()?;
        let change = if key == REMOTE_IMAGE_KEY {
            Self::RemoteImageCacheSize { mib }
        } else {
            Self::StorageLimit { key: StorageLimitKey::from_key(key)?, mib }
        };
        change.write().map(|_| change)
    }

    pub fn write(self) -> Option<(&'static str, Value)> {
        match self {
            Self::StorageLimit { key, mib } if STORAGE_CHOICES_MIB.contains(&mib) =>
                Some((key.key(), Value::Int(mib))),
            Self::RemoteImageCacheSize { mib } if REMOTE_IMAGE_CHOICES_MIB.contains(&mib) =>
                Some((REMOTE_IMAGE_KEY, Value::Int(mib))),
            _ => None,
        }
    }
}
