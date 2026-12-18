package org.smallthingz.blitz;

import android.content.Context;
import java.util.concurrent.atomic.AtomicInteger;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;

/** Run the real HTML parser and return a typed layout fixture in place of device JNI. */
@Implements(value = EmailHtmlView.class, isInAndroidSdk = false)
public class ShadowPressedDocument extends org.robolectric.shadows.ShadowViewGroup {
    public static final AtomicInteger prepares = new AtomicInteger();

    @Implementation
    protected static EmailHtmlView.Document prepare(Context context, String html, int width, int height, boolean dark)
            throws Exception {
        MailDom.parse(html);
        prepares.incrementAndGet();
        byte[] emptyTree = { 2, 0, 0, 0, 6, 0, 0, 0, 0, 0 };
        var constructor = EmailHtmlView.Document.class.getDeclaredConstructor(ViewTree.class, int.class);
        constructor.setAccessible(true);
        return constructor.newInstance(ViewTree.read(emptyTree), width);
    }
}
