package app.smallthings.email.legacy.helper;


import java.util.ArrayList;
import java.util.List;

import androidx.annotation.VisibleForTesting;
import app.smallthings.email.backend.MailNativeLibrary;
import app.smallthings.email.legacy.mail.Address;
import app.smallthings.email.legacy.mail.Message;
import app.smallthings.email.legacy.mail.Message.RecipientType;
import app.smallthings.email.core.android.account.LegacyAccount;


public class ReplyToParser {
    private static native Address[] candidate(Address[] reply, Address[] list, Address[] from);
    private static native boolean expand(Rows rows, boolean probe, int initial, int from, int to, int cc);

    private Address[] initial(Message message, LegacyAccount account) {
        MailNativeLibrary.INSTANCE.load();
        Address[] selected = candidate(message.getReplyTo(), ListHeaders.getListPostAddresses(message), message.getFrom());
        return account.isAnIdentity(selected) ? message.getRecipients(RecipientType.TO) : selected;
    }

    public ReplyToAddresses getRecipientsToReplyTo(Message message, LegacyAccount account) {
        return new ReplyToAddresses(initial(message, account));
    }

    public boolean hasMultipleReplyAllRecipients(Message message, LegacyAccount account, ReplyToAddresses replyTo) {
        MailNativeLibrary.INSTANCE.load();
        if (replyTo.to.length > 1) return true;
        return new Rows(message, account, replyTo.to).visit(true);
    }

    public ReplyToAddresses getRecipientsToReplyAllTo(Message message, LegacyAccount account) {
        Rows rows = new Rows(message, account, initial(message, account));
        rows.to = new ArrayList<>();
        rows.cc = new ArrayList<>();
        rows.visit(false);
        return new ReplyToAddresses(rows.to, rows.cc);
    }

    // Synchronous borrowed adapters. Retain the exact original Address
    // objects, including personal-name spelling and null-vs-empty identity.
    private static final class Rows {
        private final LegacyAccount account;
        private final Address[][] groups;
        private List<Address> to;
        private List<Address> cc;

        Rows(Message message, LegacyAccount account, Address[] first) {
            this.account = account;
            groups = new Address[][] {first, message.getFrom(), message.getRecipients(RecipientType.TO),
                    message.getRecipients(RecipientType.CC)};
        }

        boolean visit(boolean probe) {
            return expand(this, probe, groups[0].length, groups[1].length, groups[2].length, groups[3].length);
        }

        private String key(int group, int index, boolean name) {
            Address address = groups[group][index];
            if (name) return address.getPersonal();
            return group != 0 && account.isAnIdentity(address) ? null : address.getAddress();
        }

        private void add(int group, int index, boolean copy) {
            (copy ? cc : to).add(groups[group][index]);
        }
    }

    public static class ReplyToAddresses {
        public final Address[] to;
        public final Address[] cc;

        @VisibleForTesting
        public ReplyToAddresses(List<Address> toAddresses, List<Address> ccAddresses) {
            to = toAddresses.toArray(new Address[toAddresses.size()]);
            cc = ccAddresses.toArray(new Address[ccAddresses.size()]);
        }

        @VisibleForTesting
        public ReplyToAddresses(Address[] toAddresses) {
            to = toAddresses;
            cc = new Address[0];
        }
    }

}
