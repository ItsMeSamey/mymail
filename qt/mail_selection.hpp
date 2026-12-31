#pragma once
#include <QtWidgets>
#include "page_order.hpp"
#include <algorithm>
#include <optional>
#include <functional>

namespace MailSelection {
constexpr int StableKeyRole = Qt::UserRole + 5;
using Rows = QList<QJsonObject>;

// Some providers expose All Mail instead of Archive. Only substitute it for Archive actions.
inline QString specialDestination(const QJsonArray &folders, bool archive) {
    QString key;
    int best = 5;
    for (const auto &entry : folders) {
        const auto folder = entry.toObject();
        const auto raw = folder.value("key").toString();
        if (raw.isEmpty()) continue;
        const auto role = folder.value("unifiedFolder").toString(folder.value("role").toString());
        int rank = 5;
        if (role == (archive ? "archive" : "spam")) rank = 0;
        else if (archive && role == "all") rank = 2;
        else if (role.isEmpty()) {
            auto name = folder.value("name").toString().trimmed().toLower();
            if (name.startsWith("[gmail]/") || name.startsWith("[google mail]/")) name = name.section('/', 1);
            if (archive && (name == "archive" || name == "archives")) rank = 1;
            else if (archive && name == "all mail") rank = 3;
            else if (!archive && (name == "spam" || name == "junk" || name == "junk email" || name == "junk e-mail")) rank = 1;
        }
        if (rank < best) { best = rank; key = raw; }
        else if (rank == best) key.clear();
    }
    return key;
}

// Keep the press-time modifiers until release/activation: releasing Ctrl
// before mouse-up must not turn a selection gesture into an open request.
class MessageList final : public QListWidget {
    bool selecting = false;
    QTimer preview;
    QPersistentModelIndex target;
    static bool modifiesSelection(Qt::KeyboardModifiers mods) {
        return mods.testFlag(Qt::ControlModifier) || mods.testFlag(Qt::ShiftModifier);
    }
protected:
    QItemSelectionModel::SelectionFlags selectionCommand(const QModelIndex &index, const QEvent *event = nullptr) const override {
        return selecting ? QListWidget::selectionCommand(index, event) : QItemSelectionModel::NoUpdate;
    }
    void hideEvent(QHideEvent *event) override {
        cancelPreview();
        QListWidget::hideEvent(event);
    }
    void mousePressEvent(QMouseEvent *event) override {
        cancelPreview();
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
        const bool plain = event->modifiers() == Qt::NoModifier;
        if (plain && event->key() == Qt::Key_Space) {
            if (!event->isAutoRepeat() && currentItem() && !currentItem()->isHidden() && onToggleCheck)
                onToggleCheck(currentItem());
            event->accept();
            return;
        }
        cancelPreview();
        if (checking && event->key() == Qt::Key_Escape) {
            clearSelection();
            event->accept();
            return;
        }
        const bool prior = selecting;
        selecting = selecting || modifiesSelection(event->modifiers());
        QListWidget::keyPressEvent(event);
        selecting = prior;
        if (plain) switch (event->key()) {
        case Qt::Key_Up: case Qt::Key_Down: case Qt::Key_Home: case Qt::Key_End:
        case Qt::Key_PageUp: case Qt::Key_PageDown:
            schedulePreview();
        }
    }
public:
    explicit MessageList(QWidget *parent = nullptr) : QListWidget(parent) {
        preview.setSingleShot(true);
        connect(&preview, &QTimer::timeout, this, [this] {
            if (onScheduled) onScheduled(nullptr);
            if (target.isValid() && target == currentIndex() && !isRowHidden(target.row()) && onPreview)
                onPreview(currentItem());
        });
    }
    std::function<void(QListWidgetItem *)> onPreview, onToggleCheck, onScheduled;
    bool previewPending() const { return preview.isActive() && target.isValid() && target == currentIndex(); }
    void cancelPreview() {
        if (!preview.isActive()) return;
        preview.stop();
        if (onScheduled) onScheduled(nullptr);
    }
    void schedulePreview(int delay = 100) {
        target = currentIndex();
        preview.start(delay);
        if (onScheduled && previewPending() && !isRowHidden(target.row())) onScheduled(currentItem());
    }
    bool checking = false;
    bool selectionGesture() const { return selecting; }
};

// Never trust a retained index after a model
// replacement: each item must still identify the exact current stable key.
inline Rows validatedRows(const QListWidget &list, const QJsonObject &page, const QList<QListWidgetItem *> &items) {
    const auto source = page.value("rows").toArray();
    Rows result;
    QSet<QString> admitted;
    for (const auto *item : items) {
        if (!item || item->listWidget() != &list || item->isHidden()) continue;
        bool valid;
        const auto i = item->data(Qt::UserRole).toLongLong(&valid);
        if (!valid || i < 0 || i >= source.size()) return {};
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

inline Rows rowForItem(const QListWidget &list, const QJsonObject &page, QListWidgetItem *item) {
    return validatedRows(list, page, {item});
}

inline Rows rows(const QListWidget &list, const QJsonObject &page) {
    if (list.selectionModel()->hasSelection()) return validatedRows(list, page, list.selectedItems());
    return rowForItem(list, page, list.currentItem());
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
    // The cache tuple and signedIn change shape when a saved account reconnects.
    // The draft owner carries the same host and user on both sides.
    const auto folder = [](const QJsonObject &page) {
        for (const auto &entry : page.value("folders").toArray())
            if (entry.toObject().value("id") == page.value("folder")) return entry.toObject().value("key");
        return QJsonValue();
    };
    const auto account = a.value("draftOwner").toObject();
    const bool sameAccount = !account.value("host").toString().isEmpty() && !account.value("user").toString().isEmpty()
        ? account == b.value("draftOwner").toObject()
        : a.value("owner") == b.value("owner") && a.value("signedIn") == b.value("signedIn");
    return sameAccount && a.value("folder") == b.value("folder") && folder(a) == folder(b);
}

// A refresh waits for the mailbox transport, not local presentation.
inline bool mailboxPresentationAvailable(bool busy, const QString &operation, const QJsonObject &page) {
    return !busy || (operation == "refresh" && page.value("rows").isArray());
}

inline bool preserveVisibleSelection(const QString &operation, bool warmed, bool switched,
                                      const QJsonObject &before, const QJsonObject &after) {
    return (warmed || operation == "refresh") && !switched && sameScope(before, after);
}

// A backend mutation owns commands, not already-rendered local controls.
// Only these exact stable-mailbox operations may retain a local presentation
// receipt. Store minimal identity fields, not the message rows or body.
struct LocalControlScope {
    QString operation;
    QJsonValue owner, signedIn, folder, folderKey;
    quint64 epoch;
};
inline std::optional<LocalControlScope> captureLocalControls(const QString &operation,
    const QJsonObject &page, quint64 epoch) {
    if (operation != "refresh" && operation != "star" && operation != "seen" && operation != "batch")
        return std::nullopt;
    auto owner = page.value("owner");
    const auto draft = page.value("draftOwner").toObject();
    if (owner.toArray().isEmpty() && !draft.value("host").toString().isEmpty() && !draft.value("user").toString().isEmpty())
        owner = QJsonArray{draft.value("host"), draft.value("user")};
    const auto signedIn = page.value("signedIn");
    const auto folder = page.value("folder");
    if (!page.value("rows").isArray() || !folder.isDouble() ||
        (owner.toArray().isEmpty() && signedIn.toString().isEmpty())) return std::nullopt;
    QJsonValue key;
    int matches = 0;
    for (const auto &entry : page.value("folders").toArray()) {
        const auto row = entry.toObject();
        if (row.value("id") != folder) continue;
        key = row.value("key");
        ++matches;
    }
    if (matches != 1 || key.isUndefined() || key.isNull() ||
        (key.isString() && key.toString().isEmpty() && owner.toArray().at(0).toString() != "maildir")) return std::nullopt;
    return LocalControlScope{operation, owner, signedIn, folder, key, epoch};
}
inline bool localControlsAvailable(bool busy, const std::optional<LocalControlScope> &origin,
    const QString &operation, const QJsonObject &page, quint64 epoch) {
    if (!busy) return true;
    if (!origin) return false;
    const auto current = captureLocalControls(operation, page, epoch);
    return current && origin->operation == current->operation && origin->epoch == current->epoch &&
        origin->owner == current->owner && origin->signedIn == current->signedIn &&
        origin->folder == current->folder && origin->folderKey == current->folderKey;
}

// A folder click during refresh carries only stable folder identity, never
// the old numeric target index. Require exact unique target key and ID.
struct RefreshFolderReceipt {
    LocalControlScope scope;
    QString key;
};
inline std::optional<qint64> uniqueFolderId(const QJsonArray &folders, const QString &key) {
    if (key.isEmpty()) return std::nullopt;
    std::optional<qint64> id;
    for (const auto &entry : folders) {
        const auto row = entry.toObject();
        if (row.value("key").toString() != key) continue;
        const auto value = row.value("id");
        const auto candidate = value.toInteger(-1);
        if (id || candidate < 0 || !value.isDouble() || value != QJsonValue(candidate)) return std::nullopt;
        id = candidate;
    }
    if (!id) return std::nullopt;
    int matches = 0;
    for (const auto &entry : folders)
        if (entry.toObject().value("id") == QJsonValue(*id)) ++matches;
    return matches == 1 ? id : std::nullopt;
}
inline std::optional<RefreshFolderReceipt> captureRefreshFolder(const QJsonObject &page,
    qint64 target, quint64 epoch) {
    const auto scope = captureLocalControls("refresh", page, epoch);
    if (!scope || target < 0 || QJsonValue(target) == scope->folder) return std::nullopt;
    const auto folders = page.value("folders").toArray();
    for (const auto &entry : folders) {
        const auto row = entry.toObject();
        if (row.value("id") != QJsonValue(target)) continue;
        const auto key = row.value("key").toString();
        if (uniqueFolderId(folders, key) != std::optional<qint64>(target)) return std::nullopt;
        return RefreshFolderReceipt{*scope, key};
    }
    return std::nullopt;
}
inline std::optional<qint64> admitRefreshFolder(const RefreshFolderReceipt &receipt,
    const QJsonObject &page, quint64 epoch, bool mailboxVisible, bool busy) {
    if (busy || !mailboxVisible ||
        !localControlsAvailable(true, std::optional<LocalControlScope>{receipt.scope}, "refresh", page, epoch))
        return std::nullopt;
    const auto target = uniqueFolderId(page.value("folders").toArray(), receipt.key);
    if (!target || QJsonValue(*target) == page.value("folder")) return std::nullopt;
    return target;
}

// Keep the actual current folder selected while a different folder is only
// queued. Do not block the rail selection model: the view needs its signals
// to repaint the previous and restored highlights. Navigation uses explicit
// clicked/activated signals, not passive selection changes.
inline void restoreFolderSelection(QComboBox &folders, QListView &rail, qint64 current) {
    const QSignalBlocker comboUpdate(&folders);
    for (int i = 0; i < folders.count(); ++i) {
        if (folders.itemData(i).toLongLong() != current) continue;
        folders.setCurrentIndex(i);
        rail.setCurrentIndex(folders.model()->index(i, 0));
        return;
    }
}

// One explicit flag target from a visible, online OAuth mailbox refresh.
struct RefreshFlagReceipt {
    LocalControlScope scope;
    QSet<QString> keys;
    bool star, enabled;
};
inline QSet<QString> flagKeys(const Rows &selected) {
    QSet<QString> result;
    if (selected.isEmpty() || selected.size() > 64) return {};
    for (const auto &row : selected) {
        const auto key = row.value("key").toString();
        if (key.isEmpty() || result.contains(key)) return {};
        result.insert(key);
    }
    return result;
}
inline bool refreshFlagAvailable(const QJsonObject &page, const Rows &selected) {
    return !page.value("cached").toBool() && !page.value("signedIn").toString().isEmpty() &&
        !flagKeys(selected).isEmpty();
}
inline std::optional<RefreshFlagReceipt> captureRefreshFlag(const QJsonObject &page,
    const Rows &selected, quint64 epoch, bool star) {
    if (!refreshFlagAvailable(page, selected)) return std::nullopt;
    const auto scope = captureLocalControls("refresh", page, epoch);
    if (!scope) return std::nullopt;
    return RefreshFlagReceipt{*scope, flagKeys(selected), star,
        !allFlagged(selected, star ? QString("star") : QString("read"))};
}
inline void retireDepartedRefreshFlag(std::optional<RefreshFlagReceipt> &receipt, const Rows &selected) {
    if (receipt && receipt->keys != flagKeys(selected)) receipt.reset();
}
inline std::optional<QJsonArray> admitRefreshFlag(const RefreshFlagReceipt &receipt,
    const QJsonObject &page, const Rows &selected, quint64 epoch, bool mailboxVisible, bool busy) {
    if (busy || !mailboxVisible || !refreshFlagAvailable(page, selected) ||
        receipt.keys != flagKeys(selected) ||
        !localControlsAvailable(true, std::optional<LocalControlScope>{receipt.scope}, "refresh", page, epoch))
        return std::nullopt;
    const auto current = page.value("rows").toArray();
    for (const auto &row : selected) {
        const auto id = row.value("id").toInteger(-1);
        if (id < 0 || id >= current.size() || current.at(id).toObject() != row) return std::nullopt;
    }
    return keys(selected); // Exact current order for existing batch command.
}
inline QString refreshFlagAction(const RefreshFlagReceipt &r) {
    return r.star ? (r.enabled ? "star" : "unstar") : (r.enabled ? "read" : "unread");
}

// The user may choose another message while refreshing. Never retain its
// old row index: only a matching visible stable key in the refreshed exact
// account/folder/epoch may become a read request.
struct RefreshReadReceipt {
    QJsonObject origin;
    QString key;
    quint64 mailboxEpoch;
};

inline bool mailboxActuallyVisible(const QWidget &window, const QWidget &list) {
    return window.isVisible() && !window.isMinimized() && list.isVisible();
}

// A newer local selection/filter departure must not be resurrected when
// a later click-free selection change makes the old key visible again.
inline void retireDepartedRefreshRead(std::optional<RefreshReadReceipt> &receipt, const Rows &selected) {
    if (receipt && (selected.size() != 1 || selected.first().value("key").toString() != receipt->key))
        receipt.reset();
}

// Hide events (including a hidden parent feed) retire the intent even if
// the same route is shown again before the refresh response arrives.
class RefreshReadVisibility final : public QObject {
    QWidget &window;
    QWidget &list;
    std::optional<RefreshReadReceipt> &receipt;
    std::optional<RefreshFlagReceipt> *flag;
    std::optional<RefreshFolderReceipt> *folder;
protected:
    bool eventFilter(QObject *watched, QEvent *event) override {
        if ((watched == &window || watched == &list) &&
            (event->type() == QEvent::Hide ||
             (watched == &window && event->type() == QEvent::WindowStateChange && window.isMinimized()))) {
            receipt.reset();
            if (flag) flag->reset();
            if (folder) folder->reset();
        }
        return false;
    }
public:
    RefreshReadVisibility(QWidget &window, QWidget &list, std::optional<RefreshReadReceipt> &receipt,
                          std::optional<RefreshFlagReceipt> *flag = nullptr,
                          std::optional<RefreshFolderReceipt> *folder = nullptr)
        : window(window), list(list), receipt(receipt), flag(flag), folder(folder) {
        window.installEventFilter(this);
        list.installEventFilter(this);
    }
};

inline std::optional<qint64> admitRefreshRead(const RefreshReadReceipt &receipt,
    const QJsonObject &page, const Rows &selected, quint64 epoch, bool mailboxVisible, bool busy) {
    if (busy || !mailboxVisible || receipt.mailboxEpoch != epoch || receipt.key.isEmpty() ||
        !sameScope(receipt.origin, page) || selected.size() != 1 ||
        selected.first().value("key").toString() != receipt.key) return std::nullopt;
    const auto id = selected.first().value("id").toInteger(-1);
    const auto current = page.value("rows").toArray();
    if (id < 0 || id >= current.size() || current.at(id).toObject() != selected.first()) return std::nullopt;
    return id;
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
        const auto *item = dynamic_cast<const MailPageOrder::Item *>(list.item(int(index)));
        bool validId = false;
        const auto id = item ? item->data(Qt::UserRole).toLongLong(&validId) : -1;
        if (!validId || id < 0 || id >= newRows.size() || item->sourceIndex != id) return false;
        const auto oldRow = oldRows.at(id).toObject(), newRow = newRows.at(id).toObject();
        const auto key = newRow.value("key").toString();
        if (key.isEmpty() || seen.contains(key) || oldRow.value("key") != newRow.value("key") ||
            oldRow.value("id").toInteger(-1) != id || newRow.value("id").toInteger(-1) != id ||
            item->data(StableKeyRole).toString() != key) return false;
        seen.insert(key);
    }
    return true;
}

// Pixel-relative anchor for insertions, reorders and filter matches that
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
    if (!anchor.key.isEmpty() && (!item || item->data(StableKeyRole).toString() != anchor.key)) {
        for (int i = 0; i < list.count(); ++i)
            if (list.item(i)->data(StableKeyRole).toString() == anchor.key) {
                item = list.item(i);
                break;
            }
    }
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
        auto *item = reuse ? static_cast<MailPageOrder::Item *>(list.item(int(index))) :
            new MailPageOrder::Item(&list, int(index));
        const auto value = newRows.at(item->sourceIndex);
        const bool changed = !reuse || oldRows.at(item->sourceIndex) != value;
        if (changed) item->row = value.toObject();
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
    QSet<QString> keys;
    keys.reserve(expected.size());
    for (const auto &value : expected) {
        const auto key = value.toString();
        if (!key.isEmpty()) keys.insert(key);
    }
    if (keys.isEmpty()) return;
    const auto source = page.value("rows").toArray();
    // One selection update for the entire receipt. Qt otherwise merges a
    // growing set of ranges for every single restored item on the UI thread.
    QItemSelection restored;
    int first = -1, last = -1;
    for (int n = 0; n < list.count(); ++n) {
        auto *item = list.item(n);
        if (item->isHidden()) continue;
        const auto i = item->data(Qt::UserRole).toLongLong();
        if (i < 0 || i >= source.size()) continue;
        const auto row = source.at(i).toObject();
        const auto key = row.value("key").toString();
        if (!keys.contains(key) || row.value("id").toInteger(-1) != i ||
            item->data(StableKeyRole).toString() != key) continue;
        if (first < 0 || n != last + 1) {
            if (first >= 0) restored.select(list.model()->index(first, 0), list.model()->index(last, 0));
            first = n;
        }
        last = n;
    }
    if (first >= 0) restored.select(list.model()->index(first, 0), list.model()->index(last, 0));
    list.selectionModel()->select(restored, QItemSelectionModel::Select);
}

}
