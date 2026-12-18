//! Android's domain-message projection contract. No message headers, account
//! identities, attachment contents, or IDs cross the ABI to fetch this plan.
use crate::pending_commands::Flag;

const HEADERS: &str = "subject\nfrom\nsender\nreply-to\ndate\nmessage-id\nin-reply-to\nreferences\nmime-version\ncontent-type\ncontent-transfer-encoding\ncontent-disposition\ncontent-id\nto\ncc\nbcc";

pub fn units() -> impl Iterator<Item = u16> {
    use Flag::*;
    [
        // Two source bits, then download ordinal for the four combinations.
        XDownloadedFull as u16, XDownloadedPartial as u16, 0, 2, 1, 2,
        // Standard domain flags first in UI order, then opaque named flags.
        Seen as u16, Flagged as u16, Answered as u16, Forwarded as u16, Draft as u16, Deleted as u16,
        XDestroyed as u16, XSendFailed as u16, XSendInProgress as u16, XRemoteCopyStarted as u16,
        XMigratedFromV50 as u16, XDraftOpenpgpInline as u16, XSubjectDecrypted as u16,
        140, // Preview limit in UTF-16 host units.
    ].into_iter().chain(HEADERS.encode_utf16())
}

pub fn nonnegative_size(raw: &[u16]) -> i64 {
    super::attachment_info::android_header_size(raw).filter(|&value| value >= 0).unwrap_or(0)
}

#[cfg(test)]
mod tests {
    use super::*;
    use alloc::{string::String, vec::Vec};

    #[test]
    fn selected_domain_flags_exclude_transport_and_download_only_flags() {
        let wire = units().collect::<Vec<_>>();
        assert_eq!(&wire[..20], &[10, 11, 0, 2, 1, 2, 1, 3, 2, 6, 4, 0, 7, 8, 9, 12, 13, 14, 15, 140]);
        let header = String::from_utf16(&wire[20..]).unwrap();
        assert_eq!(header.split('\n').count(), 16);
        assert!(header.split('\n').any(|key| key == "content-transfer-encoding"));
        assert!(!header.contains("x-original-to"));
    }

    #[test]
    fn fallback_sizes_keep_wide_decimal_and_discard_negative_or_overflow() {
        for (text, expected) in [("١٢", 12), ("+3", 3), ("-1", 0), (" 2", 0),
            ("9223372036854775807", i64::MAX), ("9223372036854775808", 0)] {
            assert_eq!(nonnegative_size(&text.encode_utf16().collect::<Vec<_>>()), expected);
        }
    }
}
