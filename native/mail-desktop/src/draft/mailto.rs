//! Only open links that the local unsent draft store can faithfully represent.
use super::DraftFields;

pub(crate) fn fields(link: &str) -> Result<DraftFields, &'static str> {
    let link = mail_backend::draft::mailto::parse(link)?;
    if link.in_reply_to.is_some() {
        return Err("This desktop composer cannot open threaded mailto replies yet.");
    }
    Ok(link.fields)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn malformed_thread_header_still_opens_an_ordinary_editable_draft() {
        let f = fields("mailto:a@example.invalid?subject=Review&in-reply-to=%3Ca%40b%3Ejunk&body=notes").unwrap();
        assert_eq!(f.to, "a@example.invalid");
        assert_eq!(f.subject, "Review");
        assert_eq!(f.body, "notes");
        assert!(fields("mailto:a?in-reply-to=%3Cfirst%40example%3E%20%3Csecond%40example%3E").is_err());
    }

    #[test]
    fn unsupported_threading_does_not_get_silently_dropped() {
        assert!(fields("mailto:a@example.invalid?in-reply-to=%3Ct%40example.invalid%3E").is_err());
        assert_eq!(fields("mailto:a@example.invalid?in-reply-to=&subject=Review").unwrap().subject, "Review");
    }
}
