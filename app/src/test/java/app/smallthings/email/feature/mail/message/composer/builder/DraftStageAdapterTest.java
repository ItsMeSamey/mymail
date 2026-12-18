package app.smallthings.email.legacy.message;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;

import app.smallthings.email.core.android.testing.RobolectricTest;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;

public class DraftStageAdapterTest extends RobolectricTest {
    private final List<Integer> reads = new ArrayList<>();

    private IdentityHeaderParser.DraftInput fixture(long footer) {
        return new IdentityHeaderParser.DraftInput() {
            @Override public String readPart(int kind) {
                reads.add(kind);
                return kind == 2 ? "abc" : "a💌b";
            }

            @Override public long footer() {
                reads.add(4);
                return footer;
            }
        };
    }

    @Test public void invalidPrimaryStopsBeforeReadingOptionalPartOrFooter() throws Exception {
        assertEquals(-3, stage("-1", 1L << 32, new String[3], new int[2]));
        assertEquals(List.of(2), reads);
    }

    @Test public void legacyHtmlFallbackAndUtf16AlternateStageBeforeFooter() throws Exception {
        String[] parts = new String[3];
        int[] anchors = new int[2];
        assertEquals(3, stage("3", 1L << 32, parts, anchors));
        assertEquals(List.of(2, 3, 4), reads);
        assertArrayEquals(new String[]{"", "abc", "ab"}, parts);
        assertArrayEquals(new int[]{0, 0}, anchors);
    }

    @Test public void invalidFooterDoesNotProduceAnEditorReceipt() throws Exception {
        assertEquals(-4, stage("3", 2L << 32, new String[3], new int[2]));
        assertEquals(List.of(2, 3, 4), reads);
    }

    private int stage(String offset, long footer, String[] parts, int[] anchors) throws Exception {
        return IdentityHeaderParser.stageEditorV1(3, false, offset, "1", "1", "2", parts, anchors, fixture(footer));
    }
}
