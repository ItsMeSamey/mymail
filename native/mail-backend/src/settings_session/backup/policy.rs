//! k9settings compatibility policy. No XML, credentials, JVM object ownership
//! or storage effects. The host supplies narrow typed observations and performs
//! each edit synchronously: a failed cast/decoder aborts before the next read.
use super::{catalog, Rule};
use crate::{account_state::model::FixedAccountSettings, settings_session::general};
use alloc::{string::String, vec::Vec};
use core::fmt::Write;
mod screen;

pub fn export_step(draft: i32, event: i32, facts: i32) -> i32 {
    screen::export_step(draft, event, facts)
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
#[repr(i32)]
pub enum Access {
    Theme = 1, Int, RequiredInt, Boolean, SoftBoolean, SoftInt, FolderSentinel,
    Security, Auth, EmptyText, PathBlank, RemoveBoolean, LightFlag, LightColor,
    SetNull = 20, SetInt, SetBoolean, SetText, SetTheme, SetSubTheme,
    SetAnimation, Copy, SetStringOrNull, SetLight, SetPath,
}

const MISSING: i64 = i64::MIN;

/// The callback receives only a policy key, operation, optional static label
/// and scalar. It never returns strings: paths and arbitrary values remain
/// local to the host. Reads returning MISSING are distinct from every i32.
pub fn upgrade(
    version: i32,
    mut visit: impl FnMut(Access, &'static str, &'static str, i32) -> Option<i64>,
) -> Option<()> {
    use Access::*;
    match version {
        24 => {
            let view = visit(Theme, "messageViewTheme", "", 0)?;
            if view != MISSING {
                let global = visit(Theme, "theme", "", 0)?;
                let sub = if view == global { "USE_GLOBAL" } else {
                    match view { 0 => "LIGHT", 1 => "DARK", 2 => "FOLLOW_SYSTEM", _ => return None }
                };
                visit(SetSubTheme, "messageViewTheme", sub, 0)?;
            }
        }
        31 => {
            let percent = match visit(Int, "fontSizeMessageViewContent", "", 0)? {
                MISSING => return Some(()), 1 => 40, 2 => 75, 4 => 175, 5 => 250, _ => 100,
            };
            visit(SetInt, "fontSizeMessageViewContentPercent", "", percent)?;
        }
        53 => {
            for key in ["archiveFolderName", "autoExpandFolderName", "draftsFolderName",
                    "sentFolderName", "spamFolderName", "trashFolderName"] {
                if visit(FolderSentinel, key, "-NONE-", 0)? == 1 {
                    visit(SetNull, key, "", 0)?;
                }
            }
        }
        54 => {
            for key in ["archiveFolderSelection", "draftsFolderSelection", "sentFolderSelection",
                    "spamFolderSelection", "trashFolderSelection"] {
                visit(SetText, key, "MANUAL", 0)?;
            }
        }
        58 => {
            if visit(Theme, "theme", "", 0)? == 0 {
                visit(SetTheme, "theme", "FOLLOW_SYSTEM", 0)?;
            }
        }
        74 => {
            if visit(RequiredInt, "idleRefreshMinutes", "", 0)? == 1 {
                visit(SetInt, "idleRefreshMinutes", "", 2)?;
            }
        }
        79 => {
            if visit(Int, "registeredNameColor", "", 0)? == i64::from(0xff00008fu32 as i32) {
                visit(SetInt, "registeredNameColor", "", 0xff1093f5u32 as i32)?;
            }
        }
        80 => {
            // Always read all three, even for disabled/missing lights.
            let on = visit(LightFlag, "led", "", 0)?;
            let led = visit(LightColor, "ledColor", "", 0)?;
            let account = visit(Int, "chipColor", "", 0)?;
            if on != MISSING && led != MISSING {
                let chip = if account == MISSING { 0 } else { account as i32 };
                visit(SetLight, "notificationLight", "", chip)?;
            }
        }
        81 => {
            let wifi = visit(Boolean, "useCompression.WIFI", "", 0)?;
            let mobile = visit(Boolean, "useCompression.MOBILE", "", 0)?;
            let other = visit(Boolean, "useCompression.OTHER", "", 0)?;
            visit(SetBoolean, "useCompression", "", i32::from([wifi, mobile, other] == [1; 3]))?;
        }
        89 => {
            let list = visit(SoftBoolean, "messageViewReturnToList", "", 0)?;
            let next = visit(SoftBoolean, "messageViewShowNext", "", 0)?;
            let action = if list == 1 { "ReturnToMessageList" }
                else if next == 1 { "ShowNextMessage" } else { "ShowPreviousMessage" };
            visit(SetText, "messageViewPostDeleteAction", action, 0)?;
        }
        91 => { visit(Copy, "sendClientInfo", "sendClientId", 0)?; }
        92 => {
            let security = match visit(Security, "connectionSecurity", "", 0)? {
                1 => "NONE", 2 | 3 => "STARTTLS_REQUIRED", _ => "SSL_TLS_REQUIRED",
            };
            visit(SetText, "connectionSecurity", security, 0)?;
        }
        94 => {
            let tls = matches!(visit(Security, "connectionSecurity", "", 0)?, 3 | 4);
            let auth = visit(Auth, "authenticationType", "", 0)?;
            match auth {
                1 | 2 => {
                    let name = if auth == 1 && !tls { "CRAM_MD5" } else { "PLAIN" };
                    visit(SetText, "authenticationType", name, 0)?;
                }
                _ => { visit(SetStringOrNull, "authenticationType", "", 0)?; }
            }
        }
        95 => {
            if visit(EmptyText, "username", "", 0)? == 1 {
                visit(SetText, "authenticationType", "NONE", 0)?;
                visit(SetText, "username", "", 0)?;
                visit(SetNull, "password", "", 0)?;
            }
        }
        106 => {
            if visit(PathBlank, "incomingServerSettings", "pathPrefix", 0)? == 1 {
                visit(SetText, "folderPathDelimiter", "/", 0)?;
            } else {
                visit(SetPath, "folderPathDelimiter", "", 0)?;
            }
        }
        107 => {
            if matches!(visit(SoftInt, "automaticCheckIntervalMinutes", "", 0)?, MISSING | 60) {
                visit(SetInt, "automaticCheckIntervalMinutes", "", 15)?;
            }
        }
        111 => {
            match visit(SoftBoolean, "animations", "", 0)? {
                MISSING => (),
                n => { visit(SetAnimation, "animations", if n == 1 { "ON" } else { "OFF" }, 0)?; }
            }
        }
        112 => {
            if visit(RemoveBoolean, "messageFormatAuto", "", 0)? == 1 {
                visit(SetText, "messageFormat", "AUTO", 0)?;
            }
        }
        _ => return None,
    }
    Some(())
}

const ALIASES: &[(&str, &str)] = &[
    ("messageViewPostMarkAsUnreadAction", "messageViewPostMarkAsReadAction"),
    ("threadedView", "isThreadedViewEnabled"),
    ("useBackgroundAsUnreadIndicator", "isUseBackgroundAsUnreadIndicator"),
];
const OPTIONAL: &[&str] = &[
    "renderedMessageCacheSizeMiB", "incognitoKeyboard", "messageActionsOrder", "messageActionsCutoff",
    "messageViewPostMarkAsUnreadAction", "readerReplyForwardMode", "splitViewMode", "threadedView",
];
const ROLES: &[(&str, &str)] = &[
    ("autoExpandFolderName", "empty"), ("archiveFolderName", "skip"), ("draftsFolderName", "skip"),
    ("sentFolderName", "skip"), ("spamFolderName", "skip"), ("trashFolderName", "skip"),
];

/// Immutable trusted pairs, never file contents. A blank second column is
/// intentional. The generic floor schema and these product overrides differ.
pub fn table(which: i32) -> Option<String> {
    if which >= 40 { return super::xml::table(which); }
    let mut data = String::new();
    data.try_reserve(4096).ok()?;
    let mut append = |list: &[(&str, &str)]| -> Option<()> {
        for &(key, value) in list { writeln!(data, "{key}\t{value}").ok()?; }
        Some(())
    };
    match which {
        0 | 1 | 3 => {
            // Reuse the product policy, with one legacy insertion-order
            // difference: unified inbox precedes the unread indicator.
            let mut indicator = None;
            for pref in general::preferences(which == 1) {
                if which == 3 && pref.target != general::Target::ReaderShortcut { continue; }
                let pair = (pref.key, pref.value.wire());
                if pref.key == "isUseBackgroundAsUnreadIndicator" {
                    indicator = Some(pair);
                    continue;
                }
                append(&[pair])?;
                if pref.key == "showUnifiedInbox" { append(&[indicator.take()?])?; }
            }
            if indicator.is_some() { return None; }
        }
        2 => append(FixedAccountSettings::STORAGE_VALUES)?,
        4 => append(ALIASES)?,
        5 => append(ROLES)?,
        // Source -> destination pairs. Do not populate unselected global
        // values just because an upgrade supplied a first-version default.
        6 | 7 => {
            for &key in OPTIONAL { append(&[(key, key)])?; }
            if which == 6 { append(&[("fontSizeMessageViewContent", "fontSizeMessageViewContentPercent")])?; }
        }
        10..=12 => {
            let scope = which - 10;
            for &(key, revisions) in catalog(scope)? {
                let action = if revisions.last()?.1 == Rule::Removed {
                    "retired"
                } else if scope == 0 {
                    "default"
                } else if scope == 1 && ROLES.iter().any(|r| r.0 == key) {
                    "role"
                } else {
                    "stored"
                };
                append(&[(key, action)])?;
            }
        }
        20 => append(&[
            ("96", "folderNotifyNewMailMode:notificationsEnabled"),
            ("98", "folderPushMode:pushEnabled"),
            ("99", "folderSyncMode:syncEnabled"),
            ("100", "folderDisplayMode:visible"),
            ("104", "avatarMonogram"),
        ])?,
        21 => append(&[
            ("trashFolderName", "INBOX"), ("draftsFolderName", "INBOX"),
            ("spamFolderName", "INBOX"), ("sentFolderName", "INBOX"),
        ])?,
        30 => append(&[
            ("24", ""), ("31", ""), ("58", ""), ("79", ""), ("89", ""), ("111", ""),
        ])?,
        31 => append(&[
            ("53", ""), ("54", ""), ("74", ""), ("80", "light"), ("81", ""),
            ("91", ""), ("106", "server"), ("107", ""), ("112", ""),
        ])?,
        34 => append(&[("92", ""), ("94", ""), ("95", "")])?,
        _ => return None,
    }
    Some(data)
}

// The low byte contains four two-bit FolderClass ordinals in historical
// inheritance order. The top flag denotes an exact ignored folder match.
// Absent/mistyped is NO_CLASS, which stops fallback, not INHERITED.
fn enabled(version: i32, mode: i32, row: i32) -> Option<bool> {
    if !(0..=511).contains(&row) || !(0..=4).contains(&mode) { return None; }
    let first = match version { 96 => 0, 98 => 1, 99 => 2, 100 => 3, _ => return None };
    if version == 96 && row & 256 != 0 { return Some(false); }
    let class = (first..4).map(|i| (row >> (2 * i)) & 3).find(|&n| n != 1).unwrap_or(0);
    Some(match mode {
        0 => false, 1 => true, 2 => class == 2, 3 => class == 2 || class == 3, _ => class != 3,
    })
}

/// Interleave ordinary upgrades with cross-section barriers. The final
/// pass is intentional, including equal endpoints and injected hooks above
/// the requested target. A barrier is invoked *before* that row's edits.
fn stages(target: i32, shape: &[i32]) -> Option<Vec<i32>> {
    let (&from, versions) = shape.split_first()?;
    let mut hooks = Vec::new();
    hooks.try_reserve_exact(versions.len()).ok()?;
    hooks.extend(versions.iter().copied().filter(|&v| v > from));
    hooks.sort_unstable();
    hooks.dedup();
    let words = hooks.len().checked_mul(6)?.checked_add(3)?;
    i32::try_from(words).ok()?;
    let mut out = Vec::new();
    out.try_reserve_exact(words).ok()?;
    let mut current = from;
    for version in hooks {
        let before = version.checked_sub(1)?;
        out.extend([current, before, 0, before, version, 1]);
        current = version;
    }
    out.extend([current, target, 0]);
    Some(out)
}

/// Local-only indexes, versions and flags. No names, UUIDs, account settings
/// or authorization material. Screen tables and schedules have independent
/// checked lengths, not bounded by the input word count.
pub fn project(op: i32, flags: i32, rows: &[i32]) -> Option<Vec<i32>> {
    if op == 4 { return super::xml::identity_order(rows); }
    if op == 1001 { return stages(flags, rows); }
    if op == 1000 && rows.is_empty() { return screen::table(flags); }
    let mut out = Vec::new();
    out.try_reserve_exact(rows.len().checked_add(2)?).ok()?;
    match op {
        96 | 98 | 99 | 100 => {
            for &row in rows { out.push(i32::from(enabled(op, flags, row)?)); }
        }
        104 => {
            // Existing customized monogram wins. Otherwise choose source
            // before platform UTF-16 take(2) and invariant uppercase.
            let source = if flags & 1 != 0 { 0 } else if flags & 2 != 0 { 1 }
                else if flags & 4 != 0 { 2 } else { 3 };
            out.push(source);
        }
        1 => {
            // First N rows are file order, remaining rows are requested IDs.
            // An ID is the first position of its exact UUID in the file, or
            // -1 for a missing request. Preserve duplicate file entries.
            let (&n, ids) = rows.split_first()?;
            let n = usize::try_from(n).ok()?;
            let file = ids.get(..n)?;
            let mut selected = Vec::new();
            selected.try_reserve_exact(n).ok()?;
            selected.resize(n, false);
            let mut missing = 0i32;
            for &request in ids.get(n..)? {
                if request == -1 { missing = missing.checked_add(1)?; }
                else { *selected.get_mut(usize::try_from(request).ok()?)? = true; }
            }
            // flags: global requested, global exists. A request without a
            // section warns; only the intersection authorizes import.
            out.push(match flags { 1 => -1, 3 => 1, 0 | 2 => 0, _ => return None });
            out.push(missing);
            for (i, &id) in file.iter().enumerate() {
                let slot = usize::try_from(id).ok()?;
                if slot > i || file.get(slot) != Some(&id) { return None; }
                if selected[slot] { out.push(i32::try_from(i).ok()?); }
            }
        }
        3 => {
            let keys = ["inTopGroup", "syncEnabled", "visible", "notificationsEnabled", "pushEnabled"];
            let mut defaults = 0;
            for (i, key) in keys.iter().enumerate() {
                let history = catalog(2)?.iter().find(|row| row.0 == *key)?.1;
                let Rule::Flag(on) = history.last()?.1 else { return None; };
                defaults |= i32::from(on) << i;
            }
            for (i, &bits) in rows.iter().enumerate() {
                if !(0..32).contains(&bits) { return None; }
                if bits != defaults { out.push(i32::try_from(i).ok()?); }
            }
        }
        _ => return None,
    }
    Some(out)
}

/// Post-publication status projection. No allocation or fallible JNI call
/// after commit. The host reports classifications and emptiness only.
pub fn prompts(incoming: i32, outgoing: i32, flags: i32) -> i32 {
    let oauth = incoming == 2 || outgoing == 2;
    let ask_in = incoming == 0 && flags & 1 != 0;
    let ask_out = outgoing == 0 && flags & 6 == 6;
    i32::from(oauth) | (i32::from(ask_in) << 1) | (i32::from(ask_out) << 2)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn combined_hooks_split_snapshots_before_editing_the_next_version() {
        assert_eq!(project(1001, 3, &[1,2]).unwrap().as_slice(), &[1,1,0, 1,2,1, 2,3,0]);
        assert_eq!(project(1001, 100, &[97,104,98,99,98,96]).unwrap().as_slice(), &[
            97,97,0, 97,98,1, 98,98,0, 98,99,1, 99,103,0, 103,104,1, 104,100,0,
        ]);
        assert_eq!(project(1001, 4, &[9,8,9]).unwrap().as_slice(), &[9,4,0]);
        assert_eq!(project(1001, 1, &[i32::MAX,i32::MIN]).unwrap().as_slice(), &[i32::MAX,1,0]);
        assert!(project(1001, 1, &[]).is_none());
    }

    #[test]
    fn every_registered_edit_has_an_implementation() {
        let mut versions = Vec::new();
        for group in [30, 31, 34] {
            for line in table(group).unwrap().lines() {
                let version: i32 = line.split_once('\t').unwrap().0.parse().unwrap();
                assert!(upgrade(version, |_, _, _, _| Some(0)).is_some());
                versions.push(version);
            }
        }
        assert_eq!(&versions[..], &[24,31,58,79,89,111, 53,54,74,80,81,91,106,107,112, 92,94,95]);
        assert!(upgrade(110, |_, _, _, _| panic!()).is_none());
    }

    #[test]
    fn edit_failures_are_terminal_and_do_not_reorder_writes() {
        use Access::*;
        let mut calls = Vec::new();
        assert!(upgrade(95, |op, key, token, _| {
            calls.push((op, key, token));
            (key != "authenticationType").then_some(1)
        }).is_none());
        assert_eq!(&calls[..], &[
            (EmptyText, "username", ""),
            (SetText, "authenticationType", "NONE"),
        ]);
        let mut led = Vec::new();
        upgrade(80, |op, _, _, _| { led.push(op); Some(MISSING) }).unwrap();
        assert_eq!(&led[..], &[LightFlag, LightColor, Int]);
    }

    #[test]
    fn modes_ignore_only_the_notification_exclusions_and_inherit_one_way() {
        for version in [96,98,99,100] {
            for mode in 0..=4 {
                for bits in 0..512 {
                    let mut class = 0;
                    for (at, shift) in [(100, 6), (99, 4), (98, 2), (96, 0)] {
                        if version <= at && ((bits >> shift) & 3) != 1 { class = (bits >> shift) & 3; }
                    }
                    let visible = [false, true, class == 2, class >= 2, class != 3][mode as usize];
                    assert_eq!(enabled(version, mode, bits), Some(visible && !(version == 96 && bits >= 256)));
                }
            }
        }
        assert_eq!(project(3, 0, &[4, 0, 31, 4]).unwrap().as_slice(), &[1, 2]);
    }

    #[test]
    fn selection_preserves_file_order_and_repeated_missing_warnings() {
        let ids = [4, 0, 1, 0, 3, 3, -1, 0, 0, -1];
        assert_eq!(project(1, 1, &ids).unwrap().as_slice(), &[-1, 2, 0, 2, 3]);
        assert_eq!(project(1, 3, &[0]).unwrap().as_slice(), &[1, 0]);
        assert!(project(1, 0, &[1, 1]).is_none());
        assert!(project(1, 0, &[1, 0, -2]).is_none());
        for incoming in 0..=2 {
            for outgoing in 0..=2 {
                for mask in 0..8 {
                    let result = prompts(incoming, outgoing, mask);
                    assert_eq!(result & 1 != 0, incoming == 2 || outgoing == 2);
                    assert_eq!(result & 2 != 0, incoming == 0 && mask % 2 == 1);
                    assert_eq!(result & 4 != 0, outgoing == 0 && mask >= 6);
                }
            }
        }
    }

    #[test]
    fn retired_keys_stay_in_the_filter_but_never_export() {
        let release = table(0).unwrap();
        let debug = table(1).unwrap();
        assert!(release.starts_with(&debug));
        assert_eq!(release.lines().count(), 30);
        assert!(debug.starts_with("language\t\nfixedMessageViewTheme\ttrue\n"));
        assert!(debug.ends_with("enableSensitiveLogging\tfalse\n"));
        assert!(debug.contains("showUnifiedInbox\ttrue\nisUseBackgroundAsUnreadIndicator\ttrue\n"));
        assert_eq!(table(3).unwrap().lines().count(), 5);
        assert_eq!(table(2).unwrap().lines().count(), 16);
        assert!(table(11).unwrap().contains("autoExpandFolderName\trole\n"));
        assert!(table(12).unwrap().contains("integrate\tretired\n"));
        assert!(table(6).unwrap().contains("fontSizeMessageViewContent\tfontSizeMessageViewContentPercent\n"));
        assert!(!table(7).unwrap().contains("fontSizeMessageViewContent"));
    }
}
