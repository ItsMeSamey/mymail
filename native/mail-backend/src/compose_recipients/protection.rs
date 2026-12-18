//! Immutable composer decision. No addresses, keys or provider handles
//! cross this boundary. A missing status cannot authorize encrypted delivery.
#[derive(Clone, Copy, PartialEq, Eq)]
pub enum Provider { Absent, Starting, Failed, Ready }
#[derive(Clone, Copy, PartialEq, Eq)]
pub enum Mode { Sign, Default, Disable, Enable }

#[derive(Clone, Copy)]
pub struct Inputs {
    pub provider: Provider, pub mode: Mode, pub key: bool, pub inline: bool, pub protect_drafts: bool,
    pub reply: bool, pub prefer: bool, pub mutual: bool, pub available: bool, pub confirmed: bool,
    pub failed: bool, pub pending: bool,
}

// Wire order: RecipientMvpView indicators, ComposeCryptoStatus errors and toggle.
enum Display { Absent, Starting, Signed, Unavailable, Enabled, Missing, Trusted, Available, Error }
enum Special { None, Inline, Signed, Both }
#[derive(Clone, Copy)]
enum Error { None, Provider, Key, Recipients }
enum Toggle { Missing, Signed, Prompt, Disable, Explain, Enable, Default }

impl Inputs {
    pub fn plan(self) -> i32 {
        self.indicators().0
    }

    /// The same immutable snapshot drives the UI and both MIME builders.
    /// The low 15 bits retain the presentation wire; the two bytes above
    /// are the ordinary and draft payloads respectively. Not a send grant.
    pub fn with_payloads(self, protect_subject: bool) -> i32 {
        let (ui, enabled) = self.indicators();
        ui | (self.payload(enabled, protect_subject, false) << 15)
            | (self.payload(enabled, protect_subject, true) << 23)
    }

    fn payload(self, enabled: bool, subject: bool, draft: bool) -> i32 {
        // Low three bits: sign, encrypt, inline. Inline alone isn't a
        // provider operation; reserve it for pre-build draft rejection.
        const PLAIN: i32 = 0;
        const SIGN: i32 = 1;
        const ENCRYPT: i32 = 2;
        const INLINE: i32 = 4;
        const REJECT_DRAFT: i32 = INLINE;
        const SUBJECT: i32 = 8;
        const GOSSIP: i32 = 16;
        const USERS: i32 = 32;
        const CAPTURE: i32 = 64;
        const SEVEN_BIT: i32 = 128;

        // Drafts encrypt to self, never sign or use inline. Protecting
        // drafts alone must not trigger Autocrypt gossip.
        let headers = (if subject { SUBJECT } else { 0 }) | (if enabled { GOSSIP } else { 0 });
        if draft {
            return match (enabled || self.protect_drafts, self.key) {
                (false, _) => PLAIN,
                (true, false) => REJECT_DRAFT,
                (true, true) => ENCRYPT | CAPTURE | SEVEN_BIT | headers,
            };
        }
        match (enabled, self.mode == Mode::Sign, self.inline) {
            (true, _, true) => SIGN | ENCRYPT | INLINE | USERS | CAPTURE | SEVEN_BIT,
            (true, _, false) => SIGN | ENCRYPT | USERS | CAPTURE | SEVEN_BIT | headers,
            (false, true, true) => SIGN | INLINE | CAPTURE,
            (false, true, false) => SIGN | SEVEN_BIT,
            (false, false, _) => PLAIN,
        }
    }

    fn indicators(self) -> (i32, bool) {
        let Self { provider, mode, key, inline, protect_drafts, reply, prefer, mutual,
            available, confirmed, failed, pending } = self;
        let signed = mode == Mode::Sign;
        let default = reply || (available && prefer && mutual);
        let enabled = provider != Provider::Absent &&
            (mode == Mode::Enable || (mode == Mode::Default && default));
        let display = match provider {
            Provider::Absent => Display::Absent,
            Provider::Starting => Display::Starting,
            Provider::Failed => Display::Error,
            Provider::Ready if failed => Display::Error,
            _ if enabled && !available => Display::Missing,
            _ if enabled && confirmed => Display::Trusted,
            _ if enabled => Display::Enabled,
            _ if signed => Display::Signed,
            _ if available => Display::Available,
            _ => Display::Unavailable,
        };
        let special = match (provider, signed, inline) {
            (Provider::Ready, true, true) => Special::Both,
            (Provider::Ready, true, false) => Special::Signed,
            (Provider::Ready, false, true) if available => Special::Inline,
            _ => Special::None,
        };
        let send = if provider != Provider::Ready { Error::Provider }
            else if !key && (enabled || signed) { Error::Key }
            else if enabled && !available { Error::Recipients }
            else { Error::None };
        let draft = if provider == Provider::Ready && protect_drafts && !key { Error::Key } else { send };
        let toggle = match mode {
            _ if enabled && !available => Toggle::Missing,
            Mode::Sign => Toggle::Signed,
            Mode::Default if pending => Toggle::Prompt,
            Mode::Default if default => Toggle::Disable,
            Mode::Default => Toggle::Explain,
            Mode::Disable if !default => Toggle::Enable,
            _ => Toggle::Default,
        };
        let ui = display as i32 | (special as i32) << 4 | (send as i32) << 6 | (draft as i32) << 8 |
            (toggle as i32) << 10 | (enabled as i32) << 13 | ((provider != Provider::Absent && inline) as i32) << 14;
        (ui, enabled)
    }
}

