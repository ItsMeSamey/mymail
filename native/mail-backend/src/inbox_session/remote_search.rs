//! The explicit Inbox search visit's presentation and opaque page window.
//! Android owns the exact view/request receipt and the original typed SearchPage.
use super::loading::page_size;

const MASK: u64 = i32::MAX as u64;
const TAG_SHIFT: u32 = 62;
const DOWNLOAD: u64 = 1 << TAG_SHIFT;
const TAIL: u64 = 2 << TAG_SHIFT;

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum SearchEvent {
    Begin,
    Started,
    QueryComplete { total: u32, limit: u32 },
    Finished { remainder: u32 },
    Discard,
    NextPage { remainder: u32, limit: u32 },
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
enum SearchState {
    Idle,
    Pending,
    Sending,
    Downloading { total: u32, count: u32 },
    Tail { total: u32, offset: u32 },
}

impl SearchState {
    fn decode(word: u64) -> Option<Self> {
        let first = ((word >> 31) & MASK) as u32;
        let second = (word & MASK) as u32;
        match word >> TAG_SHIFT {
            0 => match word {
                0 => Some(Self::Idle),
                1 => Some(Self::Pending),
                2 => Some(Self::Sending),
                _ => None,
            },
            1 if second <= first => Some(Self::Downloading { total: first, count: second }),
            2 if second <= first => Some(Self::Tail { total: first, offset: second }),
            _ => None,
        }
    }

    fn encode(self) -> u64 {
        let packed = |tag, a, b| tag | (u64::from(a) << 31) | u64::from(b);
        match self {
            Self::Idle => 0,
            Self::Pending => 1,
            Self::Sending => 2,
            Self::Downloading { total, count } => packed(DOWNLOAD, total, count),
            Self::Tail { total, offset } => packed(TAIL, total, offset),
        }
    }
}

/// A valid new frame, or None if the event must not affect the current state.
/// Only lengths/offsets cross the wire; a page never contains mail identifiers.
pub fn transition(word: u64, event: SearchEvent) -> Option<u64> {
    use SearchEvent::*;
    use SearchState::*;
    let state = SearchState::decode(word)?;
    let next = match (state, event) {
        (Idle, Begin) => Pending,
        (Pending, Started) => Sending,
        (Pending | Sending, QueryComplete { total, limit }) if u64::from(total) <= MASK => Downloading {
            total,
            count: page_size(total as usize, limit as usize) as u32,
        },
        (Pending | Sending | Downloading { .. }, Finished { remainder }) if u64::from(remainder) <= MASK => {
            Tail { total: remainder, offset: 0 }
        }
        (Tail { total, offset }, NextPage { remainder, limit }) if total == remainder && offset < total => {
            Tail { total, offset: offset + page_size((total - offset) as usize, limit as usize) as u32 }
        }
        // Pending stop or saved-state restore marks search performed without a tail.
        // The host keeps an already-completed logical tail across view recreation.
        (_, Discard) => Tail { total: 0, offset: 0 },
        _ => return None,
    };
    Some(next.encode())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn pending_word_never_regresses_and_retired_query_cannot_publish() {
        let pending = transition(0, SearchEvent::Begin).unwrap();
        let sending = transition(pending, SearchEvent::Started).unwrap();
        let downloading = transition(sending, SearchEvent::QueryComplete { total: 14, limit: 5 }).unwrap();
        assert_eq!(SearchState::decode(downloading), Some(SearchState::Downloading { total: 14, count: 5 }));
        assert_eq!(transition(downloading, SearchEvent::Started), None);
        let canceled = transition(downloading, SearchEvent::Discard).unwrap();
        assert_eq!(transition(canceled, SearchEvent::Finished { remainder: 9 }), None);
        assert_eq!(transition(canceled, SearchEvent::Begin), None);
    }

    #[test]
    fn pages_consume_disjoint_windows_and_require_the_exact_host_remainder_size() {
        let pending = transition(0, SearchEvent::Begin).unwrap();
        let tail = transition(pending, SearchEvent::Finished { remainder: 9 }).unwrap();
        assert_eq!(transition(tail, SearchEvent::NextPage { remainder: 8, limit: 3 }), None);
        let first = transition(tail, SearchEvent::NextPage { remainder: 9, limit: 3 }).unwrap();
        assert_eq!(SearchState::decode(first), Some(SearchState::Tail { total: 9, offset: 3 }));
        let last = transition(first, SearchEvent::NextPage { remainder: 9, limit: 0 }).unwrap();
        assert_eq!(SearchState::decode(last), Some(SearchState::Tail { total: 9, offset: 9 }));
        assert_eq!(transition(last, SearchEvent::NextPage { remainder: 9, limit: 0 }), None);
        assert_eq!(transition(u64::MAX, SearchEvent::Discard), None);
    }
}
