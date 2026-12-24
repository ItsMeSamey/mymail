//! Selected-body presentation lease. One integer per bound platform view;
//! no native pointers, background jobs or global registry. Every replacement,
//! fallback and deferred mount invalidates all callbacks from its predecessor.
const KIND: u64 = 7;
const COMPACT: u64 = 1;
const EXTENDED: u64 = 2;
const BOUNDED: u64 = 3;
const READABLE: u64 = 4;
const FAILED: u64 = 5;
const REPORTED: u64 = 6;
const CLOSED: u64 = 7;
const ACTIVE: u64 = 8;
const READY: u64 = 16;
const PAUSED: u64 = 32;

/// Wire order follows DocumentEvent. State is published before platform
/// effects. An ignored event must perform no callbacks or view mutations.
pub fn transition(state: u64, event: i32, ticket: u64) -> u64 {
    let kind = state & KIND;
    if kind == CLOSED || ticket != state >> 8 { return state; }
    let next = (state & !255).wrapping_add(256);
    let paused = state & PAUSED;
    let mounted = state & ACTIVE != 0;
    let fallback = (EXTENDED..=READABLE).contains(&kind);
    match event {
        0 => next | paused | COMPACT,
        1 => next | paused | READABLE,
        2 | 3 if kind == COMPACT => next | paused | if event == 3 { BOUNDED } else { EXTENDED },
        // A lost WebView or recoverable provider error can only degrade, never
        // re-enter that provider from the readable-only surface.
        4 if matches!(kind, EXTENDED | BOUNDED) && mounted => next | paused | READABLE,
        5 if fallback && !mounted && paused == 0 => next | kind | ACTIVE,
        6 if fallback && mounted => next | kind | paused,
        7 if kind == COMPACT || mounted => state | READY,
        2 | 3 | 4 | 8 if (kind == COMPACT || mounted) && state & READY == 0 => next | paused | FAILED,
        9 if kind == FAILED => next | paused | REPORTED,
        10 | 12 => {
            let state = if mounted { next | paused | kind } else { state };
            if event == 10 { state | PAUSED } else { state }
        }
        11 => state & !PAUSED,
        13 => next | CLOSED,
        14 => next | paused | EXTENDED,
        _ => state,
    }
}

/// Geometry is sampled by the platform from a single live view tree. An empty
/// reader window is a separate observation; never promote it to a body frame.
#[allow(clippy::too_many_arguments)]
pub fn surface(
    state: u64, ticket: u64, visible: bool, laid_out_empty: bool, cards: bool,
    pending: bool, cards_visible: bool, no_body: bool, window: bool, evidence: i32,
    html: bool, hidden_images: bool, granted: bool,
) -> i32 {
    if state >> 8 != ticket || state & READY == 0 || state & PAUSED != 0 { return 0; }
    if visible { return 1; }
    if !laid_out_empty { return 0; }
    if cards {
        if pending { return 4; }
        if !cards_visible { return 0; }
        if no_body { return 2; }
        // ReaderEmptyBody: empty plain, empty HTML, or blocked remote-only.
        if !(evidence == 1 || html && (evidence == 2 || evidence == 3 && hidden_images && !granted)) {
            return 0;
        }
    }
    if window { 3 } else { 0 }
}

#[cfg(test)]
mod tests {
    use super::*;
    fn step(s: u64, event: i32) -> u64 { transition(s, event, s >> 8) }

    #[test]
    fn html_starts_in_provider_and_recovers_once() {
        let selected = step(0, 14);
        assert_eq!(selected & KIND, EXTENDED);
        let mounted = step(selected, 5);
        let readable = step(mounted, 4);
        assert_eq!(readable & KIND, READABLE);
        assert_eq!(transition(readable, 7, mounted >> 8), readable);
        let paused = step(step(mounted, 10), 14);
        assert_eq!(step(paused, 5), paused);
        assert_eq!(step(step(paused, 11), 5) & ACTIVE, ACTIVE);
    }

    #[test]
    fn paused_mount_rejects_old_completion_even_after_reattachment() {
        let compact = step(0, 0);
        let provider = step(step(compact, 3), 5);
        let paused = step(provider, 10);
        assert_eq!(step(paused, 5), paused);
        let mounted = step(step(paused, 11), 5);
        assert_eq!(transition(mounted, 7, provider >> 8), mounted);
        assert_eq!(transition(mounted, 2, compact >> 8), mounted);
        let ready = step(mounted, 7);
        assert_eq!(step(ready, 7), ready);
        let lost = step(ready, 4);
        assert_eq!(lost & 255, READABLE);
        assert_eq!(step(lost, 4), lost);
        let closed = step(lost, 13);
        assert_eq!(step(closed, 0), closed);
    }

    #[test]
    fn compact_errors_are_not_webview_recoveries_and_report_only_once() {
        let error = step(step(0, 0), 4);
        assert_eq!(error & KIND, FAILED);
        let shown = step(error, 9);
        assert_eq!(step(shown, 9), shown);
        assert_eq!(transition(step(error, 1), 9, error >> 8), step(error, 1));
    }

    #[test]
    fn only_attachment_evidence_commits_an_attachment_frame() {
        let ready = step(step(0, 0), 7);
        let frame = |pending, no_body, evidence, granted| surface(ready, ready >> 8, false, true,
            true, pending, true, no_body, true, evidence, true, true, granted);
        assert_eq!(frame(true, false, 3, false), 4);
        assert_eq!(frame(false, true, 0, false), 2);
        assert_eq!(frame(false, false, 0, false), 0);
        assert_eq!(frame(false, false, 1, false), 3);
        assert_eq!(frame(false, false, 3, false), 3);
        assert_eq!(frame(false, false, 3, true), 0);
    }
}
