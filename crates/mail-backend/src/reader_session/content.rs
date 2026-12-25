//! Reader body context menu. No addresses, image bytes, or URI grants enter
//! this planner. Each four-bit slot preserves the platform's existing item ID.
#[repr(u32)]
#[derive(Clone, Copy)]
enum Action {
    None, Open, Share, CopyLink, CopyText, ViewImage, Download, CopyImage,
    ViewPart, SavePart, Dial, AddPhone, CopyPhone, Send, AddEmail, CopyEmail,
}

fn pack(heading: u32, items: [Action; 7]) -> u32 {
    items.into_iter().rev().fold(heading, |bits, item| (bits << 4) | item as u32)
}

pub fn menu(link: Option<&str>, text: bool, image: Option<&str>, resolved: bool) -> u32 {
    use Action::*;
    let mut items = [Action::None; 7];
    let mut heading = 0;
    if let Some(scheme) = image {
        if scheme.eq_ignore_ascii_case("cid") {
            // Never expose a failed inline lookup as an external URI.
            if resolved {
                heading = 4;
                items[4] = ViewPart;
                items[5] = SavePart;
            }
        } else {
            heading = if scheme.eq_ignore_ascii_case("data") { 4 } else { 5 };
            items[4] = ViewImage;
            if scheme.eq_ignore_ascii_case("http") || scheme.eq_ignore_ascii_case("https") {
                items[5] = Download;
            }
            items[6] = CopyImage;
        }
    }
    if let Some(scheme) = link {
        // Linked images have a single link heading and retain independent
        // image commands, even when the content-ID lookup was unavailable.
        if image.is_none() && scheme.eq_ignore_ascii_case("tel") {
            heading = 2;
            items[..3].copy_from_slice(&[Dial, AddPhone, CopyPhone]);
        } else if image.is_none() && scheme.eq_ignore_ascii_case("mailto") {
            heading = 3;
            items[..3].copy_from_slice(&[Send, AddEmail, CopyEmail]);
        } else {
            heading = 1;
            if !scheme.eq_ignore_ascii_case("file") { items[0] = Open; }
            items[1] = Share;
            items[2] = CopyLink;
            if image.is_none() && text { items[3] = CopyText; }
        }
    }
    pack(heading, items)
}

#[cfg(test)]
#[test]
fn linked_images_keep_one_heading_and_never_promote_unresolved_parts() {
    assert_eq!(menu(None, true, None, false), 0);
    assert_eq!(menu(None, false, Some("CID"), false), 0);
    assert_eq!(menu(None, false, Some("cid"), true), 0x4098_0000);
    assert_eq!(menu(Some("https"), true, Some("CID"), false), 0x1000_0321);
    assert_eq!(menu(Some("https"), true, Some("DATA"), false), 0x1705_0321);
    assert_eq!(menu(None, false, Some("Https"), false), 0x5765_0000);
    assert_eq!(menu(Some("FILE"), true, None, false), 0x1000_4320);
    assert_eq!(menu(Some("tel"), true, None, false), 0x2000_0cba);
    assert_eq!(menu(Some("MAILTO"), true, None, false), 0x3000_0fed);
}
