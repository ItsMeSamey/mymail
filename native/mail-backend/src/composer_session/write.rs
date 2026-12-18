//! A retained write owns a single ticket. Hosts keep the draft, UUID and
//! database ID local. Only the active ticket may consume a queued result.
#[derive(Clone, Copy, PartialEq, Eq)]
#[repr(i32)]
pub enum Write {
    Idle = 0, Pending = 1, Queued = 2,
    Retry = 3, Saved = 4, Edited = 5, Close = 6,
}

impl Write {
    pub fn outcome(saved: bool, edited: bool, close: bool) -> Self {
        if !saved { Self::Retry }
        else if edited { Self::Edited }
        else if close { Self::Close }
        else { Self::Saved }
    }

    /// A terminal state consumes the ticket before host effects. Retrying
    /// creates a fresh task; rotation never restarts the database operation.
    pub fn transition(self, event: Event, active: bool, edited: bool, close: bool) -> Option<Self> {
        match (self, event) {
            (Self::Idle, Event::Start) if active => Some(Self::Pending),
            (Self::Pending, Event::Complete(_)) if !active => Some(Self::Queued),
            (Self::Pending, Event::Complete(saved)) | (Self::Queued, Event::Attach(saved))
                if active => Some(Self::outcome(saved, edited, close)),
            _ => None,
        }
    }
}

pub enum Event { Start, Complete(bool), Attach(bool) }

/// Draft completion remains receipt-based. A detached write preserves its
/// close intent without retaining an Android callback or any draft contents.
pub fn retained_draft_step(state: i32, event: i32, active: bool, value: bool, edited: bool) -> Option<i32> {
    const PHASE_MASK: i32 = 7;
    const CLOSE_REQUEST: i32 = 8;
    if state & !(PHASE_MASK | CLOSE_REQUEST) != 0 { return None; }
    let phase = match state & PHASE_MASK {
        0 => Write::Idle, 1 => Write::Pending, 2 => Write::Queued, _ => return None,
    };
    let input = match event {
        0 => Event::Start,
        1 => Event::Complete(value),
        2 => Event::Attach(value),
        _ => return None,
    };
    let close = if matches!(input, Event::Start) { value } else { state & CLOSE_REQUEST != 0 };
    let next = phase.transition(input, active, edited, close)?;
    let retain = matches!(next, Write::Pending | Write::Queued);
    Some(next as i32 | if retain && close { CLOSE_REQUEST } else { 0 })
}

/// One editor progress value, independent of Android Bundle keys and message
/// contents. Desktop keeps its edit generation and reconciliation ticket.
#[derive(Clone, Copy, Default)]
pub struct EditorProgress(i32);

impl EditorProgress {
    const DIRTY: i32 = 1;
    const EDITED: i32 = 2;
    const WARNED: i32 = 4;
    const CLOSE: i32 = 8;
    const UP: i32 = 16;
    const RESTORED: i32 = Self::DIRTY | Self::EDITED | Self::WARNED;

    pub const fn from_wire(state: i32) -> Self { Self(state & (Self::RESTORED | Self::CLOSE | Self::UP)) }
    pub const fn wire(self) -> i32 { self.0 }
    pub fn subject_warned(self) -> bool { self.0 & Self::WARNED != 0 }
    pub fn close_after_save(self) -> bool { self.0 & Self::CLOSE != 0 }
    pub fn set_subject_warned(&mut self, warned: bool) { self.set(Self::WARNED, warned); }
    pub fn set_close_after_save(&mut self, close: bool) { self.set(Self::CLOSE, close); }

    fn set(&mut self, mask: i32, enabled: bool) {
        self.0 = (self.0 & !mask) | if enabled { mask } else { 0 };
    }

    pub fn check_subject(&mut self, empty: bool) -> bool {
        if !empty || self.subject_warned() { return false; }
        self.set_subject_warned(true);
        true
    }

