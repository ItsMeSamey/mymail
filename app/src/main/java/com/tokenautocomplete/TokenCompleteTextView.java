package com.tokenautocomplete;

import app.smallthings.email.backend.ComposerFields;

import android.content.Context;
import android.graphics.Rect;
import android.os.Parcel;
import android.os.Parcelable;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.UiThread;
import androidx.annotation.VisibleForTesting;
import androidx.appcompat.widget.AppCompatAutoCompleteTextView;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.Layout;
import android.text.NoCopySpan;
import android.text.Selection;
import android.text.SpanWatcher;
import android.text.Spannable;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.AttributeSet;
import android.util.Log;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.accessibility.AccessibilityEvent;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.ExtractedText;
import android.view.inputmethod.ExtractedTextRequest;
import android.view.inputmethod.InputConnection;
import android.view.inputmethod.InputConnectionWrapper;
import android.view.inputmethod.InputMethodManager;
import android.widget.Filter;
import android.widget.ListAdapter;
import android.widget.ListView;
import android.widget.TextView;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * GMail style auto complete view with easy token customization
 * override getViewForObject to provide your token view
 * <br>
 * Created by mgod on 9/12/13.
 *
 * @author mgod
 */
public abstract class TokenCompleteTextView<T> extends AppCompatAutoCompleteTextView
        implements TextView.OnEditorActionListener, ViewSpan.Layout {
    //Logging
    public static final String TAG = "TokenAutoComplete";

    private Tokenizer tokenizer;
    private T selectedObject;
    private TokenListener<T> listener;
    private TokenSpanWatcher spanWatcher;
    private TokenTextWatcher textWatcher;
    private CountSpan countSpan;
    private @Nullable SpannableStringBuilder hiddenContent;
    private Layout lastLayout = null;
    private boolean initialized = false;
    private boolean performBestGuess = true;
    private boolean savingState = false;
    private boolean completeOnKeyUp = false;
    private boolean allowCollapse = true;
    private boolean internalEditInProgress = false;

    @Nullable private TokenImageSpan pressedTokenSpan;
    // When focus is gained due to tapping a token, don't auto-show the IME (avoids keyboard flicker).
    private boolean suppressImeOnNextFocus;

    private transient String lastCompletionText = null;

    /**
     * Add the TextChangedListeners
     */
    protected void addListeners() {
        Editable text = getText();
        if (text != null) {
            text.setSpan(spanWatcher, 0, text.length(), Spanned.SPAN_INCLUSIVE_INCLUSIVE);
            addTextChangedListener(textWatcher);
        }
    }

    /**
     * Remove the TextChangedListeners
     */
    protected void removeListeners() {
        Editable text = getText();
        if (text != null) {
            @SuppressWarnings("unchecked")
            TokenSpanWatcher[] spanWatchers = text.getSpans(0, text.length(), TokenSpanWatcher.class);
            for (TokenSpanWatcher watcher : spanWatchers) {
                text.removeSpan(watcher);
            }
            removeTextChangedListener(textWatcher);
        }
    }

    /**
     * Initialise the variables and various listeners
     */
    @SuppressWarnings("this-escape")
    private void init() {
        if (initialized) return;

        // Initialise variables
        setTokenizer(new CharacterTokenizer(Arrays.asList(',', ';'), ","));
        Editable text = getText();
        assert null != text;
        spanWatcher = new TokenSpanWatcher();
        textWatcher = new TokenTextWatcher();
        hiddenContent = null;
        countSpan = new CountSpan();

        // Initialise TextChangedListeners
        addListeners();

        setTextIsSelectable(false);
        setLongClickable(false);

        //In theory, get the soft keyboard to not supply suggestions. very unreliable
        setInputType(getInputType() |
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS |
                InputType.TYPE_TEXT_FLAG_AUTO_COMPLETE);
        setHorizontallyScrolling(false);

        // Listen to IME action keys
        setOnEditorActionListener(this);

        // Initialise the text filter (listens for the split chars)
        setFilters(new InputFilter[]{new InputFilter() {
            @Override
            public CharSequence filter(CharSequence source, int start, int end,
                                       Spanned dest, int destinationStart, int destinationEnd) {
                if (internalEditInProgress) {
                    return null;
                }

                //Detect split characters, remove them and complete the current token instead
                // We only want to handle the case where the user inputs a single split character here
                if (source.length() == 1 && start == 0 && end == 1 && tokenizer.containsTokenTerminator(source)
                        && completesOnSeparator(dest, destinationStart, destinationEnd, source.charAt(0))) {
                    performCompletion();
                    return "";
                }

                return null;
            }
        }});

        initialized = true;
    }

    @SuppressWarnings("this-escape")
    public TokenCompleteTextView(Context context) {
        super(context);
        init();
    }

    @SuppressWarnings("this-escape")
    public TokenCompleteTextView(Context context, AttributeSet attrs) {
        super(context, attrs);
        init();
    }

    @SuppressWarnings("this-escape")
    public TokenCompleteTextView(Context context, AttributeSet attrs, int defStyle) {
        super(context, attrs, defStyle);
        init();
    }

    @Override
    protected void performFiltering(CharSequence text, int keyCode) {
        Filter filter = getFilter();
        if (filter != null) {
            filter.filter(currentCompletionText(), this);
        }
    }

    /** Domain-specific editors may treat a typed delimiter as literal text in this candidate. */
    protected boolean completesOnSeparator(Spanned destination, int insertion, int replacementEnd, char separator) {
        return true;
    }

    /** Read only raw text after the last chip; edits touching a chip keep legacy handling. */
    @Nullable
    protected final String candidatePrefix(Spanned destination, int insertion, int replacementEnd) {
        long range = tokenRange(destination, insertion, replacementEnd, true);
        return range == -1L ? null : TextUtils.substring(destination, left(range), insertion);
    }

    public void setTokenizer(Tokenizer t) {
        tokenizer = t;
    }

    /**
     * Set the listener that will be notified of changes in the Token list
     *
     * @param l The TokenListener
     */
    public void setTokenListener(TokenListener<T> l) {
        listener = l;
    }

    /**
     * Override if you want to prevent a token from being added. Defaults to false.
     * @param token the token to check
     * @return true if the token should not be added, false if it's ok to add it.
     */
    public boolean shouldIgnoreToken(@SuppressWarnings("unused") T token) {
        return false;
    }

    /**
     * Get the list of Tokens
     *
     * @return List of tokens
     */
    public List<T> getObjects() {
        ArrayList<T>objects = new ArrayList<>();
        Editable text = getText();
        if (hiddenContent != null) {
            text = hiddenContent;
        }
        @SuppressWarnings("unchecked")
        TokenImageSpan[] spans = text.getSpans(0, text.length(), TokenImageSpan.class);
        for (TokenImageSpan span : spans) {
            objects.add(span.getToken());
        }
        return objects;
    }

    /**
     * Get the content entered in the text field, including hidden text when ellipsized
     *
     * @return CharSequence of the entered content
     */
    public CharSequence getContentText() {
        if (hiddenContent != null) {
            return hiddenContent;
        } else {
            return getText();
        }
    }

    /**
     * Set whether we try to guess an entry from the autocomplete spinner or just use the
     * defaultObject implementation for inline token completion.
     *
     * @param guess true to enable guessing
     */
    public void performBestGuess(boolean guess) {
        performBestGuess = guess;
    }

    /**
     * Set whether the view should collapse to a single line when it loses focus.
     *
     * @param allowCollapse true if it should collapse
     */
    public void allowCollapse(boolean allowCollapse) {
        this.allowCollapse = allowCollapse;
    }

    /**
     * A token view for the object
     *
     * @param object the object selected by the user from the list
     * @return a view to display a token in the text field for the object
     */
    abstract protected View getViewForObject(T object);

    /**
     * Provides a default completion when the user hits , and there is no item in the completion
     * list
     *
     * @param completionText the current text we are completing against
     * @return a best guess for what the user meant to complete or null if you don't want a guess
     */
    abstract protected T defaultObject(String completionText);

    /**
     * Correctly build accessibility string for token contents.
     * This seems to be a hidden API, but there doesn't seem to be another reasonable way
     *
     * @return custom string for accessibility
     */
    @SuppressWarnings("unused")
    public CharSequence getTextForAccessibility() {
        if (getObjects().isEmpty()) {
            return getText();
        }

        SpannableStringBuilder description = new SpannableStringBuilder();
        Editable text = getText();
        int selectionStart = -1;
        int selectionEnd = -1;
        int i;
        //Need to take the existing tet buffer and
        // - replace all tokens with a decent string representation of the object
        // - set the selection span to the corresponding location in the new CharSequence
        for (i = 0; i < text.length(); ++i) {
            //See if this is where we should start the selection
            int origSelectionStart = Selection.getSelectionStart(text);
            if (i == origSelectionStart) {
                selectionStart = description.length();
            }
            int origSelectionEnd = Selection.getSelectionEnd(text);
            if (i == origSelectionEnd) {
                selectionEnd = description.length();
            }

            //Replace token spans
            @SuppressWarnings("unchecked")
            TokenImageSpan[] tokens = text.getSpans(i, i, TokenImageSpan.class);
            if (tokens.length > 0) {
                TokenImageSpan token = tokens[0];
                description = description.append(tokenizer.wrapTokenValue(token.getToken().toString()));
                i = text.getSpanEnd(token);
                continue;
            }

            description = description.append(text.subSequence(i, i + 1));
        }

        int origSelectionStart = Selection.getSelectionStart(text);
        if (i == origSelectionStart) {
            selectionStart = description.length();
        }
        int origSelectionEnd = Selection.getSelectionEnd(text);
        if (i == origSelectionEnd) {
            selectionEnd = description.length();
        }

        if (selectionStart >= 0 && selectionEnd >= 0) {
            Selection.setSelection(description, selectionStart, selectionEnd);
        }

        return description;
    }

    /**
     * Clear the completion text only.
     */
    @SuppressWarnings("unused")
    public void clearCompletionText() {
        //Respect currentCompletionText in case hint is visible or if other checks are added.
        if (currentCompletionText().length() == 0){
            return;
        }

        long currentRange = getCurrentCandidateTokenRange();
        internalEditInProgress = true;
        getText().delete(left(currentRange), right(currentRange));
        internalEditInProgress = false;
    }

    @Override
    public void onInitializeAccessibilityEvent(AccessibilityEvent event) {
        super.onInitializeAccessibilityEvent(event);

        if (event.getEventType() == AccessibilityEvent.TYPE_VIEW_TEXT_SELECTION_CHANGED) {
            CharSequence text = getTextForAccessibility();
            event.setFromIndex(Selection.getSelectionStart(text));
            event.setToIndex(Selection.getSelectionEnd(text));
            event.setItemCount(text.length());
        }
    }

    private static final long NO_RANGE = Long.MIN_VALUE;
    private long[] tokenEdges;
    private long cachedRange = NO_RANGE;
    private int cachedCursor;

    private static long pack(int first, int second) {
        return ((long) first << 32) | (second & 0xffffffffL);
    }

    private static int left(long range) { return (int) (range >> 32); }
    private static int right(long range) { return (int) range; }

    private long getCurrentCandidateTokenRange() {
        Editable text = getText();
        return tokenRange(text, getSelectionEnd(), text.length(), false);
    }

    // Only span offsets cross JNI. Re-read every pair before reuse: the same
    // Editable can change layout without changing either its length or selection.
    private long tokenRange(Spanned text, int cursor, int limit, boolean separator) {
        @SuppressWarnings("unchecked")
        TokenImageSpan[] spans = text.getSpans(0, limit, TokenImageSpan.class);
        if (spans.length == 0) {
            tokenEdges = null;
            cachedRange = NO_RANGE;
            return pack(0, separator ? cursor : limit);
        }
        if (tokenEdges == null || tokenEdges.length != spans.length) {
            tokenEdges = new long[spans.length];
            cachedRange = NO_RANGE;
        }
        for (int i = 0; i < spans.length; i++) {
            int end = text.getSpanEnd(spans[i]);
            long edge = pack(text.getSpanStart(spans[i]), end);
            if (tokenEdges[i] != edge) cachedRange = NO_RANGE;
            tokenEdges[i] = edge;
        }
        // A tail stays valid while typing beyond every chip. Never reuse it
        // at the exact chip end, where the original editor collapses the range.
        long range = cachedRange;
        if (separator || range == NO_RANGE || (cursor != cachedCursor &&
                (right(range) != Integer.MAX_VALUE || cursor <= left(range)))) {
            range = ComposerFields.tokenRangeV1(tokenEdges, cursor, separator ? limit : -1);
            if (range == NO_RANGE) throw new IllegalStateException("Missing recipient geometry");
            if (separator) return range;
            cachedCursor = cursor;
            cachedRange = range;
        }
        int end = Math.min(limit, right(range));
        return end < left(range) ? pack(cursor, cursor) : pack(left(range), end);
    }

    /**
     * Override if you need custom logic to provide a sting representation of a token
     * @param token the token to convert
     * @return the string representation of the token. Defaults to {@link Object#toString()}
     */
    protected CharSequence tokenToString(T token) {
        return token.toString();
    }

    protected String currentCompletionText() {
        Editable editable = getText();
        long currentRange = getCurrentCandidateTokenRange();

        String result = TextUtils.substring(editable, left(currentRange), right(currentRange)).trim();
        Log.d(TAG, "Completion text updated");
        return result;
    }

    protected float maxTextWidth() {
        return getWidth() - getPaddingLeft() - getPaddingRight();
    }

    @Override
    public int getMaxViewSpanWidth() {
        return (int)maxTextWidth();
    }

    public void redrawTokens() {
        // There's no straight-forward way to convince the widget to redraw the text and spans. We trigger a redraw by
        // making an invisible change (either adding or removing a dummy span).

        Editable text = getText();
        if (text == null) return;

        int textLength = text.length();
        DummySpan[] dummySpans = text.getSpans(0, textLength, DummySpan.class);
        if (dummySpans.length > 0) {
            text.removeSpan(DummySpan.INSTANCE);
        } else {
            text.setSpan(DummySpan.INSTANCE, 0, textLength, Spannable.SPAN_INCLUSIVE_INCLUSIVE);
        }
    }

    @Override
    public boolean enoughToFilter() {
        if (tokenizer == null) {
            return false;
        }

        int cursorPosition = getSelectionEnd();

        if (cursorPosition < 0) {
            return false;
        }

        long currentCandidateRange = getCurrentCandidateTokenRange();

        //Don't allow 0 length entries to filter
        return right(currentCandidateRange) - left(currentCandidateRange) >= Math.max(getThreshold(), 1);
    }

    @Override
    public void performCompletion() {
        if ((getAdapter() == null || getListSelection() == ListView.INVALID_POSITION) && enoughToFilter()) {
            Object bestGuess;
            if (getAdapter() != null && getAdapter().getCount() > 0 && performBestGuess) {
                bestGuess = getAdapter().getItem(0);
            } else {
                bestGuess = defaultObject(currentCompletionText());
            }
            replaceText(convertSelectionToString(bestGuess));
        } else {
            super.performCompletion();
        }
    }

    @Override
    public InputConnection onCreateInputConnection(@NonNull EditorInfo outAttrs) {
        InputConnection superConn = super.onCreateInputConnection(outAttrs);
        if (superConn != null) {
            TokenInputConnection conn = new TokenInputConnection(superConn, true);
            outAttrs.imeOptions &= ~EditorInfo.IME_FLAG_NO_ENTER_ACTION;
            outAttrs.imeOptions |= EditorInfo.IME_FLAG_NO_EXTRACT_UI;
            return conn;
        } else {
            return null;
        }
    }

    /**
     * Create a token and hide the keyboard when the user sends the DONE IME action
     * Use IME_NEXT if you want to create a token and go to the next field
     */
    private void handleDone() {
        // Attempt to complete the current token token
        performCompletion();

        // Hide the keyboard
        InputMethodManager imm = (InputMethodManager) getContext().getSystemService(
                Context.INPUT_METHOD_SERVICE);
        if (imm != null) {
            imm.hideSoftInputFromWindow(getWindowToken(), 0);
        }
    }

    @Override
    public boolean onKeyUp(int keyCode, @NonNull KeyEvent event) {
        // A completion armed by an enter or dpad centre key down is finished off here. It is drained before the
        // tab key is looked at, so that a tab key up arriving while enter is still held cannot leave it armed to
        // fire on some later, unrelated key up.
        if (completeOnKeyUp) {
            completeOnKeyUp = false;
            handleDone();
        }

        if (keyCode == KeyEvent.KEYCODE_TAB && event.hasNoModifiers()) {
            return handleTabInCompletionList();
        }

        return super.onKeyUp(keyCode, event);
    }

    @Override
    public boolean onKeyDown(int keyCode, @NonNull KeyEvent event) {
        boolean handled = false;
        switch (keyCode) {
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_DPAD_CENTER:
                if (event.hasNoModifiers()) {
                    completeOnKeyUp = true;
                    handled = true;
                }
                break;
        }

        // The tab key is deliberately not handled here. AutoCompleteTextView consumes it while the completion
        // list is open and leaves it alone otherwise, which is what lets the framework move the focus on to the
        // next view. Consuming it here would trap the focus in this field.
        return handled || super.onKeyDown(keyCode, event);
    }

    /**
     * Handles the tab key while the completion list is open.
     *
     * {@link android.widget.AutoCompleteTextView} completes straight away on tab, which takes the choice away
     * from the user as soon as there is more than one suggestion. Instead a single suggestion is completed and
     * several suggestions move the selection into the list, so it can be walked with tab or the arrow keys and
     * confirmed with enter.
     *
     * @return true if the key was consumed.
     */
    private boolean handleTabInCompletionList() {
        ListAdapter adapter = getAdapter();
        if (!isPopupShowing() || adapter == null || adapter.getCount() == 0) {
            return false;
        }

        if (adapter.getCount() == 1) {
            // Nothing to choose between, complete the only suggestion and stay in this field.
            setListSelection(0);
            performCompletion();
            return true;
        }

        if (getListSelection() == ListView.INVALID_POSITION) {
            // The drop down keeps its selection hidden, and ignores key events, until something is selected.
            // Selecting the first suggestion here is what makes it navigable in the first place.
            setListSelection(0);
        }
        // With a selection in place the list moves it along itself, so there is nothing left to do but keep
        // the key away from AutoCompleteTextView's complete-on-tab handling.
        return true;
    }

    @Override
    public boolean onEditorAction(TextView view, int action, KeyEvent keyEvent) {
        if (action == EditorInfo.IME_ACTION_DONE) {
            handleDone();
            return true;
        }
        return false;
    }

    protected final void suppressImeOnNextFocus() {
        suppressImeOnNextFocus = true;
    }

    protected final boolean shouldShowImeOnFocus() {
        final boolean suppressed = suppressImeOnNextFocus;
        suppressImeOnNextFocus = false;
        return !suppressed;
    }

    @VisibleForTesting
    @Nullable
    TokenImageSpan hitTestTokenForTest(float textX, float textY) {
        Editable text = getText();
        Layout layout = getLayout();
        if (text == null || layout == null) return null;
        return findTokenSpanUnderTouch(text, layout, textX, textY);
    }

    @VisibleForTesting
    void setHiddenContentForTest(@Nullable SpannableStringBuilder content) {
        hiddenContent = content;
    }

    @Nullable
    private TokenImageSpan findTokenSpanUnderTouch(@NonNull Editable text, @NonNull Layout layout, float x, float y) {
        if (x < 0f || y < 0f || y > layout.getHeight()) return null;

        final int line = layout.getLineForVertical((int) y);

        // Don't treat taps in the line's empty gutter as token taps.
        final float leftEdge  = Math.min(layout.getLineLeft(line),  layout.getLineRight(line));
        final float rightEdge = Math.max(layout.getLineLeft(line),  layout.getLineRight(line));
        if (x < leftEdge || x > rightEdge) return null;

        final int offset = layout.getOffsetForHorizontal(line, x);
        final int qs = Math.max(0, offset - 1);
        final int qe = Math.min(text.length(), offset + 1);

        TokenImageSpan best = null;
        int bestStart = Integer.MIN_VALUE;

        @SuppressWarnings("unchecked")
        TokenImageSpan[] spans = text.getSpans(qs, qe, TokenImageSpan.class);
        for (TokenImageSpan s : spans) {
            final int start = text.getSpanStart(s);
            if (start > bestStart && isTouchInsideSpan(text, layout, s, x, y)) {
                // Near boundaries multiple spans can be returned; prefer the span with the greatest start index.
                bestStart = start;
                best = s;
            }
        }
        return best;
    }

    private boolean isTouchInsideSpan(@NonNull Editable text, @NonNull Layout layout,
        @NonNull TokenImageSpan span, float x, float y) {
        final int start = text.getSpanStart(span);
        final int end   = text.getSpanEnd(span);
        if (start < 0 || end <= start) return false;

        final int startLine = layout.getLineForOffset(start);
        final int endLine   = layout.getLineForOffset(end);

        for (int line = startLine; line <= endLine; line++) {
            final int top = layout.getLineTop(line);
            final int bottom = layout.getLineBottom(line);
            if (y < top || y > bottom) continue;

            final float left  = (line == startLine) ? layout.getPrimaryHorizontal(start) : layout.getLineLeft(line);
            final float right = (line == endLine)   ? layout.getPrimaryHorizontal(end)   : layout.getLineRight(line);

            if (x >= Math.min(left, right) && x <= Math.max(left, right)) return true;
        }
        return false;
    }

    @Override
    public boolean onTouchEvent(@NonNull MotionEvent e) {
        final Editable text = getText();
        final Layout layout = getLayout();
        if (text == null || layout == null) return super.onTouchEvent(e);

        final float x = e.getX() - getTotalPaddingLeft() + getScrollX();
        final float y = e.getY() - getTotalPaddingTop() + getScrollY();

        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                pressedTokenSpan = findTokenSpanUnderTouch(text, layout, x, y);
                if (pressedTokenSpan == null) return super.onTouchEvent(e);
                if (!isFocused()) {
                    suppressImeOnNextFocus();
                    requestFocusFromTouch();
                }
                return true;

            case MotionEvent.ACTION_MOVE:
                if (pressedTokenSpan == null) return super.onTouchEvent(e);
                if (!isTouchInsideSpan(text, layout, pressedTokenSpan, x, y)) pressedTokenSpan = null;
                return true;

            case MotionEvent.ACTION_UP:
                if (pressedTokenSpan == null) return super.onTouchEvent(e);
                if (isTouchInsideSpan(text, layout, pressedTokenSpan, x, y)) pressedTokenSpan.onClick();
                pressedTokenSpan = null;
                return true;

            case MotionEvent.ACTION_CANCEL:
                if (pressedTokenSpan != null) { pressedTokenSpan = null; return true; }
                return super.onTouchEvent(e);

            default:
                return super.onTouchEvent(e);
        }
    }

    @Override
    protected void onSelectionChanged(int selStart, int selEnd) {
        //Never let users select text
        selEnd = selStart;

        Editable text = getText();
        if (text != null) {
            //Make sure if we are in a span, we select the spot 1 space after the span end
            @SuppressWarnings("unchecked")
            TokenImageSpan[] spans = text.getSpans(selStart, selEnd, TokenImageSpan.class);
            for (TokenImageSpan span : spans) {
                int spanEnd = text.getSpanEnd(span);
                if (selStart <= spanEnd && text.getSpanStart(span) < selStart) {
                    if (spanEnd == text.length())
                        setSelection(spanEnd);
                    else
                        setSelection(spanEnd + 1);
                    return;
                }
            }

        }

        super.onSelectionChanged(selStart, selEnd);
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);

        // Reflow now, during layout, so the first draw doesn't use a layout that doesn't match the token sizes.
        if (w != oldw) {
            redrawTokens();
        }
    }

    @Override
    protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        super.onLayout(changed, left, top, right, bottom);
        lastLayout = getLayout(); //Used for checking text positions
    }

    /**
     * Collapse the view by removing all the tokens not on the first line. Displays a "+x" token.
     * Restores the hidden tokens when the view gains focus.
     *
     * @param hasFocus boolean indicating whether we have the focus or not.
     */
    public void performCollapse(boolean hasFocus) {
        internalEditInProgress = true;
        if (!hasFocus  && getObjects().size() > 1) {
            // Display +x thingy/ellipse if appropriate
            final Editable text = getText();
            if (text != null && hiddenContent == null && lastLayout != null) {

                //Ellipsize copies spans, so we need to stop listening to span changes here
                text.removeSpan(spanWatcher);

                Spanned ellipsized = SpanUtils.ellipsizeWithSpans(countSpan, getObjects().size(),
                        lastLayout.getPaint(), text, maxTextWidth());

                if (ellipsized != null) {
                    hiddenContent = new SpannableStringBuilder(text);
                    setText(ellipsized);
                    TextUtils.copySpansFrom(ellipsized, 0, ellipsized.length(),
                            TokenImageSpan.class, getText(), 0);
                    TextUtils.copySpansFrom(text, 0, hiddenContent.length(),
                            TokenImageSpan.class, hiddenContent, 0);
                    hiddenContent.setSpan(spanWatcher, 0, hiddenContent.length(), Spanned.SPAN_INCLUSIVE_INCLUSIVE);
                } else {
                    getText().setSpan(spanWatcher, 0, getText().length(), Spanned.SPAN_INCLUSIVE_INCLUSIVE);
                }
            }
        } else {
            if (hiddenContent != null) {
                setText(hiddenContent);
                TextUtils.copySpansFrom(hiddenContent, 0, hiddenContent.length(),
                        TokenImageSpan.class, getText(), 0);
                hiddenContent = null;

                // Avoid cursor jump (0 -> end) during expand
                final boolean wasCursorVisible = isCursorVisible();
                setCursorVisible(false);

                post(() -> {
                    Editable t = getText();
                    if (t != null) setSelection(t.length());
                    setCursorVisible(wasCursorVisible);
                });

                @SuppressWarnings("unchecked")
                TokenSpanWatcher[] watchers = getText().getSpans(0, getText().length(), TokenSpanWatcher.class);
                if (watchers.length == 0) {
                    //Span watchers can get removed in setText
                    getText().setSpan(spanWatcher, 0, getText().length(), Spanned.SPAN_INCLUSIVE_INCLUSIVE);
                }
            }
        }
        internalEditInProgress = false;
    }

    @Override
    public void onFocusChanged(boolean hasFocus, int direction, Rect previous) {
        super.onFocusChanged(hasFocus, direction, previous);

        // Collapse the view to a single line
        if (allowCollapse) performCollapse(hasFocus);
    }

    @SuppressWarnings("unchecked")
    @Override
    protected CharSequence convertSelectionToString(Object object) {
        selectedObject = (T) object;
        return "";
    }

    protected TokenImageSpan buildSpanForObject(T obj) {
        if (obj == null) {
            return null;
        }
        View tokenView = getViewForObject(obj);
        return new TokenImageSpan(tokenView, obj);
    }

    @Override
    protected void replaceText(CharSequence ignore) {
        clearComposingText();

        // Don't build a token for an empty String
        if (selectedObject == null || selectedObject.toString().equals("")) return;

        TokenImageSpan tokenSpan = buildSpanForObject(selectedObject);

        Editable editable = getText();
        long candidateRange = getCurrentCandidateTokenRange();
        int start = left(candidateRange), end = right(candidateRange);

        String original = TextUtils.substring(editable, start, end);

        //Keep track of  replacements for a bug workaround
        if (original.length() > 0) {
            lastCompletionText = original;
        }

        if (editable != null) {
            internalEditInProgress = true;
            if (tokenSpan == null) {
                editable.replace(start, end, "");
            } else if (shouldIgnoreToken(tokenSpan.getToken())) {
                editable.replace(start, end, "");
                if (listener != null) {
                    listener.onTokenIgnored(tokenSpan.getToken());
                }
            } else {
                SpannableStringBuilder ssb = new SpannableStringBuilder(tokenizer.wrapTokenValue(tokenToString(tokenSpan.token)));
                editable.replace(start, end, ssb);
                editable.setSpan(tokenSpan, start, start + ssb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                editable.insert(start + ssb.length(), " ");
            }
            internalEditInProgress = false;
        }
    }

    @Override
    public boolean extractText(@NonNull ExtractedTextRequest request, @NonNull ExtractedText outText) {
        try {
            return super.extractText(request, outText);
        } catch (IndexOutOfBoundsException ex) {
            Log.d(TAG, "Unable to extract completion text");
            return false;
        }
    }

    /**
     * Append a token object to the object list. May only be called from the main thread.
     *
     * @param object the object to add to the displayed tokens
     */
    @UiThread
    public void addObjectSync(T object) {
        if (object == null) return;
        if (shouldIgnoreToken(object)) {
            if (listener != null) {
                listener.onTokenIgnored(object);
            }
            return;
        }
        insertSpan(buildSpanForObject(object));
        if (getText() != null && isFocused()) setSelection(getText().length());
    }

    // An alternate address can make two different tokens equal. Only the span
    // the user opened is authoritative, in both the collapsed and full text.
    protected final boolean ownsVisibleSpan(TokenImageSpan span) {
        Editable visible = getText();
        if (visible == null || span == null || visible.getSpanStart(span) < 0) return false;
        Editable full = hiddenContent == null ? visible : hiddenContent;
        if (full.getSpanStart(span) < 0) return false;
        @SuppressWarnings("unchecked")
        TokenImageSpan[] spans = full.getSpans(0, full.length(), TokenImageSpan.class);
        for (TokenImageSpan other : spans) {
            if (other != span && other.getToken() == span.getToken()) return false;
        }
        return true;
    }

    @UiThread
    protected final void removeVisibleSpan(TokenImageSpan span) {
        if (!ownsVisibleSpan(span)) return;
        // The full buffer owns the watcher. Its callback can replace the displayed text.
        if (hiddenContent != null) removeSpan(hiddenContent, span);
        Editable visible = getText();
        if (visible != null && visible.getSpanStart(span) >= 0) removeSpan(visible, span);
        if (getText() != null) updateCountSpan();
    }

    /**
     * Remove an object from the token list. Will remove duplicates if present or do nothing if no
     * object is present in the view. Uses {@link Object#equals(Object)} to find objects. May only
     * be called from the main thread
     *
     * @param object object to remove, may be null or not in the view
     */
    @UiThread
    public void removeObjectSync(T object) {
        //To make sure all the appropriate callbacks happen, we just want to piggyback on the
        //existing code that handles deleting spans when the text changes
        ArrayList<Editable>texts = new ArrayList<>();
        //If there is hidden content, it's important that we update it first
        if (hiddenContent != null) {
            texts.add(hiddenContent);
        }
        if (getText() != null) {
            texts.add(getText());
        }

        // If the object is currently visible, remove it
        for (Editable text: texts) {
            @SuppressWarnings("unchecked")
            TokenImageSpan[] spans = text.getSpans(0, text.length(), TokenImageSpan.class);
            for (TokenImageSpan span : spans) {
                if (span.getToken().equals(object)) {
                    removeSpan(text, span);
                }
            }
        }

        updateCountSpan();
    }

    /**
     * Set the count span the current number of hidden objects
     */
    private void updateCountSpan() {
        Editable text = getText();

        int visibleCount = getText().getSpans(0, getText().length(), TokenImageSpan.class).length;
        countSpan.setCount(getObjects().size() - visibleCount);

        SpannableStringBuilder spannedCountText = new SpannableStringBuilder(countSpan.getCountText());
        spannedCountText.setSpan(countSpan, 0, spannedCountText.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);

        internalEditInProgress = true;
        int countStart = text.getSpanStart(countSpan);
        if (countStart != -1) {
            //Span is in the text, replace existing text
            //This will also remove the span if the count is 0
            text.replace(countStart, text.getSpanEnd(countSpan), spannedCountText);
        } else {
            text.append(spannedCountText);
        }

        internalEditInProgress = false;
    }

    /**
     * Remove a span from the current EditText and fire the appropriate callback
     *
     * @param text Editable to remove the span from
     * @param span TokenImageSpan to be removed
     */
    private void removeSpan(Editable text, TokenImageSpan span) {
        //We usually add whitespace after a token, so let's try to remove it as well if it's present
        int end = text.getSpanEnd(span);
        if (end < text.length() && text.charAt(end) == ' ') {
            end += 1;
        }

        internalEditInProgress = true;
        text.delete(text.getSpanStart(span), end);
        internalEditInProgress = false;

        if (allowCollapse && !isFocused()) {
            updateCountSpan();
        }
    }

    /**
     * Insert a new span for an Object
     *
     * @param tokenSpan span to insert
     */
    private void insertSpan(TokenImageSpan tokenSpan) {
        CharSequence ssb = tokenizer.wrapTokenValue(tokenToString(tokenSpan.token));

        Editable editable = getText();
        if (editable == null) return;

        // If we haven't hidden any objects yet, we can try adding it
        if (hiddenContent == null) {
            internalEditInProgress = true;
            int offset = editable.length();

            long currentRange = getCurrentCandidateTokenRange();
            if (right(currentRange) - left(currentRange) > 0) {
                // The user has entered some text that has not yet been tokenized.
                // Find the beginning of this text and insert the new token there.
                offset = left(currentRange);
            }

            editable.insert(offset, ssb);
            editable.insert(offset  + ssb.length(), " ");
            editable.setSpan(tokenSpan, offset, offset + ssb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            internalEditInProgress = false;
        } else {
            CharSequence tokenText = tokenizer.wrapTokenValue(tokenToString(tokenSpan.getToken()));
            int start = hiddenContent.length();
            hiddenContent.append(tokenText);
            hiddenContent.append(" ");
            hiddenContent.setSpan(tokenSpan, start, start + tokenText.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            updateCountSpan();
        }
    }

    protected class TokenImageSpan extends ViewSpan implements NoCopySpan {
        private T token;

        @SuppressWarnings("WeakerAccess")
        public TokenImageSpan(View d, T token) {
            super(d, TokenCompleteTextView.this);
            this.token = token;
        }

        @SuppressWarnings("WeakerAccess")
        public T getToken() {
            return this.token;
        }

        @SuppressWarnings("WeakerAccess")
        public void onClick() {
            Editable text = getText();
            if (text == null) return;

            if (getSelectionStart() != text.getSpanEnd(this)) {
                //Make sure the selection is not in the middle of the span
                setSelection(text.getSpanEnd(this));
            }
        }
    }

    public interface TokenListener<T> {
        void onTokenAdded(T token);
        void onTokenRemoved(T token);
        void onTokenIgnored(T token);
    }

    private class TokenSpanWatcher implements SpanWatcher {

        @SuppressWarnings("unchecked")
        @Override
        public void onSpanAdded(Spannable text, Object what, int start, int end) {
            if (what instanceof TokenCompleteTextView<?>.TokenImageSpan && !savingState) {
                TokenImageSpan token = (TokenImageSpan) what;

                // If we're not focused: collapse the view if necessary
                if (!isFocused() && allowCollapse) performCollapse(false);

                if (listener != null)
                    listener.onTokenAdded(token.getToken());
            }
        }

        @SuppressWarnings("unchecked")
        @Override
        public void onSpanRemoved(Spannable text, Object what, int start, int end) {
            if (what instanceof TokenCompleteTextView<?>.TokenImageSpan && !savingState) {
                TokenImageSpan token = (TokenImageSpan) what;

                if (listener != null)
                    listener.onTokenRemoved(token.getToken());
            }
        }

        @Override
        public void onSpanChanged(Spannable text, Object what,
                                  int oldStart, int oldEnd, int newStart, int newEnd) {
        }
    }

    private class TokenTextWatcher implements TextWatcher {
        ArrayList<TokenImageSpan> spansToRemove = new ArrayList<>();

        @Override
        public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            // count > 0 means something will be deleted
            if (count > 0 && getText() != null) {
                Editable text = getText();

                int end = start + count;

                @SuppressWarnings("unchecked")
                TokenImageSpan[] spans = text.getSpans(start, end, TokenImageSpan.class);

                //NOTE: I'm not completely sure this won't cause problems if we get stuck in a text changed loop
                //but it appears to work fine. Spans will stop getting removed if this breaks.
                ArrayList<TokenImageSpan> spansToRemove = new ArrayList<>();
                for (TokenImageSpan token : spans) {
                    if (text.getSpanStart(token) < end && start < text.getSpanEnd(token)) {
                        spansToRemove.add(token);
                    }
                }
                this.spansToRemove = spansToRemove;
            }
        }

        @Override
        public void afterTextChanged(Editable text) {
            ArrayList<TokenImageSpan> spansCopy = new ArrayList<>(spansToRemove);
            spansToRemove.clear();
            for (TokenImageSpan token : spansCopy) {
                //Only remove it if it's still present
                if (text.getSpanStart(token) != -1 && text.getSpanEnd(token) != -1) {
                    removeSpan(text, token);
                }

            }
        }

        @Override
        public void onTextChanged(CharSequence s, int start, int before, int count) {
        }
    }

    @Override
    public Parcelable onSaveInstanceState() {
        removeListeners();
        try {
            savingState = true;
            Parcelable parent = super.onSaveInstanceState();
            savingState = false;
            SavedState state = new SavedState(parent);
            state.allowCollapse = allowCollapse;
            state.performBestGuess = performBestGuess;
            state.tokenizer = tokenizer;
            CharSequence content = getContentText();
            state.contentText = content == null ? "" : content.toString();
            saveTokens(state, hiddenContent != null ? hiddenContent : getText());
            return state;
        } finally {
            // Android may take a snapshot without recreating the running editor.
            savingState = false;
            addListeners();
        }
    }

    private void saveTokens(SavedState state, @Nullable Spanned content) {
        // Recipient and the String fixture use the original Serializable wire.
        // Never depend on a generic Signature being retained by the shrinker.
        state.parcelableClassName = SavedState.SERIALIZABLE_PLACEHOLDER;
        @SuppressWarnings("unchecked")
        TokenImageSpan[] spans = content == null ? null : content.getSpans(0, content.length(), TokenImageSpan.class);
        int count = spans == null ? 0 : spans.length;
        long[] order = new long[count];
        for (int i = 0; i < count; i++) {
            int ordinal = spans[i].getToken() instanceof Serializable ? i : i | Integer.MIN_VALUE;
            order[i] = pack(content.getSpanStart(spans[i]), ordinal);
        }
        int saved = count == 0 ? 0 : ComposerFields.tokenOrderV1(order);
        if (saved < 0 || saved > count) throw new IllegalStateException("Missing recipient order");
        if (saved != count) Log.e(TAG, "Some tokens not Serializable/Parcelable; state restore may be incorrect");
        state.tokenStarts = new int[saved];
        state.tokenEnds = new int[saved];
        ArrayList<Serializable> tokens = new ArrayList<>(saved);
        for (int i = 0; i < saved; i++) {
            TokenImageSpan span = spans[right(order[i])];
            state.tokenStarts[i] = left(order[i]);
            state.tokenEnds[i] = content.getSpanEnd(span);
            tokens.add((Serializable) span.getToken());
        }
        state.baseObjects = tokens;
    }

    private void restoreTokenSpansFromState(
        @NonNull Editable editable,
        @NonNull List<T> objects,
        @Nullable int[] starts,
        @Nullable int[] ends
    ) {
        // Defensive: clear any existing token spans before restoring saved ranges.
        @SuppressWarnings("unchecked")
        TokenImageSpan[] existing = editable.getSpans(0, editable.length(), TokenImageSpan.class);
        for (TokenImageSpan s : existing) {
            editable.removeSpan(s);
        }

        if (objects.isEmpty()) return;

        int count = objects.size();
        if (starts == null || ends == null || starts.length != count || ends.length != count) {
            return;
        }

        for (int i = 0; i < count; i++) {
            int start = starts[i];
            int end = ends[i];

            if (start < 0 || end > editable.length() || start >= end) continue;

            TokenImageSpan span = buildSpanForObject(objects.get(i));
            if (span != null) {
                editable.setSpan(span, start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
        }
    }

    @SuppressWarnings("unchecked")
    @Override
    public void onRestoreInstanceState(Parcelable state) {
        if (!(state instanceof SavedState)) {
            super.onRestoreInstanceState(state);
            return;
        }

        SavedState ss = (SavedState) state;
        super.onRestoreInstanceState(ss.getSuperState());

        allowCollapse = ss.allowCollapse;
        performBestGuess = ss.performBestGuess;
        tokenizer = ss.tokenizer;

        // Ensure we don't register duplicate watchers during restore.
        removeListeners();

        List<T> objects = (List<T>) ss.baseObjects;

        savingState = true;
        internalEditInProgress = true;
        try {
            // Start from a clean expanded state. Collapse (and hiddenContent) will be rebuilt after restore if needed.
            hiddenContent = null;

            // Restore text once, then re-attach token spans by saved ranges.
            setText(ss.contentText != null ? ss.contentText : "");

            Editable editable = getText();
            if (editable != null && objects != null) {
                restoreTokenSpansFromState(editable, objects, ss.tokenStarts, ss.tokenEnds);
                setSelection(editable.length());
            }
        } finally {
            internalEditInProgress = false;
            savingState = false;
            addListeners();
        }

        // Collapse the view if necessary
        if (!isFocused() && allowCollapse) {
            post(new Runnable() {
                @Override
                public void run() {
                    //Resize the view and display the +x if appropriate
                    performCollapse(isFocused());
                }
            });
        }
    }

    /**
     * Handle saving the token state
     */
    private static class SavedState extends BaseSavedState {
        static final String SERIALIZABLE_PLACEHOLDER = "Serializable";

        boolean allowCollapse;
        boolean performBestGuess;
        String parcelableClassName;
        List<?> baseObjects;
        String tokenizerClassName;
        Tokenizer tokenizer;
        @Nullable String contentText;
        @Nullable int[] tokenStarts;
        @Nullable int[] tokenEnds;

        @SuppressWarnings({"rawtypes", "deprectation"})
        SavedState(Parcel in) {
            super(in);
            allowCollapse = in.readInt() != 0;
            performBestGuess = in.readInt() != 0;
            parcelableClassName = in.readString();
            if (SERIALIZABLE_PLACEHOLDER.equals(parcelableClassName)) {
                @SuppressWarnings("deprecation")
                Serializable objects = in.readSerializable();
                baseObjects = (ArrayList) objects;
            } else {
                try {
                    ClassLoader loader = Class.forName(parcelableClassName).getClassLoader();
                    @SuppressWarnings("deprecation")
                    ArrayList objects = in.readArrayList(loader);
                    baseObjects = objects;
                } catch (ClassNotFoundException ex) {
                    //This should really never happen, class had to be available to get here
                    throw new RuntimeException(ex);
                }
            }
            tokenizerClassName = in.readString();
            try {
                ClassLoader loader = Class.forName(tokenizerClassName).getClassLoader();
                @SuppressWarnings("deprecation")
                Tokenizer parcel = in.readParcelable(loader);
                tokenizer = parcel;
            } catch (ClassNotFoundException ex) {
                //This should really never happen, class had to be available to get here
                throw new RuntimeException(ex);
            }
            // Backward-compatible: older parcels don't contain the fields below.
            if (in.dataAvail() > 0) {
                contentText = in.readString();
                tokenStarts = in.createIntArray();
                tokenEnds = in.createIntArray();
            }
        }

        SavedState(Parcelable superState) {
            super(superState);
        }

        @Override
        public void writeToParcel(@NonNull Parcel out, int flags) {
            super.writeToParcel(out, flags);
            out.writeInt(allowCollapse ? 1 : 0);
            out.writeInt(performBestGuess ? 1 : 0);
            if (SERIALIZABLE_PLACEHOLDER.equals(parcelableClassName)) {
                out.writeString(SERIALIZABLE_PLACEHOLDER);
                out.writeSerializable((Serializable)baseObjects);
            } else {
                out.writeString(parcelableClassName);
                out.writeList(baseObjects);
            }
            out.writeString(tokenizer.getClass().getCanonicalName());
            out.writeParcelable(tokenizer, 0);
            out.writeString(contentText);
            out.writeIntArray(tokenStarts);
            out.writeIntArray(tokenEnds);
        }

        @NonNull
        @Override
        public String toString() {
            String str = "TokenCompleteTextView.SavedState{"
                    + Integer.toHexString(System.identityHashCode(this))
                    + " tokens=" + baseObjects;
            return str + "}";
        }

        @SuppressWarnings("hiding")
        public static final Parcelable.Creator<SavedState> CREATOR
                = new Parcelable.Creator<SavedState>() {
            public SavedState createFromParcel(Parcel in) {
                return new SavedState(in);
            }

            public SavedState[] newArray(int size) {
                return new SavedState[size];
            }
        };
    }

    private class TokenInputConnection extends InputConnectionWrapper {

        TokenInputConnection(InputConnection target, boolean mutable) {
            super(target, mutable);
        }

        @Override
        public boolean setComposingText(CharSequence text, int newCursorPosition) {
            //There's an issue with some keyboards where they will try to insert the first word
            //of the prefix as the composing text
            CharSequence hint = getHint();
            if (hint != null && text != null) {
                String firstWord = hint.toString().trim().split(" ")[0];
                if (!firstWord.isEmpty() && firstWord.equals(text.toString())) {
                    text = ""; //It was trying to use th hint, so clear that text
                }
            }

            //Also, some keyboards don't correctly respect the replacement if the replacement
            //is the same number of characters as the replacement span
            //We need to ignore this value if it's available
            if (lastCompletionText != null && text != null &&
                    text.length() == lastCompletionText.length() + 1 &&
                    text.toString().startsWith(lastCompletionText)) {
                text = text.subSequence(text.length() - 1, text.length());
                lastCompletionText = null;
            }

            return super.setComposingText(text, newCursorPosition);
        }
    }
}
