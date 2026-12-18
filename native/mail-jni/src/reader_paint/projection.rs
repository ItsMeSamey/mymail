//! Plan one element without editing the document or retaining platform handles.
use super::paint::{foreground, over, tone};

const BLACK: u32 = 0xff00_0000;
const WHITE: u32 = 0xffff_ffff;
const BROWSER_LINK: u32 = 0xff00_00ee;

const ADAPTED: u64 = 1;
const DEFAULT_LINK: u64 = 2;
const EDIT: u64 = 4;
const EXTENDED: u64 = 8;
const LOCAL: u64 = 16;
const CACHE: u64 = 32;
const READABLE: u64 = 64;
const BUTTON_PAPER: u64 = 128;

#[derive(Default)]
pub(crate) struct Node {
    pub surface: u32, pub ink: u32, pub muted: u32, pub dark: bool,
    pub bg: u32, pub browser: u32, pub adapted: bool, pub old: u32,
    pub raw: u32, pub fill: u32, pub visible: bool, pub button: bool,
    pub unproven: bool, pub image: bool, pub active: bool, pub obscured: bool,
    pub fallback: bool, pub matte: bool, pub default_link: bool,
}

fn neutral_level(c: u32) -> Option<u32> {
    let [b, g, r, _] = c.to_le_bytes();
    (r.max(g).max(b) - r.min(g).min(b) <= 22)
        .then(|| (r as u32 + g as u32 + b as u32) / 3)
}

impl Node {
    pub(crate) fn project(&self, previous: u64, proof: impl Fn(Option<u32>) -> bool) -> (u64, [u32; 7]) {
        let mut flags = 0;
        let opaque = self.fill >> 24 == 255;
        let known = !self.unproven && !self.active;
        if known && self.button && opaque && tone(self.fill) & 1 != 0 {
            flags |= BUTTON_PAPER;
        }
        let opposite = opaque && !self.unproven &&
            neutral_level(self.fill).is_some_and(|v| if self.dark { v >= 204 } else { v <= 72 });
        let paper = opposite && !self.button && !self.image;
        let exposed = opposite && self.image && self.obscured && self.fallback && proof(None);
        let bg = if paper || exposed { self.surface } else { over(self.fill, self.bg) };
        let browser = if paper || self.browser == self.bg { bg } else { over(self.fill, self.browser) };
        let adapted = paper || (!self.image && !opaque && self.adapted);
        if adapted { flags |= ADAPTED; }
        if self.default_link && known && bg == browser && foreground(BROWSER_LINK, bg) != BROWSER_LINK {
            flags |= DEFAULT_LINK | EDIT;
        }
        let fill = if paper || exposed { self.surface }
            else if self.matte { if self.dark { WHITE } else { 0xff17_1717 } }
            else { 0 };
        if fill != 0 { flags |= EDIT; }
        // Surface edits and backing are always opaque; zero means no edit.
        // Extended ink has its own presence bit because a role can be transparent.
        let mut out = [bg, browser, self.old, fill, 0, 0, 0];
        if !self.visible || self.raw >> 24 == 0 { return (flags, out); }

        let level = neutral_level(self.raw);
        let role = if level.is_some_and(|v| if self.dark { v < 64 } else { v > 195 }) {
            self.ink
        } else { self.muted };
        let target = if adapted && level.is_some_and(|v| if self.dark { v < 195 } else { v > 65 }) {
            (self.raw & BLACK) | (role & !BLACK)
        } else { self.raw };

        // The caller passes a cache entry only for the same immutable image.
        // A changed target, an intervening layer, or incomplete proof disqualifies it.
        let mut readable = false;
        if self.active && !self.unproven && !self.obscured {
            readable = if previous & CACHE != 0 && (previous >> 32) as u32 == target {
                previous & READABLE != 0
            } else { proof(Some(target)) };
            flags |= CACHE | (u64::from(target) << 32);
            if readable { flags |= READABLE; }
        }
        if !known && !readable {
            // A backing always requires an override, so skip the discarded
            // foreground search against an untrusted page color.
            let black = foreground(target, BLACK) == target;
            out[5] = if black { BLACK } else { WHITE };
            out[4] = if black { target } else { foreground(target, WHITE) };
            if self.unproven { flags |= LOCAL; } else { out[2] = out[4]; }
            return (flags | EDIT, out);
        }

        let guarded = if readable { target } else { foreground(target, bg) };
        if guarded != self.old || guarded != self.raw {
            flags |= EDIT;
            out[2] = guarded;
            out[4] = guarded;
        }
        if known && bg != browser && foreground(guarded, browser) != guarded {
            let adjusted = foreground(target, browser);
            let preferred = if level.is_some() { role } else { adjusted };
            out[6] = [preferred, adjusted, self.ink, self.muted].into_iter()
                .find(|&c| foreground(c, browser) == c && foreground(c, bg) == c)
                .unwrap_or(adjusted);
            flags |= EXTENDED | EDIT;
        }
        (flags, out)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn image_cache_depends_on_ink_and_coverage() {
        let mut node = Node { visible: true, raw: BLACK, old: BLACK, bg: WHITE, browser: WHITE,
            active: true, ..Node::default() };
        let (ticket, _) = node.project(0, |ink| ink == Some(BLACK));
        assert_ne!(ticket & READABLE, 0);
        assert_eq!(node.project(ticket, |_| panic!()).0, ticket);
        node.raw = WHITE;
        assert_eq!(node.project(ticket, |_| false).1[5], BLACK);
        node.unproven = true;
        let (bits, out) = node.project(ticket, |_| panic!());
        assert_eq!(bits & (CACHE | LOCAL), LOCAL);
        assert_eq!((out[2], out[4], out[5]), (BLACK, WHITE, BLACK));
    }

    #[test]
    fn control_paper_and_inherited_ink_are_distinct() {
        let mut node = Node { visible: true, old: BLACK, raw: BLACK, fill: WHITE,
            surface: BLACK, dark: true, ink: WHITE, ..Node::default() };
        let (flags, out) = node.project(0, |_| panic!());
        assert_eq!(flags, ADAPTED | EDIT);
        assert_eq!((out[0], out[2], out[3]), (BLACK, WHITE, BLACK));
        node.button = true;
        let (flags, out) = node.project(0, |_| panic!());
        assert_eq!(flags, BUTTON_PAPER);
        assert_eq!((out[0], out[2], out[3]), (WHITE, BLACK, 0));
    }
}
