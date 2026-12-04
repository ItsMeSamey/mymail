package org.smallthingz.blitz;

import java.util.ArrayList;
import java.util.List;
import org.smallthingz.blitz.ViewTree.Element;

/** One repeated text table in a bounded surrounding document. */
final class TablePlan {
    final Element table;
    final List<Element> rows;
    final List<Element> representatives = new ArrayList<>();
    int[] classes;

    private TablePlan(Element table, List<Element> rows) {
        this.table = table;
        this.rows = rows;
    }

    static TablePlan find(Element root, int parts) {
        TablePlan plan = root == null ? null : findTable(root, parts);
        return plan == null || outside(root, plan.table, 192) < 0 ? null : plan;
    }

    private static int outside(Element node, Element table, int left) {
        if (node == table) return left;
        if (--left < 0) return -1;
        for (Object child : node.children) {
            left = child instanceof Element ? outside((Element)child, table, left) : left - 1;
            if (left < 0) return -1;
        }
        return left;
    }

    private static TablePlan findTable(Element node, int parts) {
        if (node.kind == ViewTree.TABLE && node.style.width == -1 && Float.isNaN(node.style.height)) {
            List<Element> rows = new ArrayList<>();
            if (collect(node, rows) && rows.size() >= 100 &&
                    parts - rows.size() * (1 + rows.get(0).children.length) <= 100) {
                return new TablePlan(node, rows);
            }
        }
        for (Object child : node.children) {
            if (child instanceof Element) {
                TablePlan nested = findTable((Element) child, parts);
                if (nested != null) return nested;
            }
        }
        return null;
    }

    private static boolean collect(Element container, List<Element> rows) {
        for (Object item : container.children) {
            if (!(item instanceof Element)) continue;
            Element row = (Element)item;
            if (row.kind == ViewTree.TABLE_GROUP) {
                if (!collect(row, rows)) return false;
            } else if (row.kind == ViewTree.TABLE_ROW && rows.size() < 512 &&
                    Float.isNaN(row.style.height) && row.children.length > 0 && row.children.length <= 8 &&
                    (rows.isEmpty() || rows.get(0).children.length == row.children.length)) {
                for (Object child : row.children) {
                    if (!(child instanceof Element)) return false;
                    Element cell = (Element)child;
                    if (cell.kind != ViewTree.TABLE_CELL || cell.colspan != 1 ||
                            !Float.isNaN(cell.style.height) || !Float.isNaN(cell.style.width)) return false;
                }
                rows.add(row);
            } else return false;
        }
        return true;
    }

    boolean classify(TableWitnessClasses metrics) {
        classes = metrics.classify(rows);
        if (classes == null) return false;
        for (int i = 0; i < classes.length; i++) {
            if (classes[i] == representatives.size()) representatives.add(rows.get(i));
        }
        return true;
    }
}
