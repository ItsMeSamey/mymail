//! Configuration editor and preview effects. Email addresses, Bcc, signature,
//! account revisions, native views and scheduling never enter this policy.
pub const NAME: usize = 0;
pub const ADDRESS: usize = 1;
pub const BCC: usize = 2;
pub const ENABLED: usize = 3;
pub const POSITION: usize = 4;
pub const SIGNATURE: usize = 5;
pub const SAVE: usize = 6;
pub const BACK: usize = 7;
pub const FORMAT: usize = 8;
pub const APPEARANCE: usize = 9;

const DROP_BLANK: i32 = 1;
const VALIDATE_ADDRESS: i32 = 2;
const REFRESH_PREVIEW: i32 = 4;
const SAVE_ACCOUNT: i32 = 8;
const EXIT: i32 = 16;
const BEFORE_QUOTE: i32 = 32;

pub const EDIT_SIZE: usize = (APPEARANCE + 1) * 2;
pub const PREVIEW_SIZE: usize = 16;
pub const REBIND_SIZE: usize = 4;

fn edit(event: usize, fact: bool) -> i32 {
    match event {
        NAME | ENABLED | FORMAT => 0,
        ADDRESS => VALIDATE_ADDRESS,
        BCC if fact => DROP_BLANK,
        POSITION if fact => BEFORE_QUOTE,
        SIGNATURE | APPEARANCE => REFRESH_PREVIEW,
        SAVE if fact => SAVE_ACCOUNT,
        BACK => EXIT,
        _ => 0,
    }
}

const VISIBLE: i32 = 1;
const ACTIVE: i32 = 2;
const RETIRE: i32 = 4;
const CONFIGURE: i32 = 1;
const SCHEDULE: i32 = 2;

fn preview(enabled: bool, html: bool, configured: bool, requested: bool) -> i32 {
    if html && configured {
        VISIBLE | if enabled { ACTIVE } else if requested { RETIRE } else { 0 }
    } else if requested { RETIRE } else { 0 }
}

fn rebind(html_matches: bool, config_matches: bool) -> i32 {
    (if config_matches { 0 } else { CONFIGURE }) | (if html_matches && config_matches { 0 } else { SCHEDULE })
}

/// All decisions fit in one immutable descriptor loaded once. Text editing,
/// preview equality and setting persistence don't incur new JNI crossings.
pub fn tables() -> [i32; EDIT_SIZE + PREVIEW_SIZE + REBIND_SIZE] {
    core::array::from_fn(|index| {
        if index < EDIT_SIZE { edit(index >> 1, index & 1 != 0) }
        else if index < EDIT_SIZE + PREVIEW_SIZE {
            let bits = index - EDIT_SIZE;
            preview(bits & 1 != 0, bits & 2 != 0, bits & 4 != 0, bits & 8 != 0)
        } else {
            let bits = index - EDIT_SIZE - PREVIEW_SIZE;
            rebind(bits & 1 != 0, bits & 2 != 0)
        }
    })
}

#[test]
fn writes_only_follow_an_explicit_valid_save_and_blank_bcc_normalizes_only_on_edit() {
    let plan = tables();
    for event in 0..=APPEARANCE {
        for fact in [false, true] {
            let effects = plan[event * 2 + usize::from(fact)];
            assert_eq!(effects & SAVE_ACCOUNT != 0, event == SAVE && fact);
            assert_eq!(effects & DROP_BLANK != 0, event == BCC && fact);
            assert_eq!(effects & BEFORE_QUOTE != 0, event == POSITION && fact);
            assert_eq!(effects & REFRESH_PREVIEW != 0, event == SIGNATURE || event == APPEARANCE);
            assert_eq!(effects & EXIT != 0, event == BACK);
        }
    }
}

#[test]
fn hidden_preview_retires_only_a_requested_body_and_unchanged_binds_keep_the_deadline() {
    assert_eq!(tables()[EDIT_SIZE..EDIT_SIZE + PREVIEW_SIZE],
        [0, 0, 0, 0, 0, 0, VISIBLE, VISIBLE | ACTIVE,
         RETIRE, RETIRE, RETIRE, RETIRE, RETIRE, RETIRE, VISIBLE | RETIRE, VISIBLE | ACTIVE]);
    assert_eq!(tables()[EDIT_SIZE + PREVIEW_SIZE..],
        [CONFIGURE | SCHEDULE, CONFIGURE | SCHEDULE, SCHEDULE, 0]);
}
