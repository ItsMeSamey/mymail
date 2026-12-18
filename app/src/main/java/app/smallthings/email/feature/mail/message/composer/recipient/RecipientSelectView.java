package app.smallthings.email.legacy.view;


import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BiConsumer;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.annotation.SuppressLint;
import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.drawable.ColorDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.ContactsContract.Contacts;
import android.text.Editable;
import android.text.Spanned;
import android.text.TextUtils;
import android.util.AttributeSet;
import android.util.TypedValue;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.view.inputmethod.InputMethodManager;
import android.widget.ListPopupWindow;
import android.widget.ListView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.loader.app.LoaderManager;
import androidx.loader.app.LoaderManager.LoaderCallbacks;
import androidx.loader.content.Loader;
import app.smallthings.email.compat.legacy.di.DI;
import app.smallthings.email.legacy.activity.AlternateRecipientAdapter;
import app.smallthings.email.legacy.activity.AlternateRecipientAdapter.AlternateRecipientListener;
import app.smallthings.email.legacy.activity.compose.RecipientAdapter;
import app.smallthings.email.legacy.activity.compose.RecipientLoader;
import app.smallthings.email.legacy.mail.Address;
import app.smallthings.email.android.R;
import app.smallthings.email.legacy.ui.compose.RecipientChromePalette;
import app.smallthings.email.legacy.view.RecipientSelectView.Recipient;
import android.widget.TextView;
import com.tokenautocomplete.TokenCompleteTextView;
import app.smallthings.email.legacy.ui.NativeContactAvatarView;
import app.smallthings.email.core.preference.GeneralSettingsManager;
import app.smallthings.email.core.preference.display.visualSettings.message.list.MessageListPreferencesManager;

import static app.smallthings.email.legacy.FontSizes.FONT_DEFAULT;


public class RecipientSelectView extends TokenCompleteTextView<Recipient> implements AlternateRecipientListener {
    private static final int FILTER = 0, OPEN = 1, RESULT = 2, PRESENT = 3, APPLY = 4, COPY = 5;
    private static final int SUGGEST = 3;
    private static native int popup(int state, int event, int field, int units, boolean current);


    private final MessageListPreferencesManager messageListPreferencesManager =
        DI.get(MessageListPreferencesManager.class);

    private RecipientAdapter adapter;
    @Nullable
    private String cryptoProvider;
    private boolean showCryptoEnabled;
    @Nullable
    private LoaderManager loaderManager;

    private ListPopupWindow alternatesPopup;
    private RecipientChromePalette popupChrome;
    private AlternateRecipientAdapter alternatesAdapter;
    private Lookup lookup;
    private TokenListener<Recipient> listener;
    private int tokenTextSize = FONT_DEFAULT;
    @Nullable private CharSequence recipientError;
    @Nullable private BiConsumer<CharSequence, Boolean> recipientErrorListener;


    public RecipientSelectView(Context context) {
        super(context);
        initView(context);
    }

    public RecipientSelectView(Context context, AttributeSet attrs) {
        super(context, attrs);
        initView(context);
    }

    public RecipientSelectView(Context context, AttributeSet attrs, int defStyle) {
        super(context, attrs, defStyle);
        initView(context);
    }

