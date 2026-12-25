//! Android's quoted-reply attribution, from the selected Mail catalog. User
//! values are opaque arguments: even a sender literally named "%d" stays "%d".
use crate::catalog::StockLabel;

pub(crate) fn caption(ids: &[&str], author: &str, date: Option<&str>) -> Option<String> {
    if author.is_empty() { return None; }
    let date = date.filter(|s| !s.is_empty());
    let label = if date.is_some() { StockLabel::ReplyHeaderWithDate } else { StockLabel::ReplyHeader };
    let mut parts = label.label(ids).split('%');
    let mut result = parts.next()?.to_owned();
    for part in parts {
        if let Some(rest) = part.strip_prefix('a') {
            result.push_str(author);
            result.push_str(rest);
        } else {
            let rest = part.strip_prefix('d')?;
            result.push_str(date?);
            result.push_str(rest);
        }
    }
    Some(result)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn android_slots_respect_translation_order_and_keep_values_literal() {
        assert_eq!(caption(&["en"], "A", Some("B")).as_deref(), Some("On B, A wrote:"));
        assert_eq!(caption(&["gd"], "%1$s %d", Some("%a")).as_deref(), Some("Sgrìobh %1$s %d %a:"));
        assert_eq!(caption(&["br"], "A", Some("B")).as_deref(), Some("D'an/arB eo bet skrivet gant A:"));
        assert_eq!(caption(&["he"], "A", None).as_deref(), Some("A כתב:"));
        assert_eq!(caption(&["x-missing", "fr"], "A", Some("")).as_deref(), Some("A a écrit :"));
        assert_eq!(caption(&[], "A", None).as_deref(), Some("A wrote:"));
        assert_eq!(caption(&[], "", Some("B")), None);
    }
}
