package com.tokenautocomplete;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import android.content.Context;
import android.os.Parcel;
import android.os.Parcelable;
import android.text.Editable;
import android.text.Spanned;
import android.text.SpannableStringBuilder;
import android.view.View;
import android.widget.TextView;
import androidx.appcompat.view.ContextThemeWrapper;
import androidx.test.core.app.ApplicationProvider;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import java.lang.reflect.Field;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@RunWith(RobolectricTestRunner.class)
public class TokenCompleteTextViewStateRestoreTest {

    static class TestTokenView extends TokenCompleteTextView<String> {
        TestTokenView(Context context) { super(context); }

        @Override protected View getViewForObject(String object) {
            TextView tv = new TextView(getContext());
            tv.setText(object);
            return tv;
        }

        @Override protected String defaultObject(String completionText) {
            return completionText;
        }

        String visibleText() {
            return getText() == null ? "" : getText().toString();
        }

        String fullText() {
            CharSequence c = getContentText();
            return c == null ? "" : c.toString();
        }
    }

    private static Context themedContext() {
        Context base = ApplicationProvider.getApplicationContext();
        return new ContextThemeWrapper(base, androidx.appcompat.R.style.Theme_AppCompat);
    }

    private static TestTokenView newView(Context context, boolean allowCollapse) {
        TestTokenView v = new TestTokenView(context);
        v.allowCollapse(allowCollapse);
        return v;
    }

    private static TestTokenView roundTrip(Context context, TestTokenView before) {
        Parcelable state = before.onSaveInstanceState();
        TestTokenView after = newView(context, true);
        after.onRestoreInstanceState(state);
        return after;
    }

    private static int countOccurrences(String haystack, String needle) {
        int count = 0, idx = 0;
        while ((idx = haystack.indexOf(needle, idx)) != -1) {
            count++;
            idx += needle.length();
        }
        return count;
    }

    private static int countPlusIndicators(String s) {
        Matcher m = Pattern.compile("\\+\\d+").matcher(s);
        int count = 0;
        while (m.find()) count++;
        return count;
    }

    @Test
    public void restore_singleToken_plusTail_noDuplication_fullTextPreserved() {
        Context context = themedContext();

        TestTokenView before = newView(context, false);
        before.addObjectSync("one@example.com");
        before.getText().append("tail");

        String expectedFull = before.fullText();
        TestTokenView after = roundTrip(context, before);

        assertEquals(expectedFull, after.fullText());
        assertEquals(List.of("one@example.com"), after.getObjects());
        assertEquals(1, countOccurrences(after.fullText(), "one@example.com"));
        assertTrue(after.fullText().contains("tail"));
    }

    @Test
    public void restore_twoTokens_plusTail_noDuplication_andOrderPreserved() {
        Context context = themedContext();

        TestTokenView before = newView(context, false);
        before.addObjectSync("one@example.com");
        before.addObjectSync("two@example.com");
        before.getText().append("tail");

        String expectedFull = before.fullText();
        TestTokenView after = roundTrip(context, before);

        assertEquals(expectedFull, after.fullText());
        assertEquals(List.of("one@example.com", "two@example.com"), after.getObjects());
        assertEquals(1, countOccurrences(after.fullText(), "one@example.com"));
        assertEquals(1, countOccurrences(after.fullText(), "two@example.com"));
        assertTrue(after.fullText().contains("tail"));
    }

