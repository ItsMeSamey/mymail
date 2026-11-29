package app.smallthings.email.legacy.helper;


import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;

import androidx.annotation.VisibleForTesting;
import app.smallthings.email.legacy.mail.Address;
import app.smallthings.email.legacy.mail.Message;
import app.smallthings.email.legacy.mail.Message.RecipientType;
import app.smallthings.email.core.android.account.LegacyAccount;


public class ReplyToParser {

    public ReplyToAddresses getRecipientsToReplyTo(Message message, LegacyAccount account) {
        Address[] candidateAddress;

        Address[] replyToAddresses = message.getReplyTo();
        Address[] listPostAddresses = ListHeaders.getListPostAddresses(message);
        Address[] fromAddresses = message.getFrom();

        if (replyToAddresses.length > 0) {
            candidateAddress = replyToAddresses;
        } else if (listPostAddresses.length > 0) {
            candidateAddress = listPostAddresses;
        } else {
            candidateAddress = fromAddresses;
        }

        boolean replyToAddressIsUserIdentity = account.isAnIdentity(candidateAddress);
        if (replyToAddressIsUserIdentity) {
            candidateAddress = message.getRecipients(RecipientType.TO);
        }

        return new ReplyToAddresses(candidateAddress);
    }

    /** Checks action availability using the same initial recipients and filtering as reply-all composition. */
    public boolean hasMultipleReplyAllRecipients(Message message, LegacyAccount account, ReplyToAddresses replyTo) {
        Address[] initial = replyTo.to;
        // Composition keeps every initial recipient, including duplicates.
        if (initial.length > 1) return true;

        Address first = initial.length == 1 ? initial[0] : null;
        Address[][] recipientGroups = {
            message.getFrom(),
            message.getRecipients(RecipientType.TO),
            message.getRecipients(RecipientType.CC)
        };
        for (Address[] recipients : recipientGroups) {
            for (Address address : recipients) {
                if (address.equals(first) || account.isAnIdentity(address)) continue;
                if (first != null) return true;
                first = address;
            }
        }
        return false;
    }

    public ReplyToAddresses getRecipientsToReplyAllTo(Message message, LegacyAccount account) {
        List<Address> replyToAddresses = Arrays.asList(getRecipientsToReplyTo(message, account).to);

        HashSet<Address> alreadyAddedAddresses = new HashSet<>(replyToAddresses);
        ArrayList<Address> toAddresses = new ArrayList<>(replyToAddresses);
        ArrayList<Address> ccAddresses = new ArrayList<>();

        for (Address address : message.getFrom()) {
            if (!alreadyAddedAddresses.contains(address) && !account.isAnIdentity(address)) {
                toAddresses.add(address);
                alreadyAddedAddresses.add(address);
            }
        }

        for (Address address : message.getRecipients(RecipientType.TO)) {
            if (!alreadyAddedAddresses.contains(address) && !account.isAnIdentity(address)) {
                toAddresses.add(address);
                alreadyAddedAddresses.add(address);
            }
        }

        for (Address address : message.getRecipients(RecipientType.CC)) {
            if (!alreadyAddedAddresses.contains(address) && !account.isAnIdentity(address)) {
                ccAddresses.add(address);
                alreadyAddedAddresses.add(address);
            }
        }

        return new ReplyToAddresses(toAddresses, ccAddresses);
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
