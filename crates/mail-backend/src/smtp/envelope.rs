//! Build SMTP paths before writing the first command. Android owns the socket,
//! pipelining, and the uncertainty boundary after the DATA terminator.
use alloc::{string::String, vec::Vec};
use io_smtp::rfc5321::{
    mail::SmtpMailCommand,
    rcpt::SmtpRcptCommand,
    types::{
        atom::Atom, domain::Domain, local_part::LocalPart, mailbox::Mailbox, parameter::Parameter,
    },
};

pub fn command(units: &[u16], sender: bool, utf8: bool, eight_bit: bool) -> Option<String> {
    let address = String::from_utf16(units).ok()?;
    if address.chars().any(char::is_control) {
        return None;
    }
    let (local, domain) = address.rsplit_once('@')?;
    // Validate literals separately because the shared DNS parser excludes them.
    let validation_domain = if domain.starts_with('[') {
        let ip = domain.strip_prefix('[')?.strip_suffix(']')?;
        if ip.get(..5).is_some_and(|p| p.eq_ignore_ascii_case("IPv6:")) {
            ip[5..].parse::<core::net::Ipv6Addr>().ok()?;
        } else {
            ip.parse::<core::net::Ipv4Addr>().ok()?;
        }
        "example.org"
    } else {
        domain
    };
    let ascii: Vec<_> = local
        .chars()
        .chain(core::iter::once('@'))
        .chain(validation_domain.chars())
        .map(|c| if c.is_ascii() { c as u16 } else { b'x' as u16 })
        .collect();
    crate::mailbox::parse(&ascii, crate::mailbox::Config::RELAXED, |_, _, _| ()).ok()?;
    let path = Mailbox {
        local_part: LocalPart(local.into()),
        domain: Domain(domain.into()).into(),
    };
    let mut bytes: Vec<u8> = if sender {
        let mut parameters = Vec::new();
        if utf8 {
            parameters.push(Parameter {
                keyword: Atom::parse(b"SMTPUTF8").ok()?,
                value: None,
            });
        }
        if eight_bit {
            parameters.push(Parameter {
                keyword: Atom::parse(b"BODY").ok()?,
                value: Some("8BITMIME".into()),
            });
        }
        SmtpMailCommand {
            reverse_path: path.into(),
            parameters,
        }
        .into()
    } else {
        SmtpRcptCommand {
            forward_path: path.into(),
            parameters: Vec::new(),
        }
        .into()
    };
    if !bytes.ends_with(b"\r\n") {
        return None;
    }
    bytes.truncate(bytes.len() - 2);
    String::from_utf8(bytes).ok()
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn paths_are_data_and_options_only_apply_to_sender() {
        let render = |address: &str, sender, utf8| {
            command(
                &address.encode_utf16().collect::<Vec<_>>(),
                sender,
                utf8,
                true,
            )
        };
        assert_eq!(
            render("a%z@example.org", true, true).as_deref(),
            Some("MAIL FROM:<a%z@example.org> SMTPUTF8 BODY=8BITMIME")
        );
        assert_eq!(
            render("é@example.org", false, true).as_deref(),
            Some("RCPT TO:<é@example.org>")
        );
        assert_eq!(
            render("user@dømi.example", false, false).as_deref(),
            Some("RCPT TO:<user@dømi.example>")
        );
        assert_eq!(
            render("u@[IPv6:::1]", false, false).as_deref(),
            Some("RCPT TO:<u@[IPv6:::1]>")
        );
        assert!(render("u@[invalid]", false, false).is_none());
        assert!(render("a@example.org>\r\nDATA", false, true).is_none());
        assert!(render("x@example.org> SIZE=5", true, true).is_none());
    }
}
