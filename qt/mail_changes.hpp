#pragma once
#include "mail_selection.hpp"

namespace MailChanges {
// A group is one user action. A unified selection may span several accounts.
struct Change {
    QJsonObject owner, source;
    QJsonArray keys;
    QString action, destination;
    quint64 group, epoch;
    bool reading;

    bool removes() const { return action == "trash" || action == "move"; }

    static bool inbox(const QJsonObject &folder) {
        return folder.value("inbox").toBool() ||
            folder.value("folderKey").toString().compare("INBOX", Qt::CaseInsensitive) == 0;
    }

    bool masks(const QJsonObject &account, const QJsonObject &folder, const QString &key) const {
        if (!removes() || owner != account || key.isEmpty() || !keys.contains(key)) return false;
        // A unified inbox can use {inbox:true} before its folder roster arrives.
        // Only INBOX is case-insensitive in IMAP. All other keys must match exactly.
        return (source.contains("folderKey") && source.value("folderKey") == folder.value("folderKey")) ||
            (inbox(source) && inbox(folder));
    }

    QJsonObject resume(const QJsonObject &page) const {
        if (page.value("draftOwner") != owner || page.contains("error") ||
            !(page.value("savedLogin").toBool() || page.value("liveConnection").toBool())) return {};
        const auto folder = page.value("folder").toInt(-1);
        const auto folders = page.value("folders").toArray();
        const auto current = folders.at(folder).toObject();
        if (source.contains("folderKey") ? current.value("key") != source.value("folderKey")
            : current.value("name").toString().compare("inbox", Qt::CaseInsensitive) != 0) return {};
        const auto rows = page.value("rows").toArray();
        for (auto key : keys) {
            int matches = 0;
            for (auto row : rows) matches += row.toObject().value("key") == key;
            if (matches != 1) return {};
        }
        QJsonObject command{{"action","batch"},{"id",keys},{"folder",folder},{"path",action}};
        if (!destination.isEmpty()) {
            const auto target = MailSelection::uniqueFolderId(folders, destination);
            if (!target || *target == folder || folders.at(*target).toObject().value("key") != destination) return {};
            command["changes"] = QJsonObject{{"destination",*target}};
        }
        return {{"action","resume"},{"savedLogin",page.value("savedLogin").toBool()},
                {"liveConnection",page.value("liveConnection").toBool()},{"changes",command}};
    }
    bool applied(const QJsonObject &page) const {
        if (page.contains("error") || page.value("stale").toBool() || page.value("draftOwner") != owner) return false;
        if (removes()) {
            if (!page.value("rows").isArray()) return false;
            for (auto row : page.value("rows").toArray())
                if (keys.contains(row.toObject().value("key"))) return false;
        }
        return true;
    }
};
}
