//! Android control bindings for the live preference owners. The integer
//! zoom slider is not a string-size field. Values are platform Ints,
//! not the restricted interactive picker choices: imports may have other sizes.
use super::{display::AppTheme, fonts, interaction::Confirmation, network, routes};
use alloc::string::String;
use core::fmt::Write;

// Order is the Control ABI. The first nine are boolean controls.
const FIELDS: &[&str] = &[
    "messagelist_show_correspondent_names", "messagelist_sender_above_subject",
    "messagelist_show_contact_name", "messagelist_show_contact_picture",
    "threaded_view", "messageview_autofit_width", "privacy_incognito_keyboard",
    "debug_logging", "sync_debug_logging", "theme", network::REMOTE_IMAGE_KEY,
    "messagelist_preview_lines", "message_list_date_time_format", "confirm_actions",
    "swipe_action_right", "swipe_action_left", "post_remove_navigation",
    "post_mark_as_unread_navigation",
];

/// Static, ASCII-only, generated once by the platform. No user setting is
/// sent back to the schema owner. Groups are newline-separated TSV rows.
pub fn schema() -> Option<String> {
    let mut out = String::new();
    out.try_reserve_exact(3072).ok()?;
    for (slot, key) in FIELDS.iter().enumerate() {
        writeln!(out, "field\t{key}\t{}", slot < 9).ok()?;
    }
    for theme in [AppTheme::Light, AppTheme::Dark, AppTheme::FollowSystem] {
        writeln!(out, "theme\t{}", theme.wire().to_ascii_lowercase()).ok()?;
    }
    for item in Confirmation::ALL { writeln!(out, "confirm\t{}", item.ui_value()).ok()?; }
    for &font in fonts::FontSlot::ALL {
        // Original load/save order: zoom is immediately before compose input.
        if font == fonts::FontSlot::MessageComposeInput {
            writeln!(out, "font\t{}\t{}\t{}\tfalse\ttrue", fonts::ZOOM_KEY,
                fonts::ZOOM_STORAGE_KEY, fonts::ZOOM_DEFAULT).ok()?;
        }
        writeln!(out, "font\t{}\t{}\t{}\t{}\tfalse", font.key(), font.storage_key(),
            font.default_size(), font.affects_message_list()).ok()?;
    }
    for key in network::StorageLimitKey::ALL {
        writeln!(out, "limit\t{}\t{}\t{}", key.key(), key.default_mib(), key.is_mail_cache_target()).ok()?;
    }
    for mib in network::STORAGE_CHOICES_MIB { writeln!(out, "size\t{mib}").ok()?; }
    for mib in network::REMOTE_IMAGE_CHOICES_MIB { writeln!(out, "image\t{mib}").ok()?; }
    for section in routes::Section::ALL { writeln!(out, "section\t{}", section.key()).ok()?; }
    for key in routes::DEBUG_KEYS { writeln!(out, "debug\t{key}").ok()?; }
    for (alias, section) in routes::ALIASES { writeln!(out, "alias\t{alias}\t{}", section.key()).ok()?; }
    for (root, key, section) in routes::MOVED_TARGETS {
        writeln!(out, "moved\t{root}\t{key}\t{}", section.key()).ok()?;
    }
    writeln!(out, "connected\t{}", routes::CONNECTED_APPS).ok()?;
    write!(out, "compose-chip\t{}\t{}", fonts::COMPOSER_CHIP_FIRST, fonts::COMPOSER_CHIP_DEFAULT).ok()?;
    for size in fonts::COMPOSER_CHIP_SIZES { write!(out, "\t{size}").ok()?; }
    out.push('\n');
    Some(out)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn control_groups_are_static_and_the_slider_is_not_a_size_picker() {
        let text = schema().unwrap();
        assert!(text.is_ascii());
        let count = |tag: &str| text.lines().filter(|s| s.starts_with(tag)).count();
        assert_eq!((count("field\t"), count("theme\t"), count("confirm\t")), (18, 3, 6));
        assert_eq!((count("limit\t"), count("image\t"), count("size\t")), (8, 5, 8));
        let zoom = text.lines().filter(|s| s.starts_with("font\t")).nth(9).unwrap();
        assert_eq!(zoom, "font\tmessage_view_content_font_slider\tfontSizeMessageViewContentPercent\t100\tfalse\ttrue");
        assert_eq!(count("font\t"), 11);
        assert_eq!((count("section\t"), count("debug\t")), (5, 5));
        assert_eq!((count("alias\t"), count("moved\t")), (3, 1));
        assert!(text.lines().any(|line| line == "moved\tdisplay_preferences\tmessageview_autofit_width\tinteraction_preferences"));
        assert_eq!(count("compose-chip\t"), 1);
        assert!(text.ends_with("compose-chip\t10\t-1\t10\t-1\t12\t-1\t14\t-1\t15\t-1\t16\t-1\t18\t-1\t20\n"));
    }
}
