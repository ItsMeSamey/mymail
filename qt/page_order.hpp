#pragma once
#include <QtWidgets>
#include <algorithm>

namespace MailPageOrder {
// These values also index Android's MailPageOrder. Sorting never changes IDs
// or the server page used for reads, pagination and batch operations.
enum Order { Server, Newest, Oldest, Sender, Subject };
struct Item final : QListWidgetItem {
    const int sourceIndex;
    QJsonObject row;
    int rank;
    Item(QListWidget *list, int index) : QListWidgetItem(list), sourceIndex(index), rank(index) {}
    bool operator<(const QListWidgetItem &other) const override {
        return rank < static_cast<const Item &>(other).rank;
    }
};

inline bool apply(QListWidget &list, int order) {
    if (list.count() < 2) return false;
    QVector<Item *> source(list.count());
    QSet<Item *> hidden;
    for (int i = 0; i < list.count(); ++i) {
        auto *item = dynamic_cast<Item *>(list.item(i));
        if (!item || item->sourceIndex < 0 || item->sourceIndex >= source.size() || source[item->sourceIndex])
            return false;
        source[item->sourceIndex] = item;
        if (item->isHidden()) hidden.insert(item);
    }
    // Thread IDs are scoped to one mailbox. Start from the server order every
    // time so a tie never inherits the preceding sort choice.
    struct Group { QList<Item *> items; QString text; qint64 date; bool missing; };
    QVector<Group> groups;
    QHash<QPair<int,QString>, int> threads;
    for (auto *item : source) {
        const auto &row = item->row;
        const auto thread = row.value("thread").toString();
        if (!thread.isEmpty()) {
            const auto key = qMakePair(row.value("accountIndex").toInt(-1), thread);
            const auto index = threads.value(key, -1);
            if (index >= 0) {
                groups[index].items.append(item);
                continue;
            }
            threads.insert(key, groups.size());
        }
        const auto date = row.value("date");
        const auto text = order == Sender || order == Subject ?
            row.value(order == Sender ? "sender" : "subject").toString() : QString();
        groups.append({{item}, text, date.toInteger(), order == Sender || order == Subject ?
            text.trimmed().isEmpty() : !date.isDouble()});
    }
    if (order != Server) std::stable_sort(groups.begin(), groups.end(), [order](const Group &a, const Group &b) {
        if (a.missing != b.missing) return !a.missing;
        if (a.missing) return false;
        if (order == Newest || order == Oldest) return order == Newest ? a.date > b.date : a.date < b.date;
        return QString::compare(a.text, b.text, Qt::CaseInsensitive) < 0;
    });
    int rank = 0;
    bool changed = false;
    for (const auto &group : groups) for (auto *item : group.items) {
        if (list.item(rank) != item) changed = true;
        item->rank = rank++;
    }
    if (!changed) return false;
    const QSignalBlocker block(&list);
    list.sortItems();
    for (auto *item : source) item->setHidden(hidden.contains(item));
    return true;
}
}
