//! Identity editor navigation, validation presentation and commit authority.
//! Actual text, Parcelable state, latest account/identity equality and writes
//! stay in the platform adapter.
const TITLE_CREATE: i32 = 1;
const RESTORED: i32 = 2;
const ARGUMENT: i32 = 4;

const SAVE_ENABLED: i32 = 1;
const PRIMARY_REQUIRED: i32 = 2;
const PRIMARY_INVALID: i32 = 4;
const REPLY_INVALID: i32 = 8;

const SHOW_SIGNATURE: i32 = 1;
const SHOW_PREVIEW: i32 = 2;
const LOAD_SIGNATURE: i32 = 4;
const KEEP_SIGNATURE: i32 = 8;

const APPEND: i32 = 1;
const REPLACE: i32 = 2;
const FINISH: i32 = 1;

pub const START: usize = 0;
pub const VALIDATE: usize = 4;
pub const SIGNATURE: usize = 68;
pub const WRITE: usize = 76;
pub const SETTLE: usize = 80;
pub const COUNT: usize = 84;

fn entry(create: bool, restored: bool) -> i32 {
    (if create { TITLE_CREATE } else { 0 })
        | if restored { RESTORED } else if !create { ARGUMENT } else { 0 }
}

fn validate(email: bool, reply_to: bool, email_focus: bool, reply_focus: bool, touched: bool, email_blank: bool) -> i32 {
    let email_notice = if email || email_focus || !touched && email_blank { 0 }
        else if email_blank { PRIMARY_REQUIRED } else { PRIMARY_INVALID };
    email_notice
        | (if !reply_to && !reply_focus { REPLY_INVALID } else { 0 })
        | (if email && reply_to { SAVE_ENABLED } else { 0 })
}

fn signature(enabled: bool, html: bool, loaded: bool) -> i32 {
    (if enabled { SHOW_SIGNATURE } else { 0 })
        | (if enabled && html { SHOW_PREVIEW } else { 0 })
        | (if enabled && !loaded { LOAD_SIGNATURE } else { 0 })
        | (if !loaded { KEEP_SIGNATURE } else { 0 })
}

fn write(create: bool, same_latest: bool) -> i32 {
    if create { APPEND } else if same_latest { REPLACE } else { 0 }
}

pub fn table() -> [i32; COUNT] {
    core::array::from_fn(|i| {
        let bits = |offset| i - offset;
        if i < VALIDATE {
            entry(i & 1 != 0, i & 2 != 0)
        } else if i < SIGNATURE {
            let v = bits(VALIDATE);
            validate(v & 1 != 0, v & 2 != 0, v & 4 != 0, v & 8 != 0, v & 16 != 0, v & 32 != 0)
        } else if i < WRITE {
            let v = bits(SIGNATURE);
            signature(v & 1 != 0, v & 2 != 0, v & 4 != 0)
        } else if i < SETTLE {
            let v = bits(WRITE);
            write(v & 1 != 0, v & 2 != 0)
        } else if bits(SETTLE) != 0 { FINISH }
        else { 0 }
    })
}

#[test]
fn starting_and_saving_are_distinct_choices() {
    let t = table();
    assert_eq!(&t[START..VALIDATE], &[ARGUMENT, TITLE_CREATE, RESTORED, TITLE_CREATE | RESTORED]);
    assert_eq!(&t[WRITE..SETTLE], &[0, APPEND, REPLACE, APPEND]);
    assert_eq!(&t[SETTLE..], &[0, FINISH, FINISH, FINISH]);
}

#[test]
fn error_visibility_never_grants_write_and_disabled_signature_preserves_original() {
    let t = table();
    for v in 0..64 {
        let flags = t[VALIDATE + v];
        assert_eq!(flags & SAVE_ENABLED != 0, v & 3 == 3);
        assert_eq!(flags & PRIMARY_REQUIRED != 0, v & (1 | 4) == 0 && v & (16 | 32) == (16 | 32));
        assert_eq!(flags & PRIMARY_INVALID != 0, v & (1 | 4 | 32) == 0);
        assert_eq!(flags & REPLY_INVALID != 0, v & (2 | 8) == 0);
    }
    assert_eq!(&t[SIGNATURE..WRITE], &[
        KEEP_SIGNATURE, KEEP_SIGNATURE | SHOW_SIGNATURE | LOAD_SIGNATURE,
        KEEP_SIGNATURE, KEEP_SIGNATURE | SHOW_SIGNATURE | SHOW_PREVIEW | LOAD_SIGNATURE,
        0, SHOW_SIGNATURE, 0, SHOW_SIGNATURE | SHOW_PREVIEW,
    ]);
}
