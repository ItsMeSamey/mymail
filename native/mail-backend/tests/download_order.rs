// Link the library that exports the existing C ABI.
extern crate mail_backend as _;

unsafe extern "C" {
    fn mail_download_order_imap_v1(rows: *mut u64, count: usize);
}

#[test]
fn imap_download_order_uses_unsigned_uids_and_original_positions() {
    let uids = [2, 10, u32::MAX, 10, 1u32 << 31, u32::MAX, 1];
    let word = |position: usize| (u64::from(uids[position]) << 32) | position as u64;
    let mut rows: Vec<_> = (0..uids.len()).map(word).collect();

    // The function borrows exactly these writable words for the call.
    unsafe { mail_download_order_imap_v1(rows.as_mut_ptr(), rows.len()) };
    assert_eq!(rows, [2, 5, 4, 1, 3, 0, 6].map(word));
}
