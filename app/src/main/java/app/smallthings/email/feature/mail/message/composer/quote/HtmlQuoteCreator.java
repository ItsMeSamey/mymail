package app.smallthings.email.legacy.message.quote;


import app.smallthings.email.legacy.CoreResourceProvider;
import app.smallthings.email.compat.legacy.di.DI;
import app.smallthings.email.core.android.account.QuoteStyle;
import app.smallthings.email.legacy.mail.Message;


public class HtmlQuoteCreator {
    public static InsertableHtmlContent quoteOriginalHtmlMessage(Message originalMessage,
            String messageBody, QuoteStyle quoteStyle, boolean hideTimeZone) {
        CoreResourceProvider resourceProvider = DI.get(CoreResourceProvider.class);
        return new ComposeQuote(new QuoteDateFormatter(), resourceProvider)
                .prepare(originalMessage, quoteStyle, hideTimeZone).html(messageBody);
    }
}
