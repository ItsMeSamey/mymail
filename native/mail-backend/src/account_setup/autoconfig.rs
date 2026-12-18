//! Event-driven autoconfig grammar. The platform owns XML tokenization, IDNA,
//! localized diagnostics and the typed server settings. No credential, XML
//! text, network target or username is needed to drive the grammar.
const NEXT: i64 = 0;
const BEGIN_PROVIDER: i64 = 1;
const BEGIN_IMAP: i64 = 2;
const BEGIN_SMTP: i64 = 3;
const CLEAR_TEXT: i64 = 4;
const CAPTURE_TEXT: i64 = 5;
const DOMAIN: i64 = 6;
const HOST: i64 = 7;
const PORT: i64 = 8;
const USER: i64 = 9;
const AUTH: i64 = 10;
const SOCKET: i64 = 11;
const FINISH_IMAP: i64 = 12;
const FINISH_SMTP: i64 = 13;
const PUBLISH: i64 = 14;
const SKIP: i64 = 15;
const EOF: i64 = 16;
const OPEN: i64 = 17;
const CLOSE: i64 = 18;

const END_DOC: u8 = 0;
const END_TAG: u8 = 1;
const TEXT: u8 = 2;
const CONFIG: u8 = 4;
const PROVIDER: u8 = 5;
const DOMAIN_TAG: u8 = 6;
const INCOMING: u8 = 7;
const OUTGOING: u8 = 8;
const HOST_TAG: u8 = 9;
const PORT_TAG: u8 = 10;
const USER_TAG: u8 = 11;
const AUTH_TAG: u8 = 12;
const SOCKET_TAG: u8 = 13;
const OTHER_TAG: u8 = 14;

#[repr(i32)]
#[derive(Debug, Eq, PartialEq)]
enum Error {
    Callback = -1,
    Config = 1,
    Provider,
    Domain,
    Incoming,
    Outgoing,
    Host,
    Port,
    User,
    Auth,
    Socket,
    Text,
}

#[derive(Clone, Copy)]
struct Event(i64);
impl Event {
    fn kind(self) -> u8 { self.0 as u8 }
    fn depth(self) -> i64 { self.0 >> 8 }
    fn is_start(self) -> bool { (CONFIG..=OTHER_TAG).contains(&self.kind()) }
}

struct Grammar<F>(F);
impl<F: FnMut(i64) -> Option<i64>> Grammar<F> {
    fn effect(&mut self, action: i64) -> Result<i64, Error> {
        (self.0)(action).ok_or(Error::Callback)
    }

    fn next(&mut self) -> Result<Event, Error> {
        let event = self.effect(NEXT)?;
        if event < 0 || event as u8 > OTHER_TAG { return Err(Error::Callback); }
        Ok(Event(event))
    }

    // A matching close has the opening depth; the platform's XML parser
    // checks tag names and well-formedness. Other closing tags are consumed
    // without delivering them to the current element.
    fn element(&mut self, start: Event) -> Result<Option<Event>, Error> {
        loop {
            let event = self.next()?;
            match event.kind() {
                END_DOC => {
                    self.effect(EOF)?;
                    return Err(Error::Callback);
                }
                END_TAG if event.depth() == start.depth() => {
                    self.effect(CLOSE)?;
                    return Ok(None);
                },
                END_TAG => continue,
                _ => return Ok(Some(event)),
            }
        }
    }

    fn skip(&mut self, start: Event) -> Result<(), Error> {
        self.effect(OPEN)?;
        self.effect(SKIP)?;
        while self.element(start)?.is_some() {}
        Ok(())
    }

    fn text(&mut self, start: Event) -> Result<(), Error> {
        self.effect(OPEN)?;
        self.effect(CLEAR_TEXT)?;
        while let Some(event) = self.element(start)? {
            if event.kind() != TEXT { return Err(Error::Text); }
            self.effect(CAPTURE_TEXT)?;
        }
        Ok(())
    }

    fn server(&mut self, start: Event, incoming: bool) -> Result<bool, Error> {
        let begin = if incoming { BEGIN_IMAP } else { BEGIN_SMTP };
        if self.effect(begin)? == 0 {
            self.skip(start)?;
            return Ok(false);
        }
        self.effect(OPEN)?;
        let mut seen = 0u8;
        while let Some(event) = self.element(start)? {
            let field = match event.kind() {
                HOST_TAG => (HOST, 1),
                PORT_TAG => (PORT, 2),
                USER_TAG => (USER, 4),
                AUTH_TAG => (AUTH, 8),
                SOCKET_TAG => (SOCKET, 16),
                // Legacy server grammar does NOT skip unknown opening tags;
                // known fields nested in them are still read.
                _ => continue,
            };
            self.text(event)?;
            let recognized = self.effect(field.0)?;
            if field.0 != AUTH || recognized != 0 { seen |= field.1; }
        }
        for (bit, missing) in [(1,Error::Host),(2,Error::Port),(4,Error::User),(8,Error::Auth),(16,Error::Socket)] {
            if seen & bit == 0 { return Err(missing); }
        }
        self.effect(if incoming { FINISH_IMAP } else { FINISH_SMTP })?;
        Ok(true)
    }

