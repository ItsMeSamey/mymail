//! One immutable lookup owner per recipient field. The host keeps exact
//! loader, token and address identities. The low bits describe the only
//! next admissible effect; zero retires the owner.
const FILTER: i32 = 1;
const ALTERNATES: i32 = 2;
const SUGGEST: i32 = 3;
const POST: i32 = 4;
const SHOW: i32 = 5;
const APPLY: i32 = 6;

pub fn step(state: i32, event: i32, field: i32, units: i32, current: bool) -> i32 {
    if !current || !(0..4).contains(&field) { return 0; }
    // One Activity LoaderManager also owns source/decode (1,2) and
    // attachment tasks (64+). Neither other fields nor these jobs alias.
    let filter = (8 + field * 2) << 3;
    let alternates = filter + 8;
    match (state, event) {
        (0, 0) if units >= 2 => filter | FILTER,
        (0, 1) => alternates | ALTERNATES,
        (_, 2) if state == (filter | FILTER) => filter | SUGGEST,
        (_, 2) if state == (alternates | ALTERNATES) => alternates | POST,
        (_, 3) if state == (alternates | POST) => alternates | SHOW,
        (_, 4) if state == (alternates | SHOW) => alternates | APPLY,
        (_, 5) if state == (alternates | SHOW) => state, // copy is repeatable
        _ => 0,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn unrelated_loads_and_old_tokens_cannot_deliver() {
        let mut slots = 0u64;
        for field in 0..4 {
            assert_eq!(step(0, 0, field, 1, true), 0);
            for event in 0..=1 {
                let load = step(0, event, field, 2, true);
                let id = load >> 3;
                assert!((3..64).contains(&id) && slots & (1 << id) == 0);
                slots |= 1 << id;
                assert_eq!(step(load, 2, (field + 1) % 4, 0, true), 0);
                let result = step(load, 2, field, 0, true);
                if event == 0 { assert_eq!(result & 7, SUGGEST); continue; }
                assert_eq!(step(result, 3, field, 0, false), 0);
                let visible = step(result, 3, field, 0, true);
                assert_eq!(step(visible, 5, field, 0, true), visible);
                let command = step(visible, 4, field, 0, true);
                assert_eq!(command & 7, APPLY);
                assert_eq!(step(command, 4, field, 0, true), 0);
            }
        }
    }
}
