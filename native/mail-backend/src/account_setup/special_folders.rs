//! Special-folder wizard policy. Android owns the offered objects, the current
//! server-operation token, the durable effect queue and the localized controls.
const MANUAL: i32 = 1;
const SUCCESS: i32 = 2;
const LOADING: i32 = 4;
const ERROR: i32 = 8;
const OPTIONAL: i32 = 16;

pub fn transition(event: i32, flags: i32) -> i32 {
    match event {
        0 if flags & OPTIONAL != 0 => SUCCESS | LOADING | (flags & ERROR) | OPTIONAL,
        0 => MANUAL | (flags & ERROR),
        1 => (flags & (MANUAL | LOADING | ERROR | OPTIONAL) == (MANUAL | OPTIONAL)) as i32,
        2 => (flags | LOADING) & !ERROR,
        3 => (flags | ERROR) & !(LOADING | SUCCESS),
        4 => flags & !LOADING,
        5 => {
            let status = if flags & ERROR != 0 { 1 } else if flags & LOADING != 0 { 2 }
                else if flags & SUCCESS != 0 { 3 } else { 0 };
            let form = if status == 0 { 4 } else { 0 };
            let next = if flags & (MANUAL | LOADING) == MANUAL { 8 } else { 0 };
            status | form | next
        }
        _ => 0,
    }
}
