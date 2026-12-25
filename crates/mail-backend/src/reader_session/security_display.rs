//! Presentation of existing Android OpenPGP results. No key material, sender,
//! provider handle or pending intent is passed to this classifier.

#[repr(i32)]
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub enum Status {
    Loading = 0,
    Cancelled = 1,
    Disabled = 2,
    UnencryptedSignError = 3,
    IncompleteSigned = 4,
    UnencryptedSignVerified = 5,
    UnencryptedSignUnverified = 6,
    UnencryptedSignUnknown = 7,
    UnencryptedSignMismatch = 8,
    UnencryptedSignExpired = 9,
    UnencryptedSignRevoked = 10,
    UnencryptedSignInsecure = 11,
    EncryptedSignVerified = 12,
    EncryptedSignUnverified = 13,
    EncryptedSignUnknown = 14,
    EncryptedSignMismatch = 15,
    EncryptedSignExpired = 16,
    EncryptedSignRevoked = 17,
    EncryptedSignInsecure = 18,
    EncryptedSignError = 19,
    EncryptedInsecure = 20,
    EncryptedUnsigned = 21,
    EncryptedError = 22,
    IncompleteEncrypted = 23,
    EncryptedNoProvider = 24,
    UnsupportedEncrypted = 25,
    UnsupportedSigned = 26,
}
use Status::*;

// Stable error tags are assigned at the annotation boundary, independent of
// enum ordinals. The decryption/signature numbers are the OpenIntents API.
pub fn status(error: i32, encryption: i32, signature: i32, sender: i32) -> Result<Status, i32> {
    match error {
        0 => {}
        1 => return Ok(Cancelled),
        2 => return Ok(UnencryptedSignError),
        3 => return Ok(EncryptedError),
        4 => return Ok(IncompleteSigned),
        5 => return Ok(IncompleteEncrypted),
        6 => return Ok(UnsupportedSigned),
        7 => return Ok(UnsupportedEncrypted),
        8 => return Ok(EncryptedNoProvider),
        _ => return Err(-1),
    }
    let encrypted = match encryption {
        -1 => false,
        0 => return Ok(EncryptedInsecure),
        1 => true,
        _ => return Err(-1),
    };
    let pick = |plain, locked| if encrypted { locked } else { plain };
    Ok(match signature {
        -1 => pick(Disabled, EncryptedUnsigned),
        0 => pick(UnencryptedSignError, EncryptedSignError),
        1 | 3 => match sender {
            // A valid key alone does not verify this sender.
            1 => pick(UnencryptedSignVerified, EncryptedSignVerified),
            0 | 2 => pick(UnencryptedSignUnverified, EncryptedSignUnverified),
            3 => pick(UnencryptedSignMismatch, EncryptedSignMismatch),
            _ => return Err(-2),
        },
        2 => pick(UnencryptedSignUnknown, EncryptedSignUnknown),
        4 => pick(UnencryptedSignRevoked, EncryptedSignRevoked),
        5 => pick(UnencryptedSignExpired, EncryptedSignExpired),
        6 => pick(UnencryptedSignInsecure, EncryptedSignInsecure),
        _ => return Err(-2),
    })
}

// One immutable UI catalog per class loader. Low three bits select the panel,
// then an exclusive existing-key or unknown-key action and the enabled bit.
// PendingIntent existence and delivery remain exclusively Android-owned.
pub fn catalog() -> [i8; 27] {
    const MESSAGE: i8 = 1;
    const ENABLED: i8 = 32;
    let mut rows = [ENABLED | MESSAGE; 27];
    rows[Disabled as usize] = 0;
    rows[Loading as usize] = 2;
    rows[Cancelled as usize] = ENABLED | 3;
    rows[IncompleteEncrypted as usize] = ENABLED | 4;
    rows[EncryptedError as usize] = ENABLED | 5;
    rows[UnsupportedEncrypted as usize] = ENABLED | 5;
    rows[EncryptedNoProvider as usize] = ENABLED | 6;
    for key in [
        EncryptedSignVerified, EncryptedSignUnverified, EncryptedSignMismatch, EncryptedSignExpired,
        EncryptedSignRevoked, EncryptedSignInsecure, UnencryptedSignVerified, UnencryptedSignUnverified,
        UnencryptedSignMismatch, UnencryptedSignExpired, UnencryptedSignRevoked, UnencryptedSignInsecure,
    ] {
        rows[key as usize] |= 8;
    }
    for missing in [EncryptedSignUnknown, UnencryptedSignUnknown] {
        rows[missing as usize] |= 16;
    }
    rows
}

