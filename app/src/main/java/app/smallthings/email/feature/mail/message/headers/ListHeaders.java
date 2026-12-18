package app.smallthings.email.legacy.helper;

import java.util.ArrayList;
import java.util.List;

import app.smallthings.email.legacy.mail.Address;
import app.smallthings.email.legacy.mail.Message;


/**
 * Intended to cover:
 *
 * RFC 2369
 * The Use of URLs as Meta-Syntax for Core Mail List Commands
 * and their Transport through Message Header Fields
 * https://www.ietf.org/rfc/rfc2369.txt
 *
 * This is the following fields:
 *
 * List-Help
 * List-Subscribe
 * List-Unsubscribe
 * List-Post
 * List-Owner
 * List-Archive
 *
 * Currently only provides a utility method for List-Post
 **/
public class ListHeaders {
    public static final String LIST_POST_HEADER = "List-Post";

    public static Address[] getListPostAddresses(Message message) {
        String[] headerValues = message.getHeader(LIST_POST_HEADER);
        if (headerValues.length < 1) {
            return new Address[0];
        }

        List<Address> listPostAddresses = new ArrayList<>();
        for (String headerValue : headerValues) {
            Address address = MailTo.listPost(headerValue);
            if (address != null) {
                listPostAddresses.add(address);
            }
        }

        return listPostAddresses.toArray(new Address[listPostAddresses.size()]);
    }
}