    @Override
    public InputConnection onCreateInputConnection(@NonNull EditorInfo outAttrs) {
        InputConnection ic = super.onCreateInputConnection(outAttrs);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && isIncognitoKeyboardEnabled()) {
            outAttrs.imeOptions |= EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING;
        }
        return ic;
    }

    public void setRecipientErrorListener(@NonNull BiConsumer<CharSequence, Boolean> listener) {
        recipientErrorListener = listener;
        listener.accept(recipientError, false);
    }

    @Nullable
    @Override
    public CharSequence getError() {
        return recipientError;
    }

    @Override
    public void setError(@Nullable CharSequence error) {
        publishRecipientError(error, false);
    }

    public void showValidationError(@NonNull CharSequence error) {
        requestFocus();
        publishRecipientError(error, true);
    }

    private void publishRecipientError(@Nullable CharSequence error, boolean reveal) {
        if (!reveal && TextUtils.equals(recipientError, error)) return;
        recipientError = error;
        if (recipientErrorListener != null) recipientErrorListener.accept(error, reveal);
    }

    @Override
    protected void onTextChanged(CharSequence text, int start, int before, int count) {
        super.onTextChanged(text, start, before, count);
        setError(null);
    }

    @Override
    public void onInitializeAccessibilityNodeInfo(@NonNull AccessibilityNodeInfo info) {
        super.onInitializeAccessibilityNodeInfo(info);
        if (recipientError != null) {
            info.setContentInvalid(true);
            info.setError(recipientError);
        }
    }

    private boolean isIncognitoKeyboardEnabled() {
        GeneralSettingsManager generalSettingsManager = DI.get(GeneralSettingsManager.class);
        return generalSettingsManager.getConfig().getPrivacy().isIncognitoKeyboardEnabled();
    }

    private void initView(Context context) {
        // TODO: validator?

        alternatesPopup = new ListPopupWindow(context);
        alternatesPopup.setListSelector(new ColorDrawable(Color.TRANSPARENT));
        alternatesAdapter = new AlternateRecipientAdapter(context, this);
        alternatesPopup.setAdapter(alternatesAdapter);
        alternatesPopup.setOnDismissListener(() -> {
            if (lookup != null && lookup.token != null) retireLookup();
        });
        popupChrome = new RecipientChromePalette(context);
        bindPopupChrome();

        // if a token is completed, pick an entry based on best guess.
        // Note that we override performCompletion, so this doesn't actually do anything
        performBestGuess(true);

        adapter = new RecipientAdapter(context);
        setAdapter(adapter);

        setLongClickable(true);
    }

    @Override
    public boolean shouldIgnoreToken(Recipient token) {
        // don't allow duplicates, based on equality of recipient objects, which is email addresses
        return getObjects().contains(token);
    }

    public void setTokenTextSize(int tokenTextSize) {
        this.tokenTextSize = tokenTextSize;
    }

    @Override
    protected View getViewForObject(Recipient recipient) {
        View view = inflateLayout();

        RecipientTokenViewHolder holder = new RecipientTokenViewHolder(view);
        view.setTag(holder);

        bindObjectView(recipient, view);

        return view;
    }

    @SuppressLint("InflateParams")
    private View inflateLayout() {
        LayoutInflater layoutInflater = LayoutInflater.from(getContext());
        View view = layoutInflater.inflate(R.layout.recipient_token_item, null, false);

        // Since the recipient chip views are not part of the view hierarchy we need to manually invalidate this
        // RecipientSelectView whenever a contact picture was loaded in order for the image to be drawn.
        // The redraw is posted because Glide can deliver a memory-cached picture synchronously while the token span is
        // being drawn (see RecipientTokenSpan.draw()). Changing the text's spans at that point reflows the layout in the
        // middle of the draw pass and crashes in DynamicLayout.getLineStart().
        NativeContactAvatarView contactPhotoView = view.findViewById(R.id.contact_photo);
        contactPhotoView.setImageChanged(() -> post(this::redrawTokens));
        // Shared grain can become ready after the first image bind. Repaint the existing span.
        contactPhotoView.setDetachedAvatarInvalidation(this::postInvalidateOnAnimation);

        return view;
    }

    private void bindObjectView(Recipient recipient, View view) {
        RecipientTokenViewHolder holder = (RecipientTokenViewHolder) view.getTag();

        holder.vName.setText(recipient.getDisplayNameOrAddress(
            messageListPreferencesManager.getConfig().isShowCorrespondentNames()
        ));
        if (tokenTextSize != FONT_DEFAULT) {
            holder.vName.setTextSize(TypedValue.COMPLEX_UNIT_SP, tokenTextSize);
        }

        RecipientAdapter.setContactPhotoOrPlaceholder(getContext(), holder.vContactPhoto, recipient);

        boolean hasCryptoProvider = cryptoProvider != null;
        if (!hasCryptoProvider) {
            holder.hideCryptoState();
            return;
        }

        boolean isAvailable = recipient.cryptoStatus == RecipientCryptoStatus.AVAILABLE_TRUSTED ||
            recipient.cryptoStatus == RecipientCryptoStatus.AVAILABLE_UNTRUSTED;

        holder.showCryptoState(isAvailable, showCryptoEnabled);
    }

    private List<Recipient> parseRecipients(String text) {
        try {
            List<Address> parsedAddresses = UserInputEmailAddressParser.parse(text);

            if (parsedAddresses.isEmpty()) {
                setError(getContext().getString(R.string.recipient_error_parse_failed));
                return List.of();
            }

            List<Recipient> recipients = new ArrayList<>();
            for (Address a : parsedAddresses) {
                recipients.add(new Recipient(a));
            }
            return recipients;
        } catch (NonAsciiEmailAddressException e) {
            setError(getContext().getString(R.string.recipient_error_non_ascii));
            return List.of();
        }
    }

    @Override
    protected Recipient defaultObject(String completionText) {
        List<Recipient> recipients = parseRecipients(completionText);
        if (!recipients.isEmpty()) {
            return recipients.get(0);
        }
        return null;
    }

    public void setLoaderManager(@Nullable LoaderManager loaderManager) {
        if (this.loaderManager != loaderManager) retireLookup();
        if (loaderManager != null) app.smallthings.email.backend.MailNativeLibrary.INSTANCE.load();
        this.loaderManager = loaderManager;
    }

    @Override
    protected void onDetachedFromWindow() {
        loaderManager = null;
        retireLookup();
        super.onDetachedFromWindow();
    }

    @Override
    protected void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        bindPopupChrome();
    }

    private void bindPopupChrome() {
        if (popupChrome == null) return;
        setDropDownBackgroundDrawable(popupChrome.popupBackground());
        alternatesPopup.setBackgroundDrawable(popupChrome.popupBackground());
    }

    @Override
    public void onFocusChanged(boolean hasFocus, int direction, Rect previous) {
        if (!hasFocus) {
            performCompletion();
        }

        super.onFocusChanged(hasFocus, direction, previous);
        if (hasFocus && shouldShowImeOnFocus()) {
            displayKeyboard();
        }
    }

    /**
     * TokenCompleteTextView removes composing strings, and etc, but leaves internal composition predictions partially
     * constructed. Changing either/or the Selection or Candidate start/end positions, forces the IMM to reset cleaner.
     */
    @Override
    protected void replaceText(CharSequence text) {
        super.replaceText(text);

        InputMethodManager imm = (InputMethodManager) getContext().getSystemService(
            Context.INPUT_METHOD_SERVICE);
        imm.updateSelection(this, getSelectionStart(), getSelectionEnd(), -1, -1);
    }

    private void displayKeyboard() {
        InputMethodManager imm = (InputMethodManager) getContext().getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm == null) {
            return;
        }
        imm.showSoftInput(this, InputMethodManager.SHOW_IMPLICIT);
    }

    @Override
    public void showDropDown() {
        boolean cursorIsValid = adapter != null;
        if (!cursorIsValid) {
            return;
        }

        super.showDropDown();
    }

    @Override
    protected boolean completesOnSeparator(Spanned destination, int insertion, int replacementEnd, char separator) {
        String prefix = candidatePrefix(destination, insertion, replacementEnd);
        return prefix == null || prefix.isEmpty() || Address.completesOnSeparator(prefix, separator);
    }

    @Override
    public void performCompletion() {
        if (getListSelection() == ListView.INVALID_POSITION && enoughToFilter()) {
            List<Recipient> recipients = parseRecipients(currentCompletionText());
            if (!recipients.isEmpty()) {
                clearCompletionText();
                for (Recipient r : recipients) {
                    addObjectSync(r);
                }
            }
        } else {
            super.performCompletion();
        }
    }

    @Override
    protected void performFiltering(@NonNull CharSequence text, int keyCode) {
        if (loaderManager != null) begin(currentCompletionText(), null);
    }

    public void setCryptoProvider(@Nullable String cryptoProvider) {
        // An account switch may keep the same provider but cannot keep its suggestions.
        this.cryptoProvider = cryptoProvider;
        retireLookup();
    }

    public void setShowCryptoEnabled(boolean showCryptoEnabled) {
        this.showCryptoEnabled = showCryptoEnabled;

        redrawAllTokens();
    }

    private void redrawAllTokens() {
        Editable text = getText();
        if (text == null) {
            return;
        }

        RecipientTokenSpan[] recipientSpans = text.getSpans(0, text.length(), RecipientTokenSpan.class);
        for (RecipientTokenSpan recipientSpan : recipientSpans) {
            bindObjectView(recipientSpan.getToken(), recipientSpan.view);
        }

        invalidate();
        redrawTokens();
        invalidateCursorPositionHack();
    }

    public void addRecipients(Recipient... recipients) {
        for (Recipient recipient : recipients) {
            addObjectSync(recipient);
        }
    }

    public Address[] getAddresses() {
        List<Recipient> recipients = getObjects();
        Address[] address = new Address[recipients.size()];
        for (int i = 0; i < address.length; i++) {
            address[i] = recipients.get(i).address;
        }

        return address;
    }

    private void showAlternates(RecipientTokenSpan span) {
        if (loaderManager == null) return;
        InputMethodManager keyboard = (InputMethodManager) getContext().getSystemService(Context.INPUT_METHOD_SERVICE);
        if (keyboard != null) keyboard.hideSoftInputFromWindow(getWindowToken(), 0);
        begin(null, span);
    }

    private int field() {
        return getId() == R.id.to ? 0 : getId() == R.id.cc ? 1 : getId() == R.id.bcc ? 2 : getId() == R.id.reply_to ? 3 : -1;
    }

    private void begin(String query, RecipientTokenSpan span) {
        if (loaderManager == null) return;
        retireLookup();
        if (loaderManager == null || lookup != null) return;
        int state = popup(0, span == null ? FILTER : OPEN, field(), query == null ? 0 : query.length(), true);
        if (state == 0 || loaderManager.getLoader(state >>> 3) != null) return;
        Lookup request = new Lookup(state, query, span);
        lookup = request;
        loaderManager.initLoader(request.slot, null, request);
    }

    private void retireLookup() {
        Lookup old = lookup;
        if (old == null) return;
        lookup = null;
        clearLookupViews(old);
        // Destroy only the loader this view registered, never a successor after recreation.
        if (old.manager.<List<Recipient>>getLoader(old.slot) == old.loader) old.manager.destroyLoader(old.slot);
    }

    private void clearLookupViews(Lookup old) {
        if (old.token == null) {
            adapter.setHighlight(null);
            adapter.setRecipients(null);
        } else {
            alternatesPopup.dismiss();
            alternatesAdapter.clear();
        }
    }

    private final class Lookup implements LoaderCallbacks<List<Recipient>> {
        final LoaderManager manager = loaderManager;
        final int slot;
        final String query;
        final RecipientTokenSpan span;
        final Recipient token;
        final Address original;
        final RecipientLoader loader;
        int state;

        Lookup(int state, String query, RecipientTokenSpan span) {
            this.state = state;
            slot = state >>> 3;
            this.query = query;
            this.span = span;
            token = span == null ? null : span.getToken();
            original = token == null ? null : token.address;
            Uri uri = token == null ? null : token.getContactLookupUri();
            loader = token == null ? new RecipientLoader(getContext(), cryptoProvider, query) :
                    uri != null ? new RecipientLoader(getContext(), cryptoProvider, uri, true) :
                    new RecipientLoader(getContext(), cryptoProvider, original);
        }

        boolean advance(int event) {
            if (lookup != this) return false;
            boolean owned = manager == loaderManager && isAttachedToWindow() && isShown() &&
                    manager.<List<Recipient>>getLoader(slot) == loader &&
                    (token == null ? query.equals(currentCompletionText()) :
                            token.address == original && ownsVisibleSpan(span));
            state = popup(state, event, field(), 0, owned);
            if (state == 0) retireLookup();
            return state != 0;
        }

        @Override public Loader<List<Recipient>> onCreateLoader(int id, Bundle args) { return loader; }

        @Override public void onLoadFinished(Loader<List<Recipient>> source, List<Recipient> data) {
            if (source != loader || !advance(RESULT)) return;
            if ((state & 7) == SUGGEST) {
                adapter.setHighlight(query);
                adapter.setRecipients(data);
            } else if (!post(() -> {
                if (advance(PRESENT)) showAlternatesPopup(token, data);
            })) retireLookup();
        }

        @Override public void onLoaderReset(Loader<List<Recipient>> source) {
            if (lookup == this && source == loader) {
                lookup = null;
                clearLookupViews(this);
            }
        }
    }

    private void showAlternatesPopup(Recipient token, List<Recipient> data) {
        View anchor = getRootView().findViewById(getDropDownAnchor());
        alternatesPopup.setAnchorView(anchor != null ? anchor : this);
        alternatesPopup.setWidth(getDropDownWidth());
        alternatesAdapter.setCurrentRecipient(token);
        alternatesAdapter.setAlternateRecipientInfo(data);
        alternatesPopup.show();
        ListView list = alternatesPopup.getListView();
        list.setDivider(null);
        list.setChoiceMode(ListView.CHOICE_MODE_SINGLE);
    }

    @Override
    public boolean onKeyPreIme(int keyCode, KeyEvent event) {
        if (keyCode != KeyEvent.KEYCODE_BACK || !alternatesPopup.isShowing()) return super.onKeyPreIme(keyCode, event);
        retireLookup();
        return true;
    }

    @Override
    public boolean onKeyDown(int keyCode, @NonNull KeyEvent event) {
        if (lookup != null && lookup.token != null) retireLookup();
        return super.onKeyDown(keyCode, event);
    }

    public boolean tryPerformCompletion() {
        if (!hasUncompletedText()) {
            return false;
        }
        int previousNumRecipients = getTokenCount();
        performCompletion();
        int numRecipients = getTokenCount();

        return previousNumRecipients != numRecipients;
    }

    private int getTokenCount() {
        return getObjects().size();
    }

    public boolean hasUncompletedText() {
        String currentCompletionText = currentCompletionText();
        return !TextUtils.isEmpty(currentCompletionText) && !isPlaceholderText(currentCompletionText);
    }

    static private boolean isPlaceholderText(String currentCompletionText) {
        // TODO string matching here is sort of a hack, but it's somewhat reliable and the info isn't easily available
        return currentCompletionText.startsWith("+") && currentCompletionText.substring(1).matches("[0-9]+");
    }

    @Override
    public void onRecipientRemove(Recipient token) {
        Lookup request = lookup;
        if (request == null || request.token != token || !request.advance(APPLY)) return;
        retireLookup();
        if (token.address == request.original) removeVisibleSpan(request.span);
    }

    @Override
    public void onRecipientChange(Recipient token, Recipient alternate) {
        Lookup request = lookup;
        if (request == null || request.token != token || !request.advance(APPLY)) return;
        retireLookup();
        if (token.address != request.original || !ownsVisibleSpan(request.span)) return;
        token.address = alternate.address;
        token.addressLabel = alternate.addressLabel;
        token.cryptoStatus = alternate.cryptoStatus;
        bindObjectView(token, request.span.view);
        if (listener != null) listener.onTokenChanged(token);
        invalidate();
        redrawTokens();
        invalidateCursorPositionHack();
    }

    @Override
    public void onRecipientAddressCopy(Recipient currentRecipient) {
        if (lookup == null || !lookup.advance(COPY)) return;
        ClipboardManager clipboardManager = DI.get(ClipboardManager.class);
        String label = getContext().getResources().getString(R.string.clipboard_label_name_and_email_address);
        String nameAndEmailAddress = currentRecipient.address.toString();
        clipboardManager.setPrimaryClip(ClipData.newPlainText(label, nameAndEmailAddress));
    }

    /**
     * Changing the size of our RecipientTokenSpan doesn't seem to redraw the cursor in the new position. This will make
     * sure the cursor position is recalculated.
     */
    private void invalidateCursorPositionHack() {
        int oldStart = getSelectionStart();
        int oldEnd = getSelectionEnd();

        // The selection values need to actually change in order for the cursor to be redrawn. If the cursor already
        // is at position 0 this won't trigger a redraw. But that's fine because the size of our span can't influence
        // cursor position 0.
        setSelection(0);

        setSelection(oldStart, oldEnd);
    }

    /**
     * This method builds the span given a recipient object. We override it with identical functionality, but using the
     * custom RecipientTokenSpan class which allows us to retrieve the view for redrawing at a later point.
     */
    @Override
    protected TokenImageSpan buildSpanForObject(Recipient obj) {
        if (obj == null) {
            return null;
        }

        View tokenView = getViewForObject(obj);
        return new RecipientTokenSpan(tokenView, obj);
    }

    /**
     * We use a specialized version of TokenCompleteTextView.TokenListener as well, adding a callback for
     * onTokenChanged.
     */
    public void setTokenListener(TokenListener<Recipient> listener) {
        super.setTokenListener(listener);
        this.listener = listener;
    }


    public enum RecipientCryptoStatus {
        UNDEFINED,
        UNAVAILABLE,
        AVAILABLE_UNTRUSTED,
        AVAILABLE_TRUSTED
    }

    public interface TokenListener<T> extends TokenCompleteTextView.TokenListener<T> {
        void onTokenChanged(T token);
    }

    private class RecipientTokenSpan extends TokenImageSpan {
        private final View view;

        public RecipientTokenSpan(View view, Recipient recipient) {
            super(view, recipient);
            this.view = view;
        }

        @Override
        public void onClick() {
            showAlternates(this);
        }

        @Override
        public void draw(@NonNull Canvas canvas, CharSequence text, int start, int end, float x, int top, int y,
            int bottom, @NonNull Paint paint) {
            super.draw(canvas, text, start, end, x, top, y, bottom, paint);

            // Dispatch onPreDraw event so image loading using Glide will work properly.
            ((NativeContactAvatarView) view.findViewById(R.id.contact_photo)).dispatchImagePreDraw();
        }
    }

    private static class RecipientTokenViewHolder {
        final TextView vName;
        final NativeContactAvatarView vContactPhoto;
        final View cryptoStatus;
        final View cryptoStatusEnabled;
        final View cryptoStatusError;


        RecipientTokenViewHolder(View view) {
            vName = view.findViewById(android.R.id.text1);
            vContactPhoto = view.findViewById(R.id.contact_photo);

            cryptoStatus = view.findViewById(R.id.contact_crypto_status_icon);
            cryptoStatusEnabled = view.findViewById(R.id.contact_crypto_status_icon_enabled);
            cryptoStatusError = view.findViewById(R.id.contact_crypto_status_icon_error);
        }

        void showCryptoState(boolean isAvailable, boolean isShowEnabled) {
            cryptoStatus.setVisibility(!isShowEnabled && isAvailable ? View.VISIBLE : View.GONE);
            cryptoStatusEnabled.setVisibility(isShowEnabled && isAvailable ? View.VISIBLE : View.GONE);
            cryptoStatusError.setVisibility(isShowEnabled && !isAvailable ? View.VISIBLE : View.GONE);
        }

        void hideCryptoState() {
            cryptoStatus.setVisibility(View.GONE);
            cryptoStatusEnabled.setVisibility(View.GONE);
            cryptoStatusError.setVisibility(View.GONE);
        }
    }

    public static class Recipient implements Serializable {
        // Preserve the UID of recipients serialized by the prior unminified app.
        private static final long serialVersionUID = 292286503460938408L;

        @Nullable // null means the address is not associated with a contact
        public final Long contactId;
        public final String contactLookupKey;

        @NonNull
        public Address address;

        public String addressLabel;
        public final int timesContacted;
        public final String sortKey;
        public final boolean starred;

        @Nullable // null if the contact has no photo. transient because we serialize this manually, see below.
        public transient Uri photoThumbnailUri;

        @NonNull
        private RecipientCryptoStatus cryptoStatus;

        public Recipient(@NonNull Address address) {
            this.address = address;
            this.contactId = null;
            this.cryptoStatus = RecipientCryptoStatus.UNDEFINED;
            this.contactLookupKey = null;
            timesContacted = 0;
            sortKey = null;
            starred = false;
        }

        public Recipient(String name, String email, String addressLabel, long contactId, String lookupKey,
            int timesContacted, String sortKey, boolean starred) {
            this.address = new Address(email, name);
            this.contactId = contactId;
            this.addressLabel = addressLabel;
            this.cryptoStatus = RecipientCryptoStatus.UNDEFINED;
            this.contactLookupKey = lookupKey;
            this.timesContacted = timesContacted;
            this.sortKey = sortKey;
            this.starred = starred;
        }

        public String getDisplayNameOrAddress(Boolean showCorrespondentNames) {
            final String displayName = showCorrespondentNames ? getDisplayName() : null;

            if (displayName != null) {
                return displayName;
            }

            return address.getAddress();
        }

        public boolean isValidEmailAddress() {
            return (address.getAddress() != null);
        }

        public String getDisplayNameOrUnknown(Context context) {
            String displayName = getDisplayName();
            if (displayName != null) {
                return displayName;
            }

            return context.getString(R.string.unknown_recipient);
        }

        public String getNameOrUnknown(Context context) {
            String name = address.getPersonal();
            if (name != null) {
                return name;
            }

            return context.getString(R.string.unknown_recipient);
        }

        private String getDisplayName() {
            if (TextUtils.isEmpty(address.getPersonal())) {
                return null;
            }

            return address.getPersonal();
        }

        @NonNull
        public RecipientCryptoStatus getCryptoStatus() {
            return cryptoStatus;
        }

        public void setCryptoStatus(@NonNull RecipientCryptoStatus cryptoStatus) {
            this.cryptoStatus = cryptoStatus;
        }

        @Nullable
        public Uri getContactLookupUri() {
            if (contactId == null) {
                return null;
            }

            return Contacts.getLookupUri(contactId, contactLookupKey);
        }

        @Override
        public boolean equals(Object o) {
            // Equality is entirely up to the address
            return o instanceof Recipient && address.equals(((Recipient) o).address);
        }

        @NonNull
        @Override
        public String toString() {
            return address.toString();
        }

        private void writeObject(ObjectOutputStream oos) throws IOException {
            oos.defaultWriteObject();

            // custom serialization, Android's Uri class is not serializable
            if (photoThumbnailUri != null) {
                oos.writeInt(1);
                oos.writeUTF(photoThumbnailUri.toString());
            } else {
                oos.writeInt(0);
            }
        }

        private void readObject(ObjectInputStream ois) throws ClassNotFoundException, IOException {
            ois.defaultReadObject();

            // custom deserialization, Android's Uri class is not serializable
            if (ois.readInt() != 0) {
                String uriString = ois.readUTF();
                photoThumbnailUri = Uri.parse(uriString);
            }
        }
    }
}
