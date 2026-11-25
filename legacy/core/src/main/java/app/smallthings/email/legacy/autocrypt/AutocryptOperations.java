package app.smallthings.email.legacy.autocrypt;


import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;

import android.content.Intent;
import android.os.Bundle;
import androidx.annotation.Nullable;

import app.smallthings.email.legacy.mail.Address;
import app.smallthings.email.legacy.mail.Message;
import app.smallthings.email.legacy.mail.Message.RecipientType;
import app.smallthings.email.legacy.mail.internet.MimeBodyPart;
import app.smallthings.email.legacy.mail.internet.MimeUtility;
import org.openintents.openpgp.AutocryptPeerUpdate;
import org.openintents.openpgp.util.OpenPgpApi;


public class AutocryptOperations {
    private final AutocryptHeaderParser autocryptHeaderParser;
    private final AutocryptGossipHeaderParser autocryptGossipHeaderParser;


    public static AutocryptOperations getInstance() {
        final AutocryptHeaderParser autocryptHeaderParser = AutocryptHeaderParser.INSTANCE;
        final AutocryptGossipHeaderParser autocryptGossipHeaderParser = AutocryptGossipHeaderParser.INSTANCE;
        return new AutocryptOperations(autocryptHeaderParser, autocryptGossipHeaderParser);
    }


    private AutocryptOperations(AutocryptHeaderParser autocryptHeaderParser,
            AutocryptGossipHeaderParser autocryptGossipHeaderParser) {
        this.autocryptHeaderParser = autocryptHeaderParser;
        this.autocryptGossipHeaderParser = autocryptGossipHeaderParser;
    }

    public boolean addAutocryptPeerUpdateToIntentIfPresent(Message currentMessage, Intent intent) {
        AutocryptHeader autocryptHeader = autocryptHeaderParser.getValidAutocryptHeader(currentMessage);
        if (autocryptHeader == null) {
            return false;
        }

        // The advisory key is bound to a single From author, excluding the generic Sender fallback.
        String[] fromHeaders = currentMessage.getHeader("From");
        if (fromHeaders == null || fromHeaders.length != 1) {
            return false;
        }
        Address[] from = Address.parse(MimeUtility.unfold(fromHeaders[0]));
        if (from.length != 1) {
            return false;
        }
        String messageFromAddress = from[0].getAddress();
        if (!autocryptHeader.getAddr().equalsIgnoreCase(messageFromAddress)) {
            return false;
        }

        Date effectiveDate = getEffectiveDate(currentMessage);
        if (effectiveDate == null) {
            return false;
        }

        AutocryptPeerUpdate data = AutocryptPeerUpdate.create(
            autocryptHeader.getKeyData(), effectiveDate, autocryptHeader.isPreferEncryptMutual());
        intent.putExtra(OpenPgpApi.EXTRA_AUTOCRYPT_PEER_ID, messageFromAddress);
        intent.putExtra(OpenPgpApi.EXTRA_AUTOCRYPT_PEER_UPDATE, data);
        return true;
    }

    public boolean addAutocryptGossipUpdateToIntentIfPresent(Message message, MimeBodyPart decryptedPart, Intent intent) {
        Bundle updates = createGossipUpdateBundle(message, decryptedPart);

        if (updates == null) {
            return false;
        }

        intent.putExtra(OpenPgpApi.EXTRA_AUTOCRYPT_PEER_GOSSIP_UPDATES, updates);
        return true;
    }

    @Nullable
    private Bundle createGossipUpdateBundle(Message message, MimeBodyPart decryptedPart) {
        List<String> gossipAcceptedAddresses = getGossipAcceptedAddresses(message);
        if (gossipAcceptedAddresses.isEmpty()) {
            return null;
        }

        List<AutocryptGossipHeader> autocryptGossipHeaders =
                autocryptGossipHeaderParser.getAllAutocryptGossipHeaders(decryptedPart);
        if (autocryptGossipHeaders.isEmpty()) {
            return null;
        }

        Date effectiveDate = getEffectiveDate(message);
        return effectiveDate == null ? null :
                createGossipUpdateBundle(gossipAcceptedAddresses, autocryptGossipHeaders, effectiveDate);
    }

