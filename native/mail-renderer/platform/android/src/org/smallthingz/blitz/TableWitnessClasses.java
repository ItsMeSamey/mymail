package org.smallthingz.blitz;

import android.graphics.Paint;
import android.os.LocaleList;
import java.util.List;
import org.smallthingz.blitz.ViewTree.Element;

/** Research-only shape classes. Compare with stock Android line breaks and bounds before using. */
final class TableWitnessClasses {
    static { ViewTree.Library.ensureLoaded(); }

    private final Paint paint;
    private final float density, fontScale;
    private final LocaleList locales;

    TableWitnessClasses(Paint snapshot, float density, float fontScale) {
        paint = new Paint(snapshot);
        locales = snapshot.getTextLocales();
        this.density = density;
        this.fontScale = fontScale;
    }

    native int[] classify(List<Element> rows);
}
