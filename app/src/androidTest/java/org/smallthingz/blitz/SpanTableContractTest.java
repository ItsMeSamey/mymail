package org.smallthingz.blitz;

import android.content.Context;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.TextView;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;
import org.junit.runner.RunWith;

import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class SpanTableContractTest {
    @Test public void anIntrinsicItineraryMountsEachSelectableCellOnceAndDeclinesNarrowWidth() {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        float density = context.getResources().getDisplayMetrics().density;
        int width = Math.round(360 * density);
        String html = "<html><head><style>body{margin:0}</style></head><body dir=rtl><table dir=ltr><tr>" +
                "<td dir=rtl rowspan=2>Tuesday</td><td>Morning</td></tr><tr><td>Afternoon</td></tr></table></body></html>";
        EmailHtmlView.Document doc = EmailHtmlView.LayoutWire.prepare(html, width, width * 2, density, false).decode();
        assertNotNull(doc.spans);
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            EmailHtmlView host = new EmailHtmlView(context);
            host.displayDocument(doc, null, null, new TableViewport.Listener() {
                @Override public void ready() {}
                @Override public void unsupported() {}
            });
            measure(host, width);
            ViewGroup body = (ViewGroup)host.getChildAt(0);
            SpanTable grid = (SpanTable)body.getChildAt(0);
            assertEquals(body.getWidth() - body.getPaddingRight(), grid.getRight());
            assertEquals(View.LAYOUT_DIRECTION_LTR, grid.getLayoutDirection());
            assertEquals(3, grid.getChildCount());
            AccessibilityNodeInfo.CollectionInfo collection = grid.createAccessibilityNodeInfo().getCollectionInfo();
            assertEquals(2, collection.getRowCount());
            assertEquals(2, collection.getColumnCount());
            ViewGroup day = (ViewGroup)grid.getChildAt(0);
            assertEquals(View.LAYOUT_DIRECTION_RTL, day.getLayoutDirection());
            View morning = grid.getChildAt(1), afternoon = grid.getChildAt(2);
            assertEquals(day.getTop(), morning.getTop());
            assertEquals(day.getBottom(), afternoon.getBottom());
            assertTrue(day.getRight() < morning.getLeft());
            assertEquals(morning.getLeft(), afternoon.getLeft());
            TextView text = (TextView)day.getChildAt(0);
            assertEquals("Tuesday", text.getText().toString());
            assertTrue(text.isTextSelectable());
            AccessibilityNodeInfo.CollectionItemInfo cell = text.createAccessibilityNodeInfo().getCollectionItemInfo();
            assertEquals(2, cell.getRowSpan());
            assertEquals(0, cell.getColumnIndex());
            measure(host, Math.round(20 * density));
            assertEquals(View.INVISIBLE, grid.getVisibility());
        });
    }

    private static void measure(View view, int width) {
        view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED);
        view.layout(0, 0, width, view.getMeasuredHeight());
    }
}
