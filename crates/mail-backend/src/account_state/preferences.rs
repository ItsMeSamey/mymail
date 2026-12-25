//! Static account adapter contract. Storage and account authority remain with
//! the platform: neither keys scoped to an account nor values enter this API.
mod exposed;
mod pages;

use super::model::{DEFAULT_RINGTONE_URI, NO_OPENPGP_KEY, NotificationVibration, UNASSIGNED_ACCOUNT_NUMBER};
use alloc::string::String;
use core::fmt::Write;

pub(super) const SYNC_MINUTES: i32 = 15;
pub(super) const PUSH_LIMIT: i32 = 10;
pub(super) const SEARCH_LIMIT: i32 = 25;
pub(super) const NOTIFY_ON_CREATION: bool = true;

// Stable AccountField order, independent of the overview's presentation.
// A read-only route cannot register an edit. Folder mutations additionally
// require the displayed assignment and observed refresh timestamp.
const FIELDS: &[(&str, bool)] = &[
    ("account_sync_remote_deletetions", false),
    ("account_notify", true),
    ("account_notify_self", true),
    ("openpgp_hide_sign_only", true),
    ("openpgp_encrypt_subject", true),
    ("openpgp_encrypt_all_drafts", true),
    ("autocrypt_prefer_encrypt", true),
    ("upload_sent_messages", false),
    ("subscribed_folders_only", true),
    ("send_client_info", true),
    ("account_hide_mail_client", true),
    ("account_hide_timezone", true),
    ("chip_color", true),
    ("openpgp_key", true),
    ("account_description", true),
    ("show_pictures_enum", true),
    ("account_check_frequency", true),
    ("expunge_policy", true),
    ("max_push_folders", false),
    ("quote_style", true),
    ("auto_select_folder", false),
    ("account_combined_vibration", true),
    ("account_remote_search_num_results", true),
    ("account_ringtone", true),
    ("notification_light", true),
];

// Order of distinct post-commit actions, not order of taps. Android executes
// each effect against the current owner, including scheduler retry handling.
fn effects(mask: u8) -> impl Iterator<Item = u8> {
    [1, 2, 4].into_iter().filter(move |bit| mask & *bit != 0)
}

fn defaults(out: &mut String) -> core::fmt::Result {
    let vibration = NotificationVibration::default();
    // Enum indices are the wire contract, not persisted values. The adapter
    // still reads and writes enum names using the platform Storage codec.
    for (name, value) in [
        ("automaticCheckIntervalMinutes", SYNC_MINUTES), ("accountNumber", UNASSIGNED_ACCOUNT_NUMBER),
        ("messagesNotificationChannelVersion", 0), ("maxPushFolders", PUSH_LIMIT),
        ("remoteSearchNumResults", SEARCH_LIMIT), ("vibratePattern", vibration.pattern as i32),
        ("vibrateTimes", vibration.repeat_count), ("sortTypeEnum", 0), ("showPicturesEnum", 0),
        ("folderNotifyNewMailMode", 1), ("folderDisplayMode", 4), ("folderSyncMode", 2),
        ("folderPushMode", 0), ("folderSelection", 0), ("expungePolicy", 0),
        ("notificationLight", 0), ("quoteStyle", 0),
    ] {
        writeln!(out, "i\t{name}\t{value}")?;
    }
    for (name, value) in [("cryptoKey", NO_OPENPGP_KEY), ("lastSyncTime", 0), ("lastFolderListRefreshTime", 0)] {
        writeln!(out, "l\t{name}\t{value}")?;
    }
    for (name, value) in [
        ("notifyOnCreation", NOTIFY_ON_CREATION), ("notifyNewMail", false), ("notifySelfNewMail", true),
        ("signatureUse", false), ("signatureIsHtml", false), ("syncRemoteDeletions", true),
        ("subscribedFoldersOnly", false), ("useCompression", true), ("sendClientInfo", true),
        ("hideUserAgent", false), ("hideTimeZone", false), ("ring", true), ("vibrate", vibration.enabled),
        ("signatureBeforeQuotedText", false), ("openPgpHideSignOnly", true), ("openPgpEncryptSubject", true),
        ("openPgpEncryptAllDrafts", true), ("autocryptMutualMode", false), ("remoteSearchFullText", false),
        ("uploadSentMessages", true), ("migrateToOAuth", false), ("isFinishedSetup", true),
        ("sortAscending", false), ("messageFormatAuto", false), ("markMessageAsReadOnView", true),
    ] {
        writeln!(out, "b\t{name}\t{value}")?;
    }
    writeln!(out, "s\tringtone\t{DEFAULT_RINGTONE_URI}")
}

pub fn schema(section: i32) -> Option<String> {
    let mut out = String::new();
    out.try_reserve_exact(2048).ok()?;
    match section {
        0 => defaults(&mut out).ok()?,
        1 => {
            for (key, writable) in FIELDS {
                writeln!(out, "{key}\t{writable}").ok()?;
            }
            for mask in 0..8 {
                write!(out, "{mask}").ok()?;
                for bit in effects(mask) { write!(out, "\t{bit}").ok()?; }
                out.push('\n');
            }
        }
        2 | 3 => exposed::write(&mut out, section == 3).ok()?,
        4 => pages::routes(&mut out).ok()?,
        5 => pages::choices(&mut out)?,
        6 => crate::settings_session::avatar_editor::append_table(&mut out),
        _ => return None,
    }
    Some(out)
}

#[cfg(test)]
mod tests {
    use super::*;
    use alloc::collections::BTreeSet;

    #[test]
    fn account_defaults_are_unique_and_restore_is_not_creation() {
        let data = schema(0).unwrap();
        let mut seen = BTreeSet::new();
        for row in data.lines() {
            let mut columns = row.split('\t');
            let kind = columns.next().unwrap();
            assert!(seen.insert(columns.next().unwrap()));
            let value = columns.next().unwrap();
            assert!(columns.next().is_none());
            match kind {
                "i" => assert!(value.parse::<i32>().is_ok()),
                "l" => assert!(value.parse::<i64>().is_ok()),
                "b" => assert!(value.parse::<bool>().is_ok()),
                "s" => assert_eq!(value, DEFAULT_RINGTONE_URI),
                _ => panic!("unexpected account scalar"),
            }
        }
        assert_eq!(seen.len(), 46);
        assert!(data.lines().any(|s| s == "b\tnotifyOnCreation\ttrue"));
        assert!(data.lines().any(|s| s == "b\tnotifyNewMail\tfalse"));
        assert!(data.lines().any(|s| s == "b\tnotifySelfNewMail\ttrue"));
    }

    #[test]
    fn writes_and_effects_are_distinct() {
        assert_eq!(FIELDS.len(), 25);
        assert!(FIELDS.iter().filter(|row| !row.1).map(|row| row.0).eq([
            "account_sync_remote_deletetions", "upload_sent_messages", "max_push_folders", "auto_select_folder",
        ]));
        for mask in 0..8 {
            assert_eq!(effects(mask).fold(0, |acc, bit| acc | bit), mask);
        }
        assert!(effects(7).eq([1, 2, 4]));
        assert!(effects(5).eq([1, 4]));
        assert!(schema(-1).is_none());
    }
}
