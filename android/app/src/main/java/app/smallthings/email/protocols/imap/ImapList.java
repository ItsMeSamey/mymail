package app.smallthings.email.legacy.mail.store.imap;


import java.text.DateFormat;
import java.text.ParseException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.Locale;

import app.smallthings.email.core.common.exception.MessagingException;


/**
 * Represents an IMAP list response and is also the base class for the
 * ImapResponse.
 */
public class ImapList extends ArrayList<Object> {
    private static final long serialVersionUID = -4067248341419617583L;
    private static final DateFormat[] DATES = {
        new SimpleDateFormat("dd-MMM-yyyy HH:mm:ss Z", Locale.US),
        new SimpleDateFormat("dd MMM yyyy HH:mm:ss Z", Locale.US),
        new SimpleDateFormat("E, dd MMM yyyy HH:mm:ss Z", Locale.US),
        new SimpleDateFormat("dd-MMM-yyyy HH:mm:ss", Locale.US),
    };

    public ImapList getList(int index) {
        return (ImapList)get(index);
    }

    public boolean isList(int index) {
        return inRange(index) && get(index) instanceof ImapList;
    }

    public String getString(int index) {
        return (String)get(index);
    }

    public boolean isString(int index) {
        return inRange(index) && get(index) instanceof String;
    }

    public boolean isLong(int index) {
        if (!inRange(index)) {
            return false;
        }

        Object value = get(index);
        if (!(value instanceof String)) {
            return false;
        }

        try {
            Long.parseLong((String) value);
            return true;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    public long getLong(int index) {
        return Long.parseLong(getString(index));
    }

    public int getNumber(int index) {
        return Integer.parseInt(getString(index));
    }

    public Date getDate(int index) throws MessagingException {
        return getDate(getString(index));
    }

    public Date getKeyedDate(String key) throws MessagingException {
        return getDate(getKeyedString(key));
    }

    private Date getDate(String value) throws MessagingException {
        try {
            if (value == null || "NIL".equals(value)) {
                return null;
            }
            return parseDate(value);
        } catch (ParseException pe) {
            throw new MessagingException("Unable to parse IMAP datetime '" + value + "' ", pe);
        }
    }


    int findKey(String key) {
        if (key != null) {
            for (int i = 0, n = size() - 1; i < n; i++) {
                if (ImapResponseParser.equalsIgnoreCase(get(i), key)) return i;
            }
        }
        return -1;
    }

    public Object getKeyedValue(String key) {
        int i = findKey(key);
        return i < 0 ? null : get(i + 1);
    }

    public ImapList getKeyedList(String key) {
        return (ImapList)getKeyedValue(key);
    }

    public String getKeyedString(String key) {
        return (String)getKeyedValue(key);
    }

    public boolean containsKey(String key) {
        return findKey(key) >= 0;
    }

    public int getKeyIndex(String key) {
        int index = findKey(key);
        if (index >= 0) return index;
        throw new IllegalArgumentException("getKeyIndex() only works for keys that are in the collection.");
    }

    private boolean inRange(int index) {
        return index >= 0 && index < size();
    }

    private Date parseDate(String value) throws ParseException {
        // Retain the platform's lenient fallback order and final exception.
        for (int i = 0; i < DATES.length - 1; i++) {
            DateFormat format = DATES[i];
            try {
                synchronized (format) { return format.parse(value); }
            } catch (Exception ignored) { }
        }
        DateFormat last = DATES[DATES.length - 1];
        synchronized (last) { return last.parse(value); }
    }
}
