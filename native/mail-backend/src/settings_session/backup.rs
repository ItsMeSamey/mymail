//! Versioned k9settings declarations, in historical export order. This is the
//! backup content version, not the database or app version. A changed default
//! is not a migration: only a first introduction or final removal emits one.
//! Typed JVM values and Android resource arrays are bound by the host. No
//! account, address, credential, file or preference store belongs to this table.
pub mod policy;
pub mod xml;

use alloc::{string::String, vec::Vec};
use core::fmt::Write;

pub const VERSION: i32 = 119;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Rule {
    Removed,
    Flag(bool),
    ReadOnView,
    Nullable,
    Text(&'static str),
    Ringtone(&'static str),
    Color(u32),
    Range(i32, i32, i32),
    Cache(i32),
    Integers(i32, &'static str),
    IntegerResource(i32, &'static str),
    Mapped(i32, &'static str),
    Expunge,
    Domain(&'static str),
    Theme(&'static str),
    Language,
    Clock(&'static str),
    ActionOrder,
    ReplyTo,
    Server(ServerList),
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
#[repr(i32)]
pub enum ServerList { SecurityLegacy = 10, Security, AuthLegacy, Auth94, Auth95 }
use Rule::*;
use ServerList::*;

const FONT: Rule = Mapped(-1, "10:tiniest,12:tiny,14:smaller,16:small,18:medium,20:large,22:larger");
const WEB_FONT: Rule = Mapped(3, "1:smallest,2:smaller,3:normal,4:larger,5:largest");
const DELETE: Rule = Mapped(0, "0:NEVER,2:DELETE,3:MARK_AS_READ");

pub type Field = (&'static str, &'static [(i32, Rule)]);
pub fn catalog(group: i32) -> Option<&'static [Field]> {
    match group {
        0 => Some(GENERAL),
        1 => Some(ACCOUNT),
        2 => Some(FOLDER),
        3 => Some(IDENTITY),
        4 => Some(SERVER),
        _ => None,
    }
}

const GENERAL: &[Field] = &[
    ("animations", &[(1, Flag(true)), (111, Domain("AnimationPreference.FOLLOW_SYSTEM"))]),
    ("backgroundOperations", &[
        (1, Domain("BackgroundOps.WHEN_CHECKED_AUTO_SYNC")),
        (83, Domain("BackgroundOps")),
    ]),
    ("changeRegisteredNameColor", &[(1, Flag(true))]),
    ("confirmDelete", &[(1, Flag(false))]),
    ("confirmDeleteStarred", &[(2, Flag(false))]),
    ("confirmSpam", &[(1, Flag(false))]),
    ("confirmMarkAllRead", &[(44, Flag(true))]),
    ("enableDebugLogging", &[(1, Flag(false))]),
    ("enableSyncDebugLogging", &[(103, Flag(false))]),
    ("enableSensitiveLogging", &[(1, Flag(false))]),
    ("fontSizeMessageComposeInput", &[(5, FONT)]),
    ("fontSizeMessageListDate", &[(1, FONT)]),
    ("fontSizeMessageListPreview", &[(1, FONT)]),
    ("fontSizeMessageListSender", &[(1, FONT)]),
    ("fontSizeMessageListSubject", &[(1, FONT)]),
    ("fontSizeMessageViewAdditionalHeaders", &[(1, FONT)]),
    ("fontSizeMessageViewCC", &[(1, FONT)]),
    ("fontSizeMessageViewContent", &[(1, WEB_FONT), (31, Removed)]),
    ("fontSizeMessageViewDate", &[(1, FONT)]),
    ("fontSizeMessageViewSender", &[(1, FONT)]),
    ("fontSizeMessageViewSubject", &[(1, FONT)]),
    ("fontSizeMessageViewTime", &[(1, FONT)]),
    ("fontSizeMessageViewTo", &[(1, FONT)]),
    ("hideSpecialAccounts", &[(1, Flag(false)), (69, Removed)]),
    ("language", &[(1, Language)]),
    ("messageListPreviewLines", &[(1, Range(0, 6, 2))]),
    ("messageListStars", &[(1, Flag(true))]),
    ("messageViewFixedWidthFont", &[(1, Flag(false))]),
    ("messageViewReturnToList", &[(1, Flag(false)), (89, Removed)]),
    ("messageViewShowNext", &[(1, Flag(false)), (89, Removed)]),
    ("quietTimeEnabled", &[(1, Flag(false))]),
    ("quietTimeEnds", &[(1, Clock("7:00"))]),
    ("quietTimeStarts", &[(1, Clock("21:00"))]),
    ("registeredNameColor", &[(1, Color(0xFF00008F)), (79, Color(0xFF1093F5))]),
    ("showContactName", &[(1, Flag(false))]),
    ("showCorrespondentNames", &[(1, Flag(true))]),
    ("showUnifiedInbox", &[(69, Flag(true)), (101, Flag(true))]),
    ("isShowAccountSelector", &[(102, Flag(true))]),
    ("sortTypeEnum", &[(10, Domain("SortType"))]),
    ("sortAscending", &[(10, Flag(false))]),
    ("theme", &[(1, Theme("legacy")), (58, Theme("application"))]),
    ("messageViewTheme", &[(16, Theme("legacy")), (24, Theme("message"))]),
    ("useVolumeKeysForNavigation", &[(1, Flag(false))]),
    ("useBackgroundAsUnreadIndicator", &[(19, Flag(true)), (59, Flag(false))]),
    ("threadedView", &[(20, Flag(true))]),
    ("splitViewMode", &[(23, Domain("SplitViewMode.NEVER"))]),
    ("messageComposeTheme", &[(24, Theme("compose"))]),
    ("fixedMessageViewTheme", &[(24, Flag(true))]),
    ("showContactPicture", &[(25, Flag(true))]),
    ("autofitWidth", &[(28, Flag(true))]),
    ("colorizeMissingContactPictures", &[(29, Flag(true))]),
    ("messageViewDeleteActionVisible", &[(30, Flag(true))]),
    ("messageViewArchiveActionVisible", &[(30, Flag(false))]),
    ("messageViewMoveActionVisible", &[(30, Flag(false))]),
    ("messageViewCopyActionVisible", &[(30, Flag(false))]),
    ("messageViewSpamActionVisible", &[(30, Flag(false))]),
    ("fontSizeMessageViewContentPercent", &[(31, Range(40, 250, 100))]),
    ("client_id_preset_key", &[(114, Text("thunderbird_mobile"))]),
    ("hideUserAgent", &[(32, Flag(false))]),
    ("hideTimeZone", &[(32, Flag(false))]),
    ("lockScreenNotificationVisibility", &[(37, Domain("LockScreenNotificationVisibility.MESSAGE_COUNT"))]),
    ("confirmDeleteFromNotification", &[(38, Flag(true))]),
    ("messageListSenderAboveSubject", &[(38, Flag(false))]),
    ("notificationQuickDelete", &[
        (38, Domain("NotificationQuickDelete.NEVER")),
        (67, Domain("NotificationQuickDelete.ALWAYS")),
    ]),
    ("notificationDuringQuietTimeEnabled", &[(39, Flag(true))]),
    ("confirmDiscardMessage", &[(40, Flag(true))]),
    ("pgpInlineDialogCounter", &[(43, Range(0, i32::MAX, 0))]),
    ("pgpSignOnlyDialogCounter", &[(45, Range(0, i32::MAX, 0))]),
    ("fontSizeMessageViewBCC", &[(48, FONT)]),
    ("hideHostnameWhenConnecting", &[(49, Flag(false)), (56, Removed)]),
    ("showRecentChanges", &[(73, Flag(true))]),
    ("showStarredCount", &[(75, Flag(true))]),
    ("swipeRightAction", &[(83, Domain("SwipeAction.ToggleSelection"))]),
    ("swipeLeftAction", &[(83, Domain("SwipeAction.ToggleRead"))]),
    ("showComposeButtonOnMessageList", &[(85, Flag(true))]),
    ("messageListDensity", &[(86, Domain("UiDensity.Default"))]),
    ("fontSizeMessageViewAccountName", &[(87, FONT)]),
    ("messageViewPostDeleteAction", &[(89, Domain("PostRemoveNavigation.ReturnToMessageList"))]),
    ("messageViewPostMarkAsUnreadAction", &[(90, Domain("PostMarkAsUnreadNavigation.ReturnToMessageList"))]),
    ("shouldShowSetupArchiveFolderDialog", &[(105, Flag(true))]),
    ("drawerExpandAllFolder", &[(108, Flag(false))]),
    ("messageViewBodyContentType", &[(109, Domain("BodyContentType.TEXT_HTML"))]),
    ("messageListDateTimeFormat", &[(110, Domain("MessageListDateTimeFormat.Contextual"))]),
    ("incognitoKeyboard", &[(116, Flag(false))]),
    ("messageActionsOrder", &[(116, ActionOrder)]),
    ("messageActionsCutoff", &[(116, Range(0, 3, 3))]),
    ("readerReplyForwardMode", &[(118, Domain("ReaderReplyForwardMode.Menu"))]),
    ("renderedMessageCacheSizeMiB", &[(119, Cache(512))]),
];

const ACCOUNT: &[Field] = &[
    ("alwaysBcc", &[(11, Text(""))]),
    ("alwaysShowCcBcc", &[(13, Flag(false))]),
    ("archiveFolderName", &[(1, Text("-NONE-")), (53, Nullable)]),
    ("autoExpandFolderName", &[(1, Text("INBOX")), (78, Nullable)]),
    ("automaticCheckIntervalMinutes", &[
        (1, IntegerResource(-1, "check_frequency_values")),
        (61, IntegerResource(60, "check_frequency_values")),
        (107, IntegerResource(15, "check_frequency_values")),
    ]),
    ("chipColor", &[(1, Color(0xFF0000FF))]),
    ("defaultQuotedTextShown", &[(1, Flag(true))]),
    ("deletePolicy", &[(1, DELETE)]),
    ("displayCount", &[(1, IntegerResource(25, "display_count_values"))]),
    ("draftsFolderName", &[(1, Text("-NONE-")), (53, Nullable)]),
    ("expungePolicy", &[(1, Expunge)]),
    ("folderDisplayMode", &[(1, Domain("FolderMode.NOT_SECOND_CLASS")), (100, Removed)]),
    ("folderPushMode", &[
        (1, Domain("FolderMode.FIRST_CLASS")),
        (72, Domain("FolderMode.NONE")),
        (98, Removed),
    ]),
    ("folderSyncMode", &[(1, Domain("FolderMode.FIRST_CLASS")), (99, Removed)]),
    ("idleRefreshMinutes", &[
        (1, Integers(24, "1,2,3,6,12,24,36,48,60")),
        (74, IntegerResource(24, "idle_refresh_period_values")),
    ]),
    ("led", &[(1, Flag(true)), (80, Removed)]),
    ("ledColor", &[(1, Color(0xFF0000FF)), (80, Removed)]),
    ("markMessageAsReadOnView", &[(7, ReadOnView)]),
    ("markMessageAsReadOnDelete", &[(63, Flag(true))]),
    ("maxPushFolders", &[(1, Range(0, 100, 10)), (117, Range(0, 1000, 10))]),
    ("maximumAutoDownloadMessageSize", &[
        (1, IntegerResource(32768, "autodownload_message_size_values")),
        (93, IntegerResource(131072, "autodownload_message_size_values")),
    ]),
    ("maximumPolledMessageAge", &[(1, IntegerResource(-1, "message_age_values"))]),
    ("messageFormat", &[(1, Domain("MessageFormat"))]),
    ("messageFormatAuto", &[(2, Flag(false)), (112, Removed)]),
    ("messageReadReceipt", &[(1, Flag(false))]),
    ("notifyMailCheck", &[(1, Flag(false))]),
    ("notifyNewMail", &[(1, Flag(false))]),
    ("folderNotifyNewMailMode", &[(34, Domain("FolderMode.ALL")), (96, Removed)]),
    ("notifySelfNewMail", &[(1, Flag(true))]),
    ("quotePrefix", &[(1, Text(">"))]),
    ("quoteStyle", &[(1, Domain("QuoteStyle"))]),
    ("replyAfterQuote", &[(1, Flag(false))]),
    ("ring", &[(1, Flag(true))]),
    ("ringtone", &[(1, Ringtone("content://settings/system/notification_sound"))]),
    ("sentFolderName", &[(1, Text("-NONE-")), (53, Nullable)]),
    ("sortTypeEnum", &[(9, Domain("SortType"))]),
    ("sortAscending", &[(9, Flag(false))]),
    ("showPicturesEnum", &[(1, Domain("ShowPictures.NEVER"))]),
    ("signatureBeforeQuotedText", &[(1, Flag(false))]),
    ("spamFolderName", &[(1, Text("-NONE-")), (53, Nullable)]),
    ("stripSignature", &[(2, Flag(true))]),
    ("subscribedFoldersOnly", &[(1, Flag(false))]),
    ("syncRemoteDeletions", &[(1, Flag(true))]),
    ("trashFolderName", &[(1, Text("-NONE-")), (53, Nullable)]),
    ("useCompression.MOBILE", &[(1, Flag(true)), (81, Removed)]),
    ("useCompression.OTHER", &[(1, Flag(true)), (81, Removed)]),
    ("useCompression.WIFI", &[(1, Flag(true)), (81, Removed)]),
    ("vibrate", &[(1, Flag(false))]),
    ("vibratePattern", &[(1, IntegerResource(0, "vibrate_pattern_values"))]),
    ("vibrateTimes", &[(1, Range(1, 10, 5))]),
    ("remoteSearchNumResults", &[(18, IntegerResource(25, "remote_search_num_results_values"))]),
    ("remoteSearchFullText", &[(18, Flag(false))]),
    ("notifyContactsMailOnly", &[(42, Flag(false))]),
    ("openPgpHideSignOnly", &[(50, Flag(true))]),
    ("openPgpEncryptSubject", &[(51, Flag(true))]),
    ("openPgpEncryptAllDrafts", &[(55, Flag(true))]),
    ("autocryptMutualMode", &[(50, Flag(false))]),
    ("uploadSentMessages", &[(52, Flag(true))]),
    ("archiveFolderSelection", &[(54, Domain("SpecialFolderSelection.AUTOMATIC"))]),
    ("draftsFolderSelection", &[(54, Domain("SpecialFolderSelection.AUTOMATIC"))]),
    ("sentFolderSelection", &[(54, Domain("SpecialFolderSelection.AUTOMATIC"))]),
    ("spamFolderSelection", &[(54, Domain("SpecialFolderSelection.AUTOMATIC"))]),
    ("trashFolderSelection", &[(54, Domain("SpecialFolderSelection.AUTOMATIC"))]),
    ("ignoreChatMessages", &[(76, Flag(false))]),
    ("notificationLight", &[(80, Domain("NotificationLight.Disabled"))]),
    ("useCompression", &[(81, Flag(true))]),
    ("sendClientId", &[(88, Flag(true)), (91, Removed)]),
    ("hideUserAgent", &[(115, Flag(false))]),
    ("hideTimeZone", &[(115, Flag(false))]),
    ("sendClientInfo", &[(91, Flag(true))]),
    ("avatarType", &[(104, Domain("AvatarTypeDto.MONOGRAM"))]),
    ("avatarMonogram", &[(104, Text("XX"))]),
    ("avatarImageUri", &[(104, Nullable)]),
    ("avatarIconName", &[(104, Nullable)]),
    ("folderPathDelimiter", &[(106, Text("/"))]),
];

const FOLDER: &[Field] = &[
    ("displayMode", &[(1, Domain("FolderClass.NO_CLASS")), (100, Removed)]),
    ("notifyMode", &[(34, Domain("FolderClass.INHERITED")), (96, Removed)]),
    ("syncMode", &[(1, Domain("FolderClass.INHERITED")), (99, Removed)]),
    ("pushMode", &[
        (1, Domain("FolderClass.INHERITED")),
        (66, Domain("FolderClass.SECOND_CLASS")),
        (98, Removed),
    ]),
    ("inTopGroup", &[(1, Flag(false))]),
    ("integrate", &[(1, Flag(false)), (113, Removed)]),
    ("notificationsEnabled", &[(96, Flag(false))]),
    ("pushEnabled", &[(98, Flag(false))]),
    ("syncEnabled", &[(99, Flag(false))]),
    ("visible", &[(100, Flag(true))]),
];

const IDENTITY: &[Field] = &[
    ("signature", &[(1, Nullable)]),
    ("signatureUse", &[(1, Flag(true)), (68, Flag(false))]),
    ("signatureIsHtml", &[(111, Flag(false))]),
    ("replyTo", &[(1, ReplyTo)]),
];

const SERVER: &[Field] = &[
    ("host", &[(1, Nullable)]),
    ("port", &[(1, Range(1, 65535, -1))]),
    ("connectionSecurity", &[(1, Server(SecurityLegacy)), (92, Server(Security))]),
    ("authenticationType", &[(1, Server(AuthLegacy)), (94, Server(Auth94)), (95, Server(Auth95))]),
    ("username", &[(1, Text(""))]),
    ("password", &[(1, Nullable)]),
    ("clientCertificateAlias", &[(1, Nullable)]),
];


/// Return the declarations once per lazily loaded scope. Only these trusted
/// constants appear on the tab-separated channel, never a preference value.
/// Empty text, a null default, and a removed key have different tags.
pub fn describe(group: i32, version: i32) -> Option<String> {
    if version != VERSION { return None; }
    let fields = catalog(group)?;
    let mut out = String::new();
    out.try_reserve(fields.len() * 64).ok()?;
    for &(name, changes) in fields {
        for &(since, rule) in changes {
            out.try_reserve(192).ok()?;
            write!(out, "{name}\t{since}\t").ok()?;
            match rule {
                Removed => out.push_str("remove"),
                Flag(default) => write!(out, "flag\t{default}").ok()?,
                ReadOnView => out.push_str("read\ttrue"),
                Nullable => out.push_str("nullable"),
                Text(default) => write!(out, "text\t{default}").ok()?,
                Ringtone(default) => write!(out, "ringtone\t{default}").ok()?,
                Color(value) => write!(out, "color\t{}", value as i32).ok()?,
                Range(min, max, value) => write!(out, "range\t{min}\t{max}\t{value}").ok()?,
                Cache(value) => write!(out, "cache\t0\t4096\t{value}").ok()?,
                Integers(value, list) => write!(out, "integers\t{value}\t{list}").ok()?,
                IntegerResource(value, id) => write!(out, "resource\t{value}\t{id}").ok()?,
                Mapped(value, names) => write!(out, "mapped\t{value}\t{names}").ok()?,
                Expunge => out.push_str("expunge"),
                Domain(token) => write!(out, "domain\t{token}").ok()?,
                Theme(kind) => write!(out, "theme\t{kind}").ok()?,
                Language => out.push_str("language\t\tdefault"),
                Clock(value) => write!(out, "clock\t{value}").ok()?,
                ActionOrder => out.push_str("actions"),
                ReplyTo => out.push_str("reply"),
                Server(list) => {
                    write!(out, "server\t{}", list as i32).ok()?;
                    if list == SecurityLegacy { out.push_str("\tSSL_TLS_REQUIRED"); }
                }
            }
            out.push('\n');
        }
    }
    Some(out)
}

/// One program per scope. Each step identifies the exact version and the
/// one-based declaration index. Low bit: remove instead of bind/default.
/// Index zero invokes a registered custom upgrader before all other steps at
/// its version. No work is scheduled for gaps, including wrapped version + 1.
/// Shape: counted custom versions, then a counted signed history for each key.
pub fn plan(shape: &[i32], version: i32, through: Option<i32>) -> Option<Vec<i64>> {
    let mut out = Vec::new();
    out.try_reserve_exact(shape.len()).ok()?;
    // Keep the old headMap(version + 1) boundary even at i32::MAX.
    let limit = version.wrapping_add(1);
    let hooks = usize::try_from(*shape.first()?).ok()?;
    let mut rest = &shape[1..];
    if let Some(end) = through {
        for &at in rest.get(..hooks)? {
            if (limit..=end).contains(&at) { out.push(i64::from(at) << 32); }
        }
    } else if hooks != 0 {
        return None;
    }
    rest = rest.get(hooks..)?;
    let mut index = 1i64;
    while !rest.is_empty() {
        let count = usize::try_from(rest[0]).ok()?;
        let changes = rest.get(1..)?.get(..count)?;
        rest = &rest[1 + count..];
        let mut last = 0;
        let mut chosen = 0;
        for &change in changes {
            let at = change.checked_abs()?;
            if at <= last { return None; }
            last = at;
            if at < limit { chosen = change; }
        }
        let step = |at: i32| (i64::from(at) << 32) | (index << 1);
        if let Some(end) = through {
            let first = changes.first()?.checked_abs()?;
            // An invalid null introduction still goes to the adapter: a
            // preceding custom migration may already have supplied its value.
            if (limit..=end).contains(&first) { out.push(step(first)); }
            if first != last && *changes.last()? < 0 && (limit..=end).contains(&last) {
                out.push(step(last) | 1);
            }
        } else if chosen > 0 {
            out.push(step(chosen));
        }
        index += 1;
    }
    if through.is_some() { out.sort_unstable(); }
    Some(out)
}

pub enum Value {
    Original,
    Token(&'static str),
    Order([u8; 48], usize),
}

fn is(units: &[u16], token: &str) -> bool {
    units.iter().copied().eq(token.bytes().map(u16::from))
}

fn clock_part(units: &[u16], highest: u16) -> bool {
    // Historical regex [0-2]*[0-9]:[0-5]*[0-9], not an HH:MM parser.
    units.split_last().is_some_and(|(&end, head)| {
        (48..=57).contains(&end) && head.iter().all(|c| (48..=highest).contains(c))
    })
}

fn order(units: &[u16]) -> Option<Value> {
    const TOKENS: [&str; 6] = ["reply", "mark_as_read", "delete", "star", "archive", "spam"];
    let mut seen = 0u8;
    let mut out = [0u8; 48];
    let mut len = 0;
    for mut part in units.split(|&c| c == 44) {
        // Java String.trim(), including NUL but not Unicode whitespace.
        while part.first().is_some_and(|&c| c <= 32) { part = &part[1..]; }
        while part.last().is_some_and(|&c| c <= 32) { part = &part[..part.len() - 1]; }
        let i = TOKENS.iter().position(|token| is(part, token))?;
        if seen & (1 << i) != 0 { return None; }
        if seen != 0 { *out.get_mut(len)? = b','; len += 1; }
        seen |= 1 << i;
        let bytes = TOKENS[i].as_bytes();
        out.get_mut(len..len + bytes.len())?.copy_from_slice(bytes);
        len += bytes.len();
    }
    Some(Value::Order(out, len))
}

/// Protocol tokens only. Host names, addresses, usernames, passwords, raw
/// signatures and unrestricted text never need to enter the native validator.
pub fn normalize(codec: i32, raw: &[u16]) -> Option<Value> {
    use Value::{Original, Token};
    let matches = |values: &[&str]| values.iter().any(|v| is(raw, v));
    match codec {
        1 => {
            let colon = raw.iter().position(|&c| c == 58)?;
            (clock_part(&raw[..colon], 50) && clock_part(&raw[colon + 1..], 53)).then_some(Original)
        }
        2 => order(raw),
        3..=5 => {
            if is(raw, "light") { Some(Token("LIGHT")) }
            else if is(raw, "dark") { Some(Token("DARK")) }
            else if codec == 4 && is(raw, "follow_system") { Some(Token("FOLLOW_SYSTEM")) }
            else if codec == 5 && is(raw, "use_global") { Some(Token("USE_GLOBAL")) }
            else { None }
        }
        -5..=-3 => {
            if is(raw, "LIGHT") { Some(Token("light")) }
            else if is(raw, "DARK") { Some(Token("dark")) }
            else if codec == -4 && is(raw, "FOLLOW_SYSTEM") { Some(Token("follow_system")) }
            else if codec == -5 && is(raw, "USE_GLOBAL") { Some(Token("use_global")) }
            else { None }
        }
        n if n == SecurityLegacy as i32 => {
            Some(if matches(&["NONE", "STARTTLS_OPTIONAL", "STARTTLS_REQUIRED", "SSL_TLS_OPTIONAL", "SSL_TLS_REQUIRED"]) {
                Original
            } else { Token("SSL_TLS_REQUIRED") })
        }
        n if n == Security as i32 => matches(&["NONE", "STARTTLS_REQUIRED", "SSL_TLS_REQUIRED"]).then_some(Original),
        n if n == AuthLegacy as i32 || n == Auth94 as i32 || n == Auth95 as i32 => {
            (matches(&["PLAIN", "CRAM_MD5", "EXTERNAL", "XOAUTH2"])
                || (n == AuthLegacy as i32 && matches(&["AUTOMATIC", "LOGIN"]))
                || (n == Auth95 as i32 && is(raw, "NONE"))).then_some(Original)
        }
        _ => None,
    }
}


#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn every_backup_revision_selects_the_exact_last_live_declaration() {
        for (group, keys, changes, current) in [(0, 88, 101, 83), (1, 75, 98, 64),
                (2, 10, 16, 5), (3, 4, 5, 4), (4, 7, 10, 7)] {
            let fields = catalog(group).unwrap();
            let wire = describe(group, VERSION).unwrap();
            assert_eq!(fields.len(), keys);
            assert_eq!(wire.lines().count(), changes);
            let mut shape = Vec::new();
            shape.push(0);
            for (i, &(key, history)) in fields.iter().enumerate() {
                assert!(!fields[..i].iter().any(|f| f.0 == key));
                assert!(!history.is_empty() && history[0].1 != Removed);
                shape.push(history.len() as i32);
                for &(at, rule) in history {
                    assert!((1..=VERSION).contains(&at));
                    shape.push(if rule == Removed { -at } else { at });
                }
            }
            assert_eq!(plan(&shape, VERSION, None).unwrap().len(), current);
            for v in 0..=VERSION + 1 {
                let selected = plan(&shape, v, None).unwrap();
                let mut steps = selected.iter();
                for (i, &(_, history)) in fields.iter().enumerate() {
                    let Some(&(at, rule)) = history.iter().rev().find(|row| row.0 <= v) else { continue; };
                    if rule != Removed {
                        assert_eq!(steps.next().copied(), Some((i64::from(at) << 32) | ((i as i64 + 1) << 1)));
                    }
                }
                assert_eq!(steps.next(), None);
            }
            assert!(plan(&shape, i32::MAX, None).unwrap().is_empty());
        }
        assert!(describe(-1, VERSION).is_none() && describe(0, VERSION + 1).is_none());
    }

    #[test]
    fn upgrades_visit_custom_then_introductions_and_final_removals_in_key_order() {
        // Out-of-order hooks, two removals, an introduction, a changed
        // default (not an insertion), a null introduction and a future step.
        let shape = [3, 5, 3, 2, 2, 1, -3, 1, 3, 3, 1, 3, -5, 1, -5, 1, 6];
        let program = plan(&shape, 2, Some(5)).unwrap();
        let steps: Vec<_> = program.into_iter().map(|word| (word >> 32, word as i32)).collect();
        assert_eq!(&steps[..], &[(3, 0), (3, 3), (3, 4), (5, 0), (5, 7), (5, 8)]);
        assert!(plan(&shape, 5, Some(5)).unwrap().is_empty());
        for bad in [&[][..], &[1], &[0, 3, 1], &[0, 1, 0], &[0, 2, 2, 2], &[0, 1, i32::MIN]] {
            assert!(plan(bad, 0, Some(119)).is_none());
        }
    }

    fn token(mode: i32, raw: &str) -> Option<Value> {
        normalize(mode, &raw.encode_utf16().collect::<Vec<_>>())
    }

    #[test]
    fn wire_values_are_not_reinterpreted_as_modern_choices() {
        use Value::*;
        assert!(matches!(token(10, "other"), Some(Token("SSL_TLS_REQUIRED"))));
        assert!(matches!(token(10, "STARTTLS_OPTIONAL"), Some(Original)));
        assert!(token(11, "STARTTLS_OPTIONAL").is_none());
        assert!(matches!(token(12, "LOGIN"), Some(Original)));
        assert!(token(13, "LOGIN").is_none() && token(13, "NONE").is_none());
        assert!(matches!(token(14, "NONE"), Some(Original)));
        assert!(token(14, "none").is_none() && token(14, "NONE\0").is_none());
        assert!(token(3, "follow_system").is_none() && token(-3, "FOLLOW_SYSTEM").is_none());
        assert!(matches!(token(-5, "USE_GLOBAL"), Some(Token("use_global"))));
        assert!(matches!(token(4, "follow_system"), Some(Token("FOLLOW_SYSTEM"))));
        assert!(token(1, "229:559").is_some() && token(1, "9:7").is_some());
        assert!(token(1, "30:00").is_none() && token(1, "1:60").is_none());
        let Some(Order(bytes, n)) = token(2, " \0reply,\tdelete  ") else { panic!() };
        assert_eq!(&bytes[..n], b"reply,delete");
        for bad in ["", "reply,", "star, star", "\u{a0}reply", "spam,other"] {
            assert!(token(2, bad).is_none());
        }
        assert!(normalize(2, &[0xd800]).is_none());
    }
}
