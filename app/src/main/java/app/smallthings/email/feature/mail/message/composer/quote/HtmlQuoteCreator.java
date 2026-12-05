package app.smallthings.email.legacy.message.quote;


import app.smallthings.email.legacy.CoreResourceProvider;
import app.smallthings.email.compat.legacy.di.DI;
import app.smallthings.email.legacy.message.html.HTMLTag;
import app.smallthings.email.core.android.account.QuoteStyle;
import app.smallthings.email.legacy.mail.Address;
import app.smallthings.email.legacy.mail.Message;
import app.smallthings.email.legacy.mail.Message.RecipientType;
import app.smallthings.email.legacy.message.html.HtmlConverter;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.parser.Parser;


public class HtmlQuoteCreator {
    private static final String PREFIX_OPEN = "<div class=\"gmail_quote\">";
    private static final String PREFIX_CLOSE = "</blockquote></div>";

    // HTML bits to insert as appropriate
    // TODO is it safe to assume utf-8 here?
    private static final String FIND_INSERTION_POINT_HTML_CONTENT = "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\">\r\n<html>";
    private static final String FIND_INSERTION_POINT_HTML_END_CONTENT = "</html>";
    private static final String FIND_INSERTION_POINT_HEAD_CONTENT = "<head><meta content=\"text/html; charset=utf-8\" http-equiv=\"Content-Type\"></head>";
    private static final int ADD_HEAD = 1;
    private static final int WRAP_FRAGMENT = 2;


    public static InsertableHtmlContent restoreDraftQuote(String quoted, int bodyOffset, Integer footerOffset,
            QuoteStyle style) {
        InsertableHtmlContent content = new InsertableHtmlContent();
        content.setQuotedContent(new StringBuilder(quoted));
        int header = bodyOffset;
        // Legacy bottom-posted PREFIX drafts recorded the reply at the generated wrapper's footer.
        // Recover only a matching, explicitly closed wrapper. Never serialize or normalize the original HTML.
        if (style == QuoteStyle.PREFIX && footerOffset != null && bodyOffset == footerOffset &&
                quoted.startsWith(PREFIX_CLOSE, bodyOffset - PREFIX_CLOSE.length())) {
            Document document = Parser.htmlParser().setTrackPosition(true).parseInput(quoted, "");
            for (Element wrapper : document.select("div.gmail_quote")) {
                Element block = wrapper.lastElementChild();
                if (wrapper.endSourceRange().endPos() == bodyOffset &&
                        quoted.startsWith(PREFIX_OPEN, wrapper.sourceRange().startPos()) &&
                        block != null && block.normalName().equals("blockquote") && block.hasClass("gmail_quote") &&
                        block.endSourceRange().startPos() == bodyOffset - PREFIX_CLOSE.length() &&
                        block.endSourceRange().endPos() == wrapper.endSourceRange().startPos() &&
                        wrapper.endSourceRange().startPos() < bodyOffset) {
                    header = wrapper.sourceRange().startPos();
                    break;
                }
            }
        }
        content.setHeaderInsertionPoint(header);
        content.setFooterInsertionPoint(footerOffset != null ? footerOffset : bodyOffset);
        return content;
    }

