package org.smallthingz.blitz;

import java.util.ArrayList;
import java.util.List;
import org.smallthingz.blitz.ViewTree.Element;

/** One repeated text table in a bounded surrounding document. */
final class TablePlan {
    static { ViewTree.Library.ensureLoaded(); }

    final Element table;
    final List<Element> rows;
    final List<Element> representatives = new ArrayList<>();
    int[] classes;

    private TablePlan(Element table, List<Element> rows) {
        this.table = table;
        this.rows = rows;
    }

    static native TablePlan find(Element root, int parts);

    native boolean classify(TableWitnessClasses metrics);
}