/// Opening a prompt only projects labels. The high bit requests a typed
/// activity callback on a later explicit positive choice, never on dismissal.
pub fn prompt(kind: i32, variant: bool) -> i32 {
    // Positions in the platform resource table; zero is an absent button.
    const DISABLE: i32 = 1 << 8;
    let (positive, negative, action) = match (kind, variant) {
        (0, got_it) => (1, if got_it { 3 } else { 2 }, DISABLE),
        (1, _) | (3, true) => (4, 0, 0), // Explanation and first sign-only both use OK.
        (2, true) => (5, 0, 0),
        (2, false) => (6, 7, DISABLE),
        (3, false) => (8, 9, DISABLE),
        _ => return -1,
    };
    positive | (negative << 4) | action
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn prompt_actions_keep_explanations_and_first_use_non_mutating() {
        for (kind, normal, alternate) in [
            (0, 0x121, 0x131), (1, 4, 4), (2, 0x176, 5), (3, 0x198, 4),
        ] {
            assert_eq!(prompt(kind, false), normal);
            assert_eq!(prompt(kind, true), alternate);
        }
        assert_eq!(prompt(-1, true), -1);
        assert_eq!(prompt(4, false), -1);
    }

    #[test]
    fn payloads_share_the_display_decision_but_drafts_never_sign_or_use_recipient_ids() {
        let mut x = Inputs { provider: Provider::Ready, mode: Mode::Default, key: true,
            inline: true, protect_drafts: false, reply: false, prefer: true, mutual: true,
            available: true, confirmed: false, failed: false, pending: false };
        let payloads = |x: Inputs, hide| {
            let packed = x.with_payloads(hide);
            assert_eq!(packed & 0x7fff, x.plan());
            ((packed >> 15) & 255, packed >> 23)
        };
        assert_eq!(payloads(x, true), (0xe7, 0xda)); // inline; draft keeps both headers
        x.inline = false;
        assert_eq!(payloads(x, false), (0xf3, 0xd2));
        x.key = false;
        assert_eq!(payloads(x, true), (0xfb, 4)); // reject before draft construction
        x.mode = Mode::Sign;
        assert_eq!(payloads(x, true), (0x81, 0));
        x.inline = true;
        x.protect_drafts = true;
        x.key = true;
        assert_eq!(payloads(x, true), (0x45, 0xca)); // draft-only encryption, no gossip
        x.mode = Mode::Disable;
        assert_eq!(payloads(x, false), (0, 0xc2));
    }

    #[test]
    fn protection_precedence_and_explicit_override() {
        let mut x = Inputs { provider: Provider::Ready, mode: Mode::Default, key: false,
            inline: true, protect_drafts: true, reply: false, prefer: true, mutual: true,
            available: true, confirmed: true, failed: false, pending: false };
        assert_eq!(x.plan() & 15, 6); // trusted
        assert_eq!((x.plan() >> 6) & 15, 10); // key needed for both
        x.mode = Mode::Disable;
        assert_eq!((x.plan() >> 6) & 15, 8); // draft only
        assert_eq!(x.plan() & (1 << 13), 0);
        x.mode = Mode::Default;
        x.pending = true;
        assert_eq!((x.plan() >> 10) & 7, 2);
        x.reply = true;
        x.available = false;
        x.key = true;
        assert_eq!((x.plan() >> 6) & 15, 15); // blocked even with a key
        assert_eq!((x.plan() >> 10) & 7, 0);
        x.mode = Mode::Sign;
        assert_eq!(x.plan() & 63, 50);
        x.provider = Provider::Failed;
        assert_eq!((x.plan() >> 6) & 15, 5);
        x.provider = Provider::Absent;
        assert_eq!(x.plan() & ((1 << 14) | (1 << 13) | 63), 0);
    }
}
