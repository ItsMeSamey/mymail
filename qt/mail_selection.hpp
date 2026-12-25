#pragma once
#include <QtWidgets>
#include <algorithm>

namespace MailSelection {
constexpr int StableKeyRole = Qt::UserRole + 5;
using Rows = QList<QJsonObject>;

// Keep the press-time modifiers until release/activation: releasing Ctrl
// before mouse-up must not turn a selection gesture into an open request.
class MessageList final : public QListWidget {
    bool selecting = false;
    static bool modifiesSelection(Qt::KeyboardModifiers mods) {
        return mods.testFlag(Qt::ControlModifier) || mods.testFlag(Qt::ShiftModifier);
    }
protected:
    void mousePressEvent(QMouseEvent *event) override {
        selecting = modifiesSelection(event->modifiers());
        QListWidget::mousePressEvent(event);
    }
    void mouseReleaseEvent(QMouseEvent *event) override {
        selecting = selecting || modifiesSelection(event->modifiers());
        QListWidget::mouseReleaseEvent(event);
        selecting = false;
    }
    void mouseDoubleClickEvent(QMouseEvent *event) override {
        selecting = selecting || modifiesSelection(event->modifiers());
        QListWidget::mouseDoubleClickEvent(event);
    }
    void keyPressEvent(QKeyEvent *event) override {
        const bool prior = selecting;
        selecting = selecting || modifiesSelection(event->modifiers());
        QListWidget::keyPressEvent(event);
        selecting = prior;
    }
public:
    using QListWidget::QListWidget;
    bool selectionGesture() const { return selecting; }
};

// Visible selected rows only. Never trust a retained index after a model
// replacement: each item must still identify the exact current stable key.
inline Rows rows(const QListWidget &list, const QJsonObject &page) {
    const auto source = page.value("rows").toArray();
    Rows result;
    QSet<QString> admitted;
    for (const auto *item : list.selectedItems()) {
        if (item->isHidden()) continue;
        const auto i = item->data(Qt::UserRole).toLongLong();
        if (i < 0 || i >= source.size()) return {};
        const auto row = source.at(i).toObject();
        const auto key = row.value("key").toString();
        if (key.isEmpty() || row.value("id").toInteger(-1) != i ||
            item->data(StableKeyRole).toString() != key || admitted.contains(key)) return {};
        admitted.insert(key);
        result.append(row);
    }
    std::sort(result.begin(), result.end(), [](const auto &a, const auto &b) {
        return a.value("id").toInteger() < b.value("id").toInteger();
    });
    return result;
}

inline QJsonArray keys(const Rows &rows) {
    QJsonArray result;
    for (const auto &row : rows) result.append(row.value("key"));
    return result;
}

inline bool matchesReader(const Rows &rows, const QJsonObject &active) {
    return rows.size() == 1 && !active.isEmpty() &&
        rows.first().value("key") == active.value("key") && rows.first().value("id") == active.value("id");
}

inline bool admitBatch(const QJsonObject &origin, const QJsonObject &current, const QJsonArray &expected,
    const Rows &selected, bool confirmed, quint64 entryEpoch, quint64 currentEpoch) {
    return confirmed && entryEpoch == currentEpoch && !expected.isEmpty() &&
        origin == current && expected == keys(selected);
}

inline bool allFlagged(const Rows &rows, const QString &flag) {
    return !rows.isEmpty() && std::all_of(rows.cbegin(), rows.cend(), [&](const auto &row) {
        return row.value(flag).toBool();
    });
}

inline bool sameScope(const QJsonObject &a, const QJsonObject &b) {
    // Online pages expose signedIn, restored pages expose owner. In either
    // case require equality of both identities, plus the actual folder record.
    const auto folder = [](const QJsonObject &page) {
        for (const auto &entry : page.value("folders").toArray())
            if (entry.toObject().value("id") == page.value("folder")) return entry.toObject().value("key");
        return QJsonValue();
    };
    return a.value("owner") == b.value("owner") && a.value("signedIn") == b.value("signedIn") &&
        a.value("folder") == b.value("folder") && folder(a) == folder(b);
}

// A content-only response (flags, preview text, etc.) may reuse the actual
// item objects iff the ordered row identities and current model agree.
// Never reuse by index across an account/folder switch or reorder.
inline bool canReuseRows(const QListWidget &list, const QJsonObject &before, const QJsonObject &after) {
    if (!sameScope(before, after) || list.isSortingEnabled() ||
        !before.value("rows").isArray() || !after.value("rows").isArray()) return false;
    const auto oldRows = before.value("rows").toArray(), newRows = after.value("rows").toArray();
    if (oldRows.size() != newRows.size() || newRows.size() != list.count()) return false;
    QSet<QString> seen;
    seen.reserve(newRows.size());
    for (qsizetype index = 0; index < newRows.size(); ++index) {
        const auto oldRow = oldRows.at(index).toObject(), newRow = newRows.at(index).toObject();
        const auto key = newRow.value("key").toString();
        const auto *item = list.item(int(index));
        bool validId = false;
        const auto itemId = item ? item->data(Qt::UserRole).toLongLong(&validId) : -1;
        if (!item || !validId || key.isEmpty() || seen.contains(key) || oldRow.value("key") != newRow.value("key") ||
            oldRow.value("id").toInteger(-1) != index || newRow.value("id").toInteger(-1) != index ||
            itemId != index ||
            item->data(StableKeyRole).toString() != key) return false;
        seen.insert(key);
    }
    return true;
}

// Pixel-relative anchor for an unchanged ordered model whose filter matches
// may change. A hidden/missing anchor falls back to the previous offset.
struct ScrollAnchor {
    int row = -1;
    QString key;
    int top = 0;
};
inline ScrollAnchor captureScrollAnchor(const QListWidget &list) {
    const auto *item = list.itemAt(QPoint(list.viewport()->width()/2, 0));
    return item && !item->isHidden()
        ? ScrollAnchor{list.row(item), item->data(StableKeyRole).toString(), list.visualItemRect(item).top()}
        : ScrollAnchor{};
}
inline void restoreScrollAnchor(QListWidget &list, const ScrollAnchor &anchor, int fallback) {
    const auto *item = list.item(anchor.row);
    if (!item || item->isHidden() || anchor.key.isEmpty() ||
        item->data(StableKeyRole).toString() != anchor.key || list.verticalScrollMode()!=QAbstractItemView::ScrollPerPixel) {
        list.verticalScrollBar()->setValue(fallback);
        return;
    }
    list.scrollToItem(item, QAbstractItemView::PositionAtTop);
    auto *bar = list.verticalScrollBar();
    bar->setValue(bar->value() + list.visualItemRect(item).top() - anchor.top);
}

// Caller already checked both mailbox scope and model identities before
// replacing state. Callback retains the existing selection policy while
// receiving a single changed/new-row bit for presentation work.
template<class Visit>
bool reconcileRows(QListWidget &list, const QJsonArray &oldRows, const QJsonArray &newRows,
                   bool reuse, Visit visit) {
    bool topologyChanged = !reuse;
    if (!reuse) list.clear();
    list.clearSelection();
    for (qsizetype index = 0; index < newRows.size(); ++index) {
        const auto value = newRows.at(index);
        auto *item = reuse ? list.item(int(index)) : new QListWidgetItem(&list);
        const bool changed = !reuse || oldRows.at(index) != value;
        const bool wasHidden = item->isHidden();
        visit(item, value.toObject(), changed);
        if (changed && item->isHidden()!=wasHidden) topologyChanged = true;
    }
    return topologyChanged;
}

// A failed batch has no new mailbox page. Restore only originally admitted
// keys that still identify visible rows in the same exact route and epoch.
inline void restoreFailedBatch(QListWidget &list, const QJsonObject &origin, const QJsonObject &page,
    const QJsonArray &expected, quint64 entryEpoch, quint64 currentEpoch) {
    const QSignalBlocker block(&list);
    list.clearSelection();
    if (entryEpoch != currentEpoch || origin != page || !sameScope(origin, page)) return;
    const auto source = page.value("rows").toArray();
    for (int n = 0; n < list.count(); ++n) {
        auto *item = list.item(n);
        if (item->isHidden()) continue;
        const auto i = item->data(Qt::UserRole).toLongLong();
        if (i < 0 || i >= source.size()) continue;
        const auto row = source.at(i).toObject();
        const auto key = row.value("key").toString();
        if (!key.isEmpty() && row.value("id").toInteger(-1) == i &&
            item->data(StableKeyRole).toString() == key && expected.contains(row.value("key")))
            item->setSelected(true);
    }
}

}
