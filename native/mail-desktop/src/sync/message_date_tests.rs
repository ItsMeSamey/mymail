use super::{header_date_ms, internal_date_ms};

#[test]
fn original_date_converts_offsets_folding_weekdays_and_obsolete_years() {
    for (raw, ms) in [
        (
            &b"Subject: example\r\ndAtE: Fri, 21 Nov 1997 09:55:06 -0600 (CST)\r\n\r\n"[..],
            880127706000,
        ),
        (
            b"Date: (nested (x\\))) Tue, 29 FEB\r\n 2000 23:59:59 +0545\r\n\r\n",
            951848099000,
        ),
        (b"Date: 29 Feb 68 23:59 GMT\n\n", -57974460000),
        (b"Date: Wed, 31 Dec 1969 19:00 EST\n\n", 0),
        (b"Date: 1 Jan 1970 00:00 -0000\n\n", 0),
    ] {
        assert_eq!(header_date_ms(raw), Some(ms));
    }
}

#[test]
fn invalid_or_ambiguous_original_dates_leave_no_timestamp() {
    for value in [
        "29 Feb 1900 00:00 +0000",
        "00 Dec 2024 00:00 +0000",
        "32 May 2020 00:00 +0000",
        "1 Jan 1970 00:00 +0161",
        "1 Jan 1970 24:00 +0000",
        "1 Jan 1970 11:00:60 +0000",
        "1 Jan 1970 00:00 NOTAZONE",
        "Fri, 1 Jan 1970 00:00 GMT",
        "1 Jan 1970 00:00 GMT (unclosed",
        "1 Jan 1970\r00:00 GMT",
        "1 Jan 1970\x0c00:00 GMT",
    ] {
        assert_eq!(
            header_date_ms(format!("Date: {value}\r\n\r\n").as_bytes()),
            None,
            "{value}"
        );
    }
    for raw in [
        &b"Date: 1 Jan 1970 00:00 GMT\r\nDate: invalid\r\n\r\n"[..],
        b"Date: 1 Jan 1970 00:00 GMT\r\n",
        b"Subject: nested\n\nDate: 1 Jan 1970 00:00 GMT\n\n",
    ] {
        assert_eq!(header_date_ms(raw), None);
    }
    let huge = format!("X: {}\nDate: 1 Jan 1970 00:00 GMT\n\n", "a".repeat(65536));
    assert_eq!(header_date_ms(huge.as_bytes()), None);
    let huge = format!("Date: 1 Jan 1970 00:00 GMT ({})\n\n", "a".repeat(513));
    assert_eq!(header_date_ms(huge.as_bytes()), None);
}

#[test]
fn server_internaldate_requires_an_unambiguous_calendar_and_numeric_zone() {
    for (s, ms) in [
        (&b" 1-Jan-1970 00:59:59 +0100"[..], -1000),
        (b"29-Feb-2000 23:59:59 +0545", 951848099000),
        (b"31-Dec-1969 16:00:00 -0800", 0),
    ] {
        assert_eq!(internal_date_ms(s), Some(ms));
    }
    for s in [
        &b" 0-Jan-1970 00:00:00 +0000"[..],
        b"29-Feb-1900 00:00:00 +0000",
        b" 1-Jan-1970 00:00:00 +0260",
        b"00-MMM-0000 00:00:00 -0000",
        b" 1-Jan-1970 00:00:00 GMT",
        b"11-Jan-1970 00:00:00 +0000 trailing",
    ] {
        assert_eq!(internal_date_ms(s), None);
    }
}