    @Test
    public void restore_fromCollapsedState_doesNotPersistPlusIndicator_andRestoresFullContent() throws Exception {
        Context context = themedContext();

        TestTokenView before = newView(context, true);
        before.addObjectSync("one@example.com");
        before.addObjectSync("two@example.com");
        before.addObjectSync("three@example.com");
        before.getText().append("tail");

        String expectedExpanded = before.fullText();
        assertEquals(0, countPlusIndicators(expectedExpanded)); // expanded content must never contain "+x"

        // Deterministically simulate "collapsed" state
        Field hiddenField = TokenCompleteTextView.class.getDeclaredField("hiddenContent");
        hiddenField.setAccessible(true);

        assertTrue("Test relies on TextView using SpannableStringBuilder internally",
            before.getText() instanceof SpannableStringBuilder);
        hiddenField.set(before, before.getText());

        // Visible/collapsed representation
        before.setText("one@example.com, +2");

        assertEquals(1, countPlusIndicators(before.visibleText()));
        assertEquals(expectedExpanded, before.fullText()); // full text comes from hiddenContent

        Parcelable state = parcelRoundTrip(before.onSaveInstanceState());
        TestTokenView after = newView(context, true);
        after.onRestoreInstanceState(state);
        assertEquals(expectedExpanded.length(), after.getSelectionStart());
        assertEquals(expectedExpanded.length(), after.getSelectionEnd());

        // Restored full text must not contain "+x"
        assertEquals(expectedExpanded, after.fullText());
        assertEquals(0, countPlusIndicators(after.fullText()));

        assertEquals(List.of("one@example.com", "two@example.com", "three@example.com"), after.getObjects());
        assertTrue(after.fullText().contains("tail"));

        // No duplicated raw token text
        assertEquals(1, countOccurrences(after.fullText(), "one@example.com"));
        assertEquals(1, countOccurrences(after.fullText(), "two@example.com"));
        assertEquals(1, countOccurrences(after.fullText(), "three@example.com"));
    }

    @Test
    public void changedSpanWithSameCaretRecomputesCandidateAndPreservesOrder() throws Exception {
        Context context = themedContext();
        TestTokenView before = newView(context, false);
        Editable text = before.getText();
        text.append("aaa bbb tail");
        Object second = before.buildSpanForObject("second");
        text.setSpan(second, 4, 7, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        text.setSpan(before.buildSpanForObject("first"), 0, 3, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        before.setSelection(text.length());
        assertEquals("tail", before.currentCompletionText());
        text.append("!");
        before.setSelection(text.length());
        assertEquals("tail!", before.currentCompletionText());
        assertNull(before.candidatePrefix(text, 5, 6));
        assertEquals(" tail!", before.candidatePrefix(text, text.length(), text.length()));

        text.setSpan(second, 4, 5, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        assertEquals("bb tail!", before.currentCompletionText());
        Parcelable state = parcelRoundTrip(before.onSaveInstanceState());
        assertEquals("Serializable", field(state, "parcelableClassName"));
        assertEquals(List.of("first", "second"), field(state, "baseObjects"));
        assertArrayEquals(new int[] {0, 4}, (int[]) field(state, "tokenStarts"));
        assertArrayEquals(new int[] {3, 5}, (int[]) field(state, "tokenEnds"));

        TestTokenView after = newView(context, false);
        after.onRestoreInstanceState(state);
        assertEquals("aaa bbb tail!", after.fullText());
        assertEquals(List.of("first", "second"), after.getObjects());
    }

    private static Parcelable parcelRoundTrip(Parcelable state) throws Exception {
        Parcel parcel = Parcel.obtain();
        try {
            state.writeToParcel(parcel, 0);
            parcel.setDataPosition(0);
            Parcelable.Creator<?> creator = (Parcelable.Creator<?>) field(state, "CREATOR");
            Parcelable copy = (Parcelable) creator.createFromParcel(parcel);
            assertEquals(0, parcel.dataAvail());
            assertEquals(field(state, "contentText"), field(copy, "contentText"));
            assertEquals(field(state, "baseObjects"), field(copy, "baseObjects"));
            assertArrayEquals((int[]) field(state, "tokenStarts"), (int[]) field(copy, "tokenStarts"));
            assertArrayEquals((int[]) field(state, "tokenEnds"), (int[]) field(copy, "tokenEnds"));
            return copy;
        } finally {
            parcel.recycle();
        }
    }

    private static Object field(Parcelable state, String name) throws Exception {
        Field field = state.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(state);
    }
}
