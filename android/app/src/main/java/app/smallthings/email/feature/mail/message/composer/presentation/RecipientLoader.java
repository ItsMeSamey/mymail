package app.smallthings.email.legacy.activity.compose;


import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

import android.Manifest;
import android.content.ContentResolver;
import android.content.Context;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.provider.ContactsContract;
import android.provider.ContactsContract.CommonDataKinds.Email;
import android.provider.ContactsContract.Contacts;
import android.provider.ContactsContract.Contacts.Data;
import androidx.loader.content.AsyncTaskLoader;
import androidx.core.content.ContextCompat;

import app.smallthings.email.android.R;
import app.smallthings.email.legacy.mail.Address;
import app.smallthings.email.legacy.view.RecipientSelectView.Recipient;
import app.smallthings.email.legacy.view.RecipientSelectView.RecipientCryptoStatus;
import org.apache.james.mime4j.util.CharsetUtil;
import app.smallthings.email.legacy.logging.Log;

import static java.lang.String.CASE_INSENSITIVE_ORDER;


public class RecipientLoader extends AsyncTaskLoader<List<Recipient>> {
    private static final String TAG = "RecipientLoader";

    /*
     * Indexes of the fields in the projection. This must match the order in {@link #PROJECTION}.
     */
    private static final int INDEX_NAME = 1;
    private static final int INDEX_LOOKUP_KEY = 2;
    private static final int INDEX_EMAIL = 3;
    private static final int INDEX_EMAIL_TYPE = 4;
    private static final int INDEX_EMAIL_CUSTOM_LABEL = 5;
    private static final int INDEX_CONTACT_ID = 6;
    private static final int INDEX_PHOTO_URI = 7;
    private static final int INDEX_TIMES_CONTACTED = 8;
    private static final int INDEX_KEY_PRIMARY = 9;
    private static final int INDEX_STARRED = 10;

    private static final String[] PROJECTION = {
            ContactsContract.CommonDataKinds.Email._ID,
            ContactsContract.Contacts.DISPLAY_NAME_PRIMARY,
            ContactsContract.Contacts.LOOKUP_KEY,
            ContactsContract.CommonDataKinds.Email.DATA,
            ContactsContract.CommonDataKinds.Email.TYPE,
            ContactsContract.CommonDataKinds.Email.LABEL,
            ContactsContract.CommonDataKinds.Email.CONTACT_ID,
            ContactsContract.Contacts.PHOTO_THUMBNAIL_URI,
            ContactsContract.CommonDataKinds.Email.TIMES_CONTACTED,
            ContactsContract.Contacts.SORT_KEY_PRIMARY,
            ContactsContract.Contacts.STARRED,
    };

    private static final String SORT_ORDER = "" +
            ContactsContract.CommonDataKinds.Email.TIMES_CONTACTED + " DESC, " +
            ContactsContract.Contacts.SORT_KEY_PRIMARY + "," +
            ContactsContract.CommonDataKinds.Email.IS_SUPER_PRIMARY + " DESC, " +
            ContactsContract.CommonDataKinds.Email.IS_PRIMARY + " DESC, " +
            ContactsContract.Contacts._ID;

    private static final String[] PROJECTION_NICKNAME = {
            ContactsContract.Data.CONTACT_ID,
    };

    private static final int INDEX_CONTACT_ID_FOR_NICKNAME = 0;

    private static final String[] PROJECTION_CRYPTO_ADDRESSES = {
            "address",
            "uid_address"
    };

    private static final int INDEX_USER_ID = 1;

    private static final String[] PROJECTION_CRYPTO_STATUS = {
            "address",
            "uid_key_status",
            "autocrypt_key_status"
    };

    private static final int INDEX_EMAIL_ADDRESS = 0;
    private static final int INDEX_EMAIL_STATUS = 1;
    private static final int INDEX_AUTOCRYPT_STATUS = 2;

    private static final int CRYPTO_PROVIDER_STATUS_UNTRUSTED = 1;
    private static final int CRYPTO_PROVIDER_STATUS_TRUSTED = 2;

    private static final Comparator<Recipient> BY_NAME =
            Comparator.comparing(r -> r.sortKey, Comparator.nullsLast(CASE_INSENSITIVE_ORDER));

    private static native int lookup(int source, boolean readable, boolean provider);
    private static native void rank(long[] rows);

    private static final int SUPPLIED = 0, PICKED = 1, LOOKUP = 2, QUERY = 3, FREQUENT = 4;
    private final int source;
    private final String query;
    private final Address[] addresses;
    private final Uri contactUri;
    private final Uri provider;
    private final ContentResolver resolver;
    private final int limit;
    private List<Recipient> cachedRecipients;

