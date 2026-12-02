package org.smallthingz.blitz;

import android.content.Context;
import android.util.DisplayMetrics;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.zip.GZIPInputStream;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.shadows.ShadowViewGroup;

/** Replays native layout responses for the two offline messages; MessageBodyView builds the actual views. */
@Implements(value = EmailHtmlView.class, isInAndroidSdk = false)
public class PressedMessageLayout extends ShadowViewGroup {
    @Implementation
    public static EmailHtmlView.Document prepare(Context context, String html, int width, int height, boolean dark)
            throws IOException, NoSuchAlgorithmException {
        MailDom.Parsed mail = MailDom.read(html);
        DisplayMetrics metrics = context.getResources().getDisplayMetrics();
        ByteArrayOutputStream request = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(request)) {
            out.writeInt(mail.wire.length);
            out.writeFloat(width / metrics.density);
            out.writeFloat(height / metrics.density);
            out.writeFloat(metrics.density);
            out.writeByte(dark ? 1 : 0);
            out.write(mail.wire);
        }
        byte[] packet = request.toByteArray();
        String digest = java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(packet));
        String resource = "/reader/swipe/" + digest + ".wire.gz";
        InputStream stream = PressedMessageLayout.class.getResourceAsStream(resource);
        if (stream == null) throw new IOException("Missing native layout for " + resource);
        try (GZIPInputStream input = new GZIPInputStream(stream)) {
            return new EmailHtmlView.Document(ViewTree.read(input.readAllBytes(), ReaderTextContrast.readerCanvas(html)),
                    width, mail.paragraphFlow);
        }
    }

    @Implements(value = MessageBodyView.class, isInAndroidSdk = false)
    public static class OrdinaryWorker extends ShadowViewGroup { }
}
