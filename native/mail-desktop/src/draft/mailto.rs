//! Only open links that the local unsent draft store can faithfully represent.
use super::DraftFields;

pub(crate) fn fields(link: &str) -> Result<DraftFields, &'static str> {
    let link = mail_backend::draft::mailto::parse(link)?;
    if link.in_reply_to_header.is_some() {
        return Err("This desktop composer cannot open threaded mailto replies yet.");
    }
    Ok(link.fields)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn unsupported_threading_does_not_get_silently_dropped() {
        assert!(fields("mailto:a@example.invalid?in-reply-to=%3Ct%40example.invalid%3E").is_err());
        assert_eq!(fields("mailto:a@example.invalid?in-reply-to=&subject=Review").unwrap().subject, "Review");
    }
}