    /** Prefer the sent date, capped by the local received date; without that bound skip the optional update. */
    @Nullable
    private static Date getEffectiveDate(Message message) {
        Date internalDate = message.getInternalDate();
        if (internalDate == null) {
            return null;
        }
        Date sentDate = message.getSentDate();
        return sentDate != null && sentDate.before(internalDate) ? sentDate : internalDate;
    }

    @Nullable
    private Bundle createGossipUpdateBundle(List<String> gossipAcceptedAddresses,
            List<AutocryptGossipHeader> autocryptGossipHeaders, Date effectiveDate) {
        Bundle updates = new Bundle();
        for (AutocryptGossipHeader autocryptGossipHeader : autocryptGossipHeaders) {
            String normalizedAddress = autocryptGossipHeader.addr.toLowerCase(Locale.ROOT);
            boolean isAcceptedAddress = gossipAcceptedAddresses.contains(normalizedAddress);
            if (!isAcceptedAddress) {
                continue;
            }

            AutocryptPeerUpdate update = AutocryptPeerUpdate.create(autocryptGossipHeader.keyData, effectiveDate, false);
            updates.putParcelable(autocryptGossipHeader.addr, update);
        }
        if (updates.isEmpty()) {
            return null;
        }
        return updates;
    }

    private List<String> getGossipAcceptedAddresses(Message message) {
        ArrayList<String> result = new ArrayList<>();

        addRecipientsToList(result, message, RecipientType.TO);
        addRecipientsToList(result, message, RecipientType.CC);
        removeRecipientsFromList(result, message, RecipientType.DELIVERED_TO);

        return Collections.unmodifiableList(result);
    }

    private void addRecipientsToList(ArrayList<String> result, Message message, RecipientType recipientType) {
        for (Address address : message.getRecipients(recipientType)) {
            String addr = address.getAddress();
            if (addr != null) {
                result.add(addr.toLowerCase(Locale.ROOT));
            }
        }
    }

    private void removeRecipientsFromList(ArrayList<String> result, Message message, RecipientType recipientType) {
        for (Address address : message.getRecipients(recipientType)) {
            String addr = address.getAddress();
            if (addr != null) {
                String normalizedAddress = addr.toLowerCase(Locale.ROOT);
                result.removeIf(normalizedAddress::equals);
            }
        }
    }

    public boolean hasAutocryptHeader(Message currentMessage) {
        return currentMessage.getHeader(AutocryptHeader.AUTOCRYPT_HEADER).length > 0;
    }

    public boolean hasAutocryptGossipHeader(MimeBodyPart part) {
        return part.getHeader(AutocryptGossipHeader.AUTOCRYPT_GOSSIP_HEADER).length > 0;
    }

    public void addAutocryptHeaderToMessage(Message message, byte[] keyData,
            String autocryptAddress, boolean preferEncryptMutual) {
        AutocryptHeader autocryptHeader = new AutocryptHeader(
                Collections.<String,String>emptyMap(), autocryptAddress, keyData, preferEncryptMutual);
        String rawAutocryptHeader = autocryptHeader.toRawHeaderString();

        message.addRawHeader(AutocryptHeader.AUTOCRYPT_HEADER, rawAutocryptHeader);
    }

    public void addAutocryptGossipHeaderToPart(MimeBodyPart part, byte[] keyData, String autocryptAddress) {
        AutocryptGossipHeader autocryptGossipHeader = new AutocryptGossipHeader(autocryptAddress, keyData);
        String rawAutocryptHeader = autocryptGossipHeader.toRawHeaderString();

        part.addRawHeader(AutocryptGossipHeader.AUTOCRYPT_GOSSIP_HEADER, rawAutocryptHeader);
    }
}
