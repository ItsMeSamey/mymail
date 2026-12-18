package app.smallthings.email.legacy.helper;


import app.smallthings.email.legacy.mail.internet.MimeUtility;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class UtilityTest {

    @Test
    public void stripNewLines_removesLeadingCarriageReturns() {
        String result = MimeUtility.unfold("\r\rTest");

        assertEquals("Test", result);
    }

    @Test
    public void stripNewLines_removesLeadingLineFeeds() {
        String result = MimeUtility.unfold("\n\nTest\n\n");

        assertEquals("Test", result);
    }

    @Test
    public void stripNewLines_removesTrailingCarriageReturns() {
        String result = MimeUtility.unfold("Test\r\r");

        assertEquals("Test", result);
    }

    @Test
    public void stripNewLines_removesMidCarriageReturns() {
        String result = MimeUtility.unfold("Test\rTest");

        assertEquals("TestTest", result);
    }

    @Test
    public void stripNewLines_removesMidLineFeeds() {
        String result = MimeUtility.unfold("Test\nTest");

        assertEquals("TestTest", result);
    }

    @Test
    public void arrayContains_withObject_returnTrue() {
        Object[] container = { 10, 20, 30, 40, 50, 60, 71, 80, 90, 91 };

        boolean result = Utility.arrayContains(container, 10);

        assertTrue(result);
    }

    @Test
    public void arrayContains_withoutObject_returnFalse() {
        Object[] container = { 10, 20, 30, 40, 50, 60, 71, 80, 90, 91 };

        boolean result = Utility.arrayContains(container, 11);

        assertFalse(result);
    }

    @Test
    public void arrayContainsAny_withObject_returnsTrue() {
        Object[] container = { 10, 20, 30, 40, 50, 60, 71, 80, 90, 91 };

        boolean result = Utility.arrayContainsAny(container, 1, 2, 3, 10);

        assertTrue(result);
    }

    @Test
    public void arrayContainsAny_withoutObject_returnsFalse() {
        Object[] container = { 10, 20, 30, 40, 50, 60, 71, 80, 90, 91 };

        boolean result = Utility.arrayContainsAny(container, 1, 2, 3, 4);

        assertFalse(result);
    }
}