    /**
     * Add quoting markup to a HTML message.
     * @param originalMessage Metadata for message being quoted.
     * @param messageBody Text of the message to be quoted.
     * @param quoteStyle Style of quoting.
     * @return Modified insertable message.
     */
    public static InsertableHtmlContent quoteOriginalHtmlMessage(Message originalMessage,
            String messageBody, QuoteStyle quoteStyle, boolean hideTimeZone) {
        CoreResourceProvider resourceProvider = DI.get(CoreResourceProvider.class);
        InsertableHtmlContent insertable = findInsertionPoints(messageBody);

        String sentDate = new QuoteDateFormatter().format(originalMessage.getSentDate(), hideTimeZone);
        String fromAddress = Address.toString(originalMessage.getFrom());
        if (quoteStyle == QuoteStyle.PREFIX) {
            StringBuilder header = new StringBuilder();
            header.append(PREFIX_OPEN);
            if (sentDate.length() != 0) {
                String replyHeader = resourceProvider.replyHeader(fromAddress, sentDate);
                header.append(HtmlConverter.textToHtmlFragment(replyHeader));
            } else {
                String replyHeader = resourceProvider.replyHeader(fromAddress);
                header.append(HtmlConverter.textToHtmlFragment(replyHeader));
            }
            header.append("<blockquote class=\"gmail_quote\" " +
                    "style=\"margin: 0pt 0pt 0pt 0.8ex; border-left: 1px solid rgb(204, 204, 204); padding-left: 1ex;\">\r\n");

            insertable.insertIntoQuotedHeader(header.toString());
            insertable.insertIntoQuotedFooter(PREFIX_CLOSE);
        } else if (quoteStyle == QuoteStyle.HEADER) {

            HTMLTag span = HTMLTag.SPAN; //Fixes #9236

            StringBuilder header = new StringBuilder();
            header.append("<div style='font-size:10.0pt;font-family:\"Tahoma\",\"sans-serif\";padding:3.0pt 0in 0in 0in'>\r\n");
            header.append("<hr style='border:none;border-top:solid #E1E1E1 1.0pt'>\r\n"); // This gets converted into a horizontal line during html to text conversion.
            if (originalMessage.getFrom() != null && fromAddress.length() != 0) {
                header.append("<b>").append(resourceProvider.messageHeaderFrom()).append("</b> ")
                        .append(HtmlConverter.textToHtmlFragment(fromAddress, span))
                        .append("<br>\r\n");
            }
            if (sentDate.length() != 0) {
                header.append("<b>").append(resourceProvider.messageHeaderDate()).append("</b> ")
                        .append(sentDate)
                        .append("<br>\r\n");
            }
            if (originalMessage.getRecipients(RecipientType.TO) != null && originalMessage.getRecipients(RecipientType.TO).length != 0) {
                header.append("<b>").append(resourceProvider.messageHeaderTo()).append("</b> ")
                        .append(HtmlConverter.textToHtmlFragment(Address.toString(originalMessage.getRecipients(RecipientType.TO)),
                            span))
                        .append("<br>\r\n");
            }
            if (originalMessage.getRecipients(RecipientType.CC) != null && originalMessage.getRecipients(RecipientType.CC).length != 0) {
                header.append("<b>").append(resourceProvider.messageHeaderCc()).append("</b> ")
                        .append(HtmlConverter.textToHtmlFragment(Address.toString(originalMessage.getRecipients(RecipientType.CC)), span))
                        .append("<br>\r\n");
            }
            if (originalMessage.getSubject() != null) {
                header.append("<b>").append(resourceProvider.messageHeaderSubject()).append("</b> ")
                        .append(HtmlConverter.textToHtmlFragment(originalMessage.getSubject(), span))
                        .append("<br>\r\n");
            }
            header.append("</div>\r\n");
            header.append("<br>\r\n");

            insertable.insertIntoQuotedHeader(header.toString());
        }

        return insertable;
    }

    /**
     * <p>Find the start and end positions of the HTML in the string. This should be the very top
     * and bottom of the displayable message. It returns a {@link InsertableHtmlContent}, which
     * contains both the insertion points and potentially modified HTML. The modified HTML should be
     * used in place of the HTML in the original message.</p>
     *
     * <p>This method loosely mimics the HTML forward/reply behavior of BlackBerry OS 4.5/BIS 2.5,
     * which in turn mimics Outlook 2003 (as best I can tell).</p>
     *
     * @param content Content to examine for HTML insertion points
     * @return Insertion points and HTML to use for insertion.
     */
    private static InsertableHtmlContent findInsertionPoints(final String content) {
        InsertableHtmlContent insertable = new InsertableHtmlContent();

        if (content == null || content.isEmpty()) return insertable;

        int[] plan = ComposeQuote.insertionPoints(content);
        int header = plan[1];
        int footer = plan[2];
        StringBuilder quoted = new StringBuilder(content);
        if (plan[0] == ADD_HEAD) {
            quoted.insert(header, FIND_INSERTION_POINT_HEAD_CONTENT);
            if (footer >= header) footer += FIND_INSERTION_POINT_HEAD_CONTENT.length();
            header += FIND_INSERTION_POINT_HEAD_CONTENT.length();
        } else if (plan[0] == WRAP_FRAGMENT) {
            String preamble = FIND_INSERTION_POINT_HTML_CONTENT + FIND_INSERTION_POINT_HEAD_CONTENT;
            quoted.insert(0, preamble);
            quoted.append(FIND_INSERTION_POINT_HTML_END_CONTENT);
            header = preamble.length();
            footer += preamble.length();
        }

        insertable.setQuotedContent(quoted);
        insertable.setHeaderInsertionPoint(header);
        insertable.setFooterInsertionPoint(footer);
        return insertable;
    }
}