/// Configuration is a one-shot resume ticket. The owner publishes the returned
/// high bit before dispatch so a synchronous callback cannot reissue the ticket.
pub fn interaction(pending: bool, event: i32, success: bool) -> i32 {
    let keep = if pending { 0x100 } else { 0 };
    match event {
        0 => pending as i32,        // resume
        1 => 0x100 | 3,             // open settings
        2 => keep | success as i32, // key search
        3 => keep | 2,              // warning details: always redisplay
        _ => -1,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn annotation_errors_ignore_provider_values() {
        for (error, expected) in [
            Cancelled, UnencryptedSignError, EncryptedError, IncompleteSigned,
            IncompleteEncrypted, UnsupportedSigned, UnsupportedEncrypted, EncryptedNoProvider,
        ].into_iter().enumerate() {
            assert_eq!(status(error as i32 + 1, 1, 1, 1), Ok(expected));
        }
        assert_eq!(status(9, 1, 1, 1), Err(-1));
    }

    #[test]
    fn envelope_precedes_signature_and_sender() {
        for (sig, plain, encrypted) in [
            (-1, Disabled, EncryptedUnsigned),
            (0, UnencryptedSignError, EncryptedSignError),
            (2, UnencryptedSignUnknown, EncryptedSignUnknown),
            (4, UnencryptedSignRevoked, EncryptedSignRevoked),
            (5, UnencryptedSignExpired, EncryptedSignExpired),
            (6, UnencryptedSignInsecure, EncryptedSignInsecure),
        ] {
            assert_eq!(status(0, -1, sig, 99), Ok(plain));
            assert_eq!(status(0, 1, sig, 99), Ok(encrypted));
        }
        for sig in [1, 3] {
            for (sender, plain, encrypted) in [
                (0, UnencryptedSignUnverified, EncryptedSignUnverified),
                (1, UnencryptedSignVerified, EncryptedSignVerified),
                (2, UnencryptedSignUnverified, EncryptedSignUnverified),
                (3, UnencryptedSignMismatch, EncryptedSignMismatch),
            ] {
                assert_eq!(status(0, -1, sig, sender), Ok(plain));
                assert_eq!(status(0, 1, sig, sender), Ok(encrypted));
            }
            assert_eq!(status(0, 1, sig, -1), Err(-2));
        }
        assert_eq!(status(0, 0, 99, 1), Ok(EncryptedInsecure));
        assert_eq!(status(0, 42, 1, 1), Err(-1));
        assert_eq!(status(0, 1, 99, 1), Err(-2));
    }

    #[test]
    fn panel_and_key_catalog_matches_reader_order() {
        assert_eq!(catalog(), [
            2, 35, 0, 33, 33, 41, 41, 49, 41, 41, 41, 41, 41, 41, 49, 41, 41, 41,
            41, 33, 33, 33, 37, 36, 38, 37, 33,
        ]);
    }

    #[test]
    fn configuration_ticket_is_consumed_only_by_resume() {
        for pending in [false, true] {
            let ticket = if pending { 256 } else { 0 };
            assert_eq!(interaction(pending, 1, false), 259);
            assert_eq!(interaction(pending, 2, false), ticket);
            assert_eq!(interaction(pending, 2, true), ticket | 1);
            for success in [false, true] {
                assert_eq!(interaction(pending, 3, success), ticket | 2);
                assert_eq!(interaction(pending, 0, success), pending as i32);
                assert_eq!(interaction(pending, 4, success), -1);
            }
        }
    }
}