    fn provider(&mut self, start: Event) -> Result<(), Error> {
        self.effect(OPEN)?;
        self.effect(BEGIN_PROVIDER)?;
        let (mut domain, mut incoming, mut outgoing) = (false, false, false);
        while let Some(event) = self.element(start)? {
            match event.kind() {
                DOMAIN_TAG => {
                    self.text(event)?;
                    domain |= self.effect(DOMAIN)? != 0;
                }
                INCOMING => incoming |= self.server(event, true)?,
                OUTGOING => outgoing |= self.server(event, false)?,
                _ if event.is_start() => self.skip(event)?,
                _ => {}
            }
        }
        if !domain { return Err(Error::Domain); }
        if !incoming { return Err(Error::Incoming); }
        if !outgoing { return Err(Error::Outgoing); }
        self.effect(PUBLISH)?;
        Ok(())
    }

    fn config(&mut self, start: Event) -> Result<(), Error> {
        self.effect(OPEN)?;
        let mut provider = false;
        while let Some(event) = self.element(start)? {
            match event.kind() {
                PROVIDER => { self.provider(event)?; provider = true; }
                _ if event.is_start() => self.skip(event)?,
                _ => {}
            }
        }
        if !provider { return Err(Error::Provider); }
        Ok(())
    }

    fn document(&mut self) -> Result<(), Error> {
        let mut config = false;
        loop {
            let event = self.next()?;
            match event.kind() {
                END_DOC => return if config { Ok(()) } else { Err(Error::Config) },
                CONFIG => { self.config(event)?; config = true; }
                _ if event.is_start() => self.skip(event)?,
                _ => {}
            }
        }
    }
}

/// Returns a structural diagnostic, zero on success, or -1 when a platform
/// action threw (the adapter must propagate the original exception).
pub fn parse(inspect: impl FnMut(i64) -> Option<i64>) -> i32 {
    Grammar(inspect).document().map_or_else(|error| error as i32, |()| 0)
}

#[cfg(test)]
mod tests {
    use super::*;
    use alloc::vec::Vec;

    fn run(events: &[(i64, u8)], incoming: bool) -> (i32, Vec<i64>) {
        let mut input = events.iter();
        let mut actions = Vec::new();
        let result = parse(|action| {
            if action == NEXT { return input.next().map(|&(depth, kind)| depth << 8 | i64::from(kind)); }
            actions.push(action);
            Some(if action == BEGIN_IMAP { i64::from(incoming) } else { 1 })
        });
        (result, actions)
    }

    #[test]
    fn outer_wrappers_skip_but_unknown_server_children_are_transparent() {
        let (out, effects) = run(&[
            (1, CONFIG), (2, OTHER_TAG), (3, PROVIDER), (3, END_TAG), (2, END_TAG),
            (2, PROVIDER), (3, DOMAIN_TAG), (4, TEXT), (3, END_TAG),
            (3, INCOMING), (4, OTHER_TAG), (5, HOST_TAG), (5, END_TAG), (4, END_TAG),
            (4, PORT_TAG), (4, END_TAG), (4, USER_TAG), (4, END_TAG),
            (4, AUTH_TAG), (4, END_TAG), (4, SOCKET_TAG), (4, END_TAG), (3, END_TAG),
            (3, OUTGOING), (4, HOST_TAG), (4, END_TAG), (4, PORT_TAG), (4, END_TAG),
            (4, USER_TAG), (4, END_TAG), (4, AUTH_TAG), (4, END_TAG),
            (4, SOCKET_TAG), (4, END_TAG), (3, END_TAG),
            (2, END_TAG), (1, END_TAG), (0, END_DOC),
        ], true);
        assert_eq!(out, 0);
        assert_eq!(effects.iter().filter(|&&effect| effect == BEGIN_PROVIDER).count(), 1);
        assert_eq!(effects.iter().filter(|&&effect| effect == HOST).count(), 2);
        assert!(effects.contains(&PUBLISH));
        let mut open = 0;
        let mut peak = 0;
        for effect in effects {
            if effect == OPEN { open += 1; peak = peak.max(open); }
            if effect == CLOSE { open -= 1; }
            assert!(open >= 0);
        }
        assert_eq!((open, peak), (0, 4));
    }

    #[test]
    fn error_priority_and_unsupported_server_skip_match_legacy_parser() {
        let events = [(1,CONFIG),(2,PROVIDER),(3,INCOMING),(4,USER_TAG),(5,OTHER_TAG),
            (5,END_TAG),(4,END_TAG),(3,END_TAG),(2,END_TAG),(1,END_TAG),(0,END_DOC)];
        assert_eq!(run(&events, true).0, Error::Text as i32);
        assert_eq!(run(&events, false).0, Error::Domain as i32);
        let missing = [(1,CONFIG),(2,PROVIDER),(3,INCOMING),(3,END_TAG)];
        assert_eq!(run(&missing, true).0, Error::Host as i32);
    }
}
