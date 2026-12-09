//! Plain-text HEADER quote for the selected local message.
use crate::{catalog::StockLabel, reader_envelope::Participant, App};

pub(super) fn single_line(text: &str) -> bool {
    !text.chars().any(|c| c.is_control() || matches!(c,'\u{2028}'|'\u{2029}'))
}

fn addresses(group: &[Participant]) -> Option<String> {
    let mut value=String::new();
    for person in group {
        if person.address.is_empty() || !single_line(&person.address) || !single_line(&person.name) { return None; }
        if !value.is_empty() { value.push_str(", "); }
        person.append_quote_address(&mut value);
    }
    (!value.is_empty()).then_some(value)
}

pub(super) fn body(app: &App, offer: &super::Offer, text: &str, ids: &[&str],
    date: impl FnOnce(i64)->Option<String>) -> Option<String> {
    if app.reader_header_key()!=Some(offer.key) { return None; }
    let envelope=app.reader_details(offer.key).ok()?;
    let store=app.store.as_ref()?;
    let fields=store.header_quote_fields(offer.key.folder,offer.key.id,envelope).ok()??;
    if fields.subject.as_deref().unwrap_or("") != offer.source.subject { return None; }
    let quote = format(&fields, text, ids, fields.sent_ms.and_then(date).as_deref());
    (app.reader_header_key()==Some(offer.key) && app.reader_page_current()
        && crate::draft::still_at(app.source_file.as_ref()?, &app.profile).ok()?).then_some(quote)
}

pub(super) fn format(fields: &crate::store::QuoteHeaders, text: &str, ids: &[&str], date: Option<&str>) -> String {
    let [from,to,cc] = fields.from_to_cc.each_ref().map(|group| addresses(group));
    let mut quote=String::from("\n");
    quote.push_str(StockLabel::QuoteSeparator.label(ids));
    quote.push('\n');
    for (label,value) in [(StockLabel::QuoteFrom,from.as_deref()),(StockLabel::QuoteDate,date.filter(|s| !s.is_empty())),
        (StockLabel::QuoteTo,to.as_deref()),(StockLabel::QuoteCc,cc.as_deref()),(StockLabel::QuoteSubject,fields.subject.as_deref())] {
        if let Some(value)=value.filter(|s|single_line(s)) {
            quote.push_str(label.label(ids));
            quote.push(' ');
            quote.push_str(value);
            quote.push('\n');
        }
    }
    quote.push('\n');
    quote.push_str(text);
    quote
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::tests::Fixture;

    #[test]
    fn header_uses_the_selected_physical_fields_and_preserves_the_body() {
        let f=Fixture::new(); f.populate();
        f.exec(c"ALTER TABLE messages ADD sender_list TEXT; ALTER TABLE messages ADD to_list TEXT;
            ALTER TABLE messages ADD cc_list TEXT; ALTER TABLE messages ADD bcc_list TEXT;
            UPDATE messages SET sender_list='from@example.invalid;'||char(1)||'A, B,'||char(1)||'other@example.invalid',
                to_list='one@example.invalid,'||char(1)||'two@example.invalid;'||char(1)||'Second',
                cc_list='cc@example.invalid',bcc_list='secret@example.invalid',subject='',date='0x10tail' WHERE id=10;
            UPDATE message_parts SET header=CAST('From: from@example.invalid'||char(13,10)||
                'Reply-To: route@example.invalid'||char(13,10)||'Bcc: hidden@example.invalid'||char(13,10) AS BLOB)");
        let mut app=App::open(&f.path());
        app.select_message(10);
        let offer=app.reply_offer(app.reader_header_key().unwrap()).unwrap();
        assert_eq!(offer.source.recipient,"route@example.invalid");
        let result=body(&app,&offer,"\tline\r\nlast\n",&[],|ms| { assert_eq!(ms,16);Some("date".into()) }).unwrap();
        assert_eq!(result,"\n-------- Original Message --------\nFrom: \"A, B\" <from@example.invalid>\nSent: date\nTo: one@example.invalid, Second <two@example.invalid>\nCc: cc@example.invalid\nSubject: \n\n\tline\r\nlast\n");
        f.exec(c"UPDATE messages SET subject=NULL,date=NULL,cc_list='unsafe@example.invalid;'||char(1)||'split'||char(10)||'line' WHERE id=10");
        assert!(body(&app,&offer,"old",&[],|_|None).is_none());
        app.reload(); app.select_message(10);
        let fresh=app.reply_offer(app.reader_header_key().unwrap()).unwrap();
        let result=body(&app,&fresh,"body",&["fr"],|ms| { assert_eq!(ms,0); Some("epoch".into()) }).unwrap();
        assert_eq!(result,"\n-------- Courriel initial --------\nDe : \"A, B\" <from@example.invalid>\nEnvoyé : epoch\nÀ : one@example.invalid, Second <two@example.invalid>\nObjet : \n\nbody");
        assert!(body(&app,&offer,"old",&[],|_|None).is_none());
    }

    #[test]
    fn admitted_legacy_message_quotes_original_envelope_without_using_export_timestamp() {
        let f=Fixture::new(); f.populate();
        f.exec(c"ALTER TABLE folders RENAME TO original_folders;
            CREATE VIEW folders AS SELECT id,name,server_id,visible,type FROM original_folders;
            ALTER TABLE messages ADD to_list TEXT;
            UPDATE messages SET to_list='unverified@example.invalid',date=999 WHERE id=10;
            UPDATE message_parts SET header=CAST('From: original@example.invalid'||char(13,10)||
                'To: actual@example.invalid'||char(13,10)||'Reply-To: route@example.invalid'||char(13,10) AS BLOB)");
        let mut app=App::open(&f.path());
        app.select_message(10);
        let offer=app.reply_offer(app.reader_header_key().unwrap()).unwrap();
        assert_eq!(app.reply_draft(&offer).unwrap().fields().to,"route@example.invalid");
        let draft=app.reply_draft_styled(&offer,super::super::QuoteStyle::Header,&[],|_|panic!("no original Date")).unwrap();
        assert_eq!(draft.fields().to,"route@example.invalid");
        assert_eq!(draft.fields().body,"\n-------- Original Message --------\nFrom: original@example.invalid\nTo: actual@example.invalid\nSubject: Fixture subject\n\nFixture body.");
        f.exec(c"UPDATE message_parts SET data=x'78'");
        assert!(app.reply_draft_styled(&offer,super::super::QuoteStyle::Header,&[],|_|None).is_none());
    }

}
