//! Advisory reads only; selection, crypto and network work never run here.
//! Two slots, one per adjacent page. Low bits are occupied slots, the next
//! two identify leases which belong solely to an unfinished swipe.
const RETAIN: i32 = 0;
const LOOKAHEAD: i32 = 1;
const SWIPE: i32 = 2;
const SELECT: i32 = 3;
const RETIRE: i32 = 4;

pub fn step(owner: i32, event: i32, matched: i32, neighbors: i32, list_owned: bool) -> i32 {
    let mut live = owner & 3;
    let mut transient = (owner >> 2) & live;
    let same = matched & live;
    match event {
        RETAIN => live = same,
        SELECT => {
            live &= same | (neighbors & !transient);
            transient &= !same;
        }
        RETIRE => live &= !(same & transient),
        LOOKAHEAD | SWIPE => {
            // A pre-existing independent read always survives a coincident swipe.
            if event == LOOKAHEAD { transient &= !same; }
            if same == 0 && !list_owned && live != 3 {
                let slot = if live & 1 == 0 { 1 } else { 2 };
                live |= slot;
                if event == SWIPE { transient |= slot; }
            }
        }
        _ => return 0,
    }
    live | ((transient & live) << 2)
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn two_slots_promote_without_restarting_and_cancel_only_transient_reads() {
        let apply = |state, event, same| step(state, event, same, 0, false);
        assert_eq!(step(0, LOOKAHEAD, 0, 0, true), 0);
        assert_eq!(apply(0, SWIPE, 0), 5);
        assert_eq!(apply(5, RETIRE, 1), 0);
        assert_eq!(apply(5, LOOKAHEAD, 1), 1);
        assert_eq!(apply(1, SWIPE, 1), 1);
        assert_eq!(apply(1, LOOKAHEAD, 0), 3);
        assert_eq!(apply(3, RETAIN, 2), 2);
        assert_eq!(step(7, SELECT, 0, 3, false), 2);
        assert_eq!(step(7, SELECT, 1, 2, false), 3);
        assert_eq!(apply(15, RETAIN, 0), 0);
    }
}