    private RecipientLoader(Context context, String cryptoProvider, int source, String query,
            Address[] addresses, Uri contactUri, int limit) {
        super(context);
        this.source = source;
        this.query = query;
        this.addresses = addresses;
        this.contactUri = contactUri;
        this.limit = limit;
        resolver = context.getContentResolver();
        provider = cryptoProvider == null ? null :
                Uri.parse("content://" + cryptoProvider + ".provider.exported/autocrypt_status");
    }

    public RecipientLoader(Context context, String cryptoProvider, String query) {
        this(context, cryptoProvider, QUERY, query, null, null, Integer.MAX_VALUE);
    }

    public RecipientLoader(Context context, String cryptoProvider, Address... addresses) {
        this(context, cryptoProvider, SUPPLIED, null, addresses, null, Integer.MAX_VALUE);
    }

    public RecipientLoader(Context context, String cryptoProvider, Uri contactUri, boolean isLookupKey) {
        this(context, cryptoProvider, isLookupKey ? LOOKUP : PICKED, null, null, contactUri, Integer.MAX_VALUE);
    }

    public static RecipientLoader getMostContactedRecipientLoader(Context context, int maxRecipients) {
        return new RecipientLoader(context, null, FREQUENT, null, null, null, maxRecipients);
    }

    @Override
    public List<Recipient> loadInBackground() {
        app.smallthings.email.backend.MailNativeLibrary.INSTANCE.load();
        boolean readable = source != SUPPLIED && source != PICKED &&
                ContextCompat.checkSelfPermission(getContext(), Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED;
        int plan = lookup(source, readable, provider != null);
        Rows rows = new Rows();
        String pattern = query == null ? null : "%" + query + "%";
        while (plan != 0) {
            try {
                switch (plan & 15) {
                    case 1:
                        if (addresses != null) rows.add(addresses, false);
                        break;
                    case 2:
                        if (contactUri != null) rows.read(contactUri, null, null, null);
                        break;
                    case 3:
                        Uri contact = contactUri == null ? null : Contacts.lookupContact(resolver, contactUri);
                        if (contact != null) rows.byId(contact.getLastPathSegment(), null);
                        break;
                    case 4: rows.nicknames(pattern); break;
                    case 5:
                        rows.read(Email.CONTENT_URI, Contacts.DISPLAY_NAME_PRIMARY + " LIKE ? OR (" +
                                Email.ADDRESS + " LIKE ? AND " + Data.MIMETYPE + " = '" + Email.CONTENT_ITEM_TYPE + "')",
                                new String[] { pattern, pattern }, SORT_ORDER);
                        break;
                    case 6: order(rows.items); break;
                    case 7: rows.hints(pattern); break;
                    case 8: rows.status(); break;
                    case 9: rows.read(Email.CONTENT_URI, null, null, SORT_ORDER); break;
                    default: throw new IllegalStateException("Unknown recipient lookup");
                }
            } catch (SecurityException denied) {
                // Revocation during traversal (including close) discards this entire private batch.
                return new ArrayList<>();
            }
            plan >>>= 4;
        }
        return rows.items;
    }

    private final class Rows {
        final List<Recipient> items = new ArrayList<>();
        final Map<String, Recipient> indexed = new HashMap<>();

        void add(Address[] input, boolean unique) {
            for (Address address : input) {
                String email = address.getAddress();
                if (email == null || !isSupportedEmailAddress(email) || (unique && indexed.containsKey(email))) continue;
                Recipient row = new Recipient(address);
                items.add(row);
                indexed.put(email, row);
            }
        }

        void byId(String id, String order) {
            if (id != null) read(Email.CONTENT_URI, Email.CONTACT_ID + "=?", new String[] { id }, order);
        }

        void nicknames(String pattern) {
            try (Cursor cursor = resolver.query(ContactsContract.Data.CONTENT_URI, PROJECTION_NICKNAME,
                    ContactsContract.CommonDataKinds.Nickname.NAME + " LIKE ? AND " + Data.MIMETYPE + " = ?",
                    new String[] { pattern, ContactsContract.CommonDataKinds.Nickname.CONTENT_ITEM_TYPE }, null)) {
                if (cursor == null) return;
                HashSet<String> seen = new HashSet<>();
                while (cursor.moveToNext()) {
                    String id = cursor.getString(INDEX_CONTACT_ID_FOR_NICKNAME);
                    if (seen.add(id)) byId(id, SORT_ORDER);
                }
            }
        }

        void read(Uri uri, String selection, String[] args, String order) {
            try (Cursor cursor = resolver.query(uri, PROJECTION, selection, args, order)) {
                if (cursor == null) return;
                while (items.size() < limit && cursor.moveToNext()) {
                    String email = cursor.getString(INDEX_EMAIL);
                    if (email == null || !isSupportedEmailAddress(email) || indexed.containsKey(email)) continue;
                    Recipient row = new Recipient(cursor.getString(INDEX_NAME), email, label(cursor),
                            cursor.getLong(INDEX_CONTACT_ID), cursor.getString(INDEX_LOOKUP_KEY),
                            cursor.getInt(INDEX_TIMES_CONTACTED), cursor.getString(INDEX_KEY_PRIMARY),
                            cursor.getInt(INDEX_STARRED) == 1);
                    if (!row.isValidEmailAddress()) continue;
                    if (!cursor.isNull(INDEX_PHOTO_URI)) row.photoThumbnailUri = Uri.parse(cursor.getString(INDEX_PHOTO_URI));
                    indexed.put(email, row);
                    items.add(row);
                }
            }
        }

        void hints(String pattern) {
            Cursor result;
            try {
                result = resolver.query(provider, PROJECTION_CRYPTO_ADDRESSES, null, new String[] { pattern }, null);
            } catch (Exception error) {
                Log.e(TAG, error, "Couldn't obtain recipients from crypto provider!");
                return;
            }
            try (Cursor cursor = result) {
                if (cursor == null) return;
                while (cursor.moveToNext()) add(Address.parseUnencoded(cursor.getString(INDEX_USER_ID)), true);
            }
        }

        void status() {
            if (indexed.isEmpty()) return;
            String[] keys = indexed.keySet().toArray(new String[indexed.size()]);
            Cursor result;
            try {
                result = resolver.query(provider, PROJECTION_CRYPTO_STATUS, null, keys, null);
            } catch (SecurityException denied) {
                // Query refused: retain the supplied recipients with UNDEFINED status.
                return;
            }
            Map<String, RecipientCryptoStatus> staged = new HashMap<>();
            try (Cursor cursor = result) {
                while (cursor != null && cursor.moveToNext()) {
                    int status = Math.max(cursor.getInt(INDEX_EMAIL_STATUS), cursor.getInt(INDEX_AUTOCRYPT_STATUS));
                    for (Address address : Address.parseUnencoded(cursor.getString(INDEX_EMAIL_ADDRESS))) {
                        String key = address.getAddress();
                        if (!indexed.containsKey(key)) continue;
                        if (status == CRYPTO_PROVIDER_STATUS_TRUSTED) staged.put(key, RecipientCryptoStatus.AVAILABLE_TRUSTED);
                        else if (status == CRYPTO_PROVIDER_STATUS_UNTRUSTED) {
                            staged.putIfAbsent(key, RecipientCryptoStatus.AVAILABLE_UNTRUSTED);
                        }
                    }
                }
            }
            // No token changes until the provider cursor has closed successfully.
            indexed.forEach((key, row) -> row.setCryptoStatus(staged.getOrDefault(key, RecipientCryptoStatus.UNAVAILABLE)));
        }
    }

    private String label(Cursor cursor) {
        switch (cursor.getInt(INDEX_EMAIL_TYPE)) {
            case Email.TYPE_HOME: return getContext().getString(R.string.address_type_home);
            case Email.TYPE_WORK: return getContext().getString(R.string.address_type_work);
            case Email.TYPE_OTHER: return getContext().getString(R.string.address_type_other);
            case Email.TYPE_MOBILE: return getContext().getString(R.string.address_type_mobile);
            case Email.TYPE_CUSTOM: return cursor.getString(INDEX_EMAIL_CUSTOM_LABEL);
            default: return null;
        }
    }

    private static void order(List<Recipient> items) {
        int size = items.size();
        if (size < 2) return;
        long[] rows = new long[size];
        for (int i = 0; i < size; i++) {
            Recipient row = items.get(i);
            rows[i] = ((long) row.timesContacted << 32) | (row.starred ? 0x80000000L : 0) | i;
        }
        rank(rows);
        // Apply each permutation cycle once; the upper 33 bits retain the numeric group.
        for (int i = 0; i < size; i++) {
            if ((rows[i] & Integer.MAX_VALUE) == i) continue;
            Recipient first = items.get(i);
            int dest = i;
            do {
                int src = (int) rows[dest] & Integer.MAX_VALUE;
                items.set(dest, src == i ? first : items.get(src));
                rows[dest] = (rows[dest] & ~((long) Integer.MAX_VALUE)) | dest;
                dest = src;
            } while (dest != i);
        }
        for (int i = 0; i < size;) {
            int end = i + 1;
            while (end < size && (rows[end] >> 31) == (rows[i] >> 31)) end++;
            if (end - i > 1) items.subList(i, end).sort(BY_NAME);
            i = end;
        }
    }

    @Override
    public void deliverResult(List<Recipient> data) {
        cachedRecipients = data;

        if (isStarted()) {
            super.deliverResult(data);
        }
    }

    @Override
    protected void onStartLoading() {
        if (cachedRecipients != null) {
            super.deliverResult(cachedRecipients);
            return;
        }

        if (takeContentChanged() || cachedRecipients == null) {
            forceLoad();
        }
    }

    static boolean isSupportedEmailAddress(String address) {
        return CharsetUtil.isASCII(address);
    }
}