    pub fn apply(mut self, event: i32, value: i32) -> Self {
        match event {
            1 => self.0 = (self.0 & !Self::RESTORED) | (value & Self::RESTORED),
            2 => self.set_close_after_save(value != 0),
            3 => self.set(Self::EDITED | Self::DIRTY, true),
            4 => self.set(Self::DIRTY, value != 0),
            5 => {
                self.set(Self::EDITED, false);
                self.set_close_after_save(value != 0);
            }
            6 => self.set(Self::DIRTY, value == Write::Retry as i32 || value == Write::Edited as i32),
            7 => { self.check_subject(value == 0); }
            8 => self.set(Self::UP, value != 0),
            _ => {}
        }
        self
    }
}

#[test]
fn rotation_does_not_replay_a_draft_or_drop_its_close_preference() {
    for close in [false, true] {
        let pending = retained_draft_step(0, 0, true, close, false).unwrap();
        assert_eq!(retained_draft_step(pending, 0, true, close, false), None);
        assert_eq!(retained_draft_step(pending, 2, true, false, false), None);
        for saved in [false, true] {
            let queued = retained_draft_step(pending, 1, false, saved, false).unwrap();
            assert_eq!(retained_draft_step(queued, 1, true, saved, false), None);
            assert_eq!(retained_draft_step(queued, 2, false, saved, false), None);
            for edited in [false, true] {
                let expected = Write::outcome(saved, edited, close) as i32;
                assert_eq!(retained_draft_step(pending, 1, true, saved, edited), Some(expected));
                assert_eq!(retained_draft_step(queued, 2, true, saved, edited), Some(expected));
                assert_eq!(retained_draft_step(expected, 2, true, saved, edited), None);
            }
        }
    }
}

#[test]
fn saved_bundle_fields_and_clean_baselines_keep_their_independent_meanings() {
    use EditorProgress as E;
    let restored = E::default().apply(2, 1).apply(1, E::DIRTY | E::WARNED);
    assert_eq!(restored.wire(), E::CLOSE | E::DIRTY | E::WARNED);
    assert_eq!(restored.apply(7, 0).wire(), restored.wire());
    assert_eq!(E::default().apply(7, 1).wire(), 0);
    assert_eq!(E::default().apply(7, 0).wire(), E::WARNED);
    let edited = restored.apply(3, 0);
    assert_eq!(edited.wire(), E::CLOSE | E::DIRTY | E::WARNED | E::EDITED);
    assert_eq!(edited.apply(4, 0).wire(), E::CLOSE | E::WARNED | E::EDITED);
    let building = edited.apply(5, 1);
    assert_eq!(building.wire(), restored.wire());
    assert_eq!(building.apply(2, 0).apply(6, Write::Saved as i32).wire(), E::WARNED);
    assert_eq!(building.apply(2, 0).apply(6, Write::Retry as i32).wire(), E::WARNED | E::DIRTY);
    // Only the sheet receipt owns its restored direction; draft content restoration must not overwrite it.
    let up = E::from_wire(building.apply(8, 1).wire());
    assert_eq!(up.apply(1, 0).wire(), E::UP | E::CLOSE);
    assert_eq!(up.apply(8, 0).wire(), building.wire());
}

/// A builder receipt releases a single callback, not a write ticket or
/// permission to send. MIME, exceptions and platform prompts stay on the host.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
#[repr(i32)]
pub enum BuildReceipt {
    Wait = 0,
    Success = 1,
    Failure = 2,
    Prompt = 3,
    Cancel = 4,
}

pub fn build_receipt(
    attached: bool, cancelled: bool, message: bool, error: bool, prompt: bool,
) -> BuildReceipt {
    use BuildReceipt::*;
    match (attached, cancelled, message, error, prompt) {
        (_, true, ..) => Cancel,
        (false, ..) => Wait,
        (_, _, true, ..) => Success,
        (_, _, _, true, _) => Failure,
        (_, _, _, _, true) => Prompt,
        _ => Wait,
    }
}

#[test]
fn retain_until_both_sides_are_ready_but_cancel_supersedes_old_results() {
    use BuildReceipt::*;
    for bits in 0..8 {
        let receipt = |owner, cancel| build_receipt(owner, cancel, bits & 1 != 0, bits & 2 != 0, bits & 4 != 0);
        assert_eq!(receipt(false, false), Wait);
        assert_eq!(receipt(true, true), Cancel);
        assert_eq!(receipt(true, false), [Wait, Success, Failure, Success, Prompt, Success, Failure, Success][bits]);
    }
}
